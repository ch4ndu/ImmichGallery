package com.udnahc.immichgallery.ui.screen.favorites

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.udnahc.immichgallery.LocalAppActive
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetType
import com.udnahc.immichgallery.domain.model.GRID_SPACING_DP
import com.udnahc.immichgallery.domain.model.packIntoRows
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalTestApi::class)
class FavoritesPaginationUiTest {
    @Test
    fun autoPaginationWaitsForPackedRowsAndAttemptsEachGenerationAndPageOnce() = runComposeUiTest {
        val assets = listOf(Asset("favorite", AssetType.IMAGE, "favorite.jpg", "", "", "", isFavorite = true))
        val rows = packIntoRows(assets, availableWidth = 320f, targetRowHeight = 120f, spacing = GRID_SPACING_DP)
        var state by mutableStateOf(FavoritesState(
            assets = assets,
            isLoading = false,
            nextPage = 2,
            activeRequestGeneration = 1L
        ))
        val listState = LazyListState()
        val requested = mutableListOf<FavoritesAutoLoadKey>()
        setContent {
            CompositionLocalProvider(LocalAppActive provides false) {
                MaterialTheme {
                    Box(Modifier.size(360.dp, 640.dp)) {
                        FavoritesContent(
                            state = state,
                            listState = listState,
                            transitionAssetId = null,
                            hiddenAssetId = null,
                            onPhotoClick = {},
                            onRetry = {},
                            onLoadMore = {
                                requested += FavoritesAutoLoadKey(
                                    state.activeRequestGeneration,
                                    checkNotNull(state.nextPage)
                                )
                            },
                            onSetAvailableWidth = {},
                            onSetAvailableViewportHeight = {},
                            onSetTargetRowHeight = {},
                            sharedTransitionScope = null
                        )
                    }
                }
            }
        }

        val secondPage = FavoritesAutoLoadKey(1L, 2)
        val thirdPage = FavoritesAutoLoadKey(1L, 3)
        runOnIdle {
            assertEquals(1, listState.layoutInfo.totalItemsCount)
            assertEquals(emptyList(), requested)
            state = state.copy(rows = rows)
        }
        runOnIdle {
            assertEquals(rows.size + 1, listState.layoutInfo.totalItemsCount)
            assertEquals(listOf(secondPage), requested)
            state = state.copy(isLoadingMore = true)
        }
        runOnIdle { state = state.copy(isLoadingMore = false) }
        runOnIdle {
            assertEquals(listOf(secondPage), requested)
            state = state.copy(nextPage = 3)
        }
        runOnIdle {
            assertEquals(listOf(secondPage, thirdPage), requested)
            state = state.copy(activeRequestGeneration = 2L)
        }
        runOnIdle {
            assertEquals(listOf(secondPage, thirdPage, FavoritesAutoLoadKey(2L, 3)), requested)
        }
    }
}
