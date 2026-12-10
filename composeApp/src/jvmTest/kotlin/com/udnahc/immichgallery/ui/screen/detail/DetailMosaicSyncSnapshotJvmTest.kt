package com.udnahc.immichgallery.ui.screen.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.russhwolf.settings.Settings
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.dao.AlbumDao
import com.udnahc.immichgallery.data.local.entity.AssetEntity
import com.udnahc.immichgallery.data.remote.HttpClientFactory
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.data.repository.SessionStateRepository
import com.udnahc.immichgallery.data.repository.VIEW_CONFIG_MOSAIC_COLUMN_COUNT_KEY
import com.udnahc.immichgallery.di.platformModule
import com.udnahc.immichgallery.di.sharedModule
import com.udnahc.immichgallery.domain.action.auth.RunSessionOperationAction
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheOwnerType
import com.udnahc.immichgallery.domain.model.GroupSize
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.model.mosaicDisplayCacheFamiliesKey
import com.udnahc.immichgallery.test.TestSettings
import com.udnahc.immichgallery.ui.screen.album.AlbumDetailViewModel
import com.udnahc.immichgallery.ui.screen.people.PersonDetailViewModel
import com.udnahc.immichgallery.ui.util.SyncActivityTracker
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DetailMosaicSyncSnapshotJvmTest {
    @Test fun albumAndPersonNormalizeSavedMosaicDensityAtConstruction() = runBlocking {
        val rawConfig = ViewConfig(mosaicColumnCount = 0)
        for (owner in DetailMosaicCacheOwnerType.entries) {
            withDetail(
                owner,
                savedMosaicColumnCount = rawConfig.mosaicColumnCount,
                // Keep any observer-driven repair from hiding the constructor's initial value.
                beforeLayout = { awaitCancellation() },
                fetch = { pageOf(null) }
            ) {
                val initialConfig = when (val vm = viewModel) {
                    is AlbumDetailViewModel -> vm.state.value.viewConfig
                    is PersonDetailViewModel -> vm.state.value.viewConfig
                    else -> error("Unexpected detail ViewModel")
                }
                assertEquals(rawConfig.normalized, initialConfig, owner.name)
            }
        }
    }

    @Test fun albumSettingsPreparesTheFullCommitAfterACompetingRefresh() =
        fullSnapshotSurvivesRefresh(DetailMosaicCacheOwnerType.ALBUM)

    @Test fun personSettingsPreparesTheFullCommitAfterACompetingRefresh() =
        fullSnapshotSurvivesRefresh(DetailMosaicCacheOwnerType.PERSON)

    private fun fullSnapshotSurvivesRefresh(owner: DetailMosaicCacheOwnerType) = runBlocking {
        val admitted = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val firstPages = AtomicInteger()
        withDetail(owner, beforeLayout = {
            if (currentCoroutineContext()[CoroutineName]?.name == "settings") {
                admitted.complete(Unit)
                resume.await()
            }
        }, fetch = { page ->
            if (page == 2) pageOf("tail")
            else when (firstPages.incrementAndGet()) {
                1 -> pageOf("initial", next = 2)
                2 -> pageOf("full", next = 2)
                else -> pageOf("replacement", next = 2)
            }
        }) {
            states.first { it.ids == listOf("initial") && it.next == 2 }
            setWidth(360f)
            states.first { it.width == 360f }
            coroutineScope {
                val preparing = async(CoroutineName("settings")) { prepare(cachedConfig) }
                admitted.await()
                val complete = states.first { it.ids == listOf("full", "tail") && it.next == null }
                refresh()
                states.first { it.ids == listOf("replacement") && it.next == 2 && !it.syncing }
                val roomIds = when (owner) {
                    DetailMosaicCacheOwnerType.ALBUM -> database.albumDao().getAlbumAssets(OWNER_ID)
                    DetailMosaicCacheOwnerType.PERSON -> database.personDao().getPersonAssets(OWNER_ID)
                }.map { it.id }
                assertEquals(listOf("replacement"), roomIds)
                resume.complete(Unit)
                preparing.await().getOrThrow()
                val sections = database.detailMosaicCacheDao().getAssignments(
                    owner.name, OWNER_ID, GroupSize.MONTH.name, cachedConfig.mosaicColumnCount,
                    mosaicDisplayCacheFamiliesKey(cachedConfig.mosaicFamilies)
                )
                assertEquals(complete.assets.detailPersistentFingerprint(), sections.single().assetFingerprint)
            }
        }
    }

    @Test fun albumAndPersonReleaseBothColdAndWarmSyncIndicatorsOnCancellation() = runBlocking {
        for (owner in DetailMosaicCacheOwnerType.entries) {
            for (warm in listOf(false, true)) {
                val fullSync = CompletableDeferred<Unit>()
                val requests = AtomicInteger()
                withDetail(owner, fetch = {
                    if (requests.incrementAndGet() == 1) pageOf(if (warm) "cached" else null, next = 2)
                    else {
                        fullSync.complete(Unit)
                        awaitCancellation()
                    }
                }) {
                    states.first { it.next == 2 && !it.building && !it.syncing }
                    coroutineScope {
                        val applying = async { prepare(cachedConfig) }
                        fullSync.await()
                        val busy = states.first()
                        assertEquals(warm, busy.syncing)
                        assertEquals(!warm, busy.building)
                        applying.cancelAndJoin()
                    }
                    val idle = states.first()
                    assertFalse(idle.building)
                    assertFalse(idle.syncing)
                    assertEquals(0, activity.activeCount.value)
                }
            }
        }
    }

    @Test fun changedAlbumPagePublishesAssetsAndCursorBeforeLayoutAdmission() = runBlocking {
        val releasePage = CompletableDeferred<Unit>()
        val admission = CompletableDeferred<Snapshot>()
        lateinit var read: suspend () -> Snapshot
        withDetail(DetailMosaicCacheOwnerType.ALBUM, observeAlbumChanges = false,
            beforeLayout = { admission.complete(read()) }, fetch = {
                releasePage.await()
                pageOf("new")
            }) {
            read = { states.first() }
            releasePage.complete(Unit)
            val atInvalidation = admission.await()
            assertEquals(listOf("new"), atInvalidation.ids)
            assertFalse(atInvalidation.hasMore)
            assertFalse(atInvalidation.building)
        }
    }

    @Test fun albumAndPersonClaimOnePageBeforeTheirIoDispatcherCanStart() = runBlocking {
        for (owner in DetailMosaicCacheOwnerType.entries) {
            val calls = AtomicInteger()
            val pageTwo = CompletableDeferred<Unit>()
            withDetail(owner, fetch = { page ->
                if (page == 1) pageOf("first", next = 2)
                else {
                    calls.incrementAndGet()
                    check(page == 2)
                    pageTwo.await()
                    pageOf("second", next = 3)
                }
            }) {
                states.first { it.next == 2 && !it.building && !it.syncing }
                activity.activeCount.first { it == 0 }
                // Hold the single IO lane until both callers and an unrelated state update finish.
                withContext(io) {
                    runBlocking {
                        val start = CompletableDeferred<Unit>()
                        repeat(2) {
                            launch(Dispatchers.Default) {
                                start.await()
                                loadMore()
                            }
                        }
                        launch(Dispatchers.Default) {
                            start.await()
                            setWidth(480f)
                        }
                        start.complete(Unit)
                    }
                    assertTrue(states.first().loadingMore)
                    assertEquals(0, calls.get())
                }
                pageTwo.complete(Unit)
                states.first { !it.loadingMore && it.next == 3 && it.ids == listOf("first", "second") }
                assertEquals(1, calls.get())
            }
        }
    }

    private data class Snapshot(
        val assets: List<Asset>,
        val width: Float,
        val next: Int?,
        val hasMore: Boolean,
        val building: Boolean,
        val syncing: Boolean,
        val loadingMore: Boolean
    ) {
        val ids get() = assets.map(Asset::id)
    }

    private class Detail(
        val viewModel: ViewModel,
        val states: Flow<Snapshot>,
        val setWidth: (Float) -> Unit,
        val prepare: suspend (ViewConfig) -> Result<Unit>,
        val refresh: () -> Unit,
        val loadMore: () -> Unit,
        val io: CoroutineDispatcher,
        val database: AppDatabase,
        val activity: SyncActivityTracker
    )

    private suspend fun withDetail(
        owner: DetailMosaicCacheOwnerType,
        observeAlbumChanges: Boolean = true,
        savedMosaicColumnCount: Int? = null,
        beforeLayout: suspend () -> Unit = {},
        fetch: suspend (Int) -> String,
        block: suspend Detail.() -> Unit
    ) = withTimeout(15_000) {
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO).build()
        val client = HttpClientFactory.create(MockEngine { request ->
            val json = when (request.url.encodedPath) {
                "/api/albums/$OWNER_ID" -> """{"id":"$OWNER_ID","albumName":"Test","order":"desc"}"""
                "/api/search/metadata" -> {
                    val body = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                    fetch(Json.parseToJsonElement(body).jsonObject.getValue("page").jsonPrimitive.int)
                }
                else -> error("Unexpected request ${request.url.encodedPath}")
            }
            respond(json, headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        })
        val app = koinApplication {
            modules(sharedModule, platformModule(), module {
                single<AppDatabase> { db }
                single<Settings> {
                    TestSettings().apply {
                        savedMosaicColumnCount?.let {
                            putString("server_url", "https://immich.example")
                            putString("api_key", "test-key")
                            putInt(VIEW_CONFIG_MOSAIC_COLUMN_COUNT_KEY, it)
                        }
                    }
                }
                single<HttpClient> { client }
                if (!observeAlbumChanges) single<AlbumDao> {
                    object : AlbumDao by db.albumDao() {
                        // Isolate the sync result from the independently scheduled Room observer.
                        override fun observeAlbumAssets(albumId: String): Flow<List<AssetEntity>> = emptyFlow()
                    }
                }
            })
        }
        val io = Dispatchers.IO.limitedParallelism(1)
        try {
            val detail = with(app.koin) {
                get<ServerConfigRepository>().apply {
                    if (savedMosaicColumnCount == null) {
                        replaceSession("https://immich.example", "test-key")
                        setViewConfig(ViewConfig(mosaicEnabled = false, cacheMosaicResults = false))
                    } else {
                        assertEquals(savedMosaicColumnCount, getViewConfig().mosaicColumnCount)
                    }
                }
                val realRunner = RunSessionOperationAction(get<SessionStateRepository>())
                val runner = object : SessionOperationRunner by realRunner {
                    override suspend fun <T> runForOwner(ownerEpoch: Long, block: suspend () -> T): T {
                        beforeLayout()
                        return realRunner.runForOwner(ownerEpoch, block)
                    }
                }
                when (owner) {
                    DetailMosaicCacheOwnerType.ALBUM -> {
                        val vm = AlbumDetailViewModel(get(), get(), get(), get(), get(), get(), get(), get(),
                            get(), get(), get(), get(), get(), albumId = OWNER_ID, sessionOperationRunner = runner, ioDispatcher = io)
                        Detail(vm, vm.state.map { Snapshot(it.assets, it.availableWidth, it.nextPage, it.hasMore,
                            it.isBuilding, it.isSyncing, it.isLoadingMore) }, vm::setAvailableWidth,
                            vm::prepareMosaicViewConfig, vm::refreshAll, vm::loadMore, io, db, get())
                    }
                    DetailMosaicCacheOwnerType.PERSON -> {
                        val vm = PersonDetailViewModel(get(), get(), get(), get(), get(), get(), get(), get(), get(),
                            get(), get(), get(), get(), get(), personId = OWNER_ID, sessionOperationRunner = runner, ioDispatcher = io)
                        Detail(vm, vm.state.map { Snapshot(it.assets, it.availableWidth, it.nextPage, it.hasMore,
                            it.isBuilding, it.isSyncing, it.isLoadingMore) }, vm::setAvailableWidth,
                            vm::prepareMosaicViewConfig, vm::refreshAll, vm::loadMore, io, db, get())
                    }
                }
            }
            try {
                detail.block()
            } finally {
                withContext(NonCancellable) { detail.viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            }
        } finally {
            app.close()
            client.close()
            db.close()
        }
    }

    private fun pageOf(id: String?, next: Int? = null): String {
        val item = id?.let { """{"id":"$it","type":"IMAGE","width":400,"height":300,"fileCreatedAt":"2026-01-15T12:00:00Z"}""" }.orEmpty()
        val cursor = next?.let { ""","nextPage":"$it"""" }.orEmpty()
        return """{"assets":{"items":[$item]$cursor}}"""
    }

    private companion object {
        const val OWNER_ID = "detail"
        val cachedConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = true)
    }
}
