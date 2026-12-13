package com.udnahc.immichgallery.ui.screen.timeline

import com.udnahc.immichgallery.domain.model.SlideshowWindowSource
import com.udnahc.immichgallery.ui.component.rememberSlideshowWindowLauncher

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.udnahc.immichgallery.domain.model.ErrorItem
import com.udnahc.immichgallery.domain.model.HeaderItem
import com.udnahc.immichgallery.domain.model.AssetGroupDisplayLabel
import com.udnahc.immichgallery.domain.model.MosaicBandItem
import com.udnahc.immichgallery.domain.model.PhotoItem
import com.udnahc.immichgallery.domain.model.PlaceholderItem
import com.udnahc.immichgallery.domain.model.RowItem
import com.udnahc.immichgallery.domain.model.TimelineDateTarget
import com.udnahc.immichgallery.domain.model.TimelineBucket
import com.udnahc.immichgallery.domain.model.TimelineDisplayIndex
import com.udnahc.immichgallery.domain.model.TimelinePageIndex
import com.udnahc.immichgallery.domain.model.TimelineDisplayItem
import com.udnahc.immichgallery.domain.model.TimelineScrollTarget
import com.udnahc.immichgallery.domain.model.TimelineScrollbarTargetTracker
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.model.bucketIndexForTimelineFraction
import com.udnahc.immichgallery.domain.model.timelineScrollFractionForDisplayIndex
import com.udnahc.immichgallery.domain.model.visibleBucketIndexesForDisplayIndexes
import com.udnahc.immichgallery.ui.component.ErrorBanner
import com.udnahc.immichgallery.ui.component.JustifiedPhotoRow
import com.udnahc.immichgallery.ui.component.LoadingErrorContent
import com.udnahc.immichgallery.ui.component.MosaicPhotoBand
import com.udnahc.immichgallery.ui.component.PhotoOverlayHost
import com.udnahc.immichgallery.ui.component.PlaceholderRow
import com.udnahc.immichgallery.ui.component.ScrollbarOverlay
import com.udnahc.immichgallery.ui.component.SectionHeader
import com.udnahc.immichgallery.ui.component.SuccessBanner
import com.udnahc.immichgallery.ui.component.photoGridDisplayItemContentType
import com.udnahc.immichgallery.ui.component.localizedMonthName
import com.udnahc.immichgallery.ui.model.ConnectionUiMessage
import com.udnahc.immichgallery.ui.model.TimelineUiMessage
import com.udnahc.immichgallery.ui.model.UiMessage
import com.udnahc.immichgallery.ui.model.asText
import com.udnahc.immichgallery.ui.screen.crop.cropEditorSession
import com.udnahc.immichgallery.ui.theme.Dimens
import com.udnahc.immichgallery.ui.util.desktopGridZoom
import com.udnahc.immichgallery.ui.util.ensureReturnSourceVisible
import com.udnahc.immichgallery.ui.util.pinchToZoomRowHeight
import com.udnahc.immichgallery.ui.util.systemBarFadeIn
import com.udnahc.immichgallery.ui.util.systemBarFadeOut
import immichgallery.composeapp.generated.resources.Res
import immichgallery.composeapp.generated.resources.date_group_day
import immichgallery.composeapp.generated.resources.date_group_month
import immichgallery.composeapp.generated.resources.loading_timeline
import immichgallery.composeapp.generated.resources.timeline_empty
import immichgallery.composeapp.generated.resources.timeline_failed_tap_retry
import immichgallery.composeapp.generated.resources.timeline_unverified_months
import immichgallery.composeapp.generated.resources.timeline_unknown_date
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

private data class TimelineScrollObservation(
    val projection: TimelineDisplayIndex,
    val visibleItems: List<TimelineVisibleScrollItem>,
    // Part of identity so a count-only remeasure still re-emits and retries a pending restore.
    val totalItemsCount: Int,
    val isScrollInProgress: Boolean
)

private data class TimelinePendingRestore(
    val projection: TimelineDisplayIndex,
    val gridKey: String?,
    val scrollOffset: Int,
    // A pre-measure requestScrollToItem was issued for this projection.
    val requested: Boolean = false
)

