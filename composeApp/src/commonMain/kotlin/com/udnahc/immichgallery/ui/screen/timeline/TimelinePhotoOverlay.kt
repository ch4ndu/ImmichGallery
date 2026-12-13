package com.udnahc.immichgallery.ui.screen.timeline

import com.udnahc.immichgallery.domain.model.SlideshowWindowSource
import com.udnahc.immichgallery.domain.model.SlideshowConfig
import com.udnahc.immichgallery.domain.model.SlideshowVideoPolicy
import com.udnahc.immichgallery.ui.component.rememberSlideshowWindowLaunchScope
import com.udnahc.immichgallery.ui.component.SlideshowWindowLaunch
import com.udnahc.immichgallery.ui.component.ViewerPreferencesViewModel

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import com.udnahc.immichgallery.ui.screen.crop.CropEditor
import com.udnahc.immichgallery.ui.screen.crop.CropRefreshStatus
import com.udnahc.immichgallery.ui.screen.crop.LocalCropTools
import com.udnahc.immichgallery.ui.screen.crop.LocalCropViewer
import com.udnahc.immichgallery.ui.screen.crop.cropEditorSession
import immichgallery.composeapp.generated.resources.Res
import immichgallery.composeapp.generated.resources.back
import immichgallery.composeapp.generated.resources.error_load_timeline
import immichgallery.composeapp.generated.resources.slideshow_window_cache_unavailable
import immichgallery.composeapp.generated.resources.retry
import org.jetbrains.compose.resources.stringResource
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import com.udnahc.immichgallery.LocalAppActive
import com.udnahc.immichgallery.runSuspendCatching
import com.udnahc.immichgallery.ui.theme.Dimens
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetDetail
import com.udnahc.immichgallery.domain.model.AssetStackLookup
import com.udnahc.immichgallery.domain.model.AssetType
import com.udnahc.immichgallery.ui.component.AssetDetailSheet
import com.udnahc.immichgallery.ui.component.NormalVideoChromeTimeout
import com.udnahc.immichgallery.ui.component.ViewerChromeHold
import com.udnahc.immichgallery.ui.component.rememberViewerChromeState
import com.udnahc.immichgallery.ui.component.viewerChromeHold
import com.udnahc.immichgallery.ui.component.ViewerFilmstrip
import com.udnahc.immichgallery.ui.component.ViewerFilmstripControls
import com.udnahc.immichgallery.ui.component.AssetPage
import com.udnahc.immichgallery.ui.component.rememberSlideshowBinding
import com.udnahc.immichgallery.ui.component.BindSlideshowPager
import com.udnahc.immichgallery.ui.component.ViewerFadeLayer
import com.udnahc.immichgallery.ui.component.LocalThumbnailEnvironment
import com.udnahc.immichgallery.ui.component.SlideshowEmptyViewer
import com.udnahc.immichgallery.ui.component.SlideshowChrome
import com.udnahc.immichgallery.ui.component.DetailBottomHandle
import com.udnahc.immichgallery.ui.component.DetailTopBarOverlay
import com.udnahc.immichgallery.ui.component.PhotoDragTransform
import com.udnahc.immichgallery.ui.component.SlideshowOptionsDialog
import com.udnahc.immichgallery.ui.component.canStartInPlaceSlideshow
import com.udnahc.immichgallery.ui.component.confirmSlideshowLaunch
import com.udnahc.immichgallery.ui.component.StackAvailability
import com.udnahc.immichgallery.ui.component.StackSessionOverlay
import com.udnahc.immichgallery.ui.component.ViewerImagePrefetchCandidates
import com.udnahc.immichgallery.ui.component.rememberStackSessionController
import com.udnahc.immichgallery.ui.util.LocalViewerFullscreen
import com.udnahc.immichgallery.ui.util.LocalViewerFullscreenSession
import com.udnahc.immichgallery.ui.util.rememberViewerFullscreenSession
import com.udnahc.immichgallery.ui.util.DragToDismissState
import com.udnahc.immichgallery.ui.util.PhotoDismissMotion
import com.udnahc.immichgallery.ui.util.PlatformBackHandler
import com.udnahc.immichgallery.ui.util.desktopDetailShortcuts
import com.udnahc.immichgallery.ui.util.dragToDismiss
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

