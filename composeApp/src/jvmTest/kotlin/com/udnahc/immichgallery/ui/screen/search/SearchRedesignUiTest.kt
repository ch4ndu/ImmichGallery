package com.udnahc.immichgallery.ui.screen.search

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.udnahc.immichgallery.LocalAppActive
import com.udnahc.immichgallery.domain.model.*
import com.udnahc.immichgallery.ui.component.MosaicViewConfigIconMenu
import com.udnahc.immichgallery.ui.component.PhotoOverlayHost
import com.udnahc.immichgallery.ui.model.SearchUiMessage
import com.udnahc.immichgallery.ui.navigation.AlbumsRoute
import com.udnahc.immichgallery.ui.navigation.TabShellCallbacks
import com.udnahc.immichgallery.ui.navigation.TimelineRoute
import com.udnahc.immichgallery.ui.navigation.TopBarOverlay
import com.udnahc.immichgallery.ui.navigation.tabWithShellCallbacks
import com.udnahc.immichgallery.ui.screen.detail.PhotoGridDetailLayoutCoordinator
import com.udnahc.immichgallery.ui.screen.detail.PhotoGridDetailLayoutSnapshot
import com.udnahc.immichgallery.ui.util.MosaicConfigPreparationCoordinator
import com.udnahc.immichgallery.ui.util.MosaicWorkScheduler
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalTestApi::class)
class SearchRedesignUiTest {
    @get:Rule val compose = createComposeRule()
    private val enabledCapabilities = SearchCapabilities(true, true, true)
    private val capabilities = SearchLoadState.Content(enabledCapabilities)

