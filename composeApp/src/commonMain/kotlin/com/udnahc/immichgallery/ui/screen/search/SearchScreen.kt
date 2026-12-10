package com.udnahc.immichgallery.ui.screen.search

import com.udnahc.immichgallery.domain.model.SlideshowWindowSource
import com.udnahc.immichgallery.ui.component.rememberSlideshowWindowLauncher

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetType
import com.udnahc.immichgallery.domain.model.Person
import com.udnahc.immichgallery.domain.model.RowHeightBounds
import com.udnahc.immichgallery.domain.model.RowItem
import com.udnahc.immichgallery.domain.model.SearchCapabilities
import com.udnahc.immichgallery.domain.model.SearchCriteria
import com.udnahc.immichgallery.domain.model.SearchLoadState
import com.udnahc.immichgallery.domain.model.SearchSuggestionRequest
import com.udnahc.immichgallery.domain.model.SearchSuggestionType
import com.udnahc.immichgallery.domain.model.SearchTextMode
import com.udnahc.immichgallery.domain.model.packIntoRows
import com.udnahc.immichgallery.domain.model.valueOrNull
import com.udnahc.immichgallery.ui.component.JustifiedPhotoRow
import com.udnahc.immichgallery.ui.component.PhotoOverlayHost
import com.udnahc.immichgallery.ui.component.ScrollbarOverlay
import com.udnahc.immichgallery.ui.component.StaticPhotoOverlay
import com.udnahc.immichgallery.ui.component.StaticPhotoOverlaySourceIdentity
import com.udnahc.immichgallery.ui.component.photoGridDisplayItemContentType
import com.udnahc.immichgallery.ui.component.resolveStaticPhotoOverlayInitialIndex
import com.udnahc.immichgallery.ui.model.SearchUiMessage
import com.udnahc.immichgallery.ui.model.asTextOrNull
import com.udnahc.immichgallery.ui.theme.Dimens
import com.udnahc.immichgallery.ui.util.desktopGridZoom
import com.udnahc.immichgallery.ui.util.ensureReturnSourceVisible
import com.udnahc.immichgallery.ui.util.pinchToZoomRowHeight
import immichgallery.composeapp.generated.resources.Res
import immichgallery.composeapp.generated.resources.favorites
import immichgallery.composeapp.generated.resources.ic_albums
import immichgallery.composeapp.generated.resources.ic_arrow_forward
import immichgallery.composeapp.generated.resources.ic_favorite
import immichgallery.composeapp.generated.resources.ic_memories
import immichgallery.composeapp.generated.resources.ic_people
import immichgallery.composeapp.generated.resources.memories
import immichgallery.composeapp.generated.resources.retry
import immichgallery.composeapp.generated.resources.search_albums
import immichgallery.composeapp.generated.resources.search_date
import immichgallery.composeapp.generated.resources.search_load_more_failed
import immichgallery.composeapp.generated.resources.search_no_results
import immichgallery.composeapp.generated.resources.search_people
import immichgallery.composeapp.generated.resources.search_tags
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.viewmodel.koinViewModel

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SearchScreen(
    onPersonClick: (personId: String, personName: String) -> Unit = { _, _ -> },
    onFavoritesClick: () -> Unit = {},
    onMemoriesClick: () -> Unit = {},
    onOverlayActiveChange: (Boolean) -> Unit = {},
    viewModel: SearchViewModel = koinViewModel(),
    onShowInTimeline: ((LocalDate) -> Unit)? = null
) {
    val windowLaunch = rememberSlideshowWindowLauncher(viewModel)
    val state by viewModel.state.collectAsState()
    val listState = rememberLazyListState()
    val overlaySource = StaticPhotoOverlaySourceIdentity(
        ownerKey = "search:${state.activeRequestGeneration}",
        assetIds = state.resultIds,
        isPending = state.isLoading || state.isLoadingMore || state.nextPage != null
    )

    PhotoOverlayHost(
        initialIndexKey = overlaySource,
        onOverlayActiveChange = onOverlayActiveChange,
        onPrepareOverlayDismiss = { currentAssetId ->
            viewModel.lastViewedAssetId = currentAssetId
            viewModel.getDisplayItemIndexForReturn()
                ?.let { listState.ensureReturnSourceVisible(it) }
        },
        resolveInitialIndex = { id ->
            state.results.indexOfFirst { it.id == id }.takeIf { it >= 0 }
        },
        resolveInitialIndexState = { id ->
            resolveStaticPhotoOverlayInitialIndex(overlaySource, id)
        },
        content = { showOverlay, transitionAssetId, hiddenAssetId, onPhotoClick ->
            SearchContent(
                state = state,
                showOverlay = showOverlay,
                transitionAssetId = transitionAssetId,
                hiddenAssetId = hiddenAssetId,
                onQueryChange = viewModel::updateQuery,
                onTextModeChange = viewModel::updateTextMode,
                onSearch = viewModel::search,
                onApplyCriteria = viewModel::applyCriteria,
                onRetryCapabilities = viewModel::refreshServerCapabilities,
                onOpenPeople = viewModel::openPeopleOptions,
                onRetryPeople = viewModel::retryPeopleOptions,
                onOpenAlbums = viewModel::openAlbumOptions,
                onRetryAlbums = viewModel::retryAlbumOptions,
                onOpenTags = viewModel::openTagOptions,
                onRetryTags = viewModel::retryTagOptions,
                onLoadSuggestions = viewModel::loadSuggestionOptions,
                onRetrySuggestions = viewModel::retrySuggestionOptions,
                onRetryPreferences = viewModel::refreshPreferenceCapabilities,
                onPhotoClick = onPhotoClick,
                onSetAvailableWidth = viewModel::setAvailableWidth,
                onSetAvailableViewportHeight = viewModel::setAvailableViewportHeight,
                onSetTargetRowHeight = viewModel::setTargetRowHeight,
                onLoadMore = viewModel::loadMore,
                onFavoritesClick = onFavoritesClick,
                onMemoriesClick = onMemoriesClick,
                listState = listState,
                sharedTransitionScope = this,
            )
        },
        overlay = { initialIndex, onDismissHost, onCurrentAssetChanged, onStlTransitionActiveChanged, sharedTransitionScope ->
            StaticPhotoOverlay(
                windowLaunch = windowLaunch,
                slideshowWindowSource = state.submittedSession?.let { SlideshowWindowSource.Search(it.endpoint, it.criteria) },
                assets = state.results,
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
        }
    )
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SearchContent(
    state: SearchState,
    showOverlay: Boolean = false,
    transitionAssetId: String? = null,
    hiddenAssetId: String? = null,
    onQueryChange: (String) -> Unit,
    onTextModeChange: (SearchTextMode) -> Unit,
    onSearch: () -> Unit,
    onApplyCriteria: (SearchCriteria) -> Unit = {},
    onRetryCapabilities: () -> Unit = {},
    onOpenPeople: () -> Unit = {},
    onRetryPeople: () -> Unit = {},
    onOpenAlbums: () -> Unit = {},
    onRetryAlbums: () -> Unit = {},
    onOpenTags: () -> Unit = {},
    onRetryTags: () -> Unit = {},
    onLoadSuggestions: (SearchSuggestionRequest) -> Unit = {},
    onRetrySuggestions: (SearchSuggestionType) -> Unit = {},
    onRetryPreferences: () -> Unit = {},
    onPhotoClick: (String) -> Unit,
    onSetAvailableWidth: (Float) -> Unit,
    onSetAvailableViewportHeight: (Float) -> Unit = {},
    onSetTargetRowHeight: (Float) -> Unit = {},
    onLoadMore: () -> Unit,
    onFavoritesClick: () -> Unit = {},
    onMemoriesClick: () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    sharedTransitionScope: SharedTransitionScope? = null,
) {
    val statusBarPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val focusManager = LocalFocusManager.current
    var filterTarget by remember { mutableStateOf<SearchFilterTarget?>(null) }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } }
            .padding(horizontal = Dimens.screenPadding)
            .padding(top = statusBarPadding + Dimens.topBarHeight)
    ) {
        val resultReserve = minOf(
            Dimens.searchResultReservedHeight,
            maxHeight * 0.25f
        )
        val controlsMaxHeight = (maxHeight - resultReserve).coerceAtLeast(0.dp)
        Column(modifier = Modifier.fillMaxSize()) {
            SearchControls(
                modifier = Modifier.heightIn(max = controlsMaxHeight),
                visible = !showOverlay,
                state = SearchControlsState(
                    query = state.query,
                    textMode = state.textMode,
                    appliedCriteria = state.appliedCriteria,
                    serverCapabilities = state.serverCapabilities,
                    peopleOptions = state.peopleOptions,
                    albumOptions = state.albumOptions,
                    tagOptions = state.tagOptions
                ),
                onQueryChange = onQueryChange,
                onTextModeChange = onTextModeChange,
                onSearch = onSearch,
                onOpenFilters = { filterTarget = it },
                onApplyCriteria = onApplyCriteria,
                onRetryCapabilities = onRetryCapabilities
            )

            Box(modifier = Modifier.weight(1f)) {
                SearchResultContent(
                    state = state,
                    listState = listState,
                    transitionAssetId = transitionAssetId,
                    hiddenAssetId = hiddenAssetId,
                    onPhotoClick = onPhotoClick,
                    onSetAvailableWidth = onSetAvailableWidth,
                    onSetAvailableViewportHeight = onSetAvailableViewportHeight,
                    onSetTargetRowHeight = onSetTargetRowHeight,
                    onLoadMore = onLoadMore,
                    onFavoritesClick = onFavoritesClick,
                    onMemoriesClick = onMemoriesClick,
                    onOpenFilters = { filterTarget = it },
                    sharedTransitionScope = sharedTransitionScope
                )
            }
        }
    }
    filterTarget?.let { target ->
        SearchFilterHost(
            target = target,
            state = state,
            onDismiss = { filterTarget = null },
            onApply = onApplyCriteria,
            onOpenPeople = onOpenPeople,
            onRetryPeople = onRetryPeople,
            onOpenAlbums = onOpenAlbums,
            onRetryAlbums = onRetryAlbums,
            onOpenTags = onOpenTags,
            onRetryTags = onRetryTags,
            onLoadSuggestions = onLoadSuggestions,
            onRetrySuggestions = onRetrySuggestions,
            onRetryPreferences = onRetryPreferences
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SearchResultContent(
    state: SearchState,
    listState: LazyListState,
    transitionAssetId: String?,
    hiddenAssetId: String?,
    onPhotoClick: (String) -> Unit,
    onSetAvailableWidth: (Float) -> Unit,
    onSetAvailableViewportHeight: (Float) -> Unit,
    onSetTargetRowHeight: (Float) -> Unit,
    onLoadMore: () -> Unit,
    onFavoritesClick: () -> Unit,
    onMemoriesClick: () -> Unit,
    onOpenFilters: (SearchFilterTarget) -> Unit,
    sharedTransitionScope: SharedTransitionScope?
) {
    when {
        state.isLoading -> SearchLoadingState()
        state.error != null -> SearchMessageState(
            text = state.error.asTextOrNull().orEmpty(),
            isError = true
        )
        state.hasSearched && state.results.isEmpty() && state.nextPage == null -> SearchMessageState(
            text = stringResource(Res.string.search_no_results)
        )
        state.results.isNotEmpty() || state.nextPage != null -> SearchResultsGrid(
            state = SearchResultsGridState(
                rows = state.rows,
                resultsEmpty = state.results.isEmpty(),
                isLoadingMore = state.isLoadingMore,
                nextPage = state.nextPage,
                loadMoreError = state.loadMoreError,
                activeRequestGeneration = state.activeRequestGeneration,
                targetRowHeight = state.targetRowHeight,
                rowHeightBounds = state.rowHeightBounds
            ),
            listState = listState,
            transitionAssetId = transitionAssetId,
            hiddenAssetId = hiddenAssetId,
            onPhotoClick = onPhotoClick,
            onSetAvailableWidth = onSetAvailableWidth,
            onSetAvailableViewportHeight = onSetAvailableViewportHeight,
            onSetTargetRowHeight = onSetTargetRowHeight,
            onLoadMore = onLoadMore,
            sharedTransitionScope = sharedTransitionScope
        )
        shouldShowExploreLanding(state) -> ExploreLanding(
            tagsEnabled = state.preferenceCapabilities.valueOrNull()?.tagsEnabled == true,
            onOpenFilters = onOpenFilters,
            onFavoritesClick = onFavoritesClick,
            onMemoriesClick = onMemoriesClick
        )
        else -> Box(Modifier.fillMaxSize())
    }
}

internal fun shouldShowExploreLanding(state: SearchState): Boolean =
    state.query.isBlank() && !state.appliedCriteria.hasMetadataFilters && !state.hasSearched

@Composable
private fun ExploreLanding(
    tagsEnabled: Boolean,
    onOpenFilters: (SearchFilterTarget) -> Unit,
    onFavoritesClick: () -> Unit,
    onMemoriesClick: () -> Unit
) {
    val navBarPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = Dimens.largeSpacing,
            bottom = Dimens.bottomBarHeight + navBarPadding
        ),
        verticalArrangement = Arrangement.spacedBy(Dimens.extraLargeSpacing)
    ) {
        item(key = "search_discovery_shortcuts") {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Dimens.mediumSpacing),
                verticalArrangement = Arrangement.spacedBy(Dimens.mediumSpacing)
            ) {
                SearchDiscoveryShortcut(
                    label = stringResource(Res.string.search_people),
                    icon = Res.drawable.ic_people,
                    onClick = { onOpenFilters(SearchFilterTarget.PEOPLE) }
                )
                SearchDiscoveryShortcut(
                    label = stringResource(Res.string.search_albums),
                    icon = Res.drawable.ic_albums,
                    onClick = { onOpenFilters(SearchFilterTarget.ALBUMS) }
                )
                if (tagsEnabled) {
                    SearchDiscoveryShortcut(
                        label = stringResource(Res.string.search_tags),
                        onClick = { onOpenFilters(SearchFilterTarget.TAGS) }
                    )
                }
                SearchDiscoveryShortcut(
                    label = stringResource(Res.string.search_date),
                    onClick = { onOpenFilters(SearchFilterTarget.DATE) }
                )
            }
        }
        item(key = "search_discovery_collections") {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                if (maxWidth >= Dimens.searchFilterHostBreakpoint) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Dimens.mediumSpacing)
                    ) {
                        ExploreCollectionEntry(
                            title = stringResource(Res.string.favorites),
                            icon = Res.drawable.ic_favorite,
                            onClick = onFavoritesClick,
                            modifier = Modifier.weight(1f)
                        )
                        ExploreCollectionEntry(
                            title = stringResource(Res.string.memories),
                            icon = Res.drawable.ic_memories,
                            onClick = onMemoriesClick,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(Dimens.mediumSpacing)) {
                        ExploreCollectionEntry(
                            title = stringResource(Res.string.favorites),
                            icon = Res.drawable.ic_favorite,
                            onClick = onFavoritesClick
                        )
                        ExploreCollectionEntry(
                            title = stringResource(Res.string.memories),
                            icon = Res.drawable.ic_memories,
                            onClick = onMemoriesClick
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchDiscoveryShortcut(
    label: String,
    icon: org.jetbrains.compose.resources.DrawableResource? = null,
    onClick: () -> Unit
) {
    OutlinedButton(onClick = onClick) {
        icon?.let {
            Icon(painter = painterResource(it), contentDescription = null)
        }
        Text(label)
    }
}

@Composable
private fun ExploreCollectionEntry(
    title: String,
    icon: org.jetbrains.compose.resources.DrawableResource,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.searchBarHeight)
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null
        )
        Text(title, modifier = Modifier.weight(1f))
        Icon(
            painter = painterResource(Res.drawable.ic_arrow_forward),
            contentDescription = null
        )
    }
}

