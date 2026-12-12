package com.udnahc.immichgallery.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import com.udnahc.immichgallery.ui.screen.crop.CropViewer
import com.udnahc.immichgallery.ui.screen.crop.LocalCropViewer
import com.udnahc.immichgallery.ui.screen.crop.cropEditorSession
import com.udnahc.immichgallery.ui.util.LocalPhotoBoundsTween
import com.udnahc.immichgallery.ui.util.PHOTO_TRANSITION_DURATION_MS
import com.udnahc.immichgallery.ui.util.PhotoOverlayReturnTarget
import com.udnahc.immichgallery.ui.util.PlatformBackHandler
import com.udnahc.immichgallery.ui.util.photoTransitionFadeIn
import com.udnahc.immichgallery.ui.util.photoTransitionFadeOut
import com.udnahc.immichgallery.ui.util.resolvePhotoGridReturnAssetId
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed interface PhotoOverlayInitialIndexResolution {
    data class Found(val index: Int) : PhotoOverlayInitialIndexResolution
    data object Pending : PhotoOverlayInitialIndexResolution
    data object Absent : PhotoOverlayInitialIndexResolution
}

internal data class PhotoOverlayResolvedSelection(
    val selectedAssetId: String?,
    val initialIndex: Int?
)

internal data class StaticPhotoOverlaySourceIdentity(
    val ownerKey: String,
    val assetIds: List<String>,
    val isPending: Boolean
)

internal fun photoOverlayResolutionAssetId(
    originAssetId: String,
    currentAssetId: String?,
    hasOpened: Boolean,
    returnTarget: PhotoOverlayReturnTarget
): String = if (hasOpened && returnTarget == PhotoOverlayReturnTarget.CURRENT_ASSET) {
    currentAssetId ?: originAssetId
} else {
    originAssetId
}

internal fun retainedCurrentViewedAssetId(
    currentAssetId: String?,
    requestedAssetId: String
): String = currentAssetId ?: requestedAssetId

internal fun resolvePhotoOverlaySelection(
    requestedAssetId: String,
    resolution: PhotoOverlayInitialIndexResolution
): PhotoOverlayResolvedSelection = when (resolution) {
    is PhotoOverlayInitialIndexResolution.Found ->
        PhotoOverlayResolvedSelection(requestedAssetId, resolution.index)

    PhotoOverlayInitialIndexResolution.Pending ->
        PhotoOverlayResolvedSelection(requestedAssetId, initialIndex = null)

    PhotoOverlayInitialIndexResolution.Absent ->
        PhotoOverlayResolvedSelection(selectedAssetId = null, initialIndex = null)
}

internal suspend fun prepareThenDismissPhotoOverlay(
    returnAssetId: String?,
    onPrepare: suspend (String?) -> Unit,
    onDismissed: (String?) -> Unit,
    onStartExit: () -> Unit = {},
    awaitExit: suspend () -> Boolean = { true },
    afterExit: (() -> Unit)? = null
) {
    try {
        onPrepare(returnAssetId)
        onDismissed(returnAssetId)
    } finally {
        onStartExit()
    }
    if (afterExit != null && awaitExit()) {
        currentCoroutineContext().ensureActive()
        afterExit()
    }
}

/** Ordinary dismiss callers retain their Function1 contract. */
class PhotoOverlayDismissAction internal constructor(
    private val onDismiss: (String?, (() -> Unit)?) -> Unit
) : (String?) -> Unit {
    override fun invoke(currentAssetId: String?) = onDismiss(currentAssetId, null)

    fun dismiss(currentAssetId: String?, afterExit: () -> Unit) =
        onDismiss(currentAssetId, afterExit)
}

internal suspend fun preparePhotoGridReturnSource(
    assetId: String?,
    displayIndexByAssetId: Map<String, Int>,
    ensureVisible: suspend (Int) -> Unit
) {
    val displayIndex = assetId?.let(displayIndexByAssetId::get) ?: return
    ensureVisible(displayIndex)
}

