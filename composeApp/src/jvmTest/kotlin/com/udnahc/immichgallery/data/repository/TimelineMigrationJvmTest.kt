package com.udnahc.immichgallery.data.repository

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room.Room
import androidx.room.execSQL
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.russhwolf.settings.Settings
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.MIGRATION_1_2
import com.udnahc.immichgallery.data.local.MIGRATION_2_3
import com.udnahc.immichgallery.data.local.MIGRATION_3_4
import com.udnahc.immichgallery.data.local.MIGRATION_4_5
import com.udnahc.immichgallery.data.local.entity.TimelineAssetCrossRef
import com.udnahc.immichgallery.data.remote.HttpClientFactory
import com.udnahc.immichgallery.data.remote.TimelineApiCompatibilityException
import com.udnahc.immichgallery.data.remote.TimelineCompatibilityCategory
import com.udnahc.immichgallery.di.sharedModule
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.domain.model.SlideshowConfig
import com.udnahc.immichgallery.domain.model.SlideshowWindowRequest
import com.udnahc.immichgallery.domain.model.SlideshowWindowSource
import com.udnahc.immichgallery.domain.model.TimelineBucket
import com.udnahc.immichgallery.domain.model.TimelineCacheException
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.model.timelineBucketDisplayLabel
import com.udnahc.immichgallery.domain.model.timelineDaySections
import com.udnahc.immichgallery.test.TestSettings
import com.udnahc.immichgallery.ui.component.SlideshowCandidateStatus
import com.udnahc.immichgallery.ui.screen.slideshow.SlideshowWindowFailure
import com.udnahc.immichgallery.ui.screen.slideshow.SlideshowWindowState
import com.udnahc.immichgallery.ui.screen.slideshow.SlideshowWindowViewModel
import com.udnahc.immichgallery.ui.screen.timeline.TimelineViewModel
import com.udnahc.immichgallery.ui.screen.timeline.timelinePagerCanRetry
import com.udnahc.immichgallery.ui.screen.timeline.timelineSlideshowSource
import com.udnahc.immichgallery.ui.util.NoOpSyncActivityNotifier
import com.udnahc.immichgallery.ui.util.PlatformSyncActivityNotifier
import com.udnahc.immichgallery.ui.util.PlatformTimelineManualSyncStarter
import com.udnahc.immichgallery.ui.util.TimelineManualSyncStarter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.File
import java.nio.file.Files
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.koin.core.KoinApplication
import org.koin.dsl.koinApplication
import org.koin.dsl.module

@OptIn(ExperimentalCoroutinesApi::class)
class TimelineMigrationJvmTest {
    @Test
    fun additiveUpgradePreservesPopulatedVersionFour() = runTest {
        TimelineUpgradeFixture(version = 4).use { fixture ->
            val database = fixture.database
            assertTrue(database.assetDao().getEditRevisions().isEmpty())
            assertEquals("legacy", database.assetDao().getTimelineAssets(VERIFIED_MONTH).single().id)
            assertEquals("legacy", database.albumDao().getAlbumAssets("cached-album").single().id)
            assertEquals("legacy", database.personDao().getPersonAssets("cached-person").single().id)
            assertEquals("old", database.timelineDao().getAllBucketSnapshots().single().fingerprintHash)
            assertEquals(2L, database.syncMetadataDao().getLastSyncedAt("timeline_cold_complete"))
            database.useReaderConnection { reader ->
                for (table in TIMELINE_TABLES + "detail_mosaic_assignments") {
                    reader.usePrepared("SELECT COUNT(*) FROM $table") {
                        assertTrue(it.step())
                        assertTrue(it.getLong(0) > 0, table)
                    }
                }
            }
        }
    }