    @Test fun descriptiveModesAndExplicitSubmitWorkAtCompactWidth() {
        var state by mutableStateOf(SearchState(serverCapabilities = capabilities))
        var submissions = 0
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(360.dp, 640.dp)) {
                    SearchContent(state = state,
                        onQueryChange = { state = state.copy(query = it) },
                        onTextModeChange = { state = state.copy(textMode = it) },
                        onSearch = { submissions++ }, onPhotoClick = {},
                        onSetAvailableWidth = {}, onLoadMore = {})
                }
            }
        }
        compose.onNodeWithText("Search by Meaning").performClick()
        compose.onNodeWithText("Find words visible in an image").assertIsDisplayed()
        compose.onNodeWithText("Filename", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Search by Filename").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("holiday")
        compose.onNodeWithContentDescription("Run search").performClick()
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.runOnIdle {
            assertEquals(2, submissions)
            state = state.copy(appliedCriteria = SearchCriteria(isFavorite = true))
        }
        compose.onNodeWithText("Filters").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Open search filters. 1 applied.")
        )
    }

    @Test fun lastModeAndDiscoveryStayReachableInShortEnlargedTextViewport() {
        var state by mutableStateOf(
            SearchState(serverCapabilities = SearchLoadState.Error(enabledCapabilities))
        )
        var capabilityRetries = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1.6f)) {
                MaterialTheme {
                    Box(Modifier.size(360.dp, 440.dp)) {
                        SearchContent(state = state,
                            onQueryChange = { state = state.copy(query = it) },
                            onTextModeChange = { state = state.copy(textMode = it) },
                            onSearch = {}, onRetryCapabilities = { capabilityRetries++ },
                            onPhotoClick = {},
                            onSetAvailableWidth = {}, onLoadMore = {})
                    }
                }
            }
        }

        compose.onNodeWithText("Search by Meaning").performClick()
        compose.onNodeWithText("Retry").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, capabilityRetries) }
        val lastMode = compose.onNodeWithText("Text in photos", useUnmergedTree = true)
        lastMode.performScrollTo()
        lastMode.assertIsDisplayed()
        compose.onNodeWithText("Filters").assertIsDisplayed()
        compose.onNode(hasText("People") and hasClickAction()).assertIsDisplayed()
        lastMode.performClick()
        compose.onNodeWithText("Search by Text in photos").assertIsDisplayed()
        compose.onNodeWithText("Filters").performClick()
        compose.onNodeWithText("Apply filters").assertIsDisplayed()
    }

    @Test fun categorySwitchKeepsSearchAndDraftAndCancelDiscards() {
        val state = SearchState(serverCapabilities = capabilities,
            peopleOptions = SearchLoadState.Content(listOf(Person("p1", "Alex", ""), Person("p2", "Sam", ""))),
            albumOptions = SearchLoadState.Content(listOf(Album("a1", "Summer", 12, ""))))
        val submitted = mutableListOf<SearchCriteria>()
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(900.dp, 800.dp)) {
                    SearchContent(state = state, onQueryChange = {}, onTextModeChange = {}, onSearch = {},
                        onApplyCriteria = { submitted.add(it) }, onPhotoClick = {},
                        onSetAvailableWidth = {}, onLoadMore = {})
                }
            }
        }
        compose.onNodeWithText("Filters").performClick()
        compose.onNodeWithText("Search people…").performTextInput("Alex")
        compose.onNode(hasText("Alex") and isToggleable()).performClick()
        compose.onNode(hasText("Albums") and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("Search albums…").performTextInput("Summer")
        compose.onNode(hasText("Summer") and isToggleable()).performClick()
        compose.onNode(hasText("People") and hasAnyAncestor(isDialog())).performClick()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).assertTextContains("Alex")
        compose.onNodeWithText("Apply filters").performClick()
        compose.runOnIdle {
            assertEquals(listOf("p1"), submitted.single().personIds)
            assertEquals(listOf("a1"), submitted.single().albumIds)
        }
        compose.onNodeWithText("Filters").performClick()
        compose.onNodeWithText("Sam").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(1, submitted.size) }
    }

    @Test fun nonEmptyResultsWaitForPackedRowsBeforeAutomaticallyLoadingMore() {
        val criteria = SearchCriteria(query = "mountains")
        val assets = listOf(Asset("mountains", AssetType.IMAGE, "mountains.jpg", "", "", ""))
        var state by mutableStateOf(SearchState(
            query = "mountains",
            hasSearched = true,
            results = assets,
            submittedSession = SearchSession(criteria, SearchEndpoint.SMART, 1, nextPage = 2)
        ))
        val rows = packIntoRows(assets, availableWidth = 320f, targetRowHeight = 120f, spacing = GRID_SPACING_DP)
        val listState = LazyListState()
        val requested = mutableListOf<Int?>()
        compose.setContent {
            CompositionLocalProvider(LocalAppActive provides false) {
                MaterialTheme {
                    Box(Modifier.size(360.dp, 640.dp)) {
                        SearchContent(
                            state = state,
                            listState = listState,
                            onQueryChange = {},
                            onTextModeChange = {},
                            onSearch = {},
                            onPhotoClick = {},
                            onSetAvailableWidth = {},
                            onLoadMore = { requested.add(state.nextPage) }
                        )
                    }
                }
            }
        }

        compose.runOnIdle {
            assertEquals(1, listState.layoutInfo.totalItemsCount)
            assertEquals(emptyList(), requested)
            state = state.copy(rows = rows)
        }
        compose.runOnIdle {
            assertEquals(rows.size + 1, listState.layoutInfo.totalItemsCount)
            assertEquals(listOf<Int?>(2), requested)
            state = state.copy(isLoadingMore = true)
        }
        compose.runOnIdle { state = state.copy(isLoadingMore = false) }
        compose.runOnIdle { assertEquals(listOf<Int?>(2), requested) }
    }

    @Test fun openingResultAfterLoadMoreFailureDoesNotAutoRetryUntilRetryClick() {
        val criteria = SearchCriteria(query = "mountains")
        val asset = Asset("mountains", AssetType.IMAGE, "mountains.jpg", "", "", "")
        val results = listOf(asset)
        var state by mutableStateOf(SearchState(
            query = "mountains",
            hasSearched = true,
            serverCapabilities = capabilities,
            results = results,
            rows = packIntoRows(results, availableWidth = 320f, targetRowHeight = 120f, spacing = GRID_SPACING_DP),
            submittedSession = SearchSession(criteria, SearchEndpoint.SMART, 1, nextPage = 2)
        ))
        val listState = LazyListState()
        val requested = mutableListOf<Int?>()
        lateinit var openPhoto: (String) -> Unit
        compose.setContent {
            CompositionLocalProvider(LocalAppActive provides false) {
                MaterialTheme {
                    Box(Modifier.size(360.dp, 640.dp)) {
                        PhotoOverlayHost(
                            resolveInitialIndex = { id -> results.indexOfFirst { it.id == id }.takeIf { it >= 0 } },
                            content = { showOverlay, transitionAssetId, hiddenAssetId, onPhotoClick ->
                                SideEffect { openPhoto = onPhotoClick }
                                SearchContent(
                                    state = state,
                                    showOverlay = showOverlay,
                                    transitionAssetId = transitionAssetId,
                                    hiddenAssetId = hiddenAssetId,
                                    onQueryChange = {},
                                    onTextModeChange = {},
                                    onSearch = {},
                                    onPhotoClick = onPhotoClick,
                                    onSetAvailableWidth = {},
                                    onLoadMore = {
                                        requested.add(state.nextPage)
                                        state = state.copy(loadMoreError = SearchUiMessage.SearchFailed)
                                    },
                                    listState = listState,
                                    sharedTransitionScope = this
                                )
                            },
                            overlay = { _, dismiss, _, _, _ ->
                                Button(onClick = { dismiss(asset.id) }) { Text("Close photo") }
                            }
                        )
                    }
                }
            }
        }

        compose.onNodeWithText("Retry").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf<Int?>(2), requested)
            openPhoto(asset.id)
        }
        compose.onNodeWithText("Close photo").assertIsDisplayed().performClick()
        compose.onNodeWithText("Close photo").assertDoesNotExist()
        compose.onNodeWithText("Retry").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf<Int?>(2), requested) }

        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle { assertEquals(listOf<Int?>(2, 2), requested) }
    }

    @Test fun sparsePagesAdvanceAutomaticallyAndFailureNeedsRetry() {
        val criteria = SearchCriteria(query = "mountains")
        var state by mutableStateOf(SearchState(query = "mountains", hasSearched = true,
            serverCapabilities = capabilities,
            submittedSession = SearchSession(criteria, SearchEndpoint.SMART, 1, nextPage = 2)))
        val requested = mutableListOf<Int?>()
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(360.dp, 640.dp)) {
                    SearchContent(state = state, onQueryChange = {}, onTextModeChange = {}, onSearch = {},
                        onPhotoClick = {}, onSetAvailableWidth = {}, onLoadMore = {
                            requested.add(state.nextPage)
                            state = if (state.nextPage == 2) state.copy(
                                submittedSession = state.submittedSession?.copy(currentPage = 2, nextPage = 3)
                            ) else state.copy(loadMoreError = SearchUiMessage.SearchFailed)
                        })
                }
            }
        }
        compose.waitUntil { requested.size == 2 }
        compose.onNodeWithText("Load more").assertDoesNotExist()
        compose.onNodeWithText("Retry").assertIsDisplayed()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf<Int?>(2, 3), requested) }
        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle { assertEquals(listOf<Int?>(2, 3, 3), requested) }
    }

    @Test fun unknownToggleAndLiteralUnknownValueSelectDifferentCriteria() {
        val request = SearchSuggestionRequest(SearchSuggestionType.CAMERA_MAKE)
        val options = mapOf(request.type to SearchSuggestionOptionState(request,
            SearchLoadState.Content(listOf(SearchSuggestion.Unknown, SearchSuggestion.Value("unknown")))))
        var criteria by mutableStateOf(SearchCriteria())
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SearchMetadataFilterSections(SearchFilterTarget.CAMERA, criteria, SearchLoadState.Idle, options,
                    onCriteriaChange = { criteria = it }, onLoadSuggestions = {}, onRetrySuggestions = {},
                    onRetryPreferences = {})
            }
        }
        compose.onNodeWithText("Unknown").performClick()
        compose.runOnIdle { assertEquals(SearchOptionalValue.Unknown, criteria.make) }
        compose.waitUntil { compose.onAllNodesWithText("unknown").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("unknown").performClick()
        compose.runOnIdle { assertEquals(SearchOptionalValue.Exact("unknown"), criteria.make) }
    }

    @Test fun clearingTheMiddleSelectionReloadsOnlyMatchingLensAndCityOptions() {
        var target by mutableStateOf(SearchFilterTarget.CAMERA)
        var criteria by mutableStateOf(SearchCriteria(make = SearchOptionalValue.Exact("Nikon"),
            model = SearchOptionalValue.Exact("Z"), country = SearchOptionalValue.Exact("US"),
            state = SearchOptionalValue.Exact("Texas")))
        val requests = mutableListOf<SearchSuggestionRequest>()
        val lens = SearchSuggestionRequest(SearchSuggestionType.LENS_MODEL, make = "Nikon", model = "Z")
        val city = SearchSuggestionRequest(SearchSuggestionType.CITY, country = "US", state = "Texas")
        val options = listOf(lens, city).associate { request ->
            request.type to SearchSuggestionOptionState(request,
                SearchLoadState.Content(listOf(SearchSuggestion.Value("old selection"))))
        }
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SearchMetadataFilterSections(target, criteria, SearchLoadState.Idle, options,
                    onCriteriaChange = { criteria = it }, onLoadSuggestions = { requests += it },
                    onRetrySuggestions = {}, onRetryPreferences = {})
            }
        }
        for ((section, expected) in listOf(SearchFilterTarget.CAMERA to lens, SearchFilterTarget.LOCATION to city)) {
            compose.runOnIdle { target = section }
            compose.waitUntil { compose.onAllNodesWithText("old selection").fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithText("Any")[1].performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(listOf(expected, expected.copy(model = null, state = null)),
                    requests.filter { it.type == expected.type })
            }
            compose.onNodeWithText("old selection").assertDoesNotExist()
        }
    }

    @Test fun lateTimelineDisposalLeavesTheAlbumsShellRegistrationIntact() {
        val entries = mutableStateMapOf<String, TabShellCallbacks>()
        lateinit var nav: NavHostController
        val events = CopyOnWriteArrayList<String>()
        var refreshes = 0
        compose.setContent {
            val owner = remember {
                object : LifecycleOwner, ViewModelStoreOwner {
                    override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
                    override val viewModelStore = ViewModelStore()
                }
            }
            DisposableEffect(owner) {
                onDispose {
                    owner.lifecycle.currentState = Lifecycle.State.DESTROYED
                    owner.viewModelStore.clear()
                }
            }
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner, LocalLifecycleOwner provides owner) {
                nav = rememberNavController()
                val entry by nav.currentBackStackEntryAsState()
                val active = entry?.id?.let(entries::get)
                Column {
                    TopBarOverlay("Albums", Color.Black, true, active?.syncing == true, true,
                        onRefresh = { active?.refresh?.invoke() }, onLogout = {}, logoutEnabled = true)
                    NavHost(nav, startDestination = TimelineRoute) {
                        tabWithShellCallbacks<TimelineRoute>(entries) { callbacks ->
                            DisposableEffect(callbacks) {
                                callbacks.refresh = { error("Departed Timeline refreshed") }
                                onDispose {
                                    events += "Timeline disposed"
                                    callbacks.refresh = null
                                    callbacks.syncing = false
                                    callbacks.coldSyncBlocking = false
                                    callbacks.prepareMosaic = null
                                }
                            }
                        }
                        tabWithShellCallbacks<AlbumsRoute>(entries) { callbacks ->
                            DisposableEffect(callbacks) {
                                events += "Albums registered"
                                callbacks.refresh = { refreshes++ }
                                callbacks.syncing = true
                                onDispose {}
                            }
                        }
                    }
                }
            }
        }
        compose.runOnIdle { nav.navigate(AlbumsRoute) }
        compose.waitUntil { "Timeline disposed" in events }
        compose.runOnIdle {
            assertEquals(listOf("Albums registered", "Timeline disposed"), events)
            val albums = entries.getValue(nav.getBackStackEntry(AlbumsRoute).id)
            assertEquals(true, albums.syncing)
            albums.syncing = false
        }
        compose.onNodeWithContentDescription("Refresh").performClick()
        compose.onNodeWithText("Refresh").performClick()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    @Test fun overflowPrepareFailureAllowsCancelAndASecondApply() {
        val fail = AtomicBoolean(true)
        val saved = CopyOnWriteArrayList<ViewConfig>()
        compose.setContent {
            TopBarOverlay("Timeline", Color.Black, true, false, true, {}, {}, true,
                mosaicViewConfig = ViewConfig(),
                onMosaicViewConfigChanged = { saved += it },
                onPrepareMosaicViewConfig = {
                    if (fail.get()) error("prepare failed")
                    Result.success(Unit)
                })
        }
        applyDenseFromMenu("More options")
        cancelAfterMosaicError()
        assertEquals(emptyList(), saved.toList())
        fail.set(false)
        applyDenseFromMenu("More options")
        compose.waitUntil { compose.onAllNodesWithText("Mosaic layout").fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(5, saved.single().mosaicColumnCount) }
    }

    @Test fun iconMenuSaveFailureAllowsCancelAndASecondApply() {
        val initial = ViewConfig()
        val dense = initial.copy(mosaicColumnCount = 5)
        val attempts = CopyOnWriteArrayList<ViewConfig>()
        val firstSave = CompletableDeferred<Unit>()
        val secondSave = CompletableDeferred<Unit>()
        val layout = MutableStateFlow(PhotoGridDetailLayoutSnapshot(
            assets = emptyList(), availableWidth = 0f, targetRowHeight = DEFAULT_TARGET_ROW_HEIGHT,
            rowHeightBounds = rowHeightBoundsForViewport(0f), groupSize = GroupSize.MONTH,
            viewConfig = initial, displayItems = emptyList()
        ))
        compose.setContent {
            val scope = rememberCoroutineScope()
            val coordinator = remember(scope) {
                PhotoGridDetailLayoutCoordinator(
                    scope = scope, hasSavedTargetRowHeight = false, savedTargetRowHeight = DEFAULT_TARGET_ROW_HEIGHT,
                    targetRowHeightScope = RowHeightScope.ALBUM_DETAIL, ownerKey = "album:test", logTag = "DetailSettingsTest",
                    mosaicConfigPreparationCoordinator = MosaicConfigPreparationCoordinator(),
                    mosaicWorkScheduler = MosaicWorkScheduler(scope = scope),
                    getState = { layout.value }, updateState = { layout.update(it) }, snapshotOf = { it },
                    withAvailableWidth = { state, width, height -> state.copy(availableWidth = width, targetRowHeight = height) },
                    withViewportHeight = { state, height, bounds -> state.copy(targetRowHeight = height, rowHeightBounds = bounds) },
                    withTargetRowHeight = { state, height -> state.copy(targetRowHeight = height) },
                    withGroupSize = { state, size -> state.copy(groupSize = size) },
                    withViewConfig = { state, config -> state.copy(viewConfig = config) },
                    withDisplayItems = { state, items -> state.copy(displayItems = items) },
                    persistTargetRowHeight = { _, _ -> },
                    persistViewConfig = { config ->
                        attempts += config
                        (if (attempts.size == 1) firstSave else secondSave).await()
                    }
                )
            }
            val state by layout.collectAsState()
            MosaicViewConfigIconMenu(
                viewConfig = state.viewConfig,
                onViewConfigChanged = coordinator::setViewConfig,
                onPrepareViewConfig = { coordinator.prepareMosaicViewConfig(it) }
            )
        }
        applyDenseFromMenu("Mosaic settings")
        compose.waitUntil(timeoutMillis = 5_000) { attempts.size == 1 }
        compose.onNodeWithText("Mosaic layout").assertIsDisplayed()
        compose.onNodeWithText("Apply").assertIsNotEnabled()
        assertEquals(initial, layout.value.viewConfig)
        firstSave.completeExceptionally(IllegalStateException("storage failed"))
        cancelAfterMosaicError()
        assertEquals(initial, layout.value.viewConfig)

        applyDenseFromMenu("Mosaic settings")
        compose.waitUntil(timeoutMillis = 5_000) { attempts.size == 2 }
        compose.onNodeWithText("Mosaic layout").assertIsDisplayed()
        compose.onNodeWithText("Apply").assertIsNotEnabled()
        assertEquals(initial, layout.value.viewConfig)
        secondSave.complete(Unit)
        compose.waitUntil { compose.onAllNodesWithText("Mosaic layout").fetchSemanticsNodes().isEmpty() }
        assertEquals(dense, layout.value.viewConfig)
        assertEquals(listOf(dense, dense), attempts.toList())
    }

    private fun applyDenseFromMenu(menuDescription: String) {
        compose.onNodeWithContentDescription(menuDescription).performClick()
        compose.onNodeWithText("Mosaic").performClick()
        compose.onNodeWithText("Mosaic layout").assertIsDisplayed()
        compose.waitUntil { compose.onAllNodesWithText("Mosaic").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Logout").assertDoesNotExist()
        compose.onNodeWithText("Density").performClick()
        compose.onNodeWithText("Dense").performClick()
        compose.onNodeWithText("Apply").performClick()
    }

    private fun cancelAfterMosaicError() {
        compose.waitUntil { compose.onAllNodesWithText("Failed to prepare Mosaic cache").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Mosaic layout").assertIsDisplayed()
        compose.onNodeWithText("Failed to prepare Mosaic cache").assertIsDisplayed()
        compose.onNodeWithText("Apply").assertIsEnabled()
        compose.onNodeWithText("Cancel").assertIsEnabled().performClick()
        compose.onNodeWithText("Mosaic layout").assertDoesNotExist()
    }

    @Test fun cancelledApplyRestoresTheDialogControls() {
        val cancelled = AtomicBoolean(false)
        compose.setContent {
            MosaicViewConfigIconMenu(ViewConfig(), onViewConfigChanged = { error("unexpected save") },
                onPrepareViewConfig = {
                    cancelled.set(true)
                    throw CancellationException("preparation cancelled")
                })
        }
        applyDenseFromMenu("Mosaic settings")
        compose.waitUntil { cancelled.get() && compose.onAllNodesWithText("Cancel").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Apply").assertIsEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Mosaic layout").assertDoesNotExist()
    }

}