internal fun resolveStaticPhotoOverlayInitialIndex(
    source: StaticPhotoOverlaySourceIdentity,
    assetId: String
): PhotoOverlayInitialIndexResolution {
    val index = source.assetIds.indexOf(assetId)
    return when {
        index >= 0 -> PhotoOverlayInitialIndexResolution.Found(index)
        source.isPending -> PhotoOverlayInitialIndexResolution.Pending
        else -> PhotoOverlayInitialIndexResolution.Absent
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun PhotoOverlayHost(
    modifier: Modifier = Modifier,
    initialIndexKey: Any? = Unit,
    returnTarget: PhotoOverlayReturnTarget = PhotoOverlayReturnTarget.CURRENT_ASSET,
    onOverlayActiveChange: (Boolean) -> Unit = {},
    onPrepareOverlayDismiss: suspend (currentAssetId: String?) -> Unit = {},
    onOverlayDismissed: (currentAssetId: String?) -> Unit = {},
    resolveInitialIndex: suspend (assetId: String) -> Int?,
    resolveInitialIndexState: (suspend (assetId: String) -> PhotoOverlayInitialIndexResolution)? = null,
    content: @Composable SharedTransitionScope.(
        showOverlay: Boolean,
        transitionAssetId: String?,
        hiddenAssetId: String?,
        onPhotoClick: (String) -> Unit
    ) -> Unit,
    overlay: @Composable AnimatedVisibilityScope.(
        initialIndex: Int,
        onDismissHost: PhotoOverlayDismissAction,
        onCurrentAssetChanged: (String) -> Unit,
        onStlTransitionActiveChanged: (Boolean) -> Unit,
        sharedTransitionScope: SharedTransitionScope
    ) -> Unit,
    chrome: @Composable BoxScope.(showOverlay: Boolean) -> Unit = {}
) {
    val environment = thumbnailEnvironment()
    val presentation = remember(environment.ownerEpoch, environment.loader) {
        ThumbnailPresentation(environment.loader)
    }
    DisposableEffect(presentation) {
        onDispose { presentation.endTransition() }
    }
    val latestPresentation = rememberUpdatedState(presentation)
    val cropSession = cropEditorSession()
    val editor = cropSession?.editor
    val staticSource = initialIndexKey as? StaticPhotoOverlaySourceIdentity
    val ownerKey = staticSource?.ownerKey
    val retained = editor?.takeIf { it.viewer.ownerKey == ownerKey }
    var selectedAssetId by rememberSaveable { mutableStateOf(retained?.viewer?.originId) }
    var lastSelectedAssetId by rememberSaveable { mutableStateOf(selectedAssetId) }

    // Remount SharedTransitionLayout on every open so same-asset re-taps do
    // not reuse stale shared-element bounds from the previous transition.
    var selectionEpoch by rememberSaveable { mutableStateOf(retained?.viewer?.selectionEpoch ?: 0) }

    val viewer = CropViewer(lastSelectedAssetId, selectionEpoch, ownerKey)
    val matching = retained?.takeIf { it.viewer.copy(stack = null) == viewer && selectedAssetId != null }
    if (cropSession != null && editor != null && matching == null) SideEffect { cropSession.close(editor) }
    // Restore the covered page, never the stack child. Memories still resolves its cover.
    var hasOpenedSelection by remember(selectionEpoch) { mutableStateOf(matching != null) }
    var currentViewedAssetId by remember { mutableStateOf(matching?.baseAssetId) }
    var overlayInitialIndex by remember { mutableStateOf<Int?>(null) }
    var lastOverlayInitialIndex by remember { mutableStateOf<Int?>(null) }
    var transitionAssetIdForGrid by remember { mutableStateOf<String?>(null) }
    val latestOnOverlayDismissed = rememberUpdatedState(onOverlayDismissed)
    val latestOnPrepareOverlayDismiss = rememberUpdatedState(onPrepareOverlayDismiss)
    LaunchedEffect(selectedAssetId, initialIndexKey) {
        val id = selectedAssetId
        if (id != null) {
            // The origin remains the return target for Memories, but an established
            // viewer follows its settled asset when a refreshed source removes the origin.
            val resolutionId = photoOverlayResolutionAssetId(
                originAssetId = id,
                currentAssetId = currentViewedAssetId,
                hasOpened = hasOpenedSelection,
                returnTarget = returnTarget
            )
            when (
                val resolution = resolveInitialIndexState?.invoke(resolutionId)
                    ?: resolveInitialIndex(resolutionId)
                        ?.let(PhotoOverlayInitialIndexResolution::Found)
                    ?: PhotoOverlayInitialIndexResolution.Pending
            ) {
                is PhotoOverlayInitialIndexResolution.Found -> {
                    hasOpenedSelection = true
                    val resolved = resolvePhotoOverlaySelection(id, resolution)
                    selectedAssetId = resolved.selectedAssetId
                    overlayInitialIndex = resolved.initialIndex
                    lastOverlayInitialIndex = resolved.initialIndex
                    currentViewedAssetId = retainedCurrentViewedAssetId(
                        currentAssetId = currentViewedAssetId,
                        requestedAssetId = id
                    )
                    transitionAssetIdForGrid = transitionAssetIdForGrid ?: resolutionId
                }

                PhotoOverlayInitialIndexResolution.Pending -> {
                    val resolved = resolvePhotoOverlaySelection(id, resolution)
                    selectedAssetId = resolved.selectedAssetId
                    overlayInitialIndex = resolved.initialIndex
                    currentViewedAssetId = retainedCurrentViewedAssetId(
                        currentAssetId = currentViewedAssetId,
                        requestedAssetId = id
                    )
                }

                PhotoOverlayInitialIndexResolution.Absent -> {
                    val resolved = resolvePhotoOverlaySelection(id, resolution)
                    selectedAssetId = resolved.selectedAssetId
                    overlayInitialIndex = resolved.initialIndex
                    currentViewedAssetId = null
                    transitionAssetIdForGrid = null
                    latestPresentation.value.endTransition()
                }
            }
        } else {
            hasOpenedSelection = false
            currentViewedAssetId = null
            overlayInitialIndex = null
        }
    }
    val overlayVisible = selectedAssetId != null && overlayInitialIndex != null
    // Dismiss must reveal the grid-side shared-element source in the same
    // composition that starts AnimatedVisibility exit; otherwise the overlay
    // image appears to pause while the grid cell is still hidden.
    val gridReturnAssetId = resolvePhotoGridReturnAssetId(
        returnTarget = returnTarget,
        originAssetId = selectedAssetId,
        currentAssetId = currentViewedAssetId
    )
    val hiddenAssetIdForGrid = gridReturnAssetId.takeIf { overlayVisible }

    var stlTransitionActive by remember { mutableStateOf(false) }
    var overlayAnimActive by remember { mutableStateOf(false) }
    LaunchedEffect(selectedAssetId, selectionEpoch, overlayVisible) {
        if (selectedAssetId == null && lastSelectedAssetId == null) {
            overlayAnimActive = false
            return@LaunchedEffect
        }
        overlayAnimActive = true
        delay(PHOTO_TRANSITION_DURATION_MS.toLong())
        snapshotFlow { stlTransitionActive }.first { !it }
        overlayAnimActive = false
        latestPresentation.value.endTransition()
    }
    LaunchedEffect(selectedAssetId, overlayVisible, overlayAnimActive) {
        if (selectedAssetId == null && !overlayVisible && !overlayAnimActive) {
            transitionAssetIdForGrid = null
        }
    }

    LaunchedEffect(overlayVisible) { onOverlayActiveChange(overlayVisible) }
    val dismissScope = rememberCoroutineScope()
    var dismissInProgress by remember { mutableStateOf(false) }
    val dismissOverlay = remember(returnTarget) {
        PhotoOverlayDismissAction { dismissedAssetId, afterExit ->
            if (selectedAssetId != null && !dismissInProgress) {
                val dismissedEpoch = selectionEpoch
                val returnAssetId = resolvePhotoGridReturnAssetId(
                    returnTarget = returnTarget,
                    originAssetId = selectedAssetId,
                    currentAssetId = dismissedAssetId
                )
                dismissInProgress = true
                dismissScope.launch {
                    try {
                        prepareThenDismissPhotoOverlay(
                            returnAssetId = returnAssetId,
                            onPrepare = latestOnPrepareOverlayDismiss.value,
                            onDismissed = latestOnOverlayDismissed.value,
                            onStartExit = {
                                latestPresentation.value.captureReturn(returnAssetId)
                                transitionAssetIdForGrid = returnAssetId
                                overlayAnimActive = true
                                overlayInitialIndex = null
                                selectedAssetId = null
                            },
                            awaitExit = {
                                snapshotFlow {
                                    selectionEpoch != dismissedEpoch ||
                                        (!overlayAnimActive && !stlTransitionActive)
                                }.first { it }
                                selectionEpoch == dismissedEpoch && selectedAssetId == null
                            },
                            afterExit = afterExit
                        )
                    } finally {
                        dismissInProgress = false
                    }
                }
            }
        }
    }
    PlatformBackHandler(enabled = overlayVisible && editor == null) {
        dismissOverlay(currentViewedAssetId)
    }

    Box(modifier = modifier.fillMaxSize()) {
        CompositionLocalProvider(
            LocalCropViewer provides viewer,
            LocalPhotoBoundsTween provides overlayAnimActive,
            LocalThumbnailPresentation provides presentation
        ) {
            androidx.compose.runtime.key(selectionEpoch) {
                SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                    LaunchedEffect(this@SharedTransitionLayout, selectionEpoch) {
                        try {
                            snapshotFlow { this@SharedTransitionLayout.isTransitionActive }
                                .distinctUntilChanged()
                                .collect { stlTransitionActive = it }
                        } finally {
                            stlTransitionActive = false
                        }
                    }

                    content(
                        overlayVisible,
                        transitionAssetIdForGrid,
                        hiddenAssetIdForGrid,
                        remember {
                            { id: String ->
                                cropSession?.editor?.let { cropSession.close(it) }
                                if (selectedAssetId == null) {
                                    selectionEpoch++
                                }
                                lastSelectedAssetId = id
                                hasOpenedSelection = false
                                overlayInitialIndex = null
                                overlayAnimActive = true
                                transitionAssetIdForGrid = id
                                currentViewedAssetId = id
                                selectedAssetId = id
                            }
                        }
                    )

                    AnimatedVisibility(
                        visible = overlayVisible,
                        enter = photoTransitionFadeIn,
                        exit = photoTransitionFadeOut,
                    ) {
                        lastSelectedAssetId ?: return@AnimatedVisibility
                        if (editor != null && (!overlayVisible ||
                                (staticSource?.isPending == true && editor.baseAssetId !in staticSource.assetIds))
                        ) return@AnimatedVisibility
                        overlay(
                            overlayInitialIndex ?: lastOverlayInitialIndex ?: 0,
                            dismissOverlay,
                            { id ->
                                if (overlayVisible && cropSession?.editor == null) {
                                    currentViewedAssetId = id
                                    if (returnTarget == PhotoOverlayReturnTarget.CURRENT_ASSET) {
                                        transitionAssetIdForGrid = id
                                    }
                                }
                            },
                            {},
                            this@SharedTransitionLayout
                        )
                    }
                }
            }
        }

        chrome(overlayVisible)
    }
}