    @Test
    fun legacySchemasUpgradeWithoutDeletingOtherCollections() = runTest {
        for (version in 1..3) {
            TimelineUpgradeFixture(version).use { fixture ->
                val database = fixture.database
                val timeline = fixture.graph.koin.get<TimelineRepository>()
                assertTrue(timeline.observeVerification().first().buckets.isEmpty())
                assertFalse(timeline.hasCachedBuckets())
                assertFalse(timeline.hasCompletedColdTimelineSync())
                assertNull(timeline.getVerifiedBucketSnapshot(VERIFIED_MONTH))
                database.useReaderConnection { reader ->
                    for (table in TIMELINE_TABLES) {
                        reader.usePrepared("SELECT COUNT(*) FROM $table") {
                            assertTrue(it.step())
                            assertEquals(0L, it.getLong(0), "$table from schema $version")
                        }
                    }
                    reader.usePrepared("SELECT ownerId FROM detail_mosaic_assignments") {
                        assertTrue(it.step())
                        assertEquals("cached-album", it.getText(0))
                    }
                }
                assertEquals(listOf("legacy"), database.albumDao().getAlbumAssets("cached-album").map { it.id })
                assertEquals(listOf("legacy"), database.personDao().getPersonAssets("cached-person").map { it.id })
                assertEquals(listOf("unreferenced"), database.assetDao().getAssetsByIds(listOf("unreferenced")).map { it.id })
                assertEquals(12L, database.syncMetadataDao().getLastSyncedAt("albums"))
            }
        }
    }

