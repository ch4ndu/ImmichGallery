package com.udnahc.immichgallery.ui.component

import com.udnahc.immichgallery.data.model.ImmichPaginationCompatibilityException
import com.udnahc.immichgallery.data.model.SearchResultAssets
import com.udnahc.immichgallery.data.model.nextPageNumberAfter
import com.udnahc.immichgallery.ui.screen.album.AlbumDetailState
import com.udnahc.immichgallery.ui.screen.album.afterPaginationFailure
import com.udnahc.immichgallery.ui.screen.people.PersonDetailState
import com.udnahc.immichgallery.ui.screen.people.afterPaginationFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhotoGridDetailPaginationTest {
    @Test
    fun initialNearEndDoesNotAutoLoadButManualLoadRemainsAvailable() {
        assertFalse(
            canAutoLoadMore(
                hasMore = true,
                isLoadingMore = false,
                canScrollBackward = false,
                lastVisibleIndex = 4,
                totalItemsCount = 5
            )
        )
        assertTrue(canManuallyLoadMore(hasMore = true, isLoadingMore = false))
    }

    @Test
    fun scrolledNearEndAutoLoadsOneEligiblePage() {
        assertTrue(
            canAutoLoadMore(
                hasMore = true,
                isLoadingMore = false,
                canScrollBackward = true,
                lastVisibleIndex = 8,
                totalItemsCount = 10
            )
        )
    }

    @Test
    fun automaticDetailPagingAttemptsEachOwnerPageOnlyOnce() {
        val key = DetailAutoLoadKey(ownerKey = "album:1", nextPage = 2)

        assertTrue(
            shouldAutomaticallyLoadDetailPage(
                shouldLoadMore = true,
                isLoadingMore = false,
                candidate = key,
                lastAttempt = null
            )
        )
        assertFalse(
            shouldAutomaticallyLoadDetailPage(
                shouldLoadMore = true,
                isLoadingMore = false,
                candidate = key,
                lastAttempt = key
            )
        )
        assertTrue(
            shouldAutomaticallyLoadDetailPage(
                shouldLoadMore = true,
                isLoadingMore = false,
                candidate = key.copy(nextPage = 3),
                lastAttempt = key
            )
        )
        assertTrue(
            shouldAutomaticallyLoadDetailPage(
                shouldLoadMore = true,
                isLoadingMore = false,
                candidate = key.copy(ownerKey = "person:1"),
                lastAttempt = key
            )
        )
    }

    @Test
    fun loadingOrExhaustedPagesAreNotEligibleForMoreLoads() {
        assertFalse(
            canAutoLoadMore(
                hasMore = true,
                isLoadingMore = true,
                canScrollBackward = true,
                lastVisibleIndex = 8,
                totalItemsCount = 10
            )
        )
        assertFalse(
            canAutoLoadMore(
                hasMore = false,
                isLoadingMore = false,
                canScrollBackward = true,
                lastVisibleIndex = 8,
                totalItemsCount = 10
            )
        )
        assertFalse(canManuallyLoadMore(hasMore = false, isLoadingMore = false))
    }

    @Test
    fun rejectedCursorStopsPagingWithoutCompletingEitherDetailSource() {
        for (token in listOf("2", "1")) {
            val failure = assertFailsWith<ImmichPaginationCompatibilityException> {
                SearchResultAssets(nextPage = token).nextPageNumberAfter(currentPage = 2)
            }
            val album = AlbumDetailState(nextPage = 2).afterPaginationFailure(failure)
            val person = PersonDetailState(nextPage = 2).afterPaginationFailure(failure)
            assertTrue(album.hasMore)
            assertTrue(person.hasMore)
            assertNull(album.nextPage)
            assertNull(person.nextPage)
        }
        assertEquals(3, SearchResultAssets(nextPage = "3").nextPageNumberAfter(2))
        assertNull(SearchResultAssets().nextPageNumberAfter(2))
    }

    @Test
    fun transientFailurePreservesRetryableCursor() {
        assertEquals(
            DetailPaginationCursor(hasMore = true, nextPage = 2),
            detailPaginationCursorAfterFailure(
                hasMore = true,
                nextPage = 2,
                failure = IllegalStateException("temporary failure")
            )
        )
    }
}