@Composable
private fun SearchLoadingState() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun SearchMessageState(
    text: String,
    isError: Boolean = false
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            color = if (isError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@Immutable
private data class SearchResultsGridState(
    val rows: List<RowItem>,
    val resultsEmpty: Boolean,
    val isLoadingMore: Boolean,
    val nextPage: Int?,
    val loadMoreError: SearchUiMessage?,
    val activeRequestGeneration: Long,
    val targetRowHeight: Float,
    val rowHeightBounds: RowHeightBounds
)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SearchResultsGrid(
    state: SearchResultsGridState,
    listState: LazyListState,
    transitionAssetId: String?,
    hiddenAssetId: String?,
    onPhotoClick: (String) -> Unit,
    onSetAvailableWidth: (Float) -> Unit,
    onSetAvailableViewportHeight: (Float) -> Unit,
    onSetTargetRowHeight: (Float) -> Unit,
    onLoadMore: () -> Unit,
    sharedTransitionScope: SharedTransitionScope?
) {
    val navBarPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current

    LaunchedEffect(listState, focusManager) {
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .filter { it }
            .collect { focusManager.clearFocus() }
    }

    val shouldLoadMore by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 3
        }
    }
    val latestOnLoadMore by rememberUpdatedState(onLoadMore)
    var lastAutomaticLoadKey by remember(state.activeRequestGeneration) {
        mutableStateOf<SearchAutoLoadKey?>(null)
    }
    val automaticLoadKey = state.nextPage?.let { page ->
        SearchAutoLoadKey(state.activeRequestGeneration, page)
    }
    val canAutoLoadMore = (state.rows.isNotEmpty() || state.resultsEmpty) &&
            state.loadMoreError == null &&
            shouldLoadMore
    LaunchedEffect(canAutoLoadMore, automaticLoadKey, state.isLoadingMore) {
        if (
            shouldAutomaticallyLoadSearchPage(
                shouldLoadMore = canAutoLoadMore,
                isLoadingMore = state.isLoadingMore,
                candidate = automaticLoadKey,
                lastAttempt = lastAutomaticLoadKey
            )
        ) {
            lastAutomaticLoadKey = automaticLoadKey
            latestOnLoadMore()
        }
    }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize()
    ) {
        val widthDp = with(density) { constraints.maxWidth.toDp() }
        val visibleGridHeight = (maxHeight - Dimens.bottomBarHeight - navBarPadding)
            .value
            .coerceAtLeast(0f)
        LaunchedEffect(widthDp, visibleGridHeight) {
            onSetAvailableWidth(widthDp.value)
            onSetAvailableViewportHeight(visibleGridHeight)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pinchToZoomRowHeight(
                    state.targetRowHeight,
                    state.rowHeightBounds,
                    onSetTargetRowHeight
                )
                .desktopGridZoom(
                    state.targetRowHeight,
                    state.rowHeightBounds,
                    onSetTargetRowHeight
                )
        ) {
            ScrollbarOverlay(
                listState = listState,
                topPadding = 0.dp,
                bottomPadding = Dimens.bottomBarHeight + navBarPadding
            ) {
                SearchResultsList(
                    rows = state.rows,
                    isLoadingMore = state.isLoadingMore,
                    nextPage = state.nextPage,
                    loadMoreError = state.loadMoreError,
                    listState = listState,
                    navBarPadding = navBarPadding,
                    transitionAssetId = transitionAssetId,
                    hiddenAssetId = hiddenAssetId,
                    onPhotoClick = onPhotoClick,
                    onLoadMore = onLoadMore,
                    sharedTransitionScope = sharedTransitionScope
                )
            }
        }
    }
}