    @Test
    fun partialOfflineStartupAndDetachedSlideshowUseCurrentVerifiedMembership() = runTest {
        val originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            TimelineUpgradeFixture().use { fixture ->
                fixture.verifyPartialTimeline()
                val timeline = fixture.graph.koin.get<TimelineRepository>()
                assertEquals(0, timeline.getBucketSnapshot(EMPTY_MONTH).expectedCount)
                assertNull(timeline.getVerifiedBucketSnapshot(PENDING_MONTH))

                val beforeUpdate = timeline.getBucketSnapshot(VERIFIED_MONTH)
                val before = fixture.database.assetDao().getAssetsByIds(listOf("before")).single()
                fixture.database.assetDao().upsertAssetsRefreshingTimelineSnapshots(
                    listOf(before.copy(createdAt = "2026-01-15T08:00:00Z"))
                )
                assertEquals(beforeUpdate, timeline.getBucketSnapshot(VERIFIED_MONTH))
                fixture.online = false
                assertTrue(timeline.syncBucketAssets(VERIFIED_MONTH).isFailure)
                assertEquals(beforeUpdate, timeline.getBucketSnapshot(VERIFIED_MONTH))
                fixture.reopen()

                val vm = ViewModelProvider.create(store, viewModelFactory {
                    initializer<TimelineViewModel> { fixture.graph.koin.get() }
                })[TimelineViewModel::class]
                val owner = vm.viewModelScope.coroutineContext.job
                try {
                    vm.setTimelineLayoutMetrics(400f, 600f, 4)
                    val first = vm.state.first { it.isSourceReady }
                    assertTrue(first.hasVerifiedCatalog)
                    assertTrue(first.hasPendingMonths)
                    assertEquals(listOf(EMPTY_MONTH to 0, VERIFIED_MONTH to 2),
                        first.buckets.map { it.timeBucket to it.count })
                    assertEquals(2, first.pageIndex.totalPages)
                    val beforeMidnight = LocalDate(2026, 1, 14)
                    val afterMidnight = LocalDate(2026, 1, 15)
                    assertEquals("before", vm.resolveDateTarget(beforeMidnight).getOrThrow()?.assetId)
                    assertEquals("after", vm.resolveDateTarget(afterMidnight).getOrThrow()?.assetId)

                    val read = fixture.graph.koin.get<TimelineRepository>().getBucketSnapshot(VERIFIED_MONTH)
                    assertEquals(listOf(afterMidnight to listOf("after"), beforeMidnight to listOf("before")),
                        timelineDaySections(VERIFIED_MONTH, read.assets).map { it.date to it.assets.map { asset -> asset.id } })
                    assertEquals(read.assets.map { it.createdAt },
                        fixture.database.assetDao().observeTimelineAssets(VERIFIED_MONTH).first().map { it.createdAt })
                    assertEquals(read.assets.map { it.createdAt },
                        fixture.database.assetDao().getTimelineAssetsForBuckets(listOf(VERIFIED_MONTH))
                            .getValue(VERIFIED_MONTH).map { it.createdAt })
                    assertLoadedBucketTracksGeometry(vm, fixture)
                    assertDetachedSlideshow(fixture.graph)
                } finally {
                    store.clear()
                    owner.join()
                }
            }
        } finally {
            Dispatchers.resetMain()
            TimeZone.setDefault(originalZone)
        }
    }

    @Test
    fun detachedTimelineReconcilesTransfersIntoEarlierAndLaterPages() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (destination in listOf(VERIFIED_MONTH, "2026-04")) {
                TimelineUpgradeFixture(verifiedMonthKey = destination).use { fixture ->
                    val source = EMPTY_MONTH
                    val timeline = fixture.graph.koin.get<TimelineRepository>()
                    timeline.syncBuckets().getOrThrow()
                    timeline.syncBucketAssets(source).getOrThrow()
                    timeline.syncBucketAssets(destination).getOrThrow()
                    val assets = fixture.database.assetDao()
                    val dao = fixture.database.timelineDao()
                    assets.upsertAssets(listOf(assets.getAssetsByIds(listOf("after")).single().copy(id = "sibling")))
                    dao.replaceBucketRefs(destination, listOf(TimelineAssetCrossRef(destination, "before", 0)))
                    dao.replaceBucketRefs(source, listOf(
                        TimelineAssetCrossRef(source, "after", 0), TimelineAssetCrossRef(source, "sibling", 1)
                    ))
                    assets.refreshTimelineBucketSnapshots(listOf(source, destination))

                    val buckets = listOf(bucket(source, 2), bucket(destination, 1)).sortedByDescending { it.timeBucket }
                    val launch = SlideshowWindowRequest(
                        source = SlideshowWindowSource.Timeline(buckets, source),
                        initialAssetId = "after",
                        config = SlideshowConfig(),
                        stamp = fixture.graph.koin.get<SessionOperationRunner>().awaitAdmittedStamp()
                    )
                    val window = fixture.graph.koin.get<SlideshowWindowViewModel>()
                    try {
                        window.start(launch) {}
                        assertIs<SlideshowWindowState.Ready>(window.state.first { it != SlideshowWindowState.Loading })
                        assertEquals(listOf("after", "sibling"), window.assetsForBucket(source)?.map { it.id })
                        timeline.syncBucketAssets(destination).getOrThrow()
                        window.requestBucket(destination)
                        val state = window.timeline.first {
                            it.bucketStatuses[destination] == SlideshowCandidateStatus.MATERIALIZED
                        }
                        assertEquals(listOf("sibling"), window.assetsForBucket(source)?.map { it.id })
                        assertEquals(listOf("after", "before"), window.assetsForBucket(destination)?.map { it.id })
                        val expected = if (source > destination) listOf("sibling", "after", "before")
                            else listOf("after", "before", "sibling")
                        assertEquals(3, state.pageIndex.totalPages)
                        assertEquals(state.buckets.map { it.count }, state.pageIndex.bucketPageCounts)
                        val slides = timelineSlideshowSource(state, window::assetsForBucket)
                        assertEquals(expected, slides.map { it.asset?.id })
                        assertTrue(slides.all { it.status == SlideshowCandidateStatus.MATERIALIZED })
                    } finally {
                        window.close()
                        window.join()
                    }
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun detachedTimelineKeepsUnreadablePagesForLocalRetryAndDropsRemovedMonths() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            TimelineUpgradeFixture().use { fixture ->
                fixture.verifyPartialTimeline()
                val dao = fixture.database.timelineDao()
                val assets = fixture.database.assetDao()
                val lazyMonth = EMPTY_MONTH
                assets.upsertAssets(listOf(assets.getAssetsByIds(listOf("before")).single().copy(id = "lazy")))
                dao.replaceBucketRefs(lazyMonth, listOf(TimelineAssetCrossRef(lazyMonth, "lazy", 0)))
                assets.refreshTimelineBucketSnapshots(listOf(lazyMonth))
                val valid = dao.getVerifiedBucketSnapshots(listOf(lazyMonth)).single()
                assertEquals(valid.assetCount, assets.getTimelineAssetCount(lazyMonth))
                val launch = SlideshowWindowRequest(
                    source = SlideshowWindowSource.Timeline(
                        listOf(bucket(VERIFIED_MONTH, 2), bucket(lazyMonth, 1)), VERIFIED_MONTH
                    ),
                    initialAssetId = "after",
                    config = SlideshowConfig(),
                    stamp = fixture.graph.koin.get<SessionOperationRunner>().awaitAdmittedStamp()
                )
                fixture.online = false
                val requests = fixture.requestCount
                for (removed in listOf(false, true)) {
                    val window = fixture.graph.koin.get<SlideshowWindowViewModel>()
                    try {
                        window.start(launch) {}
                        assertIs<SlideshowWindowState.Ready>(window.state.first { it != SlideshowWindowState.Loading })
                        val initial = window.timeline.value
                        assertEquals(listOf(2, 1), initial.pageIndex.bucketPageCounts)
                        if (removed) {
                            dao.replaceBuckets(dao.getBuckets().filterNot { it.timeBucket == lazyMonth })
                        } else {
                            dao.upsertBucketSnapshots(listOf(valid.copy(fingerprintHash = "stale")))
                        }
                        window.requestBucket(lazyMonth)
                        val result = window.timeline.first {
                            val status = it.bucketStatuses[lazyMonth]
                            status != SlideshowCandidateStatus.UNRESOLVED && status != SlideshowCandidateStatus.LOADING
                        }
                        if (removed) {
                            assertEquals(listOf(VERIFIED_MONTH), result.buckets.map { it.timeBucket })
                            assertEquals(2, result.pageIndex.totalPages)
                        } else {
                            assertEquals(initial.pageIndex, result.pageIndex)
                            assertNull(window.assetsForBucket(lazyMonth))
                            val slot = timelineSlideshowSource(result, window::assetsForBucket).last()
                            assertEquals(SlideshowCandidateStatus.CACHE_UNAVAILABLE, slot.status)
                            assertTrue(timelinePagerCanRetry(result.bucketStatuses[lazyMonth]))
                            dao.upsertBucketSnapshots(listOf(valid))
                            window.requestBucket(lazyMonth, retry = true)
                            val recovered = window.timeline.first {
                                it.bucketStatuses[lazyMonth] == SlideshowCandidateStatus.MATERIALIZED
                            }
                            assertEquals(listOf("after", "before", "lazy"),
                                timelineSlideshowSource(recovered, window::assetsForBucket).map { it.asset?.id })
                        }
                        assertEquals(requests, fixture.requestCount)
                    } finally {
                        window.close()
                        window.join()
                    }
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun firstCatalogCommitPublishesPendingMonthsWithTheMarker() = runTest {
        TimelineUpgradeFixture().use { fixture ->
            val timeline = fixture.graph.koin.get<TimelineRepository>()
            val observations = timeline.observeVerification().produceIn(this)
            try {
                val before = observations.receive()
                assertFalse(before.catalogVerified)
                assertFalse(before.hasPendingMonths)
                assertTrue(before.buckets.isEmpty())

                timeline.syncBuckets().getOrThrow()
                val firstCommit = observations.receive()
                assertTrue(firstCommit.catalogVerified)
                assertTrue(firstCommit.hasPendingMonths)
                assertTrue(firstCommit.buckets.isEmpty())
            } finally {
                observations.cancel()
            }
        }
    }

    @Test
    fun invalidCatalogEntriesLeaveTheVerifiedCatalogAndMonthSnapshotIntact() = runTest {
        val wireKey = "2026-01-01T00:00:00.000+05:30"
        TimelineUpgradeFixture(verifiedMonthKey = wireKey).use { fixture ->
            val timeline = fixture.graph.koin.get<TimelineRepository>()
            fixture.catalog = """[
                {"timeBucket":"2026-04-01 00:00:00.000","count":0},
                {"timeBucket":"2026-03-01T00:00:00.000Z","count":0},
                {"timeBucket":"$EMPTY_MONTH","count":0},
                {"timeBucket":"$wireKey","count":2}
            ]"""
            val accepted = timeline.syncBuckets().getOrThrow()
            assertEquals(
                listOf("2026-04-01 00:00:00.000", "2026-03-01T00:00:00.000Z", EMPTY_MONTH, wireKey),
                accepted.buckets.map { it.timeBucket }
            )
            assertFalse(timeline.syncBuckets().getOrThrow().metadataChanged)
            timeline.syncBucketAssets(wireKey).getOrThrow()
            val verified = timeline.observeVerification().first()
            val snapshot = timeline.getBucketSnapshot(wireKey)
            assertEquals(wireKey, verified.buckets.single().timeBucket)
            assertEquals(listOf("after", "before"), snapshot.assets.map { it.id })

            val malformedKeys = listOf(
                "2026-01-invalid",
                "2026-02-30",
                "2026-01-01T25:00:00Z",
                "2026-02-30T00:00:00Z",
                "2026-01-01T00:00:00Z trailing",
                "2026-13"
            ).map { key -> """[{"timeBucket":"$key","count":2}]""" }
            val invalidCatalogs = malformedKeys + listOf(
                """[{"timeBucket":"2026-08","count":-1}]""",
                """[{"timeBucket":"2026-08","count":1},{"timeBucket":"2026-08","count":2}]"""
            )
            for (invalid in invalidCatalogs) {
                fixture.catalog = invalid
                val failure = assertIs<TimelineApiCompatibilityException>(timeline.syncBuckets().exceptionOrNull())
                assertEquals("/api/timeline/buckets", failure.endpoint)
                assertEquals("3.4.0", failure.serverVersion)
                assertEquals(TimelineCompatibilityCategory.SHAPE, failure.category)
                assertEquals(verified, timeline.observeVerification().first(), invalid)
                assertEquals(snapshot, timeline.getBucketSnapshot(wireKey), invalid)
                assertEquals(
                    accepted.buckets.map { it.timeBucket },
                    fixture.database.timelineDao().getBuckets().map { it.timeBucket },
                    invalid
                )
            }
        }
    }

    @Test
    fun startupMetadataReadsClassifySQLiteFailuresAsCacheErrors() = runTest {
        TimelineUpgradeFixture().use { fixture ->
            fixture.verifyPartialTimeline()
            val timeline = fixture.graph.koin.get<TimelineRepository>()
            val lastSyncedAt = timeline.getLastSyncedAt()
            assertTrue(timeline.hasCachedBuckets())
            fixture.database.useWriterConnection {
                it.execSQL("ALTER TABLE sync_metadata RENAME TO unavailable_sync_metadata")
            }
            suspend fun assertSQLiteReadFailure(read: suspend () -> Unit) {
                val failure = assertFailsWith<TimelineCacheException> { read() }
                // Coroutine stack trace recovery can insert another copy of the cache exception.
                val underlyingCause = generateSequence(failure.cause) { it.cause }
                    .firstOrNull { it !is TimelineCacheException }
                assertIs<SQLiteException>(underlyingCause)
            }
            try {
                assertSQLiteReadFailure { timeline.hasCachedBuckets() }
                assertSQLiteReadFailure { timeline.hasCompletedColdTimelineSync() }
                assertSQLiteReadFailure { timeline.getLastSyncedAt() }
            } finally {
                fixture.database.useWriterConnection {
                    it.execSQL("ALTER TABLE unavailable_sync_metadata RENAME TO sync_metadata")
                }
            }
            assertTrue(timeline.hasCachedBuckets())
            assertFalse(timeline.hasCompletedColdTimelineSync())
            assertEquals(lastSyncedAt, timeline.getLastSyncedAt())
        }
    }

    @Test
    fun verifiedEmptyCatalogReopensOfflineAndReaddedMonthNeedsFreshVerification() = runTest {
        TimelineUpgradeFixture().use { fixture ->
            fixture.verifyPartialTimeline()
            fixture.catalog = "[]"
            val timeline = fixture.graph.koin.get<TimelineRepository>()
            assertTrue(timeline.syncBuckets().getOrThrow().buckets.isEmpty())
            timeline.markColdTimelineSyncComplete()
            fixture.online = false
            fixture.reopen()

            val offline = fixture.graph.koin.get<TimelineRepository>()
            assertTrue(offline.hasCachedBuckets())
            assertTrue(offline.hasCompletedColdTimelineSync())
            val first = offline.observeVerification().first()
            assertTrue(first.catalogVerified)
            assertFalse(first.hasPendingMonths)
            assertTrue(first.buckets.isEmpty())

            fixture.online = true
            fixture.catalog = """[{"timeBucket":"$EMPTY_MONTH","count":0}]"""
            offline.syncBuckets().getOrThrow()
            assertTrue(offline.observeVerification().first().hasPendingMonths)
            assertNull(offline.getVerifiedBucketSnapshot(EMPTY_MONTH))
            assertFalse(offline.syncBucketAssets(EMPTY_MONTH).getOrThrow().changed)
            assertEquals(0, offline.getBucketSnapshot(EMPTY_MONTH).expectedCount)
        }
    }

    private suspend fun assertLoadedBucketTracksGeometry(vm: TimelineViewModel, fixture: TimelineUpgradeFixture) {
        val dao = fixture.database.assetDao()
        val asset = dao.getAssetsByIds(listOf("before")).single()
        val requests = fixture.bucketRequests
        vm.loadBucketAssets(VERIFIED_MONTH)
        val loaded = vm.overlayState.first { (it.materializationRevisions[VERIFIED_MONTH] ?: 0) > 0 }
        val initial = requireNotNull(vm.assetsForRender(VERIFIED_MONTH))
        assertEquals(asset.aspectRatio, initial.single { it.id == asset.id }.aspectRatio)

        // No viewport, sync completion or second load request follows this Room write.
        dao.upsertAssetsRefreshingTimelineSnapshots(
            listOf(asset.copy(aspectRatio = 2f, isEdited = true, editsResolved = true))
        )
        vm.overlayState.first {
            (it.materializationRevisions[VERIFIED_MONTH] ?: 0) > loaded.materializationRevisions.getValue(VERIFIED_MONTH)
        }
        val updated = requireNotNull(vm.assetsForRender(VERIFIED_MONTH))
        assertEquals(initial.map { it.id }, updated.map { it.id })
        assertEquals(2f, updated.single { it.id == asset.id }.aspectRatio)
        assertEquals(requests, fixture.bucketRequests)
    }

    private suspend fun assertDetachedSlideshow(graph: KoinApplication) {
        val runner = graph.koin.get<SessionOperationRunner>()
        val stamp = runner.awaitAdmittedStamp()
        val launch = SlideshowWindowRequest(
            source = SlideshowWindowSource.Timeline(
                listOf(bucket(PENDING_MONTH, 80), bucket(EMPTY_MONTH, 70), bucket(VERIFIED_MONTH, 2)),
                VERIFIED_MONTH
            ),
            initialAssetId = "legacy",
            config = SlideshowConfig(),
            stamp = stamp
        )
        val stale = graph.koin.get<SlideshowWindowViewModel>()
        try {
            stale.start(launch) {}
            assertEquals(SlideshowWindowState.Failed(SlideshowWindowFailure.MISSING_ASSET),
                stale.state.first { it != SlideshowWindowState.Loading })
        } finally {
            stale.close()
            stale.join()
        }

        val pending = graph.koin.get<SlideshowWindowViewModel>()
        try {
            pending.start(launch.copy(
                source = SlideshowWindowSource.Timeline(listOf(bucket(PENDING_MONTH, 80)), PENDING_MONTH)
            )) {}
            assertEquals(SlideshowWindowState.Failed(SlideshowWindowFailure.CACHE_UNAVAILABLE),
                pending.state.first { it != SlideshowWindowState.Loading })
        } finally {
            pending.close()
            pending.join()
        }

        val current = graph.koin.get<SlideshowWindowViewModel>()
        try {
            current.start(launch.copy(initialAssetId = "before")) {}
            val ready = assertIs<SlideshowWindowState.Ready>(current.state.first { it != SlideshowWindowState.Loading })
            assertEquals("before", ready.assets[ready.initialIndex].id)
            assertEquals(listOf(0, 2), current.timeline.value.pageIndex.bucketPageCounts)
            assertEquals(listOf(EMPTY_MONTH, VERIFIED_MONTH), current.timeline.value.buckets.map { it.timeBucket })

            graph.koin.get<SessionStateRepository>().mutate { }
            current.join()
            assertEquals(SlideshowWindowState.Closed, current.state.value)
            assertNull(current.assetsForBucket(VERIFIED_MONTH))

            val oldOwner = graph.koin.get<SlideshowWindowViewModel>()
            oldOwner.start(launch.copy(initialAssetId = "after")) { error("Retired session admitted a window") }
            oldOwner.join()
            assertEquals(SlideshowWindowState.Closed, oldOwner.state.value)
        } finally {
            current.close()
            current.join()
        }
    }

    private fun bucket(id: String, estimatedCount: Int) =
        TimelineBucket(timelineBucketDisplayLabel(id), id, estimatedCount)
}

private const val EMPTY_MONTH = "2026-02"
private const val VERIFIED_MONTH = "2026-01"
private const val PENDING_MONTH = "2026-03"
private val TIMELINE_TABLES = listOf(
    "timeline_buckets", "timeline_asset_refs", "timeline_mosaic_assignments",
    "timeline_mosaic_display_cache", "timeline_mosaic_geometry", "timeline_bucket_geometry",
    "timeline_bucket_snapshots"
)

internal class TimelineUpgradeFixture(
    version: Int = 3,
    private val verifiedMonthKey: String = VERIFIED_MONTH,
    private val incompatibleMonth: String? = null,
    engine: MockEngine? = null
) : AutoCloseable {
    private val directory = Files.createTempDirectory("timeline-upgrade").toFile()
    private val file = directory.resolve("gallery.db")
    var online = true
    var verifiedPhotos = listOf(
        "after" to "2026-01-15T00:15:00-06:00",
        "before" to "2026-01-15T05:45:00"
    )
    var catalog = """[
        {"timeBucket":"$PENDING_MONTH","count":80},
        {"timeBucket":"$EMPTY_MONTH","count":70},
        {"timeBucket":"$verifiedMonthKey","count":20}
    ]"""
    private val mockEngine = engine ?: MockEngine { request ->
        val body = if (online) when (request.url.encodedPath) {
            "/api/server/version" -> """{"major":3,"minor":4,"patch":0}"""
            "/api/timeline/buckets" -> catalog
            "/api/timeline/bucket" -> when (val month = request.url.parameters["timeBucket"]) {
                EMPTY_MONTH -> members(emptyList(), emptyList())
                verifiedMonthKey -> members(
                    verifiedPhotos.map { it.first },
                    verifiedPhotos.map { it.second }
                )
                else -> if (month != null && month == incompatibleMonth) {
                    members(
                        ids = listOf("incompatible"),
                        dates = listOf("2026-03-01T00:00:00Z"),
                        visibility = "unknown"
                    )
                } else null
            }
            else -> null
        } else null
        if (body == null) {
            respond("offline", HttpStatusCode.ServiceUnavailable)
        } else {
            respond(body, headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
    }
    private val client = HttpClientFactory.create(mockEngine)
    val requestCount get() = mockEngine.requestHistory.size
    val bucketRequests get() = mockEngine.requestHistory.count { it.url.encodedPath == "/api/timeline/bucket" }
    var database: AppDatabase
        private set
    var graph: KoinApplication
        private set

    init {
        seedLegacySchema(version)
        database = openDatabase()
        graph = openGraph()
    }

    suspend fun verifyPartialTimeline() {
        val timeline = graph.koin.get<TimelineRepository>()
        val catalog = timeline.syncBuckets().getOrThrow()
        assertEquals(listOf(80, 70, 20), catalog.buckets.map { it.count })
        assertTrue(timeline.observeBuckets().first().isEmpty())
        assertFalse(timeline.syncBucketAssets(EMPTY_MONTH).getOrThrow().changed)
        assertTrue(timeline.syncBucketAssets(VERIFIED_MONTH).getOrThrow().changed)
        assertTrue(timeline.syncBucketAssets(PENDING_MONTH).isFailure)
        timeline.syncBuckets().getOrThrow()
        assertFalse(timeline.hasCompletedColdTimelineSync())
    }

    suspend fun rejectMarkerWrites(scope: String) {
        database.useWriterConnection { writer ->
            writer.execSQL(
                """CREATE TRIGGER reject_timeline_marker BEFORE INSERT ON sync_metadata
                    WHEN NEW.scope = '$scope'
                    BEGIN SELECT RAISE(ABORT, 'test Timeline marker write failure'); END"""
            )
        }
    }

    suspend fun allowMarkerWrites() {
        database.useWriterConnection { it.execSQL("DROP TRIGGER reject_timeline_marker") }
    }

    fun reopen() {
        graph.close()
        database.close()
        database = openDatabase()
        graph = openGraph()
    }

    override fun close() {
        graph.close()
        database.close()
        client.close()
        directory.deleteRecursively()
    }

    private fun openDatabase() =
        Room.databaseBuilder<AppDatabase>(name = file.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .build()

    private fun openGraph() = koinApplication {
        modules(sharedModule, module {
            single { database }
            single<HttpClient> { client }
            single<Settings> { TestSettings() }
            single { database.timelineDao() }
            single { database.assetDao() }
            single { database.syncMetadataDao() }
            single { database.albumDao() }
            single { database.personDao() }
            single { database.detailMosaicCacheDao() }
            single<PlatformSyncActivityNotifier> { NoOpSyncActivityNotifier() }
            single<TimelineManualSyncStarter> { PlatformTimelineManualSyncStarter() }
        })
        koin.get<ServerConfigRepository>().apply {
            replaceSession("https://immich.example", "test-key")
            setViewConfig(ViewConfig(mosaicEnabled = false))
        }
    }

    private fun seedLegacySchema(version: Int) {
        val relative = "schemas/${AppDatabase::class.qualifiedName}/$version.json"
        val schemaFile = File(relative).takeIf { it.isFile } ?: File("composeApp", relative)
        val schema = Json.parseToJsonElement(schemaFile.readText()).jsonObject.getValue("database").jsonObject
        val connection = BundledSQLiteDriver().open(file.absolutePath)
        try {
            for (entry in schema.getValue("entities").jsonArray) {
                val entity = entry.jsonObject
                val table = entity.getValue("tableName").jsonPrimitive.content
                connection.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                for (index in entity["indices"]?.jsonArray.orEmpty()) {
                    connection.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            schema.getValue("setupQueries").jsonArray.forEach { connection.execSQL(it.jsonPrimitive.content) }
            connection.execSQL("PRAGMA user_version = $version")
            val seeds = listOf(
                "INSERT INTO assets VALUES ('legacy','IMAGE','legacy.jpg','2026-01-15T05:45:00',0,0,1.0,0,0)",
                "INSERT INTO assets VALUES ('unreferenced','IMAGE','shared.jpg','',0,0,1.0,0,0)",
                "INSERT INTO albums VALUES ('cached-album','Cached album',1,NULL,'')",
                "INSERT INTO album_asset_refs VALUES ('cached-album','legacy',0)",
                "INSERT INTO people VALUES ('cached-person','Cached person',0,0)",
                "INSERT INTO person_asset_refs VALUES ('cached-person','legacy',0)",
                "INSERT INTO sync_metadata VALUES ('timeline_buckets',1), ('timeline_cold_complete',2), ('albums',12)",
                "INSERT INTO timeline_buckets VALUES ('$PENDING_MONTH','March',1,0), ('$EMPTY_MONTH','February',1,1), ('$VERIFIED_MONTH','January',2,2)",
                "INSERT INTO timeline_asset_refs (timeBucket,assetId,sortOrder) VALUES ('$VERIFIED_MONTH','legacy',0), ('$PENDING_MONTH','legacy',0)",
                "INSERT INTO timeline_mosaic_assignments VALUES ('$VERIFIED_MONTH','day','legacy-day',4,'','old','[]',1)",
                "INSERT INTO timeline_mosaic_display_cache VALUES ('$VERIFIED_MONTH','day','legacy-day',4,'','old',400,1,'[]',1,10,100,0,1)",
                "INSERT INTO timeline_mosaic_geometry VALUES ('$VERIFIED_MONTH','day','legacy-day',4,'','old',400,1,10,1,100,0,'[]',1)",
                "INSERT INTO detail_mosaic_assignments VALUES ('ALBUM','cached-album','day',4,0,'legacy-day','','old','[]',1)"
            )
            seeds.forEach { connection.execSQL(it) }
            val geometryValues = "'$VERIFIED_MONTH','day',4,'','old',400,1,10,1,100,0"
            if (version >= 3) {
                connection.execSQL("INSERT INTO timeline_bucket_geometry VALUES ($geometryValues,'[]','America/Chicago',1)")
                connection.execSQL("INSERT INTO timeline_bucket_snapshots VALUES ('$VERIFIED_MONTH',1,'old',1)")
            } else {
                connection.execSQL("INSERT INTO timeline_bucket_geometry VALUES ($geometryValues,1)")
            }
        } finally {
            connection.close()
        }
    }

    private fun members(ids: List<String>, dates: List<String>, visibility: String = "timeline"): String {
        fun strings(values: List<String>) = values.joinToString(",", "[", "]") { "\"$it\"" }
        fun repeated(value: String) = ids.joinToString(",", "[", "]") { value }
        return """{
            "id":${strings(ids)}, "fileCreatedAt":${strings(dates)}, "createdAt":${strings(dates)},
            "duration":${repeated("null")}, "isImage":${repeated("true")},
            "isFavorite":${repeated("false")}, "isTrashed":${repeated("false")},
            "livePhotoVideoId":${repeated("null")}, "localOffsetHours":${repeated("0")},
            "ownerId":${repeated("\"owner\"")}, "projectionType":${repeated("null")},
            "thumbhash":${repeated("null")}, "ratio":${repeated("1.5")},
            "visibility":${repeated("\"$visibility\"")}
        }"""
    }
}
