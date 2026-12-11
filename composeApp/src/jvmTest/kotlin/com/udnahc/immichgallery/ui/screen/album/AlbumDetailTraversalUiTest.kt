package com.udnahc.immichgallery.ui.screen.album

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.asImage
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import com.russhwolf.settings.Settings
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.entity.AlbumAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.AlbumEntity
import com.udnahc.immichgallery.data.local.entity.AssetEntity
import com.udnahc.immichgallery.data.remote.HttpClientFactory
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.di.platformModule
import com.udnahc.immichgallery.di.sharedModule
import com.udnahc.immichgallery.domain.model.GroupSize
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.test.TestSettings
import com.udnahc.immichgallery.ui.component.LocalThumbnailEnvironment
import com.udnahc.immichgallery.ui.component.ThumbnailEnvironment
import com.udnahc.immichgallery.ui.component.ViewerOverlayUiFixture
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class AlbumDetailTraversalUiTest {
    @Test
    fun opensOldestWarmTileAndTraversesToTheNextDayAndBack() =
        verifyWarmTraversal(firstId = "older", nextId = "newer")

    @Test
    fun opensNewestWarmTileAndTraversesToThePreviousDayAndBack() =
        verifyWarmTraversal(firstId = "newer", nextId = "older")

    private fun verifyWarmTraversal(firstId: String, nextId: String) {
        val albumId = "album"
        // The grouped viewer must place unknown dates last even when legacy refs interleave them.
        val refs = listOf("unknown-first", firstId, "unknown-between", nextId)
        val db = Room.inMemoryDatabaseBuilder<AppDatabase>()
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        val client = HttpClientFactory.create(MockEngine { throw IOException("Offline") })
        val app = koinApplication {
            modules(sharedModule, platformModule(), module {
                single<AppDatabase> { db }
                single<Settings> { TestSettings() }
                single<HttpClient> { client }
            })
        }
        val fixture = ViewerOverlayUiFixture()
        val bitmap = Bitmap().apply {
            check(allocN32Pixels(128, 128))
            erase(0xff445566.toInt())
        }
        val image = bitmap.asImage()
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .diskCache(null)
            .components { add(Interceptor { chain -> SuccessResult(image, chain.request) }) }
            .build()
        try {
            runBlocking {
                db.albumDao().upsertAlbums(listOf(AlbumEntity(albumId, "Cached album", refs.size, null, "")))
                db.assetDao().upsertAssets(refs.map { id ->
                    val date = when (id) {
                        "older" -> "2026-05-10"
                        "newer" -> "2026-05-11"
                        else -> ""
                    }
                    AssetEntity(id, "IMAGE", "$id.jpg", date, false, 0, 2f)
                })
                db.albumDao().upsertAlbumRefs(refs.mapIndexed { index, id ->
                    AlbumAssetCrossRef(albumId, id, index)
                })
            }
            val viewModel = with(app.koin) {
                get<ServerConfigRepository>().apply {
                    replaceSession("https://immich.example", "test-key")
                    setViewConfig(ViewConfig(mosaicEnabled = false, cacheMosaicResults = false))
                }
                AlbumDetailViewModel(
                    get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get(),
                    albumId = albumId,
                    sessionOperationRunner = get()
                )
            }
            try {
                viewModel.setGroupSize(GroupSize.DAY)
                runComposeUiTest {
                    setContent {
                        fixture.Content {
                            CompositionLocalProvider(LocalThumbnailEnvironment provides ThumbnailEnvironment(null, loader)) {
                                AlbumDetailScreen(albumId, onBack = {}, viewModel = viewModel)
                            }
                        }
                    }
                    val tile = "$firstId.jpg"
                    waitUntil(timeoutMillis = 5_000) {
                        val state = viewModel.state.value
                        state.bannerError != null && state.groupSize == GroupSize.DAY &&
                            onAllNodesWithContentDescription(tile).fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithContentDescription(tile).performClick()

                    fun assertSelected(id: String) {
                        val tag = "media:$id:selected"
                        waitUntil(timeoutMillis = 5_000) {
                            onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
                        }
                        onNodeWithTag(tag).assertIsDisplayed()
                    }
                    fun pressFromSelected(id: String, key: Key) {
                        onNodeWithTag("media:$id:selected").performKeyInput { pressKey(key) }
                    }

                    assertSelected(firstId)
                    pressFromSelected(firstId, Key.DirectionRight)
                    assertSelected(nextId)
                    pressFromSelected(nextId, Key.DirectionLeft)
                    assertSelected(firstId)
                }
            } finally {
                runBlocking { viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            }
        } finally {
            fixture.dispose()
            loader.shutdown()
            bitmap.close()
            app.close()
            client.close()
            db.close()
        }
    }
}