internal data class SearchAutoLoadKey(
    val requestGeneration: Long,
    val page: Int
)

internal fun shouldAutomaticallyLoadSearchPage(
    shouldLoadMore: Boolean,
    isLoadingMore: Boolean,
    candidate: SearchAutoLoadKey?,
    lastAttempt: SearchAutoLoadKey?
): Boolean = shouldLoadMore &&
        !isLoadingMore &&
        candidate != null &&
        candidate != lastAttempt

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SearchResultsList(
    rows: List<RowItem>,
    isLoadingMore: Boolean,
    nextPage: Int?,
    loadMoreError: SearchUiMessage?,
    listState: LazyListState,
    navBarPadding: Dp,
    transitionAssetId: String?,
    hiddenAssetId: String?,
    onPhotoClick: (String) -> Unit,
    onLoadMore: () -> Unit,
    sharedTransitionScope: SharedTransitionScope?
) {
    val contentPadding = remember(navBarPadding) {
        PaddingValues(bottom = Dimens.bottomBarHeight + navBarPadding)
    }
    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(Dimens.gridSpacing)
    ) {
        itemsIndexed(
            items = rows,
            key = { _, row -> row.gridKey },
            contentType = { _, row -> photoGridDisplayItemContentType(row) }
        ) { _, row ->
            JustifiedPhotoRow(
                row = row,
                spacing = Dimens.gridSpacing,
                onPhotoClick = onPhotoClick,
                sharedTransitionScope = sharedTransitionScope,
                transitionAssetId = transitionAssetId,
                hiddenAssetId = hiddenAssetId,
            )
        }
        if (isLoadingMore) {
            item(key = "loading_more") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Dimens.mediumSpacing),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(Dimens.iconSize)
                    )
                }
            }
        } else if (nextPage != null && loadMoreError != null) {
            item(key = "load_more_retry") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Dimens.mediumSpacing),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Dimens.mediumSpacing)
                ) {
                    Text(
                        text = stringResource(Res.string.search_load_more_failed),
                        color = MaterialTheme.colorScheme.error
                    )
                    Button(onClick = onLoadMore) {
                        Text(stringResource(Res.string.retry))
                    }
                }
            }
        } else if (nextPage != null) {
            item(key = "automatic_load_more_marker") {
                Spacer(modifier = Modifier.fillMaxWidth().height(1.dp))
            }
        }
    }
}

