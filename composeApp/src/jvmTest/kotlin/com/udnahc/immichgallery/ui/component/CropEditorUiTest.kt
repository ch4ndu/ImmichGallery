package com.udnahc.immichgallery.ui.component

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.udnahc.immichgallery.data.repository.SessionOperationStamp
import com.udnahc.immichgallery.domain.model.*
import com.udnahc.immichgallery.ui.screen.crop.CropEditor
import com.udnahc.immichgallery.ui.screen.crop.CropTools
import com.udnahc.immichgallery.ui.screen.crop.CropViewer
import com.udnahc.immichgallery.ui.screen.crop.LocalCropTools
import com.udnahc.immichgallery.ui.screen.crop.RefreshPendingCrops
import com.udnahc.immichgallery.ui.screen.crop.cropEditorSession
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.IRect
import org.junit.After
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalTestApi::class)
class CropEditorUiTest {
    @get:Rule val compose = createComposeRule()
    private val fixture = ViewerOverlayUiFixture()
    private val requests = CopyOnWriteArrayList<ImageRequest>()
    private val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components {
        add(Interceptor { chain ->
            requests.add(chain.request)
            val bitmap = Bitmap().apply {
                allocN32Pixels(64, if (chain.request.data == reload) 64 else 32)
                erase(0xff223344.toInt())
                if (chain.request.data == preview) erase(0xff00aa00.toInt(), IRect.makeXYWH(24, 8, 16, 16))
            }
            SuccessResult(bitmap.asImage(), chain.request, DataSource.MEMORY)
        })
    }.memoryCache(null).diskCache(null).build()
    private val permissions = CropPermissions(SessionOperationStamp(1, 2), "owner", canDelete = false)
    private val loads = CopyOnWriteArrayList<String>()
    private val writes = CopyOnWriteArrayList<Pair<String, CropChange>>()
    private var assets by mutableStateOf(listOf("a", "b", "c").map { viewerFixtureAsset(it) })
    private val preview = "fixture://b/thumbnail?size=preview&edited=false"
    private val reload = "fixture://b/thumbnail?size=preview&edited=true"
    private var edits by mutableStateOf(emptyMap<String, AssetEditState>())

    @After
    fun cleanup() {
        fixture.dispose()
        loader.shutdown()
    }

