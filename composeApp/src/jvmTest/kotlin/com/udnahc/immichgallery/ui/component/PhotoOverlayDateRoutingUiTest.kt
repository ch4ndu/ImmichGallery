package com.udnahc.immichgallery.ui.component

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.udnahc.immichgallery.ui.util.PHOTO_TRANSITION_DURATION_MS
import com.udnahc.immichgallery.ui.util.PhotoOverlayReturnTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.LocalDate
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalSharedTransitionApi::class)
class PhotoOverlayDateRoutingUiTest {
    @get:Rule
    val compose = createComposeRule()

    private var assetIds by mutableStateOf(listOf("cover", "non-cover", "replacement"))
    private var sourcePending by mutableStateOf(false)
    private var mounted by mutableStateOf(true)
    private var viewerMounted by mutableStateOf(true)
    private var isSharedTransitionActive: () -> Boolean = { false }
    private var currentAssetId by mutableStateOf("cover")
    private val clickedDate = LocalDate(2020, 4, 17)
    private val preparedIds = mutableListOf<String?>()
    private val dismissedIds = mutableListOf<String?>()
    private val routedDates = mutableListOf<LocalDate>()
    private val events = mutableListOf<String>()
    private var preparation: CompletableDeferred<Unit>? = null

    @Test
    fun clickWaitsForReturnPreparationAndActualExitAndRoutesOnce() {
        preparation = CompletableDeferred()
        show()
        openCover()
        compose.mainClock.autoAdvance = false

        compose.onNodeWithText("Show date in Timeline").performClick()
        compose.onNodeWithText("Show date in Timeline").performClick()
        compose.mainClock.advanceTimeBy(PHOTO_TRANSITION_DURATION_MS * 2L)
        compose.runOnIdle {
            assertEquals(listOf<String?>("cover"), preparedIds)
            assertTrue(dismissedIds.isEmpty())
            assertTrue(routedDates.isEmpty())
        }
        compose.onNodeWithTag(VIEWER_TAG).assertExists()

        compose.runOnIdle { preparation?.complete(Unit) }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(PHOTO_TRANSITION_DURATION_MS / 2L)
        compose.runOnIdle {
            assertEquals(listOf<String?>("cover"), dismissedIds)
            assertTrue(routedDates.isEmpty())
        }
        compose.onNodeWithTag(VIEWER_TAG).assertExists()

        finishExit()
        compose.onNodeWithTag(VIEWER_TAG).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(clickedDate), routedDates)
            assertEquals(listOf("prepare:cover", "dismiss:cover", "route"), events)
        }
        finishExit()
        compose.runOnIdle { assertEquals(1, routedDates.size) }
    }

    @Test
    fun disposingViewerDuringSharedExitStillRoutesExactlyOnceAfterItSettles() {
        show(withSharedTransition = true)
        openCover()
        compose.mainClock.autoAdvance = false

        compose.onNodeWithText("Show date in Timeline").performClick()
        compose.mainClock.advanceTimeBy(PHOTO_TRANSITION_DURATION_MS / 2L)
        compose.runOnIdle {
            assertTrue(isSharedTransitionActive())
            viewerMounted = false
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag(VIEWER_TAG).assertDoesNotExist()

        // The bounds animation is still running after the host's fade delay.
        compose.mainClock.advanceTimeBy(PHOTO_TRANSITION_DURATION_MS.toLong())
        compose.runOnIdle {
            assertTrue(isSharedTransitionActive())
            assertTrue(routedDates.isEmpty())
        }

        finishExit()
        compose.runOnIdle {
            assertFalse(isSharedTransitionActive())
            assertEquals(listOf("prepare:cover", "dismiss:cover", "route"), events)
            assertEquals(listOf(clickedDate), routedDates)
        }
        finishExit()
        compose.runOnIdle { assertEquals(1, routedDates.size) }
    }

    @Test
    fun reopeningBeforeExitSettlesSuppressesPreviousDateRoute() {
        show(withSharedTransition = true)
        openCover()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Show date in Timeline").performClick()
        compose.mainClock.advanceTimeBy(PHOTO_TRANSITION_DURATION_MS / 2L)
        compose.runOnIdle { assertTrue(isSharedTransitionActive()) }

        compose.onNodeWithText("Open replacement").performClick()
        finishExit()

        compose.onNodeWithText("Viewing replacement").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf<String?>("cover"), dismissedIds)
            assertTrue(routedDates.isEmpty())
        }
    }

    @Test
    fun disposingHostDuringDeferredPreparationRejectsLateCompletion() {
        preparation = CompletableDeferred()
        show()
        openCover()
        compose.onNodeWithText("Show date in Timeline").performClick()
        compose.runOnIdle {
            assertEquals(1, preparedIds.size)
            mounted = false
        }
        compose.waitForIdle()
        compose.runOnIdle { preparation?.complete(Unit) }
        compose.waitForIdle()

        compose.onNodeWithTag(VIEWER_TAG).assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(dismissedIds.isEmpty())
            assertTrue(routedDates.isEmpty())
        }
    }

    @Test
    fun disposingHostDuringExitCancelsItsRoutingCompletion() {
        show()
        openCover()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Show date in Timeline").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { mounted = false }

        finishExit()

        compose.runOnIdle {
            assertEquals(listOf<String?>("cover"), dismissedIds)
            assertTrue(routedDates.isEmpty())
        }
    }

    @Test
    fun originReturnKeepsCoverWhileRoutingTheClickedNonCoverDate() {
        show(returnTarget = PhotoOverlayReturnTarget.ORIGIN_ASSET)
        openCover()
        compose.onNodeWithText("View non-cover").performClick()
        compose.onNodeWithText("Viewing non-cover").assertIsDisplayed()
        compose.onNodeWithText("Hidden cover").assertExists()
        compose.mainClock.autoAdvance = false

        compose.onNodeWithText("Show date in Timeline").performClick()
        finishExit()

        compose.runOnIdle {
            assertEquals(listOf<String?>("cover"), preparedIds)
            assertEquals(listOf<String?>("cover"), dismissedIds)
            assertEquals(listOf(clickedDate), routedDates)
        }
        compose.onNodeWithTag(VIEWER_TAG).assertDoesNotExist()
    }

    @Test
    fun removingOriginAfterPagingKeepsTheEstablishedViewerOpen() {
        show()
        openCover()
        compose.onNodeWithText("View non-cover").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assetIds = listOf("non-cover", "replacement") }
        compose.waitForIdle()

        compose.onNodeWithText("Viewing non-cover").assertIsDisplayed()
        compose.onNodeWithText("Hidden non-cover").assertExists()
        compose.runOnIdle { assertTrue(dismissedIds.isEmpty()) }
    }

    @Test
    fun originReturnRevalidatesItsCoverAfterPagingAndSourceRefresh() {
        show(returnTarget = PhotoOverlayReturnTarget.ORIGIN_ASSET)
        openCover()
        compose.onNodeWithText("View non-cover").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assetIds = listOf("cover", "replacement", "non-cover") }
        compose.waitForIdle()

        compose.onNodeWithText("Viewing non-cover").assertIsDisplayed()
        compose.onNodeWithText("Hidden cover").assertExists()
        compose.onNodeWithText("Show date in Timeline").performClick()
        finishExit()
        compose.runOnIdle { assertEquals(listOf<String?>("cover"), preparedIds) }
    }

    @Test
    fun pendingRefreshRecoversCurrentAssetEvenAfterOriginDisappears() {
        show()
        openCover()
        compose.onNodeWithText("View non-cover").performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            sourcePending = true
            assetIds = emptyList()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assetIds = listOf("non-cover")
            sourcePending = false
        }
        compose.waitForIdle()

        compose.onNodeWithText("Viewing non-cover").assertIsDisplayed()
        compose.onNodeWithText("Hidden non-cover").assertExists()
    }

    private fun openCover() {
        compose.onNodeWithText("Open cover").performClick()
        compose.onNodeWithTag(VIEWER_TAG).assertIsDisplayed()
        compose.waitForIdle()
    }

    private fun finishExit() {
        compose.mainClock.advanceTimeBy(PHOTO_TRANSITION_DURATION_MS * 2L)
        compose.waitForIdle()
    }

    private fun show(
        returnTarget: PhotoOverlayReturnTarget = PhotoOverlayReturnTarget.CURRENT_ASSET,
        withSharedTransition: Boolean = false
    ) {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(480.dp)) {
                    if (mounted) {
                        val source = StaticPhotoOverlaySourceIdentity(
                            "test",
                            if (returnTarget == PhotoOverlayReturnTarget.ORIGIN_ASSET) assetIds.filter { it == "cover" } else assetIds,
                            isPending = sourcePending
                        )
                        PhotoOverlayHost(
                            initialIndexKey = source to assetIds,
                            returnTarget = returnTarget,
                            onPrepareOverlayDismiss = { assetId ->
                                preparedIds.add(assetId)
                                events.add("prepare:$assetId")
                                preparation?.await()
                            },
                            onOverlayDismissed = { assetId ->
                                dismissedIds.add(assetId)
                                events.add("dismiss:$assetId")
                            },
                            resolveInitialIndex = { id -> assetIds.indexOf(id).takeIf { it >= 0 } },
                            resolveInitialIndexState = { id -> resolveStaticPhotoOverlayInitialIndex(source, id) },
                            content = { showOverlay, _, hiddenAssetId, onPhotoClick ->
                                val sharedScope = this
                                SideEffect { isSharedTransitionActive = { sharedScope.isTransitionActive } }
                                Box(Modifier.fillMaxSize()) {
                                    if (withSharedTransition) {
                                        // Keep the matched elements mounted when the viewer child is removed.
                                        Box(
                                            Modifier.align(Alignment.TopStart).size(32.dp)
                                                .sharedElementWithCallerManagedVisibility(
                                                    sharedContentState = rememberSharedContentState("date-route-bounds"),
                                                    visible = !showOverlay,
                                                    boundsTransform = { _, _ -> tween(SHARED_BOUNDS_DURATION_MS) }
                                                )
                                        )
                                        Box(
                                            Modifier.align(Alignment.TopEnd).size(120.dp)
                                                .sharedElementWithCallerManagedVisibility(
                                                    sharedContentState = rememberSharedContentState("date-route-bounds"),
                                                    visible = showOverlay,
                                                    boundsTransform = { _, _ -> tween(SHARED_BOUNDS_DURATION_MS) }
                                                )
                                        )
                                    }
                                    Text("Hidden $hiddenAssetId", Modifier.align(Alignment.Center))
                                    Column(Modifier.align(Alignment.BottomCenter)) {
                                        Button(onClick = {
                                            currentAssetId = "cover"
                                            onPhotoClick("cover")
                                        }) { Text("Open cover") }
                                        Button(onClick = {
                                            currentAssetId = "replacement"
                                            onPhotoClick("replacement")
                                        }) { Text("Open replacement") }
                                    }
                                }
                            },
                            overlay = overlay@{ _, dismiss, onCurrentAssetChanged, _, _ ->
                                if (!viewerMounted) return@overlay
                                LaunchedEffect(currentAssetId) { onCurrentAssetChanged(currentAssetId) }
                                Column(Modifier.testTag(VIEWER_TAG)) {
                                    Text("Viewing $currentAssetId")
                                    Button(onClick = { currentAssetId = "non-cover" }) {
                                        Text("View non-cover")
                                    }
                                    Button(onClick = {
                                        dismiss.dismiss(currentAssetId) {
                                            events.add("route")
                                            routedDates.add(clickedDate)
                                        }
                                    }) { Text("Show date in Timeline") }
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    private companion object {
        const val VIEWER_TAG = "synthetic-date-viewer"
        const val SHARED_BOUNDS_DURATION_MS = 1_000
    }
}