@Preview(name = "Explore")
@Composable
private fun SearchContentPreview() {
    SearchContent(
        state = SearchState(),
        onQueryChange = {},
        onTextModeChange = {},
        onSearch = {},
        onPhotoClick = {},
        onSetAvailableWidth = {},
        onLoadMore = {}
    )
}

@Preview(name = "Applied people filter")
@Composable
private fun SearchAppliedFilterPreview() {
    SearchContent(
        state = SearchState(
            appliedCriteria = SearchCriteria(personIds = listOf("person-1")),
            peopleOptions = SearchLoadState.Content(
                listOf(Person("person-1", "Alex", ""))
            )
        ),
        onQueryChange = {},
        onTextModeChange = {},
        onSearch = {},
        onPhotoClick = {},
        onSetAvailableWidth = {},
        onLoadMore = {}
    )
}

@Preview(name = "Loading")
@Composable
private fun SearchLoadingPreview() {
    SearchContent(
        state = SearchState(isLoading = true, hasSearched = true),
        onQueryChange = {},
        onTextModeChange = {},
        onSearch = {},
        onPhotoClick = {},
        onSetAvailableWidth = {},
        onLoadMore = {}
    )
}

@Preview(name = "Results")
@Composable
private fun SearchResultsPreview() {
    val asset = Asset(
        id = "asset-1",
        type = AssetType.IMAGE,
        fileName = "sample.jpg",
        createdAt = "2026-08-09T12:00:00Z",
        thumbnailUrl = "",
        originalUrl = ""
    )
    SearchContent(
        state = SearchState(
            query = "beach",
            hasSearched = true,
            results = listOf(asset),
            rows = packIntoRows(
                assets = listOf(asset),
                availableWidth = 360f,
                targetRowHeight = 150f,
                spacing = 2f
            )
        ),
        onQueryChange = {},
        onTextModeChange = {},
        onSearch = {},
        onPhotoClick = {},
        onSetAvailableWidth = {},
        onLoadMore = {}
    )
}

@Preview(name = "Context unavailable")
@Composable
private fun SearchCapabilityUnavailablePreview() {
    SearchContent(
        state = SearchState(
            query = "beach",
            serverCapabilities = SearchLoadState.Content(
                SearchCapabilities(searchEnabled = true, contextEnabled = false, ocrEnabled = false)
            )
        ),
        onQueryChange = {},
        onTextModeChange = {},
        onSearch = {},
        onPhotoClick = {},
        onSetAvailableWidth = {},
        onLoadMore = {}
    )
}