    @Test
    fun cancelResetAndDiscardDoNotWriteOrPageTheParentViewer() {
        show()
        openCrop()
        compose.onNodeWithText("Remove crop").assertIsNotEnabled()
        compose.onNodeWithText("Removing this crop requires the asset.edit.delete permission.").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Crop selection").performTouchInput {
            swipe(center, center + Offset(24f, 0f))
        }
        compose.onNodeWithText("Save").assertIsEnabled()
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Square").performClick()
        press(Key.DirectionRight)
        press(Key.Escape)
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithTag("media:b:selected").assertIsDisplayed()
        assertTrue(writes.isEmpty())
    }

    @Test
    fun draggingTheRightHandleBackToItsStartRestoresTheCleanSelection() {
        show()
        openCrop()
        val selection = compose.onNodeWithContentDescription("Crop selection")
        // The 200 x 100 crop occupies the middle half of the fitted 400 x 200 image.
        selection.performTouchInput {
            val right = center + Offset(minOf(width / 4f, height / 2f), 0f)
            down(right)
            moveTo(right - Offset(24f, 0f))
        }
        compose.onNodeWithText("Save").assertIsEnabled()
        selection.performTouchInput {
            moveTo(center + Offset(minOf(width / 4f, height / 2f), 0f))
            up()
        }
        compose.onNodeWithText("200 × 100").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        press(Key.Escape)
        compose.onNodeWithTag("media:b:selected").assertIsDisplayed()
        assertTrue(writes.isEmpty())
    }

    @Test
    fun saveShowsSelectedPixelsInViewerAndGridUntilAutomaticRefreshCompletes() {
        val release = CompletableDeferred<Unit>()
        val access = tools(beforeRefresh = { release.await() })
        compose.setContent {
            fixture.Content {
                CompositionLocalProvider(
                    LocalThumbnailEnvironment provides ThumbnailEnvironment(2, loader, edits = edits),
                    LocalCropTools provides access,
                    LocalViewerPlaybackEnvironment provides null
                ) {
                    RefreshPendingCrops(online = true)
                    val session = checkNotNull(cropEditorSession())
                    val editor = session.editor
                    when {
                        editor != null -> CropEditor(session, editor) {}
                        edits.isEmpty() -> Button({ session.open(CropViewer(), "b", access) }) { Text("Open") }
                        else -> Row {
                            Box(Modifier.size(160.dp).testTag("viewer")) {
                                AssetPage(assets[1], apiKey = "", isCurrentPage = true, onTap = {})
                            }
                            ThumbnailCell(assets[1], {}, Modifier.size(96.dp).testTag("grid"))
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        waitForSquare()
        compose.onNodeWithText("Square").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil { compose.onAllNodesWithTag("grid").fetchSemanticsNodes().isNotEmpty() }
        try {
            for (tag in listOf("viewer", "grid")) {
                val pixels = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
                // The square selected in the editor is green. Its surroundings are dark.
                assertEquals(0xff00aa00.toInt(), pixels[pixels.width / 5, pixels.height / 2].toArgb(), tag)
            }
            assertTrue(requests.none { it.data == reload })
        } finally {
            release.complete(Unit)
        }
        compose.waitUntil(5_000) { edits["b"]?.image?.needsRefresh == false }
        compose.waitUntil(5_000) { requests.any { it.data == "fixture://b/thumbnail?c=saved" } }
        compose.onNodeWithContentDescription("Edited photo", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { access.refreshRequest++ }
        compose.waitUntil(5_000) {
            requests.any { it.data == "fixture://b/thumbnail?c=saved" && it.diskCachePolicy == CachePolicy.WRITE_ONLY }
        }
        assertEquals(1, requests.count { it.data == reload })
        assertEquals(1, writes.size)
    }

    @Test
    fun galleryRefreshCanRestartAPendingEditWithNoViewerOrEditor() {
        val image = AssetEditRevision("b", "restored", true, permissions.session)
        edits = mapOf("b" to AssetEditState(image, SavedCropGeometry(1f, true, emptyList())))
        val started = CompletableDeferred<Unit>()
        val access = tools(beforeRefresh = { if (started.complete(Unit)) awaitCancellation() })
        compose.setContent {
            fixture.Content {
                CompositionLocalProvider(
                    LocalThumbnailEnvironment provides ThumbnailEnvironment(2, loader, edits = edits),
                    LocalCropTools provides access
                ) {
                    RefreshPendingCrops(online = true)
                    ThumbnailCell(assets[1], {}, Modifier.size(96.dp))
                }
            }
        }
        compose.waitUntil { started.isCompleted }
        compose.runOnIdle { access.refreshRequest++ }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Edited photo", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Preview may be out of date").assertDoesNotExist()
        assertTrue(requests.any { it.data == "fixture://b/thumbnail?c=restored" })
        assertTrue(writes.isEmpty())
    }

    @Test
    fun enterWritesOnlyTheSettledAssetAndRefreshDecodesWithoutResubmission() {
        val release = CompletableDeferred<Unit>()
        val access = tools(beforeRefresh = { release.await() })
        show(access = { access })
        openCrop()
        compose.onNodeWithText("Square").performClick()
        compose.onNodeWithText("100 × 100").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsEnabled()
        press(Key.Enter)
        waitForSavedPhoto()
        compose.onNodeWithTag("media:b:selected").assertIsDisplayed()
        compose.onNodeWithText("Refresh image").assertDoesNotExist()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Refresh image").assertIsEnabled().performClick()
        compose.onNodeWithText("Crop").assertDoesNotExist()
        compose.onNodeWithText("Refresh image").assertDoesNotExist()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Refresh image").assertIsNotEnabled()
        release.complete(Unit)
        compose.waitUntil { edits["b"]?.image?.needsRefresh == false }
        compose.onNodeWithText(savedMessage).assertDoesNotExist()
        compose.onNodeWithText("Refresh image").assertIsDisplayed().assertIsEnabled()
        assertEquals(listOf("b" to CropChange.Select(AssetCrop(150, 50, 100, 100))), writes.toList())
        for (url in listOf(preview, reload)) {
            val request = requests.single { it.data.toString() == url }
            assertEquals(CachePolicy.DISABLED, request.memoryCachePolicy)
            assertEquals(CachePolicy.DISABLED, request.diskCachePolicy)
        }
    }

    @Test
    fun enterOnAnotherPresetSelectsItBeforeEnterOnTheSelectedPresetSaves() {
        show()
        openCrop()
        compose.onNodeWithText("4:3").performClick()
        compose.onNodeWithText("Save").assertIsEnabled()
        val square = compose.onNodeWithText("Square")
        square.performSemanticsAction(SemanticsActions.RequestFocus)
        square.assertIsFocused()
        press(Key.Enter)
        square.assertIsSelected().assertIsFocused()
        compose.onNodeWithText("100 × 100").assertIsDisplayed()
        assertTrue(writes.isEmpty())
        press(Key.Enter)
        waitForSavedPhoto()
        assertEquals(listOf("b" to CropChange.Select(AssetCrop(150, 50, 100, 100))), writes.toList())
    }

    @Test
    fun permittedRemovalStillRequiresAnExplicitSave() {
        show(canDelete = true)
        openCrop()
        compose.onNodeWithText("Remove crop").performClick()
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        assertTrue(writes.isEmpty())
        compose.onNodeWithText("Remove crop").performClick()
        compose.onNodeWithText("Save").performClick()
        waitForSavedPhoto()
        assertEquals(listOf("b" to CropChange.Remove), writes.toList())
    }

    @Test
    fun retainedSaveSurvivesRecreationAndOnlyTheReadmittedUiConsumesTheResult() {
        val release = CompletableDeferred<Unit>()
        val admitted = tools { release.await() }
        val checking = tools(null)
        val callbacks = mutableListOf<Int>()
        var generation by mutableStateOf(0)
        var pending by mutableStateOf(false)
        compose.setContent {
            fixture.Content {
                val ui = generation
                // Rebuild the entire editor under the fixture's retained ViewModelStore.
                key(ui) {
                    val access = if (pending) checking else admitted
                    CompositionLocalProvider(
                        LocalThumbnailEnvironment provides ThumbnailEnvironment(2, loader, edits = edits),
                        LocalCropTools provides access
                    ) {
                        val session = checkNotNull(cropEditorSession())
                        val editor = session.editor
                        if (editor == null) {
                            Button({ session.open(CropViewer(), "b", access) }) { Text("Open") }
                        } else CropEditor(session, editor) { callbacks += ui }
                    }
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        waitForSquare()
        compose.onNodeWithText("Square").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil { writes.isNotEmpty() }
        compose.runOnIdle { generation++ }
        compose.onNodeWithContentDescription("b.jpg").assertIsDisplayed()
        compose.onNodeWithContentDescription("Crop selection").assertDoesNotExist()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        press(Key.Enter)
        compose.runOnIdle { pending = true }
        compose.onNodeWithContentDescription("Crop selection").assertDoesNotExist()
        compose.onNodeWithContentDescription("b.jpg").assertDoesNotExist()
        release.complete(Unit)
        compose.waitUntil { edits.isNotEmpty() }
        compose.runOnIdle {
            assertTrue(callbacks.isEmpty())
            pending = false
        }
        compose.waitUntil { compose.onAllNodesWithText("Open").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf(1), callbacks)
        assertEquals(listOf("b"), loads.toList())
        assertEquals(listOf("b" to CropChange.Select(AssetCrop(150, 50, 100, 100))), writes.toList())
    }

    @Test
    fun hostRecreationRestoresTheDraftOnTheStackMemberAndReturnsToTheSettledBase() {
        val assets = listOf(viewerFixtureAsset("a"), viewerFixtureAsset("base", stackCount = 2))
        val stack = AssetStack("stack", "base", listOf(assets.last(), viewerFixtureAsset("b")))
        val access = tools()
        var mounted by mutableStateOf(true)
        val returned = mutableListOf<String?>()
        compose.setContent {
            fixture.Content {
                if (mounted) CompositionLocalProvider(
                    LocalThumbnailEnvironment provides ThumbnailEnvironment(2, loader),
                    LocalCropTools provides access
                ) {
                    PhotoOverlayHost(
                        resolveInitialIndex = { id -> assets.indexOfFirst { it.id == id }.takeIf { it >= 0 } },
                        onOverlayDismissed = { returned += it },
                        content = { _, _, _, open -> Button({ open("a") }) { Text("Open") } },
                        overlay = { initial, dismiss, changed, _, _ ->
                            StaticPhotoOverlay(
                                assets, initial, "", { Result.success(viewerFixtureDetail(it)) },
                                getAssetStack = { Result.success(AssetStackLookup.Available(stack)) },
                                onPersonClick = null, onDismiss = dismiss, onCurrentAssetChanged = changed
                            )
                        }
                    )
                }
            }
        }
        compose.onNodeWithText("Open").performClick()
        compose.onNodeWithText("Show thumbnails").performClick()
        compose.onNodeWithContentDescription("Asset 2 of 2").performClick()
        compose.onNodeWithTag("media:base:selected").assertIsDisplayed()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("View stack").performClick()
        compose.waitUntil { compose.onAllNodesWithText("Show thumbnails").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Show thumbnails").performClick()
        compose.onNodeWithContentDescription("Asset 2 of 2").performClick()
        compose.onNodeWithTag("media:b:selected").assertIsDisplayed()
        openCrop()
        compose.onNodeWithText("Square").performClick()
        compose.runOnIdle { mounted = false }
        compose.onNodeWithText("Square").assertDoesNotExist()
        compose.runOnIdle { mounted = true }
        waitForSquare()
        compose.onNodeWithText("100 × 100").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithTag("media:b:selected").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("media:base:selected").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil { returned.isNotEmpty() }
        assertEquals(listOf<String?>("base"), returned)
        assertEquals(listOf("b"), loads.toList())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun replacingTheEditedPageDiscardsItsDraftEvenIfTheOldAssetReturns() {
        show()
        openCrop()
        compose.onNodeWithText("Square").performClick()
        val original = assets
        compose.runOnIdle { assets = original.map { if (it.id == "b") viewerFixtureAsset("new") else it } }
        compose.onNodeWithText("Save").assertDoesNotExist()
        compose.onNodeWithTag("media:new:selected").assertIsDisplayed()
        compose.runOnIdle { assets = original }
        openCrop()
        compose.onNodeWithText("200 × 100").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        assertTrue(writes.isEmpty())
    }

    @Test
    fun accountChangeCancelsPendingWorkAndDoesNotRestoreItOnReadmission() {
        val cancelled = CompletableDeferred<Unit>()
        var access by mutableStateOf(tools {
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        })
        show { access }
        openCrop()
        compose.onNodeWithText("Square").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil { writes.isNotEmpty() }
        compose.runOnIdle { access = tools(permissions.copy(session = SessionOperationStamp(2, 3))) }
        compose.waitUntil { cancelled.isCompleted }
        compose.runOnIdle { access = tools() }
        compose.onNodeWithTag("media:b:selected").assertIsDisplayed()
        openCrop()
        compose.onNodeWithText("200 × 100").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        assertEquals(1, writes.size)
        assertTrue(edits.isEmpty())
    }

    private fun tools(
        access: CropPermissions? = permissions,
        beforeRefresh: suspend () -> Unit = {},
        beforeSave: suspend () -> Unit = {}
    ) =
        CropTools(
            access,
            load = { id, grants ->
                loads.add(id)
                Result.success(CropEditorData(
                    grants, id, preview, 400, 200, null, "b.jpg", "image/jpeg", "sum",
                    CropEdits(AssetCrop(100, 50, 200, 100), emptyList()), listOf("crop"), null
                ))
            },
            save = { editor, change ->
                writes.add(editor.assetId to change)
                beforeSave()
                val image = AssetEditRevision(editor.assetId, "saved", true, editor.permissions.session)
                val saved = AssetEditState(image, SavedCropGeometry(1f, true, emptyList()))
                edits = mapOf(editor.assetId to saved)
                CropSaveResult.Accepted(saved)
            },
            refresh = { image, fetch ->
                beforeRefresh()
                fetch(reload).also { success ->
                    if (success) {
                        val next = image.copy(needsRefresh = false)
                        edits = mapOf(image.assetId to edits.getValue(image.assetId).copy(image = next))
                    }
                }
            },
            ownerEpoch = access?.session?.ownerEpoch ?: permissions.session.ownerEpoch,
            permissionsPending = access == null
        )

    private fun show(canDelete: Boolean = false, access: (() -> CropTools)? = null) {
        val defaults = tools(permissions.copy(canDelete = canDelete))
        compose.setContent {
            fixture.Content {
                val tools = access?.invoke() ?: defaults
                CompositionLocalProvider(
                    LocalThumbnailEnvironment provides ThumbnailEnvironment(tools.ownerEpoch, loader, edits = edits),
                    LocalCropTools provides tools
                ) {
                    StaticPhotoOverlay(
                        assets, 1, "", { Result.success(viewerFixtureDetail(it)) },
                        getAssetStack = { Result.success(AssetStackLookup.NoStack) },
                        onPersonClick = null, onDismiss = { error("Unexpected viewer dismissal") }
                    )
                }
            }
        }
    }

    private fun openCrop() {
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Refresh image").assertDoesNotExist()
        compose.onNodeWithText("Crop").performClick()
        waitForSquare()
        compose.onNodeWithTag("media:b:selected").assertDoesNotExist()
    }

    private val savedMessage = "Crop saved. Immich may still be updating the preview."

    private fun waitForSavedPhoto() {
        compose.waitUntil { compose.onAllNodesWithText(savedMessage).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(savedMessage).assertIsDisplayed()
    }

    private fun waitForSquare() {
        compose.waitUntil { compose.onAllNodesWithText("Square").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun press(key: Key) {
        compose.onRoot().performKeyInput { pressKey(key) }
    }
}
