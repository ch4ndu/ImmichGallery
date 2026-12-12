package com.udnahc.immichgallery.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalPlatformWindowInsets
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import com.udnahc.immichgallery.LocalAppActive
import com.udnahc.immichgallery.LocalLibraryWindowVisible
import com.udnahc.immichgallery.data.repository.SessionOperationStamp
import com.udnahc.immichgallery.domain.model.Album
import com.udnahc.immichgallery.domain.model.AssetEditRevision
import com.udnahc.immichgallery.domain.model.AssetEditState
import com.udnahc.immichgallery.domain.model.AssetType
import com.udnahc.immichgallery.domain.model.Person
import com.udnahc.immichgallery.domain.model.SavedCropGeometry
import com.udnahc.immichgallery.ui.screen.album.AlbumListContent
import com.udnahc.immichgallery.ui.screen.album.AlbumListState
import com.udnahc.immichgallery.ui.screen.people.PeopleContent
import com.udnahc.immichgallery.ui.screen.people.PeopleState
import com.udnahc.immichgallery.ui.theme.ImmichGalleryTheme
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopThumbnailFocusUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun visibleUnfocusedWindowDrawsLoadedPortraitCoverAndGridWithoutAnotherRequest() {
        val requests = ConcurrentHashMap<String, Int>()
        val colors = mapOf("portrait" to PORTRAIT, "cover" to COVER, "grid" to GRID)
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components {
            add(Interceptor { chain ->
                val name = chain.request.data.toString()
                requests.merge(name, 1) { count, increment -> count + increment }
                val bitmap = Bitmap().apply {
                    allocN32Pixels(32, 32)
                    erase(colors.getValue(name))
                }
                SuccessResult(bitmap.asImage(), chain.request, DataSource.MEMORY)
            })
        }.memoryCache(null).diskCache(null).build()

        var focused by mutableStateOf(true)
        var visible by mutableStateOf(true)
        var environment by mutableStateOf(ThumbnailEnvironment(ownerEpoch = 1L, loader = loader))
        var portrait by mutableStateOf(Person("person", "Portrait", "portrait"))
        val cover = Album("album", "Cover", 1, "cover")
        var grid by mutableStateOf(viewerFixtureAsset("asset").copy(thumbnailUrl = "grid"))

        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalAppActive provides focused,
                    LocalLibraryWindowVisible provides visible,
                    LocalThumbnailEnvironment provides environment
                ) {
                    ImmichGalleryTheme {
                        Row {
                            Box(Modifier.size(240.dp, 240.dp).testTag("portrait")) {
                                PeopleContent(
                                    state = PeopleState(people = listOf(portrait), filteredPeople = listOf(portrait)),
                                    onPersonClick = { _, _ -> },
                                    onQueryChange = {},
                                    onRetry = {}
                                )
                            }
                            Box(Modifier.size(240.dp, 240.dp).testTag("cover")) {
                                AlbumListContent(AlbumListState(albums = listOf(cover)), {}, {})
                            }
                            ThumbnailCell(grid, {}, Modifier.size(64.dp).testTag("grid"))
                        }
                    }
                }
            }
            compose.waitUntil(5_000) { colors.all { (tag, color) -> hasPixels(tag, color) } }
            val initialRequests = requests.toMap()
            assertEquals(colors.keys, initialRequests.keys)

            compose.runOnIdle { focused = false }
            for ((tag, color) in colors) {
                assertTrue(hasPixels(tag, color), "$tag lost its loaded image on focus loss")
            }
            compose.runOnIdle { focused = true }
            for ((tag, color) in colors) {
                assertTrue(hasPixels(tag, color), "$tag lost its loaded image on focus regain")
            }
            assertEquals(initialRequests, requests.toMap())

            compose.runOnIdle {
                focused = false
                portrait = portrait.copy(thumbnailUrl = "new-portrait")
                grid = grid.copy(id = "new-asset")
            }
            assertFalse(hasPixels("portrait", PORTRAIT), "A changed URL drew the old portrait")
            assertFalse(hasPixels("grid", GRID), "A changed asset drew the old grid image")
            assertTrue(hasPixels("cover", COVER))
            assertEquals(initialRequests, requests.toMap())

            compose.runOnIdle { visible = false }
            assertFalse(hasPixels("cover", COVER))
            compose.runOnIdle { visible = true }
            assertFalse(hasPixels("cover", COVER), "Showing an unfocused window restored a discarded cover")

            // Reload the cover once while focused, then exercise the navigation
            // environment used while logout suspends authenticated admission.
            compose.runOnIdle {
                portrait = portrait.copy(thumbnailUrl = "portrait")
                focused = true
            }
            compose.waitUntil(5_000) { colors.all { (tag, color) -> hasPixels(tag, color) } }
            val beforeLogout = requests.toMap()
            compose.runOnIdle {
                focused = false
                environment = ThumbnailEnvironment(ownerEpoch = null, loader = null)
            }
            for ((tag, color) in colors) {
                assertFalse(hasPixels(tag, color), "Logout left the old $tag visible")
            }
            compose.runOnIdle { environment = ThumbnailEnvironment(ownerEpoch = 2L, loader = loader) }
            for ((tag, color) in colors) assertFalse(hasPixels(tag, color))
            assertEquals(beforeLogout, requests.toMap())
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun editedBadgeFollowsDisplayedPhotoAndLiveCropChangesWithoutStealingClicks() {
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components {
            add(Interceptor { chain ->
                val bitmap = Bitmap().apply {
                    allocN32Pixels(32, 32)
                    erase(GRID)
                }
                SuccessResult(bitmap.asImage(), chain.request, DataSource.MEMORY)
            })
        }.memoryCache(null).diskCache(null).build()
        val photo = viewerFixtureAsset("photo", stackCount = 2)
        var asset by mutableStateOf(photo)
        var environment by mutableStateOf(ThumbnailEnvironment(1L, loader))
        var clicks = 0
        val revision = AssetEditRevision(photo.id, "crop", false, SessionOperationStamp(1, 2))
        fun showEdit(image: AssetEditRevision, edited: Boolean) {
            val edit = AssetEditState(image, SavedCropGeometry(1f, edited, emptyList()))
            environment = environment.copy(edits = mapOf(photo.id to edit))
        }
        try {
            compose.setContent {
                CompositionLocalProvider(LocalThumbnailEnvironment provides environment) {
                    ImmichGalleryTheme {
                        ThumbnailCell(asset, { clicks++ }, Modifier.size(96.dp).testTag("photo"))
                    }
                }
            }
            val badge = compose.onNodeWithContentDescription("Edited photo", useUnmergedTree = true)
            fun awaitPhoto() = compose.waitUntil(5_000) {
                compose.onAllNodes(hasContentDescription(photo.fileName)).fetchSemanticsNodes().isNotEmpty()
            }
            awaitPhoto()
            badge.assertDoesNotExist()
            compose.runOnIdle { asset = photo.copy(isEdited = true) }
            awaitPhoto()
            badge.assertIsDisplayed()
            compose.onNodeWithContentDescription("Stacked photos", useUnmergedTree = true).assertIsDisplayed()
            badge.performClick()
            compose.runOnIdle { assertEquals(1, clicks) }

            compose.runOnIdle { showEdit(revision.copy(needsRefresh = true), edited = true) }
            compose.onNodeWithContentDescription("Preview may be out of date").assertIsDisplayed()
            badge.assertDoesNotExist()
            compose.runOnIdle { showEdit(revision.copy(revision = "removed"), edited = false) }
            awaitPhoto()
            badge.assertDoesNotExist()
            compose.runOnIdle {
                asset = photo
                showEdit(revision, edited = true)
            }
            awaitPhoto()
            badge.assertIsDisplayed()
            compose.runOnIdle { asset = photo.copy(type = AssetType.VIDEO) }
            compose.onNodeWithContentDescription("Video").assertIsDisplayed()
            badge.assertDoesNotExist()
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun focusLossCancelsAnUnfinishedGridRequest() {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components {
            add(Interceptor {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            })
        }.memoryCache(null).diskCache(null).build()
        val asset = viewerFixtureAsset("asset").copy(thumbnailUrl = "pending")
        var focused by mutableStateOf(true)
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalAppActive provides focused,
                    LocalLibraryWindowVisible provides true,
                    LocalThumbnailEnvironment provides ThumbnailEnvironment(1L, loader)
                ) {
                    ImmichGalleryTheme { ThumbnailCell(asset, {}, Modifier.size(64.dp)) }
                }
            }
            compose.waitUntil(5_000) { started.isCompleted }
            compose.runOnIdle { focused = false }
            compose.waitUntil(5_000) { cancelled.isCompleted }
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun visibleStillViewerKeepsItsAcceptedOriginalAcrossFocusChanges() {
        val asset = viewerFixtureAsset("still").copy(thumbnailUrl = "")
        val originalRequests = AtomicInteger()
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components {
            add(Interceptor { chain ->
                assertEquals(asset.originalUrl, chain.request.data)
                originalRequests.incrementAndGet()
                val bitmap = Bitmap().apply {
                    allocN32Pixels(32, 32)
                    erase(STILL)
                }
                SuccessResult(bitmap.asImage(), chain.request, DataSource.MEMORY)
            })
        }.memoryCache(null).diskCache(null).build()

        var focused by mutableStateOf(false)
        var visible by mutableStateOf(true)
        var ownerEpoch by mutableStateOf(1L)
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalAppActive provides focused,
                    LocalLibraryWindowVisible provides visible,
                    LocalThumbnailEnvironment provides ThumbnailEnvironment(ownerEpoch, loader)
                ) {
                    ImmichGalleryTheme {
                        Box(Modifier.size(160.dp).testTag("still")) {
                            AssetPage(asset, apiKey = "", isCurrentPage = true, onTap = {})
                        }
                    }
                }
            }
            assertFalse(hasPixels("still", STILL))
            assertEquals(0, originalRequests.get())

            compose.runOnIdle { focused = true }
            compose.waitUntil(5_000) { hasPixels("still", STILL) }
            assertEquals(1, originalRequests.get())

            compose.runOnIdle { focused = false }
            assertTrue(hasPixels("still", STILL))
            assertEquals(1, originalRequests.get())

            compose.runOnIdle { focused = true }
            // On the old path only a second request can restore these pixels.
            compose.waitUntil(5_000) { hasPixels("still", STILL) }
            assertEquals(1, originalRequests.get())

            compose.runOnIdle {
                focused = false
                visible = false
            }
            assertFalse(hasPixels("still", STILL))
            compose.runOnIdle { visible = true }
            assertFalse(hasPixels("still", STILL))
            assertEquals(1, originalRequests.get())

            compose.runOnIdle { focused = true }
            compose.waitUntil(5_000) { hasPixels("still", STILL) }
            assertEquals(2, originalRequests.get())
            compose.runOnIdle {
                focused = false
                ownerEpoch = 2L
            }
            assertFalse(hasPixels("still", STILL), "A replacement session drew the old original")
            assertEquals(2, originalRequests.get())
        } finally {
            loader.shutdown()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun doubleTapZoomsPastLetterboxAndBackWithSystemBars() {
        val asset = viewerFixtureAsset("zoom").copy(thumbnailUrl = "")
        val requests = AtomicInteger()
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components {
            add(Interceptor { chain ->
                requests.incrementAndGet()
                val bitmap = Bitmap().apply {
                    allocN32Pixels(640, 320)
                    erase(STILL)
                }
                SuccessResult(bitmap.asImage(), chain.request, DataSource.MEMORY)
            })
        }.memoryCache(null).diskCache(null).build()
        val systemBars = object : PlatformWindowInsets {
            override val statusBars = PlatformInsets(getTop = { 24 })
            override val navigationBars = PlatformInsets(getBottom = { 12 })
        }
        var taps = 0
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalPlatformWindowInsets provides systemBars,
                    LocalThumbnailEnvironment provides ThumbnailEnvironment(1L, loader)
                ) {
                    ImmichGalleryTheme {
                        Box(Modifier.size(240.dp, 280.dp).testTag("zoom")) {
                            AssetPage(asset, apiKey = "", isCurrentPage = true, onTap = { taps++ })
                        }
                    }
                }
            }
            val page = compose.onNodeWithTag("zoom")
            fun doubleTap() {
                page.performTouchInput {
                    val point = center.copy(x = center.x * 0.8f)
                    click(point)
                    advanceEventTime(100)
                    click(point)
                }
                compose.waitForIdle()
            }
            // A cancelled animation can cross the zoom threshold without filling the letterbox.
            fun fillsLetterbox(): Boolean {
                val pixels = page.captureToImage().toAwtImage()
                return pixels.getRGB(pixels.width / 2, pixels.height / 4) == STILL
            }
            compose.waitUntil(5_000) { hasPixels("zoom", STILL) }
            assertFalse(fillsLetterbox())
            doubleTap()
            assertTrue(fillsLetterbox())
            doubleTap()
            assertFalse(fillsLetterbox())
            assertTrue(hasPixels("zoom", STILL))
            assertEquals(0, taps)
            assertEquals(1, requests.get())
        } finally {
            loader.shutdown()
        }
    }

    private fun hasPixels(tag: String, color: Int): Boolean {
        val image = compose.onNodeWithTag(tag).captureToImage().toAwtImage()
        return image.getRGB(0, 0, image.width, image.height, null, 0, image.width).any { it == color }
    }

    private companion object {
        val PORTRAIT = 0xFFFF00FF.toInt()
        val COVER = 0xFF00FF00.toInt()
        val GRID = 0xFF00FFFF.toInt()
        val STILL = 0xFFFF5500.toInt()
    }
}
