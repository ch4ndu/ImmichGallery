package com.udnahc.immichgallery.ui.component

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
import com.udnahc.immichgallery.ui.screen.crop.CropTools
import com.udnahc.immichgallery.ui.screen.crop.LocalCropTools
import java.util.concurrent.CopyOnWriteArrayList
import org.jetbrains.skia.Bitmap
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
                allocN32Pixels(64, 32)
                erase(0xff223344.toInt())
            }
            SuccessResult(bitmap.asImage(), chain.request, DataSource.MEMORY)
        })
    }.memoryCache(null).diskCache(null).build()
    private val permissions = CropPermissions(SessionOperationStamp(1, 2), "owner", canDelete = false)
    private val writes = CopyOnWriteArrayList<Pair<String, CropChange>>()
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
    fun enterWritesOnlyTheSettledAssetAndRefreshDecodesWithoutResubmission() {
        show()
        openCrop()
        compose.onNodeWithText("Square").performClick()
        compose.onNodeWithText("100 × 100").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsEnabled()
        press(Key.Enter)
        compose.waitUntil { compose.onAllNodesWithText("Refresh image").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("media:b:selected").assertIsDisplayed()
        compose.onNodeWithText("Crop saved. Immich may still be updating the preview.").assertIsDisplayed()
        compose.onNodeWithText("Refresh image").performClick()
        compose.waitUntil { edits["b"]?.image?.needsRefresh == false }
        compose.onNodeWithText("Refresh image").assertIsDisplayed()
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
        compose.waitUntil { compose.onAllNodesWithText("Refresh image").fetchSemanticsNodes().isNotEmpty() }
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
        compose.waitUntil { compose.onAllNodesWithText("Refresh image").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("b" to CropChange.Remove), writes.toList())
    }

    private fun show(canDelete: Boolean = false) {
        val assets = listOf("a", "b", "c").map { viewerFixtureAsset(it) }
        val tools = CropTools(
            permissions.copy(canDelete = canDelete),
            load = { id, grants ->
                Result.success(CropEditorData(
                    grants, id, preview, 400, 200, null, "b.jpg", "image/jpeg", "sum",
                    CropEdits(AssetCrop(100, 50, 200, 100), emptyList()), listOf("crop"), null
                ))
            },
            save = { editor, change ->
                writes.add(editor.assetId to change)
                val image = AssetEditRevision(editor.assetId, "saved", true, permissions.session)
                val saved = AssetEditState(image, SavedCropGeometry(1f, true, emptyList()))
                edits = mapOf(editor.assetId to saved)
                CropSaveResult.Accepted(saved)
            },
            refresh = { image, fetch ->
                fetch(reload).also { success ->
                    if (success) {
                        val next = image.copy(revision = "refreshed", needsRefresh = false)
                        edits = mapOf(image.assetId to edits.getValue(image.assetId).copy(image = next))
                    }
                }
            }
        )
        compose.setContent {
            fixture.Content {
                CompositionLocalProvider(
                    LocalThumbnailEnvironment provides ThumbnailEnvironment(2, loader, edits = edits),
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
        compose.onNodeWithText("Crop").performClick()
        compose.waitUntil { compose.onAllNodesWithText("Square").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("media:b:selected").assertDoesNotExist()
    }

    private fun press(key: Key) {
        compose.onRoot().performKeyInput { pressKey(key) }
    }
}