// Written by the composition-applied restore request, then verified, retried, superseded, or cleared
// by the post-layout observer.
private class TimelineRestoreRequests {
    var pending: TimelinePendingRestore? = null
    var lastPreparedProjection: TimelineDisplayIndex? = null
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun TimelineScreen(
    onPersonClick: (personId: String, personName: String) -> Unit = { _, _ -> },
    onRefreshCallback: ((() -> Unit)?) -> Unit = {},
    onSyncingState: (Boolean) -> Unit = {},
    onColdSyncBlockingState: (Boolean) -> Unit = {},
    onMosaicPrepareCallback: ((suspend (ViewConfig) -> Result<Unit>)?) -> Unit = {},
    onOverlayActiveChange: (Boolean) -> Unit = {},
    onDateNavigationActions: (TimelineDateNavigationActions?) -> Unit = {},
    viewModel: TimelineViewModel = koinViewModel(),
    onShowInTimeline: ((LocalDate) -> Unit)? = null
) {
    val windowLaunch = rememberSlideshowWindowLauncher(viewModel)
    val state by viewModel.state.collectAsState()
    val isBuilding by viewModel.isBuilding.collectAsState()
    val buildError by viewModel.buildError.collectAsState()
    val verificationFailed by viewModel.verificationFailed.collectAsState()
    val skeletonStatus by remember(viewModel) {
        viewModel.timelineSkeleton.map { it.status }.distinctUntilChanged()
    }.collectAsState(initial = viewModel.timelineSkeleton.value.status)
    val listState = rememberLazyListState()
    val dismissScope = rememberCoroutineScope()
    val refresh = remember(viewModel) { viewModel::refreshAll }

    DisposableEffect(viewModel, onRefreshCallback, onSyncingState, onColdSyncBlockingState, onMosaicPrepareCallback) {
        onRefreshCallback(refresh)
        onMosaicPrepareCallback(viewModel::prepareMosaicViewConfig)
        val reportState = dismissScope.launch(start = CoroutineStart.UNDISPATCHED) {
            combine(viewModel.state, viewModel.isBuilding) { timeline, blocking ->
                (timeline.isSyncing || blocking) to blocking
            }.distinctUntilChanged().collect { (syncing, blocking) ->
                onSyncingState(syncing)
                onColdSyncBlockingState(blocking)
            }
        }
        onDispose {
            reportState.cancel()
            onRefreshCallback(null)
            onSyncingState(false)
            onColdSyncBlockingState(false)
            onMosaicPrepareCallback(null)
        }
    }

    // Scroll back to last viewed asset (or its bucket placeholder) on return from detail.
    // Only snap fully off-screen return targets to the top. Partially visible
    // rows keep their current position so the shared-element source does not
    // jump when the row is already composed.
    val overlayReturnTarget = viewModel.overlayReturnTarget
    LaunchedEffect(viewModel, overlayReturnTarget) {
        val displayIndex = viewModel.getDisplayItemIndexForReturn(
            overlayReturnTarget?.assetId,
            overlayReturnTarget?.bucketTimeBucket
        ) ?: return@LaunchedEffect
        listState.ensureReturnSourceVisible(displayIndex)
    }

    // First-launch building screen (bypasses debounced state pipeline)
    if (isBuilding && !state.hasVerifiedCatalog) {
        TimelineColdSyncLoading(
            loadingText = stringResource(Res.string.loading_timeline),
            mosaicColumnCount = state.viewConfig.mosaicColumnCount,
            onTimelineLayoutMetricsChanged = viewModel::setTimelineLayoutMetrics
        )
        return
    }
    val connectionError = buildError as? ConnectionUiMessage
    if (verificationFailed && state.displayItems.isEmpty()) {
        LoadingErrorContent(
            isLoading = false,
            error = TimelineUiMessage.CacheLoadFailed.asText(),
            onRetry = viewModel::retryVerification
        ) {}
        return
    }
    val coldError = connectionError ?: buildError?.takeIf { it == TimelineUiMessage.CacheLoadFailed }
    if (coldError != null && !state.hasVerifiedCatalog) {
        LoadingErrorContent(
            isLoading = false,
            error = coldError.asText(),
            onRetry = refresh
        ) {}
        return
    }
    val cachedMosaic = state.viewConfig.mosaicEnabled && state.viewConfig.cacheMosaicResults
    val mosaicLayoutFailed = state.hasVerifiedCatalog && cachedMosaic &&
        skeletonStatus == TimelineSkeletonLoadStatus.Failed && state.pageIndex.totalPages > 0
    val gridLayoutFailed = mosaicLayoutFailed &&
        state.displayItems.none { it is RowItem || it is MosaicBandItem || it is PhotoItem }

    val coldBanner = when {
        connectionError != null && state.hasVerifiedCatalog -> connectionError
        state.bannerError is ConnectionUiMessage -> null
        buildError == TimelineUiMessage.CacheLoadFailed -> buildError
        else -> null
    }

    // Once mounted, the pager owns transfers and deletions. Crop still needs the
    // host to locate its base photo while the pager is covered.
    val openingKey = timelineOverlayInitialIndexKey(state) to verificationFailed
    var mountedKey by remember(viewModel) {
        mutableStateOf<Pair<TimelineOverlayInitialIndexKey, Boolean>?>(null)
    }
    val resolveInHost = cropEditorSession()?.editor != null || state.pageIndex.totalPages == 0
    PhotoOverlayHost(
        initialIndexKey = if (resolveInHost) openingKey else mountedKey ?: openingKey,
        onOverlayActiveChange = onOverlayActiveChange,
        resolveInitialIndex = { assetId -> viewModel.getGlobalPhotoIndex(assetId) },
        resolveInitialIndexState = { assetId ->
            timelineOverlayInitialIndexResolution(
                index = viewModel.getGlobalPhotoIndex(assetId),
                sourcePending = viewModel.verificationFailed.value || timelineOverlaySourcePending(
                    isSourceReady = state.isSourceReady,
                    isLoading = state.isLoading,
                    hasBuckets = state.hasPendingMonths || state.buckets.any { it.count > 0 },
                    totalPages = state.pageIndex.totalPages
                )
            )
        },
        content = grid@{ showOverlay, transitionAssetId, hiddenAssetId, onPhotoClick ->
            SideEffect {
                if (!showOverlay) mountedKey = null
                else if (mountedKey == null || resolveInHost) mountedKey = openingKey
            }
            // A grid-only cache failure must never tear down an open viewer or editor.
            if (gridLayoutFailed && !showOverlay) {
                LoadingErrorContent(
                    isLoading = false,
                    error = TimelineUiMessage.MosaicLayoutFailed.asText(),
                    onRetry = viewModel::retryMosaicLayout
                ) {}
                return@grid
            }
            // Grid is no longer wrapped in its own AnimatedVisibility — it stays
            // composed behind the overlay so drag-to-dismiss reveals it.
            // Per-cell AVs in ThumbnailCell drive the shared-element animation.
            TimelineContent(
                state = if (coldBanner == null) state else state.copy(bannerError = coldBanner),
                preparingMosaic = cachedMosaic && skeletonStatus == TimelineSkeletonLoadStatus.Loading,
                listState = listState,
                showOverlay = showOverlay,
                transitionAssetId = transitionAssetId,
                hiddenAssetId = hiddenAssetId,
                onVisibleBucketsChanged = viewModel::onVisibleBucketsChanged,
                onViewportBucketTargeted = viewModel::onViewportBucketTargeted,
                onScrollInProgressChanged = viewModel::onScrollInProgressChanged,
                onScrollbarDragInProgressChanged = viewModel::onScrollbarDragInProgressChanged,
                scrollTargetForFraction = viewModel::scrollTargetForFraction,
                onTargetRowHeightChanged = viewModel::setTargetRowHeight,
                onTimelineLayoutMetricsChanged = viewModel::setTimelineLayoutMetrics,
                onDateNavigationActions = onDateNavigationActions,
                resolveDateTarget = viewModel::resolveDateTarget,
                datePickerYearRange = viewModel::datePickerYearRange,
                onRetryBucket = viewModel::retryBucket,
                onRetryCache = when {
                    verificationFailed -> viewModel::retryVerification
                    mosaicLayoutFailed -> viewModel::retryMosaicLayout
                    else -> null
                },
                onPhotoClick = onPhotoClick,
                onRetry = refresh,
                onDismissBannerError = {
                    if (coldBanner != null) viewModel.dismissColdFailure(coldBanner)
                    else state.bannerError?.let(viewModel::dismissBannerError)
                },
                onDismissBannerSuccess = viewModel::dismissBannerSuccess,
                sharedTransitionScope = this,
            )
        },
        overlay = { initialIndex, onDismissHost, onCurrentAssetChanged, onStlTransitionActiveChanged, sharedTransitionScope ->
            TimelinePhotoOverlay(
                windowLaunch = windowLaunch,
                slideshowWindowSource = timelineSlideshowWindowSource(
                    state.pageIndex, state.buckets, initialIndex
                ),
                timelineState = viewModel.overlayState,
                initialIndex = initialIndex,
                apiKey = viewModel.apiKey,
                getAssetFileName = viewModel::getAssetFileName,
                getAssetDetail = viewModel::getAssetDetail,
                getAssetStack = viewModel::getAssetStack,
                assetProvider = viewModel::assetsForRender,
                resolveVerifiedPage = viewModel::verifiedPhotoIndex,
                onBucketNeeded = viewModel::loadBucketAssets,
                onRetryBucket = viewModel::retryBucket,
                onPersonClick = onPersonClick,
                onDismiss = { currentAssetId, currentBucket ->
                    dismissScope.launch {
                        val returnTarget = viewModel.rememberOverlayReturnTarget(
                            currentAssetId,
                            currentBucket
                        )
                        viewModel.getDisplayItemIndexForReturn(
                            returnTarget?.assetId,
                            returnTarget?.bucketTimeBucket
                        )
                            ?.let { listState.ensureReturnSourceVisible(it) }
                        onDismissHost(currentAssetId)
                    }
                },
                onShowInTimeline = onShowInTimeline?.let { showDate ->
                    { date, currentAssetId, currentBucket ->
                        dismissScope.launch {
                            val target = viewModel.rememberOverlayReturnTarget(currentAssetId, currentBucket)
                            viewModel.getDisplayItemIndexForReturn(target?.assetId, target?.bucketTimeBucket)
                                ?.let { listState.ensureReturnSourceVisible(it) }
                            onDismissHost.dismiss(currentAssetId) { showDate(date) }
                        }
                    }
                },
                onCurrentAssetChanged = onCurrentAssetChanged,
                onStlTransitionActiveChanged = onStlTransitionActiveChanged,
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = this,
            )
        }
    )
}

@Composable
private fun TimelineColdSyncLoading(
    loadingText: String,
    mosaicColumnCount: Int,
    onTimelineLayoutMetricsChanged: (Float, Float, Int) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val timelineMosaicColumnCount = mosaicColumnCount
        LaunchedEffect(maxWidth, maxHeight, timelineMosaicColumnCount, onTimelineLayoutMetricsChanged) {
            onTimelineLayoutMetricsChanged(
                maxWidth.value,
                maxHeight.value,
                timelineMosaicColumnCount
            )
        }

        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(Dimens.largeSpacing))
                Text(
                    text = loadingText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun TimelineContent(
    state: TimelineState,
    listState: LazyListState = rememberLazyListState(),
    showOverlay: Boolean = false,
    transitionAssetId: String? = null,
    hiddenAssetId: String? = null,
    onVisibleBucketsChanged: (List<Int>, TimelineBucketTargetReason) -> Unit,
    onViewportBucketTargeted: (Int, TimelineBucketTargetReason) -> Unit,
    onScrollInProgressChanged: (Boolean) -> Unit = {},
    onScrollbarDragInProgressChanged: (Boolean) -> Unit = {},
    scrollTargetForFraction: (Float) -> TimelineScrollTarget?,
    onTargetRowHeightChanged: (Float) -> Unit = {},
    onTimelineLayoutMetricsChanged: (Float, Float, Int) -> Unit = { _, _, _ -> },
    onRetryBucket: (String) -> Unit,
    onPhotoClick: (assetId: String) -> Unit,
    onRetry: () -> Unit,
    onDismissBannerError: () -> Unit = {},
    onDismissBannerSuccess: () -> Unit = {},
    sharedTransitionScope: SharedTransitionScope? = null,
    onDateNavigationActions: (TimelineDateNavigationActions?) -> Unit = {},
    resolveDateTarget: suspend (LocalDate) -> Result<TimelineDateTarget?> = { Result.success(null) },
    datePickerYearRange: (LocalDate) -> IntRange = { 1900..2100 },
    onRetryCache: (() -> Unit)? = null,
    preparingMosaic: Boolean = false,
) {
    val displayItems = state.displayItems
    val targetRowHeight = state.targetRowHeight
    val latestDisplayIndex by rememberUpdatedState(state.displayIndex)
    val latestPageIndex by rememberUpdatedState(state.pageIndex)
    val scrollAnchorReconciler = remember { TimelineScrollAnchorReconciler() }
    val cancelDateNavigation = TimelineDateNavigation(
        state = state,
        listState = listState,
        scrollAnchorReconciler = scrollAnchorReconciler,
        onActionsChanged = onDateNavigationActions,
        resolveTarget = resolveDateTarget,
        yearRange = datePickerYearRange,
        onBucketTargeted = onViewportBucketTargeted
    )
    LaunchedEffect(showOverlay) {
        if (showOverlay) cancelDateNavigation()
    }
    val latestCancelDateNavigation by rememberUpdatedState(cancelDateNavigation)
    val localizedBucketLabels = rememberLocalizedBucketLabels(state.bucketDisplayLabels)
    val labelProvider = remember(state.pageIndex, localizedBucketLabels) {
        { fraction: Float ->
            bucketIndexForTimelineFraction(state.pageIndex, fraction)
                ?.let(localizedBucketLabels::getOrNull)
        }
    }

    LoadingErrorContent(
        isLoading = state.isLoading && displayItems.isEmpty() && !state.hasPendingMonths,
        error = if (displayItems.isEmpty()) state.error else null,
        onRetry = onRetry
    ) {
        key(state.groupSize) {
            TimelineScrollEffects(
                listState = listState,
                displayIndex = state.displayIndex,
                scrollAnchorReconciler = scrollAnchorReconciler,
                onVisibleBucketsChanged = onVisibleBucketsChanged,
                onScrollInProgressChanged = onScrollInProgressChanged
            )

            val statusBarPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val navBarPadding =
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

            BoxWithConstraints(
                modifier = Modifier.fillMaxSize()
            ) {
                val fullGridHeight = maxHeight.value.coerceAtLeast(0f)
                // Report available width to ViewModel for row packing
                val timelineMosaicColumnCount = state.viewConfig.mosaicColumnCount
                LaunchedEffect(maxWidth, fullGridHeight, timelineMosaicColumnCount, onTimelineLayoutMetricsChanged) {
                    onTimelineLayoutMetricsChanged(
                        maxWidth.value,
                        fullGridHeight,
                        timelineMosaicColumnCount
                    )
                }

                val gridModifier = Modifier.fillMaxSize().pointerInput(Unit) {
                    // Observe user input without consuming it. Layout-driven
                    // scroll restoration must not cancel a pending date jump.
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type == PointerEventType.Press || event.type == PointerEventType.Scroll) {
                                latestCancelDateNavigation()
                            }
                        }
                    }
                }.let { base ->
                    if (state.viewConfig.mosaicEnabled) {
                        base
                    } else {
                        base
                            .pinchToZoomRowHeight(
                                targetRowHeight,
                                state.rowHeightBounds,
                                onTargetRowHeightChanged
                            )
                            .desktopGridZoom(
                                targetRowHeight,
                                state.rowHeightBounds,
                                onTargetRowHeightChanged
                            )
                    }
                }

                Box(
                    modifier = gridModifier
                ) {
                    val scrollbarTargetTracker = remember { TimelineScrollbarTargetTracker() }
                    // Route parameter callbacks through rememberUpdatedState so the
                    // remembered scrollbar lambdas below stay identity-stable across
                    // recompositions while still calling the freshest callback. This
                    // stops ScrollbarOverlay from recomposing on every parent
                    // recomposition (which fires often during the warmup wave when
                    // _bucketData / _mosaicStates produce combine emissions).
                    val latestScrollTargetForFraction by rememberUpdatedState(
                        scrollTargetForFraction
                    )
                    val latestOnViewportBucketTargeted by rememberUpdatedState(
                        onViewportBucketTargeted
                    )
                    val latestOnScrollbarDragInProgressChanged by rememberUpdatedState(
                        onScrollbarDragInProgressChanged
                    )
                    DisposableEffect(scrollbarTargetTracker) {
                        // Activity recreation can remove the thumb before its drag-stop callback.
                        onDispose { latestOnScrollbarDragInProgressChanged(false) }
                    }
                    val scrollToFractionTarget = remember<(Float, Boolean) -> Unit> {
                        { fraction, commit ->
                            latestCancelDateNavigation()
                            val target = latestScrollTargetForFraction(fraction)
                            if (target != null) {
                                scrollAnchorReconciler.requestBucketAnchor(
                                    projection = latestDisplayIndex,
                                    bucketIndex = target.bucketIndex,
                                    itemKey = latestDisplayIndex.displayIndexesByBucket[target.bucketIndex]
                                        ?.firstOrNull()
                                        ?.let(latestDisplayIndex.gridKeyByDisplayIndex::getOrNull)
                                )
                                listState.requestScrollToItem(target.displayIndex)
                                if (commit) {
                                    if (scrollbarTargetTracker.shouldNotifyDragStop(target.bucketIndex)) {
                                        latestOnViewportBucketTargeted(
                                            target.bucketIndex,
                                            TimelineBucketTargetReason.ScrollbarStop
                                        )
                                    }
                                } else if (scrollbarTargetTracker.shouldNotifyDragTarget(target.bucketIndex)) {
                                    latestOnViewportBucketTargeted(
                                        target.bucketIndex,
                                        TimelineBucketTargetReason.ScrollbarDrag
                                    )
                                }
                            }
                        }
                    }
                    val scrollFractionProvider = remember<() -> Float> {
                        {
                            val info = listState.layoutInfo
                            val firstVisibleIndex = info.visibleItemsInfo.firstOrNull()?.index
                            if (firstVisibleIndex == null) {
                                0f
                            } else {
                                // The semantic page-based fraction returns null on
                                // transient warmup state mismatches (LazyColumn's
                                // firstVisibleItemIndex has advanced past the
                                // currently-published TimelineDisplayIndex). Falling
                                // back to 0f made the spring-animated scrollbar
                                // handle warp to the top and back. Use the
                                // LazyColumn-native pixel fraction as a
                                // close-enough approximation in that window — it's
                                // always defined, continuous, and independent of
                                // the lagging snapshot.
                                timelineScrollFractionForDisplayIndex(
                                    pageIndex = latestPageIndex,
                                    timelineDisplayIndex = latestDisplayIndex,
                                    displayIndex = firstVisibleIndex
                                ) ?: nativeListScrollFraction(info)
                            }
                        }
                    }
                    val onScrollToFractionCallback = remember<(Float) -> Unit> {
                        { fraction -> scrollToFractionTarget(fraction, false) }
                    }
                    val onDragStartedCallback = remember<() -> Unit> {
                        {
                            latestOnScrollbarDragInProgressChanged(true)
                            scrollbarTargetTracker.onDragStarted()
                        }
                    }
                    val onDragStoppedCallback = remember<(Float) -> Unit> {
                        { fraction ->
                            scrollToFractionTarget(fraction, true)
                            latestOnScrollbarDragInProgressChanged(false)
                        }
                    }

                    ScrollbarOverlay(
                        listState = listState,
                        topPadding = statusBarPadding + Dimens.topBarHeight + Dimens.sectionHeaderHeight,
                        bottomPadding = Dimens.bottomBarHeight + navBarPadding,
                        scrollFractionProvider = scrollFractionProvider,
                        onScrollToFraction = onScrollToFractionCallback,
                        onDragStarted = onDragStartedCallback,
                        onDragStopped = onDragStoppedCallback,
                        labelProvider = labelProvider,
                        yearMarkers = state.yearMarkers
                    ) {
                        TimelineLazyList(
                            state = listState,
                            displayItems = displayItems,
                            sectionLabelsByKey = state.sectionLabelsByKey,
                            statusBarPadding = statusBarPadding,
                            navBarPadding = navBarPadding,
                            transitionAssetId = transitionAssetId,
                            hiddenAssetId = hiddenAssetId,
                            onPhotoClick = onPhotoClick,
                            onRetryBucket = onRetryBucket,
                            sharedTransitionScope = sharedTransitionScope
                        )
                    }

                    if (!showOverlay && (onRetryCache != null || state.hasPendingMonths)) {
                        Surface(
                            modifier = Modifier.align(Alignment.BottomCenter).padding(
                                bottom = Dimens.bottomBarHeight + navBarPadding + Dimens.largeSpacing
                            ),
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainer
                        ) {
                            if (onRetryCache != null) {
                                ErrorCell(onRetryCache)
                            } else {
                                Text(
                                    text = stringResource(Res.string.timeline_unverified_months),
                                    modifier = Modifier.padding(Dimens.largeSpacing),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    } else if (!showOverlay && state.hasVerifiedCatalog && !state.isLoading &&
                        state.pageIndex.totalPages == 0
                    ) {
                        Text(
                            text = stringResource(Res.string.timeline_empty),
                            modifier = Modifier.align(Alignment.Center),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                    TimelineOverlayChrome(
                        showOverlay = showOverlay,
                        listState = listState,
                        displayIndex = state.displayIndex,
                        sectionLabelsByKey = state.sectionLabelsByKey,
                        statusBarPadding = statusBarPadding,
                        bannerError = state.bannerError,
                        bannerSuccess = state.bannerSuccess,
                        lastSyncedAt = state.lastSyncedAt,
                        onDismissBannerError = onDismissBannerError,
                        onDismissBannerSuccess = onDismissBannerSuccess,
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                    if (preparingMosaic && !showOverlay && displayItems.isNotEmpty()) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().padding(top = statusBarPadding + Dimens.topBarHeight)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun TimelineScrollEffects(
    listState: LazyListState,
    displayIndex: TimelineDisplayIndex,
    scrollAnchorReconciler: TimelineScrollAnchorReconciler,
    onVisibleBucketsChanged: (List<Int>, TimelineBucketTargetReason) -> Unit,
    onScrollInProgressChanged: (Boolean) -> Unit
) {
    val latestDisplayIndex by rememberUpdatedState(displayIndex)
    val latestOnVisibleBucketsChanged by rememberUpdatedState(onVisibleBucketsChanged)
    val latestOnScrollInProgressChanged by rememberUpdatedState(onScrollInProgressChanged)
    val density = LocalDensity.current
    val latestDensity by rememberUpdatedState(density)
    fun anchorMetrics(): TimelineAnchorMetrics {
        val currentDensity = latestDensity
        val layoutInfo = listState.layoutInfo
        return TimelineAnchorMetrics(
            heightPx = { heightDp -> with(currentDensity) { heightDp.dp.roundToPx() } },
            spacingPx = with(currentDensity) { Dimens.gridSpacing.roundToPx() },
            viewportPx = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
        )
    }
    // Retained across observations until a coherent layout lets it apply, or newer navigation replaces it.
    val restoreRequests = remember(listState, scrollAnchorReconciler) { TimelineRestoreRequests() }

    // Runs once composition has installed this projection's items and before their next measure. The
    // request makes that measure use the restored index instead of LazyColumn's nearest-key lookup,
    // which falls back to the stale numeric index and shows the wrong month for a frame.
    SideEffect {
        if (displayIndex === restoreRequests.lastPreparedProjection) return@SideEffect
        restoreRequests.lastPreparedProjection = displayIndex
        // An active scroll keeps priority; the post-layout observer restores once it settles.
        if (listState.isScrollInProgress) return@SideEffect
        scrollAnchorReconciler.observe(
            projection = displayIndex,
            visibleItems = listState.layoutInfo.toVisibleScrollItems(),
            isScrollInProgress = false,
            metrics = anchorMetrics()
        )?.let { restore ->
            val targetIndex = restore.displayIndex
            val gridKey = targetIndex?.let(displayIndex.gridKeyByDisplayIndex::getOrNull)
            if (targetIndex != null && gridKey != null) {
                listState.requestScrollToItem(targetIndex, restore.scrollOffset)
            }
            restoreRequests.pending = TimelinePendingRestore(
                projection = displayIndex,
                gridKey = gridKey,
                scrollOffset = restore.scrollOffset,
                requested = gridKey != null
            )
        }
    }

    LaunchedEffect(listState, scrollAnchorReconciler) {
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            TimelineScrollObservation(
                projection = latestDisplayIndex,
                visibleItems = layoutInfo.toVisibleScrollItems(),
                totalItemsCount = layoutInfo.totalItemsCount,
                isScrollInProgress = listState.isScrollInProgress
            )
        }
            .distinctUntilChanged()
            .collect { observation ->
                scrollAnchorReconciler.observe(
                    projection = observation.projection,
                    visibleItems = observation.visibleItems,
                    isScrollInProgress = observation.isScrollInProgress,
                    metrics = anchorMetrics()
                )?.let { restore ->
                    // Identity travels with the restore; a newer projection's restore replaces older work.
                    restoreRequests.pending = TimelinePendingRestore(
                        projection = observation.projection,
                        gridKey = restore.displayIndex
                            ?.let(observation.projection.gridKeyByDisplayIndex::getOrNull),
                        scrollOffset = restore.scrollOffset
                    )
                }
                val pending = restoreRequests.pending ?: return@collect
                // Scrollbar/date navigation or a newer restore took over.
                if (!scrollAnchorReconciler.isRestoring(pending.projection)) {
                    restoreRequests.pending = null
                    return@collect
                }
                if (latestDisplayIndex != pending.projection || listState.isScrollInProgress) return@collect
                val targetKey = pending.gridKey
                if (targetKey == null) {
                    restoreRequests.pending = null
                    scrollAnchorReconciler.commitRestore(
                        projection = pending.projection,
                        visibleItems = listState.layoutInfo.toVisibleScrollItems(),
                        metrics = anchorMetrics()
                    )
                    return@collect
                }
                // Applying a numeric index against an older lazy item provider shows the wrong photos;
                // retry on a later observation once the measured layout matches this projection.
                if (!listState.layoutInfo.isCoherentWith(pending.projection)) return@collect
                val targetIndex = latestDisplayIndex.displayIndexByGridKey[targetKey] ?: return@collect
                // On a coherent layout the first visible index identifies the target key, so an applied
                // pre-measure request is accepted with its normalized/clamped offset.
                val requestApplied = pending.requested && listState.firstVisibleItemIndex == targetIndex
                val inPlace = requestApplied || listState.layoutInfo.visibleItemsInfo
                    .firstOrNull { item -> item.key == targetKey }
                    ?.let { item -> -item.offset == pending.scrollOffset } == true
                if (!inPlace) {
                    listState.scrollToItem(targetIndex, pending.scrollOffset)
                    // A completed scroll on an unchanged, coherent projection is accepted even when
                    // LazyColumn clamped or normalized the requested offset.
                    if (latestDisplayIndex != pending.projection ||
                        !scrollAnchorReconciler.isRestoring(pending.projection) ||
                        !listState.layoutInfo.isCoherentWith(pending.projection)
                    ) {
                        return@collect
                    }
                }
                restoreRequests.pending = null
                scrollAnchorReconciler.commitRestore(
                    projection = pending.projection,
                    visibleItems = listState.layoutInfo.toVisibleScrollItems(),
                    metrics = anchorMetrics()
                )
            }
    }
    LaunchedEffect(listState) {
        snapshotFlow {
            val projection = latestDisplayIndex
            val layoutInfo = listState.layoutInfo
            // Incoherent layouts publish no buckets so stale bands cannot start loads, while scroll
            // activity still reports so deferred work is released.
            listState.isScrollInProgress to layoutInfo.takeIf { it.isCoherentWith(projection) }?.let { info ->
                visibleBucketIndexesForDisplayIndexes(
                    displayIndex = projection,
                    visibleItemIndexes = info.visibleItemsInfo.map { it.index }
                )
            }
        }
            .distinctUntilChanged()
            .collectLatest { (isScrollInProgress, buckets) ->
                if (isScrollInProgress) {
                    latestOnScrollInProgressChanged(true)
                    buckets?.let {
                        latestOnVisibleBucketsChanged(it, TimelineBucketTargetReason.VisibleScroll)
                    }
                } else {
                    buckets?.let {
                        latestOnVisibleBucketsChanged(it, TimelineBucketTargetReason.ScrollSettled)
                    }
                    latestOnScrollInProgressChanged(false)
                }
            }
    }
}

private fun LazyListLayoutInfo.toVisibleScrollItems(): List<TimelineVisibleScrollItem> =
    visibleItemsInfo.map { item ->
        TimelineVisibleScrollItem(
            displayIndex = item.index,
            itemOffset = item.offset,
            key = item.key as? String
        )
    }

// The measured layout belongs to a projection only when its item count matches and every measured
// key sits at that key's projected index.
private fun LazyListLayoutInfo.isCoherentWith(projection: TimelineDisplayIndex): Boolean =
    totalItemsCount == projection.gridKeyByDisplayIndex.size &&
        visibleItemsInfo.all { item ->
            (item.key as? String)?.let(projection.displayIndexByGridKey::get) == item.index
        }

internal fun timelineSlideshowWindowSource(
    pageIndex: TimelinePageIndex,
    buckets: List<TimelineBucket>,
    initialIndex: Int
): SlideshowWindowSource.Timeline? {
    val bucketIndex = pageIndex.pageToBucketIndex(initialIndex) ?: return null
    val bucket = buckets.getOrNull(bucketIndex) ?: return null
    return SlideshowWindowSource.Timeline(buckets.toList(), bucket.timeBucket)
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun TimelineLazyList(
    state: LazyListState,
    displayItems: List<TimelineDisplayItem>,
    sectionLabelsByKey: Map<String, AssetGroupDisplayLabel>,
    statusBarPadding: Dp,
    navBarPadding: Dp,
    transitionAssetId: String?,
    hiddenAssetId: String?,
    onPhotoClick: (String) -> Unit,
    onRetryBucket: (String) -> Unit,
    sharedTransitionScope: SharedTransitionScope?
) {
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(Dimens.gridSpacing),
        contentPadding = remember(statusBarPadding, navBarPadding) {
            PaddingValues(
                top = statusBarPadding + Dimens.topBarHeight,
                bottom = Dimens.bottomBarHeight + navBarPadding
            )
        }
    ) {
        items(
            items = displayItems,
            key = { item -> item.gridKey },
            contentType = ::photoGridDisplayItemContentType
        ) { item ->
            TimelineDisplayItemRenderer(
                item = item,
                headerLabel = if (item is HeaderItem) sectionLabelsByKey[item.sectionLabel] else null,
                transitionAssetId = transitionAssetId,
                hiddenAssetId = hiddenAssetId,
                onPhotoClick = onPhotoClick,
                onRetryBucket = onRetryBucket,
                sharedTransitionScope = sharedTransitionScope
            )
        }
    }
}

@Composable
private fun TimelineOverlayChrome(
    showOverlay: Boolean,
    listState: LazyListState,
    displayIndex: TimelineDisplayIndex,
    sectionLabelsByKey: Map<String, AssetGroupDisplayLabel>,
    statusBarPadding: Dp,
    bannerError: UiMessage?,
    bannerSuccess: ConnectionUiMessage?,
    lastSyncedAt: Long?,
    onDismissBannerError: () -> Unit,
    onDismissBannerSuccess: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = !showOverlay,
        enter = systemBarFadeIn,
        exit = systemBarFadeOut,
    ) {
        StickyHeaderOverlay(
            listState = listState,
            displayIndex = displayIndex,
            sectionLabelsByKey = sectionLabelsByKey,
            statusBarPadding = statusBarPadding
        )
    }

    AnimatedVisibility(
        visible = !showOverlay,
        enter = systemBarFadeIn,
        exit = systemBarFadeOut,
        modifier = modifier,
    ) {
        val bannerModifier = Modifier
            .statusBarsPadding()
            .padding(top = Dimens.topBarHeight + Dimens.sectionHeaderHeight)
        if (bannerError != null) {
            ErrorBanner(
                message = bannerError.asText(),
                lastSyncedAt = lastSyncedAt,
                onDismiss = onDismissBannerError,
                modifier = bannerModifier
            )
        } else if (bannerSuccess != null) {
            SuccessBanner(
                message = bannerSuccess.asText(),
                onDismiss = onDismissBannerSuccess,
                modifier = bannerModifier
            )
        }
    }
}

private fun nativeListScrollFraction(info: LazyListLayoutInfo): Float {
    val total = info.totalItemsCount
    if (total == 0) return 0f
    val first = info.visibleItemsInfo.firstOrNull() ?: return 0f
    val itemFraction = first.index.toFloat() / total
    val pixelFraction = if (first.size > 0) {
        -first.offset.toFloat() / first.size / total
    } else 0f
    return (itemFraction + pixelFraction).coerceIn(0f, 1f)
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun TimelineDisplayItemRenderer(
    item: TimelineDisplayItem,
    headerLabel: AssetGroupDisplayLabel?,
    transitionAssetId: String?,
    hiddenAssetId: String?,
    onPhotoClick: (String) -> Unit,
    onRetryBucket: (String) -> Unit,
    sharedTransitionScope: SharedTransitionScope?
) {
    when (item) {
        is HeaderItem -> SectionHeader(
            label = timelineSectionLabelText(headerLabel ?: item.assetGroupDisplayLabel, item.label)
        )
        is RowItem -> JustifiedPhotoRow(
            row = item,
            spacing = Dimens.gridSpacing,
            onPhotoClick = onPhotoClick,
            sharedTransitionScope = sharedTransitionScope,
            transitionAssetId = transitionAssetId,
            hiddenAssetId = hiddenAssetId,
        )

        is MosaicBandItem -> MosaicPhotoBand(
            band = item,
            onPhotoClick = onPhotoClick,
            sharedTransitionScope = sharedTransitionScope,
            transitionAssetId = transitionAssetId,
            hiddenAssetId = hiddenAssetId,
        )

        is PlaceholderItem -> PlaceholderRow(estimatedHeight = item.estimatedHeight)
        is ErrorItem -> ErrorCell(onRetry = { onRetryBucket(item.timeBucket) })
        is PhotoItem -> Unit
    }
}

@Composable
private fun ErrorCell(onRetry: () -> Unit) {
    val failedText = stringResource(Res.string.timeline_failed_tap_retry)
    Box(
        Modifier
            .fillMaxWidth()
            .height(Dimens.sectionHeaderHeight)
            .clickable(onClick = onRetry),
        contentAlignment = Alignment.Center
    ) {
        Text(
            failedText,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun StickyHeaderOverlay(
    listState: LazyListState,
    displayIndex: TimelineDisplayIndex,
    sectionLabelsByKey: Map<String, AssetGroupDisplayLabel>,
    statusBarPadding: Dp
) {
    val latestDisplayIndex by rememberUpdatedState(displayIndex)
    var retainedLabel by remember { mutableStateOf<AssetGroupDisplayLabel?>(null) }
    val label by remember(listState, sectionLabelsByKey) {
        derivedStateOf {
            latestDisplayIndex.sectionLabelByDisplayIndex
                .getOrNull(listState.firstVisibleItemIndex)
                ?.let(sectionLabelsByKey::get)
        }
    }
    LaunchedEffect(label) {
        if (label != null) {
            retainedLabel = label
        }
    }

    val currentLabel = label ?: retainedLabel
    if (currentLabel != null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.8f))
                .statusBarsPadding()
                .padding(top = Dimens.topBarHeight)
                .height(Dimens.sectionHeaderHeight)
                .padding(horizontal = Dimens.sectionHeaderPadding),
            contentAlignment = Alignment.CenterStart
        ) {
            Text(
                text = timelineSectionLabelText(currentLabel, ""),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
        }
    }
}

@Composable
private fun rememberLocalizedBucketLabels(labels: List<AssetGroupDisplayLabel>): List<String> {
    val months = List(12) { localizedMonthName(it + 1) }
    val monthFormat = stringResource(Res.string.date_group_month)
    val dayFormat = stringResource(Res.string.date_group_day)
    val unknown = stringResource(Res.string.timeline_unknown_date)
    return remember(labels, months, monthFormat, dayFormat, unknown) {
        labels.map { label ->
            when (label) {
                is AssetGroupDisplayLabel.Month -> monthFormat
                    .replace("%1\$s", months.getOrElse(label.monthNumber - 1) { months.last() })
                    .replace("%2\$d", label.year.toString())
                is AssetGroupDisplayLabel.Day -> dayFormat
                    .replace("%1\$d", label.date.day.toString())
                    .replace("%2\$s", months[label.date.month.ordinal])
                    .replace("%3\$d", label.date.year.toString())
                AssetGroupDisplayLabel.UnknownDate -> unknown
            }
        }
    }
}

@Composable
private fun timelineSectionLabelText(
    label: AssetGroupDisplayLabel?,
    fallback: String
): String = when (label) {
    is AssetGroupDisplayLabel.Month -> stringResource(
        Res.string.date_group_month,
        localizedMonthName(label.monthNumber),
        label.year
    )

    is AssetGroupDisplayLabel.Day -> stringResource(
        Res.string.date_group_day,
        label.date.day,
        localizedMonthName(label.date.month.ordinal + 1),
        label.date.year
    )

    AssetGroupDisplayLabel.UnknownDate -> stringResource(Res.string.timeline_unknown_date)
    null -> fallback
}

@Preview
@Composable
private fun SectionHeaderPreview() {
    SectionHeader(label = "March 2026")
}

@Preview
@Composable
private fun ErrorCellPreview() {
    ErrorCell(onRetry = {})
}

@Preview
@Composable
private fun StickyHeaderOverlayPreview() {
    val listState = rememberLazyListState()
    StickyHeaderOverlay(
        listState = listState,
        displayIndex = TimelineDisplayIndex(),
        sectionLabelsByKey = emptyMap(),
        statusBarPadding = 0.dp
    )
}
