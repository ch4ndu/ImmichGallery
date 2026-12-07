package com.udnahc.immichgallery.ui.screen.people

import com.udnahc.immichgallery.domain.model.SlideshowWindowSource
import com.udnahc.immichgallery.ui.component.rememberSlideshowWindowLauncher

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.udnahc.immichgallery.ui.component.DetailTopBar
import com.udnahc.immichgallery.ui.component.DetailAutoLoadKey
import com.udnahc.immichgallery.ui.component.GroupSizeDropdown
import com.udnahc.immichgallery.ui.component.MosaicViewConfigIconMenu
import com.udnahc.immichgallery.ui.component.PhotoGridDetailContent
import com.udnahc.immichgallery.ui.component.PhotoOverlayHost
import com.udnahc.immichgallery.ui.component.StaticPhotoOverlaySourceIdentity
import com.udnahc.immichgallery.ui.component.preparePhotoGridReturnSource
import com.udnahc.immichgallery.ui.component.StaticPhotoOverlay
import com.udnahc.immichgallery.ui.component.resolveStaticPhotoOverlayInitialIndex
import com.udnahc.immichgallery.ui.model.asText
import com.udnahc.immichgallery.ui.model.asTextOrNull
import com.udnahc.immichgallery.ui.theme.Dimens
import com.udnahc.immichgallery.ui.util.ensureReturnSourceVisible
import com.udnahc.immichgallery.ui.util.systemBarFadeIn
import com.udnahc.immichgallery.ui.util.systemBarFadeOut
import immichgallery.composeapp.generated.resources.Res
import immichgallery.composeapp.generated.resources.loading_photos
import immichgallery.composeapp.generated.resources.unknown
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun PersonDetailScreen(
    personId: String,
    personName: String,
    onBack: () -> Unit,
    onPersonClick: (personId: String, personName: String) -> Unit = { _, _ -> },
    viewModel: PersonDetailViewModel = koinViewModel { parametersOf(personId) },
    onShowInTimeline: ((LocalDate) -> Unit)? = null
) {
    val windowLaunch = rememberSlideshowWindowLauncher(viewModel)
    val state by viewModel.state.collectAsState()
    val unknownLabel = stringResource(Res.string.unknown)
    val listState = rememberLazyListState()
    var entryResetApplied by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarText = state.snackbarMessage.asTextOrNull()

    LaunchedEffect(state.snackbarMessage) {
        val message = snackbarText ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.consumeSnackbarMessage()
    }

    DisposableEffect(viewModel) {
        viewModel.activateForegroundMosaic()
        onDispose { viewModel.deactivateForegroundMosaic() }
    }

    // This is intentionally not saveable: returning to this destination starts
    // at the top even when Navigation restores a previous LazyListState.
    LaunchedEffect(state.displayItems.isNotEmpty()) {
        if (!entryResetApplied && state.displayItems.isNotEmpty()) {
            listState.scrollToItem(0)
            entryResetApplied = true
        }
    }

    val statusBarPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val contentTopPadding = statusBarPadding + Dimens.topBarHeight
    val contentBottomPadding = navBarPadding
    val overlaySource = StaticPhotoOverlaySourceIdentity(
        ownerKey = "person:$personId",
        assetIds = state.assetIds,
        isPending = !state.isSourceReady ||
            state.isLoading ||
            state.isBuilding ||
            state.isSyncing ||
            state.isLoadingMore ||
            state.hasMore
    )

    Box(Modifier.fillMaxSize()) {
        PhotoOverlayHost(
            initialIndexKey = overlaySource,
            onPrepareOverlayDismiss = { assetId ->
                preparePhotoGridReturnSource(
                    assetId = assetId,
                    displayIndexByAssetId = state.displayIndex.assetDisplayIndexById,
                    ensureVisible = listState::ensureReturnSourceVisible
                )
            },
            resolveInitialIndex = { id ->
                state.assets.indexOfFirst { it.id == id }.takeIf { it >= 0 }
            },
            resolveInitialIndexState = { id ->
                resolveStaticPhotoOverlayInitialIndex(overlaySource, id)
            },
            content = { _, transitionAssetId, hiddenAssetId, onPhotoClick ->
                PersonDetailContent(
                    state = state,
                    ownerKey = "person:$personId",
                    transitionAssetId = transitionAssetId,
                    hiddenAssetId = hiddenAssetId,
                    onPhotoClick = onPhotoClick,
                    onRetry = viewModel::refreshAll,
                    onDismissBanner = viewModel::dismissBannerError,
                    onLoadMore = viewModel::loadMore,
                    onAvailableWidth = viewModel::setAvailableWidth,
                    onAvailableViewportHeight = viewModel::setAvailableViewportHeight,
                    onVisibleBucketIndexesChanged = viewModel::setVisibleBucketIndexes,
                    onScrollInProgressChanged = viewModel::setScrollInProgress,
                    onTargetRowHeightChanged = viewModel::setTargetRowHeight,
                    contentTopPadding = contentTopPadding,
                    contentBottomPadding = contentBottomPadding,
                    listState = listState,
                    sharedTransitionScope = this,
                )
            },
            overlay = { initialIndex, onDismissHost, onCurrentAssetChanged, onStlTransitionActiveChanged, sharedTransitionScope ->
                StaticPhotoOverlay(
                    windowLaunch = windowLaunch,
                    slideshowWindowSource = SlideshowWindowSource.Person(personId),
                    assets = state.assets,
                    initialIndex = initialIndex,
                    apiKey = viewModel.apiKey,
                    getAssetDetail = viewModel::getAssetDetail,
                    getAssetStack = viewModel::getAssetStack,
                    onPersonClick = onPersonClick,
                    onDismiss = onDismissHost,
                    onShowInTimeline = onShowInTimeline?.let { showDate ->
                        { date, currentAssetId ->
                            onDismissHost.dismiss(currentAssetId) { showDate(date) }
                        }
                    },
                    onCurrentAssetChanged = onCurrentAssetChanged,
                    onStlTransitionActiveChanged = onStlTransitionActiveChanged,
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = this,
                )
            },
            chrome = { showOverlay ->
                AnimatedVisibility(
                    visible = !showOverlay,
                    enter = systemBarFadeIn,
                    exit = systemBarFadeOut,
                ) {
                    DetailTopBar(
                        title = personName.ifBlank { unknownLabel },
                        onBack = onBack,
                        trailingContent = {
                            GroupSizeDropdown(selected = state.groupSize, onSelected = viewModel::setGroupSize)
                            MosaicViewConfigIconMenu(
                                viewConfig = state.viewConfig,
                                onViewConfigChanged = viewModel::setViewConfig,
                                onPrepareViewConfig = viewModel::prepareMosaicViewConfig
                            )
                        }
                    )
                }
            }
        )
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun PersonDetailContent(
    state: PersonDetailState,
    ownerKey: String = "person",
    transitionAssetId: String? = null,
    hiddenAssetId: String? = null,
    onPhotoClick: (String) -> Unit,
    onRetry: () -> Unit,
    onDismissBanner: () -> Unit = {},
    onLoadMore: () -> Unit,
    onAvailableWidth: (Float) -> Unit,
    onAvailableViewportHeight: (Float) -> Unit = {},
    onVisibleBucketIndexesChanged: (List<Int>) -> Unit = {},
    onScrollInProgressChanged: (Boolean) -> Unit = {},
    onTargetRowHeightChanged: (Float) -> Unit = {},
    contentTopPadding: Dp = 0.dp,
    contentBottomPadding: Dp = 0.dp,
    listState: LazyListState = rememberLazyListState(),
    sharedTransitionScope: SharedTransitionScope? = null,
) {
    PhotoGridDetailContent(
        isLoading = state.isLoading,
        isBuilding = state.isBuilding,
        assetsEmpty = state.assets.isEmpty(),
        errorMessage = state.error.asTextOrNull(),
        loadingText = if (state.isBuilding) stringResource(Res.string.loading_photos) else null,
        displayItems = state.displayItems,
        displayIndex = state.displayIndex,
        bannerMessage = state.bannerError?.asText(),
        lastSyncedAt = state.lastSyncedAt,
        transitionAssetId = transitionAssetId,
        hiddenAssetId = hiddenAssetId,
        targetRowHeight = state.targetRowHeight,
        rowHeightBounds = state.rowHeightBounds,
        viewConfig = state.viewConfig,
        onPhotoClick = onPhotoClick,
        onRetry = onRetry,
        onDismissBanner = onDismissBanner,
        onAvailableWidthChanged = onAvailableWidth,
        onAvailableViewportHeightChanged = onAvailableViewportHeight,
        onVisibleBucketIndexesChanged = onVisibleBucketIndexesChanged,
        onScrollInProgressChanged = onScrollInProgressChanged,
        onTargetRowHeightChanged = onTargetRowHeightChanged,
        contentTopPadding = contentTopPadding,
        contentBottomPadding = contentBottomPadding,
        listState = listState,
        isLoadingMore = state.isLoadingMore,
        automaticLoadMoreKey = state.nextPage?.takeIf { state.hasMore }?.let { page ->
            DetailAutoLoadKey(ownerKey = ownerKey, nextPage = page)
        },
        onLoadMore = if (state.hasMore) onLoadMore else null,
        sharedTransitionScope = sharedTransitionScope,
    )
}

@Preview
@Composable
private fun PersonDetailContentPreview() {
    PersonDetailContent(
        state = PersonDetailState(isLoading = true),
        onPhotoClick = {},
        onRetry = {},
        onLoadMore = {},
        onAvailableWidth = {},
    )
}