private data class TimelinePagerObservation(
    val state: TimelineOverlayState,
    val projectionKey: TimelinePagerProjectionKey,
    val settledPage: Int,
    val isScrollInProgress: Boolean,
    val slideshowActive: Boolean,
    val slideshowTransitioning: Boolean
)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun TimelinePhotoOverlay(
    timelineState: StateFlow<TimelineOverlayState>,
    initialIndex: Int,
    apiKey: String,
    getAssetFileName: suspend (assetId: String, fallback: String) -> Result<String>,
    getAssetDetail: suspend (String) -> Result<AssetDetail>,
    getAssetStack: suspend (String) -> Result<AssetStackLookup>,
    assetProvider: (String) -> List<Asset>?,
    onBucketNeeded: (timeBucket: String) -> Unit,
    onRetryBucket: (timeBucket: String) -> Unit,
    onPersonClick: ((personId: String, personName: String) -> Unit)?,
    onDismiss: (currentAssetId: String?, currentBucket: String?) -> Unit,
    onCurrentAssetChanged: (String) -> Unit = {},
    onStlTransitionActiveChanged: (Boolean) -> Unit = {},
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    onShowInTimeline: ((date: LocalDate, currentAssetId: String?, currentBucket: String?) -> Unit)? = null,
    slideshowWindowSource: SlideshowWindowSource? = null,
    windowLaunch: SlideshowWindowLaunch? = null,
    autoStart: SlideshowConfig? = null,
    resolveVerifiedPage: (suspend (String) -> Int?)? = null
) {
    val state by timelineState.collectAsState()
    val latestState by rememberUpdatedState(state)
    val latestAssetProvider by rememberUpdatedState(assetProvider)
    val latestResolveVerifiedPage by rememberUpdatedState(resolveVerifiedPage)
    val launchInWindow = rememberSlideshowWindowLaunchScope(windowLaunch)
    val fullscreen = LocalViewerFullscreen.current
    val fullscreenSession = rememberViewerFullscreenSession()
    var filmstripExpanded by remember { mutableStateOf(false) }
    val chrome = rememberViewerChromeState()
    var showSlideshowDialog by remember { mutableStateOf(false) }
    var pendingWindowLaunch by remember {
        mutableStateOf<Pair<SlideshowWindowSource, String>?>(null)
    }
    val preferences: ViewerPreferencesViewModel = org.koin.compose.viewmodel.koinViewModel()
    var showDetailSheet by remember { mutableStateOf(false) }
    val viewer = LocalCropViewer.current
    val cropSession = cropEditorSession()
    val editor = cropSession?.editor
    val targetPage = editor?.baseAssetId?.let(state.pageIndex.loadedAssetPageIndexes::get)
    val stackController = rememberStackSessionController(getAssetStack, editor?.viewer?.stack)
    val stackSession = stackController.state.session
    val isCoveredByStack = stackSession != null
    val slideshow = rememberSlideshowBinding(
        environmentActive = fullscreen.isWindowVisibleAndNotMinimized && LocalAppActive.current && !isCoveredByStack && !showDetailSheet && !showSlideshowDialog &&
                sharedTransitionScope?.isTransitionActive != true,
        onBucketNeeded = onBucketNeeded, onRetryBucket = onRetryBucket
    )
    val playback by slideshow.uiState.collectAsState()
    val progress = remember(slideshow) { slideshow.state.map { it.motionProgress }.distinctUntilChanged() }.collectAsState(0f)
    val slideshowConfig = playback.config
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val dismissBase: (String?, String?) -> Unit = { assetId, bucket ->
        slideshow.send { it.stop() }
        stackController.close()
        fullscreenSession.close()
        latestOnDismiss(assetId, bucket)
    }
    val fileNameCache = remember { mutableStateMapOf<String, String>() }

    val isSlideshow = slideshowConfig != null
    val singletonPlay = autoStart?.videoPolicy == SlideshowVideoPolicy.PLAY &&
            state.pageIndex.totalPages == 1 && resolvePageAsset(0, state, assetProvider)?.type == AssetType.VIDEO
    // Keep normal playback ineligible until the queued start publishes its config.
    var autoStartPending by remember { mutableStateOf(autoStart != null && (state.pageIndex.totalPages > 1 || singletonPlay)) }
    LaunchedEffect(isSlideshow) { if (isSlideshow) autoStartPending = false }
    DisposableEffect(fullscreenSession, isSlideshow, slideshowConfig?.fullscreen) {
        val lease = if (slideshowConfig?.fullscreen == true) fullscreenSession.enterSlideshow() else null
        onDispose { lease?.release() }
    }


    val onTap: () -> Unit = {
        if (isSlideshow) slideshow.send { it.toggleControls() } else chrome.toggle()
    }
    LaunchedEffect(isSlideshow) { if (!isSlideshow) chrome.show() }
    LaunchedEffect(state) { slideshow.source { timelineSlideshowSource(state, assetProvider) } }

    val totalPages = state.pageIndex.totalPages

    // An invalidated month can disappear from the runtime cache before its
    // page index changes. A different photo at the old offset proves nothing.
    val cropTarget = targetPage?.let { resolvePageAsset(it, state, assetProvider) }
    if (cropSession != null && editor != null) {
        val removed = targetPage == null && totalPages > 0 &&
            state.pageIndex.loadedAssetPageIndexes.size == totalPages
        if (removed || editor.viewer.copy(stack = null) != viewer || editor.viewer.stack != stackSession ||
            (cropTarget != null && cropTarget.id != editor.baseAssetId)
        ) {
            SideEffect {
                cropSession.close(editor)
                stackController.dismissSession()
            }
            return
        }
        if (cropTarget == null) {
            // The host resolves the base ID against Room, including transfers to
            // an unloaded month. Keep Back and discard, but defer Save and result delivery.
            val bucket = resolvePageBucket(targetPage ?: initialIndex, state)
            LaunchedEffect(bucket) {
                if (bucket != null && latestAssetProvider(bucket) == null) onBucketNeeded(bucket)
            }
            val retryBucket: (() -> Unit)? = if (bucket != null && timelinePagerCanRetry(state.bucketStatuses[bucket])) {
                { onRetryBucket(bucket) }
            } else null
            CompositionLocalProvider(LocalCropTools provides null) {
                CropEditor(cropSession, editor, onRetryTimelineBucket = retryBucket) { chrome.show() }
            }
            return
        }
    }

    if (totalPages == 0) {
        SlideshowEmptyViewer(slideshow, playback) { dismissBase(null, null) }
        return
    }

    val clampedInitial = targetPage ?: initialIndex.coerceIn(0, totalPages - 1)

    val pagerState = rememberPagerState(
        initialPage = clampedInitial
    ) { totalPages }
    if (targetPage != null && pagerState.currentPage != targetPage) {
        SideEffect { pagerState.requestScrollToPage(targetPage) }
    }
    var retainedPagerAnchor by remember {
        mutableStateOf(
            captureTimelinePagerAnchor(
                page = clampedInitial,
                state = state,
                assetProvider = assetProvider
            )
        )
    }
    val projectionKey = remember(state.buckets, state.pageIndex) { timelinePagerProjectionKey(state) }
    var reconciledProjectionKey by remember { mutableStateOf<TimelinePagerProjectionKey?>(projectionKey) }
    var lookupFailed by remember { mutableStateOf(false) }

    // Force the pager to snap to the target page on first composition. Inside
    // SharedTransitionLayout's LookaheadScope, the pager's scroll offset can
    // briefly not reflect initialPage during the first measure pass, which makes
    // the detail-side page X appear to slide in from the right.
    LaunchedEffect(Unit) {
        if (pagerState.currentPage != clampedInitial) {
            pagerState.scrollToPage(clampedInitial)
        }
    }

    LaunchedEffect(totalPages) {
        if (pagerState.currentPage >= totalPages) {
            pagerState.scrollToPage((totalPages - 1).coerceAtLeast(0))
        }
    }

    val latestAssetChangedCallback by rememberUpdatedState(onCurrentAssetChanged)
    val latestOnBucketNeeded by rememberUpdatedState(onBucketNeeded)
    val latestPlayback by rememberUpdatedState(playback)
    // One owner reconciles settled identity with changing Timeline projection.
    // A projection update is handled before the numeric settled page is
    // accepted, preventing insert/remove/materialization changes from silently
    // transferring the viewer to whichever asset inherited that page number.
    LaunchedEffect(pagerState, lookupFailed) {
        if (lookupFailed) return@LaunchedEffect
        snapshotFlow {
            TimelinePagerObservation(
                state = latestState,
                projectionKey = timelinePagerProjectionKey(latestState),
                settledPage = pagerState.settledPage,
                isScrollInProgress = pagerState.isScrollInProgress,
                slideshowActive = latestPlayback.config != null,
                slideshowTransitioning = latestPlayback.transitioning
            )
        }
            .distinctUntilChanged()
            .collect { observation ->
                if (lookupFailed || observation.isScrollInProgress || observation.slideshowTransitioning) return@collect
                val projectionChanged = observation.projectionKey != reconciledProjectionKey
                val retained = retainedPagerAnchor
                // Slideshow owns its target across lazy materialization and source
                // changes. Restoring the previous settled anchor here would undo
                // the slide just completed by BindSlideshowPager.
                if (projectionChanged && retained != null && !observation.slideshowActive) {
                    // A transferred photo can already belong to a verified but unloaded month.
                    val lookup = if (retained is TimelinePagerAnchor.Materialized &&
                        retained.assetId !in observation.state.pageIndex.loadedAssetPageIndexes
                    ) {
                        runSuspendCatching {
                            latestResolveVerifiedPage?.invoke(retained.assetId)?.also { page ->
                                // Room can advance ahead of the pager's bucket starts.
                                check(page in 0 until observation.state.pageIndex.totalPages &&
                                    resolvePageAsset(page, observation.state, latestAssetProvider) == null)
                            }
                        }
                    } else Result.success(null)
                    if (latestState != observation.state || latestPlayback.config != null ||
                        latestPlayback.transitioning || pagerState.isScrollInProgress ||
                        pagerState.settledPage != observation.settledPage
                    ) return@collect
                    val movedPage = lookup.getOrElse {
                        // Retry must resolve the same ID even if Room emits no new projection.
                        reconciledProjectionKey = null
                        lookupFailed = true
                        return@collect
                    }
                    when (val resolution = reconcileTimelinePagerAnchor(
                        anchor = retained,
                        state = observation.state,
                        assetProvider = latestAssetProvider,
                        verifiedPage = movedPage
                    )) {
                        is TimelinePagerAnchorResolution.Found -> {
                            if (pagerState.settledPage != resolution.pageIndex) {
                                pagerState.scrollToPage(resolution.pageIndex)
                            }
                            val changed = retainedPagerAnchor?.materializedAssetId() !=
                                    resolution.anchor.assetId
                            retainedPagerAnchor = resolution.anchor
                            if (changed) latestAssetChangedCallback(resolution.anchor.assetId)
                        }

                        is TimelinePagerAnchorResolution.Pending -> {
                            if (pagerState.settledPage != resolution.pageIndex) {
                                pagerState.scrollToPage(resolution.pageIndex)
                            }
                            retainedPagerAnchor = resolution.anchor
                            latestOnBucketNeeded(resolution.timeBucket)
                        }

                        TimelinePagerAnchorResolution.Empty -> {
                            retainedPagerAnchor = null
                        }
                    }
                    reconciledProjectionKey = observation.projectionKey
                    return@collect
                }

                captureTimelinePagerAnchor(
                    page = observation.settledPage,
                    state = observation.state,
                    assetProvider = latestAssetProvider
                )?.let { captured ->
                    // Invalidation can empty the cache before its new page index arrives.
                    if (!observation.slideshowActive && retained is TimelinePagerAnchor.Materialized &&
                        captured is TimelinePagerAnchor.Unresolved && captured.pageIndex == retained.pageIndex
                    ) return@collect
                    val changed = captured is TimelinePagerAnchor.Materialized &&
                            retainedPagerAnchor?.materializedAssetId() != captured.assetId
                    retainedPagerAnchor = captured
                    if (changed) {
                        latestAssetChangedCallback(captured.assetId)
                    }
                }
                reconciledProjectionKey = observation.projectionKey
            }
    }

    // Bucket of the settled page — used by the dismiss callbacks to report
    // where the user landed. The bucket-load kick itself lives in the per-page
    // LaunchedEffect inside the pager body (covers pre-composed neighbor pages
    // too); no separate kick needed here.
    val currentPage = targetPage ?: pagerState.settledPage
    val retainedPhoto = (retainedPagerAnchor as? TimelinePagerAnchor.Materialized)?.takeIf {
        !isSlideshow && !autoStartPending && editor == null
    }
    val heldAnchor = retainedPhoto?.takeIf {
        lookupFailed || (projectionKey != reconciledProjectionKey &&
            state.pageIndex.loadedAssetPageIndexes[it.assetId] != currentPage)
    }
    val currentBucketKey = heldAnchor?.timeBucket ?: resolvePageBucket(currentPage, state)
    val currentAsset = if (heldAnchor != null) null else cropTarget ?: resolvePageAsset(currentPage, state, assetProvider)
    val baseReturnId = currentAsset?.id ?: retainedPhoto?.takeIf {
        heldAnchor != null || it.pageIndex == currentPage
    }?.assetId
    // Drag and nested Info callbacks can outlive a page change or a verified transfer.
    val latestCurrentAssetId by rememberUpdatedState(baseReturnId)
    val latestCurrentBucketKey by rememberUpdatedState(currentBucketKey)

    // Before start and after Exit, do not fall through to normal looping playback.
    val singletonThumbnail = autoStart != null && totalPages == 1 && currentAsset?.type == AssetType.VIDEO && !isSlideshow
    val showDateInTimeline: ((LocalDate) -> Unit)? = onShowInTimeline?.let { showDate ->
        { date ->
            showDetailSheet = false
            showSlideshowDialog = false
            slideshow.send { it.stop() }
            stackController.dismissSession()
            stackController.close()
            fullscreenSession.close()
            showDate(date, latestCurrentAssetId, latestCurrentBucketKey)
        }
    }

    LaunchedEffect(pagerState.settledPage, baseReturnId, heldAnchor) {
        if (heldAnchor == null) stackController.onSettledAssetChanged(baseReturnId)
    }

    val slideshowTransition = BindSlideshowPager(slideshow, playback, pagerState, currentAsset)
    LaunchedEffect(Unit) {
        val config = autoStart
        if (config != null && (totalPages > 1 || singletonPlay)) {
            slideshow.start(config, clampedInitial, preferences, pauseAtEnd = singletonPlay)
            chrome.hide()
        } else if (config?.fullscreen == true && !fullscreen.isFullscreen) {
            fullscreenSession.toggle()
        }
    }


    val cropTools = LocalCropTools.current
    val environment = LocalThumbnailEnvironment.current
    val normalPhoto = currentAsset?.type == AssetType.IMAGE && !isSlideshow && !autoStartPending &&
        !isCoveredByStack && !showDetailSheet && !showSlideshowDialog
    if (cropSession != null && editor != null && !isCoveredByStack) {
        if (normalPhoto) {
            CropEditor(cropSession, editor) { chrome.show() }
        } else {
            SideEffect { cropSession.close(editor) }
        }
        return
    }

    // Neighboring unloaded buckets are skipped until materialized. The shared
    // owner filters videos, bounds requests to the viewport, and cancels work
    // displaced from the settled current ±1 neighborhood.
    ViewerImagePrefetchCandidates(
        assets = if (heldAnchor != null) emptyList() else listOf(
            pagerState.settledPage - 1,
            pagerState.settledPage,
            pagerState.settledPage + 1
        ).mapNotNull { page -> resolvePageAsset(page, state, assetProvider) } + listOfNotNull(playback.upcomingAsset)
    )

    PlatformBackHandler(enabled = !isCoveredByStack, onBack = {
        if (isSlideshow) slideshow.send { it.stop() }
        else if (!fullscreenSession.exitFullscreen()) dismissBase(latestCurrentAssetId, latestCurrentBucketKey)
    })

    if (showSlideshowDialog && heldAnchor == null) {
        SlideshowOptionsDialog(
            onConfirm = { config ->
                showSlideshowDialog = false
                val pending = pendingWindowLaunch
                pendingWindowLaunch = null
                chrome.confirmSlideshowLaunch(config, totalPages, pending, launchInWindow) {
                    slideshow.start(it, pagerState.settledPage, preferences)
                }
            },
            onDismiss = { showSlideshowDialog = false; pendingWindowLaunch = null }
        )
    }

    // Cache file names. Capture the asset id at launch so after the suspending
    // fetch returns, the cache write is keyed by the fetched id even if the
    // pager has advanced — structured cancellation makes the suspend throw on
    // key change anyway, but the explicit capture makes the invariant obvious.
    LaunchedEffect(currentAsset?.id) {
        val asset = currentAsset ?: return@LaunchedEffect
        val assetId = asset.id
        if (asset.fileName.isNotEmpty()) {
            fileNameCache[assetId] = asset.fileName
            return@LaunchedEffect
        }
        if (fileNameCache.containsKey(assetId)) return@LaunchedEffect
        getAssetFileName(assetId, asset.fileName).onSuccess { name ->
            fileNameCache[assetId] = name
        }
    }

    val resolvedFileName = currentAsset?.let {
        it.fileName.ifEmpty { fileNameCache[it.id] ?: "" }
    } ?: ""
    // Keep the last non-empty title visible while an async filename fetch is
    // in flight — avoids the top bar blanking out between pager pages.
    var lastDisplayedFileName by remember { mutableStateOf("") }
    LaunchedEffect(resolvedFileName) {
        if (resolvedFileName.isNotEmpty()) lastDisplayedFileName = resolvedFileName
    }
    val displayFileName = resolvedFileName.ifEmpty { lastDisplayedFileName }

    val density = LocalDensity.current
    val dismissThresholdPx = remember(density) {
        with(density) { PhotoDismissMotion.dismissThreshold.toPx() }
    }
    val flickVelocityPx = remember(density) {
        with(density) { PhotoDismissMotion.flickVelocity.toPx() }
    }
    val scope = rememberCoroutineScope()
    val dragState = remember(scope, dismissThresholdPx, flickVelocityPx) {
        DragToDismissState(
            scope = scope,
            dismissThresholdPx = dismissThresholdPx,
            flickVelocityPx = flickVelocityPx,
            exitSpec = PhotoDismissMotion.exitSpec,
            snapBackSpec = PhotoDismissMotion.snapBackSpec,
        )
    }
    var isCurrentPageZoomed by remember { mutableStateOf(false) }
    LaunchedEffect(currentAsset?.id) { isCurrentPageZoomed = false }

    val gestureEnabled = heldAnchor == null && !showDetailSheet && !isSlideshow &&
        !autoStartPending && !singletonThumbnail && !isCoveredByStack

    val isNormalVideo = !isSlideshow && !autoStartPending && !singletonThumbnail && currentAsset?.type == AssetType.VIDEO
    // Fullscreen changes are interactions: normal video reveals chrome with a fresh interval.
    val toggleFullscreen: () -> Unit = {
        fullscreenSession.toggle()
        if (isNormalVideo) chrome.show()
    }
    val exitFullscreen: () -> Boolean = {
        fullscreenSession.exitFullscreen().also { exited -> if (exited && isNormalVideo) chrome.show() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind { drawRect(Color.Black.copy(alpha = dragState.scrimAlpha)) }
            .dragToDismiss(
                state = dragState,
                enabled = gestureEnabled,
                isZoomed = { isCurrentPageZoomed },
                dismissThresholdPx = dismissThresholdPx,
                onDismiss = {
                    slideshow.send { it.stop() }
                    dismissBase(latestCurrentAssetId, latestCurrentBucketKey)
                },
                onOpenDetailSheet = { showDetailSheet = true },
            )
            // Swallow taps that fall in letterbox dead zones so they don't
            // reach the grid composed beneath the overlay.
            .pointerInput(isSlideshow) { detectTapGestures { if (isSlideshow) onTap() } }
            .desktopDetailShortcuts(
                enabled = heldAnchor == null && !showDetailSheet && !showSlideshowDialog && !isCoveredByStack,
                slideshowActive = isSlideshow,
                onSlideshowInteraction = { slideshow.send { it.interact() } },
                onPrev = {
                    if (isSlideshow) slideshow.send { it.previous() }
                    else if (!pagerState.isScrollInProgress) scope.launch { pagerState.animateScrollToPage((pagerState.currentPage - 1).coerceAtLeast(0)) }
                },
                onNext = {
                    if (isSlideshow) slideshow.send { it.next() }
                    else if (!pagerState.isScrollInProgress) scope.launch { pagerState.animateScrollToPage((pagerState.currentPage + 1).coerceAtMost(totalPages - 1)) }
                },
                onDismiss = {
                    if (isSlideshow) slideshow.send { it.stop() } else if (!exitFullscreen()) dismissBase(latestCurrentAssetId, latestCurrentBucketKey)
                },
                onToggleSlideshow = {
                    if (isSlideshow) slideshow.send { it.togglePause() }
                    else if (canStartInPlaceSlideshow(totalPages)) showSlideshowDialog = true
                },
                onInfo = { showDetailSheet = true },
                onToggleFullscreen = if (fullscreen.isSupported) toggleFullscreen else null,
            )
    ) {
        var bottomChromeHeightPx by remember { mutableIntStateOf(0) }
        val normalChromeEligible = !isSlideshow && !isCoveredByStack && !showDetailSheet && !showSlideshowDialog &&
                !dragState.isActive && sharedTransitionScope?.isTransitionActive != true
        val normalVideoChromeActive = isNormalVideo && normalChromeEligible && LocalAppActive.current
        NormalVideoChromeTimeout(chrome, enabled = normalVideoChromeActive, assetKey = currentAsset?.id)
        // Normal video: one eligible-and-visible signal drives top bar, footer and controls.
        val normalVideoChromeVisible = normalVideoChromeActive && chrome.visible
        val topBarVisible = if (isNormalVideo) normalVideoChromeVisible else chrome.visible && !isSlideshow && !isCoveredByStack
        val normalFooterVisible = if (isNormalVideo) normalVideoChromeVisible else chrome.visible && normalChromeEligible
        val bottomChromePadding = if (normalFooterVisible) {
            with(density) { bottomChromeHeightPx.toDp() }
        } else {
            0.dp
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = heldAnchor == null && !isCoveredByStack && !isSlideshow,
            key = { page ->
                timelinePagerPageKey(page, state, assetProvider).toSaveablePagerKey()
            }
        ) { page ->
            if (heldAnchor != null) return@HorizontalPager
            val asset = resolvePageAsset(page, state, assetProvider)
            val isSettledPage = pagerState.settledPage == page

            // Trigger loading for this page's bucket
            LaunchedEffect(page) {
                snapshotFlow {
                    resolvePageBucket(page, latestState)
                        ?.takeUnless { bucket -> latestAssetProvider(bucket) != null }
                }
                    .distinctUntilChanged()
                    .mapNotNull { it }
                    .collect { bucket -> latestOnBucketNeeded(bucket) }
            }

            val photoDragTransform = if (isSettledPage && dragState.isActive) {
                PhotoDragTransform(
                    active = true,
                    scale = dragState.scale,
                    translation = dragState.translation,
                    startPosition = dragState.startPosition,
                    dismissCommitted = dragState.dismissCommitted,
                )
            } else PhotoDragTransform.Idle

            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                if (asset != null) {
                    AssetPage(
                        asset = asset,
                        apiKey = apiKey,
                        isCurrentPage = isSettledPage && !autoStartPending && !singletonThumbnail && !isCoveredByStack && !showDetailSheet && !showSlideshowDialog && LocalAppActive.current,
                        isSlideshow = isSlideshow || autoStartPending || singletonThumbnail,
                        slideshowConfig = slideshowConfig ?: autoStart.takeIf { autoStartPending || singletonThumbnail },
                        playback = playback.takeIf {
                            it.asset?.id == asset.id || it.outgoingStill?.request?.assetId == asset.id
                        },
                        slideshowProgress = { progress.value },
                        onSlideshowEvent = { request, event -> slideshow.mediaEvent(request, event) },
                        onTap = onTap,
                        sharedTransitionScope = if (isSettledPage) sharedTransitionScope else null,
                        animatedVisibilityScope = if (isSettledPage) animatedVisibilityScope else null,
                        dragTransform = photoDragTransform,
                        isDragging = isSettledPage && dragState.isActive,
                        onZoomStateChanged = { zoomed -> isCurrentPageZoomed = zoomed },
                        bottomChromePadding = bottomChromePadding,
                        normalVideoControlsVisible = isSettledPage && normalVideoChromeVisible,
                        onNormalVideoInteraction = chrome::registerInteraction,
                        onNormalVideoHoldChange = chrome::setHold,
                    )
                } else {
                    val bucket = resolvePageBucket(page, state)
                    val status = state.bucketStatuses[bucket]
                    if (!isCoveredByStack && bucket != null && timelinePagerCanRetry(status)) {
                        Column(Modifier.padding(Dimens.largeSpacing),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(Dimens.mediumSpacing)) {
                            val message = if (autoStart != null) {
                                Res.string.slideshow_window_cache_unavailable
                            } else {
                                Res.string.error_load_timeline
                            }
                            Text(stringResource(message), color = Color.White)
                            Button(onClick = { onRetryBucket(bucket) }) { Text(stringResource(Res.string.retry)) }
                        }
                    } else CircularProgressIndicator(color = Color.White)
                }
            }
        }

        // The nested viewer keeps its composition and owns Back until it closes.
        if (heldAnchor != null && !isCoveredByStack) {
            Column(
                Modifier.align(Alignment.Center).padding(Dimens.largeSpacing),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimens.mediumSpacing)
            ) {
                if (lookupFailed) {
                    Text(stringResource(Res.string.error_load_timeline), color = Color.White)
                    Button(onClick = { lookupFailed = false }) { Text(stringResource(Res.string.retry)) }
                    Button(onClick = { dismissBase(latestCurrentAssetId, latestCurrentBucketKey) }) {
                        Text(stringResource(Res.string.back))
                    }
                } else CircularProgressIndicator(color = Color.White)
            }
            return@Box
        }

        ViewerFadeLayer(slideshowTransition)

        val editedImage = if (!isCoveredByStack && currentAsset?.type == AssetType.IMAGE) {
            environment?.edits?.get(currentAsset.id)?.image
        } else null
        DetailTopBarOverlay(
            showTopBar = topBarVisible,
            refreshImage = if (normalPhoto && !pagerState.isScrollInProgress) editedImage else null,
            onCrop = if (normalPhoto && currentAsset != null && cropTools?.permissions != null && cropSession != null &&
                environment?.loader != null && !pagerState.isScrollInProgress
            ) {
                { cropSession.open(viewer, currentAsset.id, cropTools) }
            } else null,
            animate = !isNormalVideo,
            onMenuExpandedChange = { expanded -> chrome.setHold(ViewerChromeHold.Menu, expanded) },
            modifier = if (isNormalVideo) Modifier.viewerChromeHold(chrome, ViewerChromeHold.TopBar) else Modifier,
            title = displayFileName,
            onBack = { dismissBase(latestCurrentAssetId, latestCurrentBucketKey) },
            onInfo = { showDetailSheet = true },
            onToggleFullscreen = if (fullscreen.isSupported) toggleFullscreen else null,
            isFullscreen = fullscreen.isFullscreen,
            onSlideshow = if (canStartInPlaceSlideshow(totalPages)) {
                { showSlideshowDialog = true }
            } else null,
            onSlideshowInNewWindow = if (launchInWindow != null && slideshowWindowSource != null && currentAsset != null) {
                {
                    pendingWindowLaunch = (if (slideshowWindowSource is SlideshowWindowSource.Timeline)
                        slideshowWindowSource.copy(openingBucket = currentBucketKey ?: slideshowWindowSource.openingBucket)
                        else slideshowWindowSource) to currentAsset.id
                    showSlideshowDialog = true
                }
            } else null,
            stackCount = currentAsset?.stackCount ?: 0,
            stackAvailability = currentAsset?.id
                ?.let(stackController.state::availability)
                ?: StackAvailability.Unknown,
            onStackMenuOpened = currentAsset?.let { asset ->
                { stackController.preflight(asset) }
            },
            onViewStack = currentAsset?.let { asset ->
                {
                    showSlideshowDialog = false
                    showDetailSheet = false
                    stackController.openSession(asset.id)
                }
            },
            onRetryStackCheck = currentAsset?.let { asset ->
                { chrome.registerInteraction(); stackController.retryPreflight(asset.id) }
            }
        )

        if (editedImage != null) {
            CropRefreshStatus(
                editedImage, normalPhoto,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = Dimens.bottomBarHeight)
            )
        }

        if (normalFooterVisible) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .onSizeChanged { bottomChromeHeightPx = it.height }
                    .then(if (isNormalVideo) Modifier.viewerChromeHold(chrome, ViewerChromeHold.Footer) else Modifier)
            ) {
                if (filmstripExpanded) ViewerFilmstrip(
                    totalPages = totalPages, currentPage = pagerState.settledPage,
                    pageKey = { page -> timelineFilmstripPageKey(page, state) },
                    assetForPage = { page -> resolvePageAsset(page, state, assetProvider) },
                    onPageSelected = { page ->
                        chrome.registerInteraction()
                        scope.launch { pagerState.scrollToPage(page) }
                    },
                    onVisiblePagesChanged = { pages ->
                        pages.mapNotNull { resolvePageBucket(it, state) }.distinct()
                            .filter { assetProvider(it) == null }.forEach(onBucketNeeded)
                    },
                )
                ViewerFilmstripControls(totalPages = totalPages, currentPage = pagerState.settledPage,
                    expanded = filmstripExpanded, onExpandedChange = { chrome.registerInteraction(); filmstripExpanded = it })
                DetailBottomHandle(visible = normalFooterVisible, onClick = { showDetailSheet = true }, animate = !isNormalVideo)
            }
        }

        if (isSlideshow && !isCoveredByStack) {
            SlideshowChrome(slideshow, playback, getAssetDetail,
                onInfo = { showDetailSheet = true }, modifier = Modifier.align(Alignment.BottomCenter), fullscreenSession = fullscreenSession)
        }

        if (showDetailSheet && currentAsset != null) {
            AssetDetailSheet(
                assetId = currentAsset.id,
                getAssetDetail = getAssetDetail,
                onPersonClick = onPersonClick?.let { navigate -> { personId, personName ->
                    showDetailSheet = false
                    dismissBase(null, null)
                    navigate(personId, personName)
                } },
                captureDateTime = currentAsset.createdAt,
                onShowInTimeline = showDateInTimeline,
                onDismiss = { showDetailSheet = false }
            )
        }

        if (stackSession != null) {
            CompositionLocalProvider(LocalViewerFullscreenSession provides fullscreenSession) {
                StackSessionOverlay(
                    session = stackSession,
                    apiKey = apiKey,
                    getAssetDetail = getAssetDetail,
                    getAssetStack = getAssetStack,
                    onPersonClick = onPersonClick?.let { navigate -> { personId, personName ->
                        stackController.dismissSession()
                        dismissBase(null, null)
                        navigate(personId, personName)
                    } },
                    onDismiss = stackController::dismissSession,
                    onRetry = stackController::retrySession,
                    windowLaunch = launchInWindow,
                    onShowInTimeline = showDateInTimeline
                )
            }
        }
    }
}

private fun resolvePageAsset(
    pageIndex: Int,
    state: TimelineOverlayState,
    assetProvider: (String) -> List<Asset>?
): Asset? {
    val bucketIndex = state.pageIndex.pageToBucketIndex(pageIndex) ?: return null
    val bucket = state.buckets.getOrNull(bucketIndex) ?: return null
    val bucketStart = state.pageIndex.bucketStartPages.getOrNull(bucketIndex) ?: return null
    val localIndex = pageIndex - bucketStart
    return state.projectedAsset(pageIndex, assetProvider(bucket.timeBucket)?.getOrNull(localIndex))
}

private fun resolvePageBucket(
    pageIndex: Int,
    state: TimelineOverlayState
): String? {
    val bucketIndex = state.pageIndex.pageToBucketIndex(pageIndex) ?: return null
    return state.buckets.getOrNull(bucketIndex)?.timeBucket
}
