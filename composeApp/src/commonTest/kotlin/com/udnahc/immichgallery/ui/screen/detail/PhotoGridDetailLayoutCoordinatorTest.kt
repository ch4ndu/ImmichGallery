package com.udnahc.immichgallery.ui.screen.detail

import com.udnahc.immichgallery.data.model.ImmichPaginationCompatibilityException
import com.udnahc.immichgallery.data.repository.SessionStateRepository
import com.udnahc.immichgallery.domain.action.auth.DirectSessionOperationRunner
import com.udnahc.immichgallery.domain.action.auth.RunSessionOperationAction
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetGroupDisplayLabel
import com.udnahc.immichgallery.domain.model.HeaderItem
import com.udnahc.immichgallery.domain.model.AssetType
import com.udnahc.immichgallery.domain.model.DEFAULT_TARGET_ROW_HEIGHT
import com.udnahc.immichgallery.domain.model.DetailMosaicAggregateGeometryEntry
import com.udnahc.immichgallery.domain.model.DetailMosaicArtifacts
import com.udnahc.immichgallery.domain.model.DetailMosaicArtifactsUpsert
import com.udnahc.immichgallery.domain.model.DetailMosaicAssignmentEntry
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheEntry
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheLookup
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheOwnerType
import com.udnahc.immichgallery.domain.model.DetailMosaicSectionGeometryEntry
import com.udnahc.immichgallery.domain.model.GroupSize
import com.udnahc.immichgallery.domain.model.MosaicBandItem
import com.udnahc.immichgallery.domain.model.MosaicBandKind
import com.udnahc.immichgallery.domain.model.MosaicAssignmentCheckpoint
import com.udnahc.immichgallery.domain.model.MosaicBandAssignment
import com.udnahc.immichgallery.domain.model.MosaicLayoutSpec
import com.udnahc.immichgallery.domain.model.MosaicDisplayItemRecord
import com.udnahc.immichgallery.domain.model.MosaicDisplayItemRecordKind
import com.udnahc.immichgallery.domain.model.MosaicOwnerKey
import com.udnahc.immichgallery.domain.model.MosaicRenderEngine
import com.udnahc.immichgallery.domain.model.MosaicSectionGeometryRange
import com.udnahc.immichgallery.domain.model.MosaicSectionComputer
import com.udnahc.immichgallery.domain.model.MosaicSectionRequest
import com.udnahc.immichgallery.domain.model.MosaicSectionResult
import com.udnahc.immichgallery.domain.model.PhotoGridDisplayItem
import com.udnahc.immichgallery.domain.model.PlaceholderItem
import com.udnahc.immichgallery.domain.model.ProgressChunk
import com.udnahc.immichgallery.domain.model.RowItem
import com.udnahc.immichgallery.domain.model.RowItemKind
import com.udnahc.immichgallery.domain.model.RowHeightBounds
import com.udnahc.immichgallery.domain.model.RowHeightScope
import com.udnahc.immichgallery.domain.model.AggregateGeometry
import com.udnahc.immichgallery.domain.model.SectionGeometry
import com.udnahc.immichgallery.domain.model.TimelineDisplayIndex
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.model.buildPhotoGridDisplayIndex
import com.udnahc.immichgallery.domain.model.rowHeightBoundsForViewport
import com.udnahc.immichgallery.ui.screen.people.PersonDetailState
import com.udnahc.immichgallery.ui.screen.people.afterPaginationFailure
import com.udnahc.immichgallery.ui.util.MosaicConfigPreparationCoordinator
import com.udnahc.immichgallery.ui.util.MosaicWorkCancelledException
import com.udnahc.immichgallery.ui.util.MosaicWorkScheduler
import com.udnahc.immichgallery.ui.util.PhotoGridLayoutRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PhotoGridDetailLayoutCoordinatorTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun mosaicIgnoresRowZoomAndStandardRowsStillPersistTheLatestHeight() = runTest {
        var state = coordinatorState(
            assets = List(12) { asset("a$it") },
            viewConfig = ViewConfig(
                mosaicEnabled = true, cacheMosaicResults = false, disableZoomWhenMosaicEnabled = false
            )
        )
        val publishedItems = mutableListOf<List<PhotoGridDisplayItem>>()
        val savedHeights = mutableListOf<Pair<RowHeightScope, Float>>()
        var computations = 0
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform ->
                state = transform(state)
                publishedItems += state.displayItems
            },
            mosaicEngine = CallbackMosaicSectionComputer { computations++ },
            persistTargetRowHeight = { heightScope, height -> savedHeights += heightScope to height }
        )
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        val readyItems = state.displayItems
        val standardHeight = state.targetRowHeight
        val readyComputations = computations
        assertTrue(readyItems.isFinalMosaicGroupDisplay())
        assertTrue(readyComputations > 0)
        publishedItems.clear()

        coordinator.setTargetRowHeight(160f)
        runCurrent()
        coordinator.setTargetRowHeight(180f)
        advanceUntilIdle()
        assertEquals(standardHeight, state.targetRowHeight)
        assertTrue(savedHeights.isEmpty())
        assertTrue(publishedItems.isEmpty())

        coordinator.activateForegroundMosaic()
        advanceUntilIdle()
        assertEquals(readyComputations, computations)
        assertSame(readyItems, state.displayItems)

        coordinator.setViewConfig(state.viewConfig.copy(mosaicEnabled = false))
        advanceUntilIdle()
        assertEquals(standardHeight, state.targetRowHeight)
        coordinator.setTargetRowHeight(160f)
        runCurrent()
        coordinator.setTargetRowHeight(180f)
        runCurrent()
        assertEquals(180f, state.targetRowHeight)
        assertTrue(savedHeights.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf(RowHeightScope.ALBUM_DETAIL to 180f), savedHeights)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun mosaicWithAnInvalidLayoutSpecClearsDisplayWithoutPackingStandardRows() = runTest {
        var state = coordinatorState(
            assets = List(12) { asset("a$it") },
            viewConfig = ViewConfig(mosaicEnabled = true, mosaicColumnCount = 0)
        ).copy(displayItems = listOf(HeaderItem("old", 0, "Old", label = "Old")))
        val publishedItems = mutableListOf<List<PhotoGridDisplayItem>>()
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform ->
                val previousItems = state.displayItems
                state = transform(state)
                if (state.displayItems !== previousItems) publishedItems += state.displayItems
            }
        )

        coordinator.setAvailableWidth(360f)
        advanceUntilIdle()

        assertTrue(publishedItems.isNotEmpty())
        assertTrue(publishedItems.all { it.isEmpty() })
        assertTrue(state.displayItems.isEmpty())
    }

    @Test
    fun onlyRealMosaicBandsAndCompletedMosaicFallbackRowsAreFinal() {
        val band = MosaicBandItem("band", 0, "Group", emptyList(), bandHeight = 80f)
        val row = RowItem("row", 0, "Group", emptyList(), rowHeight = 80f, kind = RowItemKind.MOSAIC_FALLBACK)

        assertTrue(listOf(band).isFinalMosaicGroupDisplay())
        assertTrue(listOf(row).isFinalMosaicGroupDisplay())
        assertTrue(listOf(band, row).isFinalMosaicGroupDisplay())
        assertFalse(listOf(row, band.copy(kind = MosaicBandKind.FALLBACK)).isFinalMosaicGroupDisplay())
        assertFalse(listOf(row.copy(kind = RowItemKind.STANDARD)).isFinalMosaicGroupDisplay())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun failedViewConfigSavePreservesTheReadyLayoutCache() = runTest {
        val originalConfig = ViewConfig(cacheMosaicResults = false)
        var state = coordinatorState(List(12) { asset("a$it") }, originalConfig)
        var computations = 0
        val coordinator = coordinator(this, testScheduler, { state }, { state = it(state) },
            persistViewConfig = { error("settings write failed") },
            mosaicEngine = CallbackMosaicSectionComputer { computations++ })
        coordinator.setAvailableWidth(360f)
        advanceUntilIdle()
        val readyComputations = computations
        assertTrue(readyComputations > 0)
        val readyItems = state.displayItems
        assertTrue(readyItems.any { it is MosaicBandItem || it is RowItem })

        val failure = assertFailsWith<IllegalStateException> {
            coordinator.setViewConfig(originalConfig.copy(mosaicColumnCount = 5))
        }
        assertEquals("settings write failed", failure.message)
        assertEquals(originalConfig, state.viewConfig)

        coordinator.activateForegroundMosaic()
        advanceUntilIdle()
        assertEquals(readyComputations, computations)
        assertEquals(readyItems, state.displayItems)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun groupingInvalidationDispatchesBeforeChangingStateAndPreservesCallOrder() = runTest {
        var state = coordinatorState(assets = multiMonthAssets())
        val coordinator = coordinator(this, testScheduler, { state }, { state = it(state) })
        coordinator.setGroupSize(GroupSize.DAY)
        coordinator.setGroupSize(GroupSize.NONE)

        assertEquals(GroupSize.MONTH, state.groupSize)
        advanceUntilIdle()
        assertEquals(GroupSize.NONE, state.groupSize)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun deactivatedOwnerStopsWorkAndResumesItsCheckpointOnlyAfterActivation() = runTest {
        val computer = PausingMosaicSectionComputer()
        var state = coordinatorState(
            assets = List(12) { asset("a$it") },
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            this, testScheduler, { state }, { state = it(state) }, mosaicEngine = computer
        )
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        runCurrent()
        computer.started.await()

        coordinator.deactivateForegroundMosaic()
        runCurrent()
        coordinator.setScrollInProgress(true)
        coordinator.setScrollInProgress(false)
        advanceUntilIdle()
        assertEquals(1, computer.calls)

        coordinator.activateForegroundMosaic()
        advanceUntilIdle()
        assertEquals(2, computer.calls)
        assertEquals(computer.pausedCheckpoint, computer.resumedCheckpoint)
        assertTrue(state.displayItems.any { it is MosaicBandItem || it is RowItem })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun reactivatedOwnerRetriesFailureAfterBackoffWithoutChangedLayoutInputs() = runTest {
        val computer = FailOnceMosaicSectionComputer()
        var state = coordinatorState(
            assets = List(12) { asset("a$it") },
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            this, testScheduler, { state }, { state = it(state) }, mosaicEngine = computer
        )
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        runCurrent()

        assertEquals(1, computer.computeCalls)
        assertTrue(state.displayItems.any { it is PlaceholderItem })
        advanceTimeBy(100)
        coordinator.deactivateForegroundMosaic()
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, computer.computeCalls)
        assertTrue(state.displayItems.any { it is PlaceholderItem })

        coordinator.activateForegroundMosaic()
        coordinator.setAvailableWidth(360f)
        coordinator.setVisibleBucketIndexes(listOf(0))
        coordinator.setScrollInProgress(false)
        coordinator.handleAssetEmission(state.assets)
        runCurrent()
        advanceTimeBy(249)
        runCurrent()
        assertEquals(1, computer.computeCalls)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, computer.computeCalls)
        assertFalse(state.displayItems.any { it is PlaceholderItem })
        assertEquals(state.assets.map { it.id }.toSet(), state.displayIndex.assetDisplayIndexById.keys)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelledRetryCleanupCannotClearReactivatedOwnersPendingBackoff() = runTest {
        val cancellationObserved = CompletableDeferred<Unit>()
        val releaseCancellation = CompletableDeferred<Unit>()
        var holdCancelledOperation = false
        val sessionOperationRunner = object : SessionOperationRunner by DirectSessionOperationRunner {
            override suspend fun <T> runForOwner(ownerEpoch: Long, block: suspend () -> T): T {
                try {
                    return DirectSessionOperationRunner.runForOwner(ownerEpoch, block)
                } catch (cancellation: CancellationException) {
                    if (holdCancelledOperation) {
                        cancellationObserved.complete(Unit)
                        withContext(NonCancellable) { releaseCancellation.await() }
                    }
                    throw cancellation
                }
            }
        }
        val computer = FailOnceMosaicSectionComputer()
        var state = coordinatorState(
            assets = List(12) { asset("a$it") },
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            this, testScheduler, { state }, { state = it(state) },
            mosaicEngine = computer,
            sessionOperationRunner = sessionOperationRunner
        )
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        runCurrent()
        assertEquals(1, computer.computeCalls)

        holdCancelledOperation = true
        coordinator.deactivateForegroundMosaic()
        runCurrent()
        cancellationObserved.await()
        coordinator.activateForegroundMosaic()
        runCurrent()
        releaseCancellation.complete(Unit)
        runCurrent()

        coordinator.setScrollInProgress(true)
        coordinator.setScrollInProgress(false)
        runCurrent()
        advanceTimeBy(249)
        runCurrent()
        assertEquals(1, computer.computeCalls)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, computer.computeCalls)
        assertFalse(state.displayItems.any { it is PlaceholderItem })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun contentRevisionCannotFlushDeferredOutputFromRemovedDateGroup() = runTest {
        var state = coordinatorState(
            assets = multiMonthAssets(),
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        var changed = false
        val publishedAfterChange = mutableListOf<List<PhotoGridDisplayItem>>()
        lateinit var coordinator: PhotoGridDetailLayoutCoordinator<TestDetailState>
        val computer = CallbackMosaicSectionComputer { request ->
            if (!changed && request.bucketIndex == 0) {
                coordinator.setScrollInProgress(true)
                coordinator.setVisibleBucketIndexes(listOf(2))
            }
        }
        coordinator = this@PhotoGridDetailLayoutCoordinatorTest.coordinator(
            this, testScheduler, { state }, { transform ->
                state = transform(state)
                if (changed) publishedAfterChange += state.displayItems
            }, mosaicEngine = computer
        )
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        runCurrent()
        assertTrue(state.displayIndex.assetDisplayIndexById.keys.none { it.startsWith("mar_") })

        changed = true
        state = state.copy(assets = state.assets.filterNot { it.id.startsWith("mar_") })
        coordinator.handleSyncedContentChange(true)
        coordinator.setScrollInProgress(false)
        advanceUntilIdle()

        assertTrue(publishedAfterChange.isNotEmpty())
        assertTrue(publishedAfterChange.all { items ->
            buildPhotoGridDisplayIndex(items).assetDisplayIndexById.keys.none { it.startsWith("mar_") }
        })
    }

    @Test
    fun batchedGroupReplacementRetainsEqualListAndRejectsAbsentGroups() {
        val first = PlaceholderItem("first", 0, "first", 100f)
        val second = PlaceholderItem("second", 1, "second", 100f)
        val current = listOf(first, second)
        assertSame(current, replaceDetailGroupItems(current, mapOf(0 to listOf(first))))
        assertSame(current, replaceDetailGroupItems(current, mapOf(3 to listOf(first))))
        val replacements = mapOf(0 to listOf(first.copy(estimatedHeight = 120f)), 1 to listOf(second.copy(estimatedHeight = 130f)))
        assertEquals(replacements.values.flatten(), replaceDetailGroupItems(current, replacements))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun progressWithoutExactGeometryDoesNotRepublishIdenticalPlaceholders() = runTest {
        val started = CompletableDeferred<Unit>()
        val emitProgress = CompletableDeferred<Unit>()
        val emitted = CompletableDeferred<Unit>()
        val computer = object : DelegatingTestMosaicSectionComputer() {
            override suspend fun computeSection(
                request: MosaicSectionRequest,
                resumeCheckpoint: MosaicAssignmentCheckpoint?,
                onProgressChunk: suspend (ProgressChunk) -> Unit,
                onCheckpoint: suspend (MosaicAssignmentCheckpoint) -> Unit,
                shouldContinue: () -> Unit
            ): MosaicSectionResult {
                started.complete(Unit)
                emitProgress.await()
                repeat(3) { emitPartial(request, onCheckpoint, onProgressChunk) }
                emitted.complete(Unit)
                awaitCancellation()
            }
        }
        var state = coordinatorState(
            List(12) { asset("a$it") }, ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        var publications = 0
        val coordinator = coordinator(this, testScheduler, { state }, { transform ->
            val next = transform(state)
            if (next !== state) publications++
            state = next
        }, mosaicEngine = computer)
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        runCurrent()
        started.await()
        val initialPublications = publications
        emitProgress.complete(Unit)
        runCurrent()
        emitted.await()

        assertEquals(initialPublications, publications)
        coordinator.deactivateForegroundMosaic()
        advanceUntilIdle()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun unchangedSyncDoesNotRebuildDisplayItems() = runTest {
        var state = coordinatorState(assets = listOf(asset("a")))
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) }
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()
        val rendered = state.displayItems

        coordinator.handleSyncedContentChange(changed = false)
        advanceUntilIdle()

        assertEquals(rendered, state.displayItems)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun changedSyncRebuildsDisplayItemsForNewAssets() = runTest {
        var state = coordinatorState(assets = listOf(asset("a")))
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) }
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()
        val initialItems = state.displayItems

        state = state.copy(assets = listOf(asset("a"), asset("b")))
        coordinator.handleSyncedContentChange(changed = true)
        advanceUntilIdle()

        assertNotEquals(initialItems, state.displayItems)
        assertEquals(1, state.displayIndex.assetDisplayIndexById["b"])
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun standardAlbumRowsFollowWarmMembershipThenPagingAndOrderOnlyRefresh() = runTest {
        val early = asset("early", "2026-05-10")
        val middle = asset("middle", "2026-05-11")
        val late = asset("late", "2026-06-10")
        var state = coordinatorState(assets = listOf(early, middle))
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM
        )
        fun rowIds() = state.displayItems.filterIsInstance<RowItem>()
            .flatMap { row -> row.photos.map { it.asset.id } }

        coordinator.setGroupSize(GroupSize.DAY)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()
        assertEquals(listOf("early", "middle"), rowIds())

        state = state.copy(assets = listOf(early, middle, late))
        coordinator.handleSyncedContentChange(changed = true)
        advanceUntilIdle()
        assertEquals(listOf("early", "middle", "late"), rowIds())

        state = state.copy(assets = listOf(late, middle, early))
        coordinator.handleSyncedContentChange(changed = true)
        advanceUntilIdle()
        assertEquals(listOf("late", "middle", "early"), rowIds())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun persistentCacheIsReadWhenOwnerSnapshotIsComplete() = runTest {
        var readCount = 0
        var state = coordinatorState(
            assets = listOf(asset("a"), asset("b"), asset("c"), asset("d")),
            viewConfig = ViewConfig(mosaicEnabled = true)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            isPersistentCacheComplete = { true },
            readPersistentCache = {
                readCount++
                emptyList()
            }
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        assertEquals(1, readCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun persistentCacheIsSkippedWhenOwnerSnapshotIsIncomplete() = runTest {
        var readCount = 0
        var state = coordinatorState(
            assets = listOf(asset("a"), asset("b"), asset("c"), asset("d")),
            viewConfig = ViewConfig(mosaicEnabled = true)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.PERSON,
            isPersistentCacheComplete = { false },
            readPersistentCache = {
                readCount++
                emptyList()
            }
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        assertEquals(0, readCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun persistentCacheWriteRunsWhenOwnerSnapshotIsComplete() = runTest {
        var writeCount = 0
        var state = coordinatorState(
            assets = List(6) { index -> asset("a$index") },
            viewConfig = ViewConfig(mosaicEnabled = true)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            isPersistentCacheComplete = { true },
            upsertPersistentCache = {
                writeCount++
            }
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        assertEquals(1, writeCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun persistentCacheWriteIsSkippedWhenOwnerSnapshotIsIncomplete() = runTest {
        var writeCount = 0
        var state = coordinatorState(
            assets = List(6) { index -> asset("a$index") },
            viewConfig = ViewConfig(mosaicEnabled = true)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.PERSON,
            isPersistentCacheComplete = { false },
            upsertPersistentCache = {
                writeCount++
            }
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        assertEquals(0, writeCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun rejectedRefreshBlocksInFlightMosaicWritesAndExplicitPreparation() = runTest {
        var source = PersonDetailState(hasMore = false, nextPage = null)
        var state = coordinatorState(assets = List(6) { asset("a$it") }, viewConfig = ViewConfig())
        val writes = mutableListOf<DetailMosaicArtifactsUpsert>()
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.PERSON,
            isPersistentCacheComplete = { !source.hasMore },
            mosaicEngine = CallbackMosaicSectionComputer {
                source = source.afterPaginationFailure(ImmichPaginationCompatibilityException())
            },
            upsertPersistentArtifacts = { writes += it }
        )
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        assertTrue(state.displayItems.isFinalMosaicGroupDisplay())
        assertTrue(coordinator.prepareMosaicViewConfig(state.viewConfig).isFailure)
        assertTrue(writes.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun sessionMutationCancelsScheduledLayoutBeforeOldArtifactsCanCommit() = runTest {
        val oldAssets = List(6) { index -> asset("old_$index") }
        val newAssets = List(6) { index -> asset("new_$index") }
        val cacheReadStarted = CompletableDeferred<Unit>()
        val releaseCacheRead = CompletableDeferred<Unit>()
        val writes = mutableListOf<DetailMosaicArtifactsUpsert>()
        val sessionStateRepository = SessionStateRepository()
        var state = coordinatorState(
            assets = oldAssets,
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = true)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            readPersistentArtifacts = { _, _, _ ->
                cacheReadStarted.complete(Unit)
                releaseCacheRead.await()
                DetailMosaicArtifacts()
            },
            upsertPersistentArtifacts = { writes += it },
            sessionOperationRunner = RunSessionOperationAction(sessionStateRepository)
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        runCurrent()
        cacheReadStarted.await()

        val mutation = async {
            sessionStateRepository.mutate {
                state = state.copy(assets = newAssets)
            }
        }
        mutation.await()
        releaseCacheRead.complete(Unit)
        advanceUntilIdle()

        assertTrue(writes.isEmpty())
        assertTrue(state.displayIndex.assetDisplayIndexById.keys.none { it.startsWith("old_") })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun sessionMutationAwaitsSchedulerExecutionAndRejectsLateProgress() = runTest {
        val oldAssets = List(12) { index -> asset("old_$index") }
        val newAssets = List(12) { index -> asset("new_$index") }
        val mosaicComputer = LateProgressMosaicSectionComputer()
        val sessionStateRepository = SessionStateRepository()
        var countLateUpdates = false
        var lateUpdateCount = 0
        var mutationObservedExecutionFinished = false
        var state = coordinatorState(
            assets = oldAssets,
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform ->
                val next = transform(state)
                if (countLateUpdates && next.displayItems != state.displayItems) {
                    lateUpdateCount += 1
                }
                state = next
            },
            mosaicEngine = mosaicComputer,
            sessionOperationRunner = RunSessionOperationAction(sessionStateRepository)
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        runCurrent()
        mosaicComputer.executionStarted.await()

        countLateUpdates = true
        val mutation = async {
            sessionStateRepository.mutate {
                mutationObservedExecutionFinished = mosaicComputer.executionFinished.isCompleted
                state = state.copy(
                    assets = newAssets,
                    displayItems = emptyList(),
                    displayIndex = TimelineDisplayIndex()
                )
            }
        }
        runCurrent()

        assertFalse(mutation.isCompleted)
        assertFalse(mosaicComputer.executionFinished.isCompleted)

        mosaicComputer.releaseExecution.complete(Unit)
        advanceUntilIdle()
        mutation.await()

        assertTrue(mosaicComputer.progressCallbackAttempted.isCompleted)
        assertTrue(mosaicComputer.executionFinished.isCompleted)
        assertTrue(mutationObservedExecutionFinished)
        assertEquals(0, lateUpdateCount)
        assertTrue(state.displayItems.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resumedLayoutCapturesSnapshotOnlyAfterSessionOperationAdmission() = runTest {
        val oldAssets = List(12) { index -> asset("old_$index") }
        val newAssets = List(12) { index -> asset("new_$index") }
        // Viewport, width, and asset invalidations now enter the session gate
        // before the initial layout, compute, and resume operations.
        val sessionOperationRunner = GatedSessionOperationRunner(gatedInvocation = 6)
        val writes = mutableListOf<DetailMosaicArtifactsUpsert>()
        var state = coordinatorState(
            assets = oldAssets,
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = true)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            upsertPersistentArtifacts = { writes += it },
            mosaicEngine = FailOnceMosaicSectionComputer(),
            sessionOperationRunner = sessionOperationRunner
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceTimeBy(5_000)
        runCurrent()
        sessionOperationRunner.awaitGatedInvocation()

        state = state.copy(assets = newAssets)
        sessionOperationRunner.release()
        advanceUntilIdle()

        assertTrue(writes.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun idleStartupComputesOnlyTheVisibleGroupAndNeighbor() = runTest {
        val mosaicComputer = RecordingMosaicSectionComputer()
        var state = coordinatorState(
            assets = multiMonthAssets(),
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            mosaicEngine = mosaicComputer
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        assertEquals(listOf(0, 1), mosaicComputer.groupIndexes)
        assertEquals(true, state.displayItems.any { it is PlaceholderItem && it.bucketIndex == 2 })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun scrollSettlingDoesNotWarmEveryIncompleteGroup() = runTest {
        val mosaicComputer = RecordingMosaicSectionComputer()
        var state = coordinatorState(
            assets = multiMonthAssets(),
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            mosaicEngine = mosaicComputer
        )

        coordinator.setScrollInProgress(true)
        coordinator.setVisibleBucketIndexes(listOf(0))
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        coordinator.setScrollInProgress(false)
        advanceTimeBy(120)
        advanceUntilIdle()

        assertEquals(listOf(0, 1), mosaicComputer.groupIndexes)
        assertEquals(true, state.displayItems.any { it is PlaceholderItem && it.bucketIndex == 2 })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun movingVisibilitySchedulesTheNextMosaicWindow() = runTest {
        val mosaicComputer = RecordingMosaicSectionComputer()
        var state = coordinatorState(
            assets = multiMonthAssets(),
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            mosaicEngine = mosaicComputer
        )

        coordinator.setScrollInProgress(true)
        coordinator.setVisibleBucketIndexes(listOf(0))
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        assertEquals(listOf(0, 1), mosaicComputer.groupIndexes)

        coordinator.setVisibleBucketIndexes(listOf(1))
        advanceUntilIdle()

        assertEquals(listOf(0, 1, 2), mosaicComputer.groupIndexes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun configPreparationCancellationKeepsReadyDisplayItems() = runTest {
        val assets = multiMonthAssets()
        var state = coordinatorState(
            assets = assets,
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = true)
        )
        val preparationCoordinator = MosaicConfigPreparationCoordinator()
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            mosaicConfigPreparationCoordinator = preparationCoordinator
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()
        val readyItems = state.displayItems
        assertTrue(readyItems.any { it is MosaicBandItem || it is RowItem })

        preparationCoordinator.cancelObsoleteWork()
        advanceUntilIdle()

        assertEquals(readyItems, state.displayItems)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun invalidatingSettersWaitForRuntimeStateTransactionBeforeSchedulingReplacement() = runTest {
        val runtimeStateMutex = Mutex(locked = true)
        val mosaicComputer = RecordingMosaicSectionComputer()
        var state = coordinatorState(
            assets = List(6) { index -> asset("a$index") },
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            mosaicEngine = mosaicComputer,
            mosaicRuntimeStateMutex = runtimeStateMutex
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.setGroupSize(GroupSize.DAY)
        runCurrent()

        assertEquals(0f, state.availableWidth)
        assertEquals(GroupSize.MONTH, state.groupSize)
        assertTrue(state.displayItems.isEmpty())
        assertTrue(mosaicComputer.groupIndexes.isEmpty())

        runtimeStateMutex.unlock()
        advanceUntilIdle()

        assertEquals(360f, state.availableWidth)
        assertEquals(GroupSize.DAY, state.groupSize)
        assertTrue(state.displayItems.any { it is MosaicBandItem || it is PlaceholderItem || it is RowItem })
        assertEquals(listOf(0), mosaicComputer.groupIndexes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun assetInvalidationWaitsForRuntimeStateTransactionBeforeReplacementLayout() = runTest {
        val runtimeStateMutex = Mutex()
        val oldAssets = List(6) { index -> asset("old_$index") }
        val newAssets = List(6) { index -> asset("new_$index") }
        var state = coordinatorState(
            assets = oldAssets,
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            mosaicRuntimeStateMutex = runtimeStateMutex
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()
        val oldItems = state.displayItems
        assertTrue(oldItems.any { item ->
            item is MosaicBandItem && item.tiles.any { it.photo.asset.id.startsWith("old_") } ||
                    item is RowItem && item.photos.any { it.asset.id.startsWith("old_") }
        })

        runtimeStateMutex.lock()
        state = state.copy(assets = newAssets)
        coordinator.handleSyncedContentChange(changed = true)
        runCurrent()

        assertEquals(oldItems, state.displayItems)

        runtimeStateMutex.unlock()
        advanceUntilIdle()

        assertTrue(state.displayIndex.assetDisplayIndexById.keys.none { it.startsWith("old_") })
        assertTrue(state.displayIndex.assetDisplayIndexById.keys.any { it.startsWith("new_") })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun configPreparationCancellationSerializesWithReplacementLayoutTransaction() = runTest {
        val runtimeStateMutex = Mutex(locked = true)
        val preparationCoordinator = MosaicConfigPreparationCoordinator()
        var state = coordinatorState(
            assets = List(6) { index -> asset("a$index") },
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            mosaicConfigPreparationCoordinator = preparationCoordinator,
            mosaicRuntimeStateMutex = runtimeStateMutex
        )

        val cancellation = async {
            preparationCoordinator.cancelObsoleteWork()
        }
        runCurrent()
        assertFalse(cancellation.isCompleted)

        coordinator.setAvailableWidth(360f)
        runCurrent()
        assertEquals(0f, state.availableWidth)

        runtimeStateMutex.unlock()
        advanceUntilIdle()

        cancellation.await()
        assertEquals(360f, state.availableWidth)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun offscreenRuntimePlaceholderUsesCachedHeightWhenAvailable() = runTest {
        val cachedHeight = 777f
        val assets = multiMonthAssets()
        var state = coordinatorState(
            assets = assets,
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = true)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            readPersistentArtifacts = { _, _, _ ->
                detailArtifacts(
                    ownerAssets = assets,
                    sectionIndex = 2,
                    sectionKey = "month:2026-01",
                    sectionAssets = assets.filter { it.id.startsWith("jan_") },
                    placeholderHeight = cachedHeight,
                    includeDisplayCache = false
                )
            }
        )

        coordinator.setScrollInProgress(true)
        coordinator.setVisibleBucketIndexes(listOf(0))
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        val placeholder = state.displayItems
            .filterIsInstance<PlaceholderItem>()
            .first { it.bucketIndex == 2 }
        assertEquals(cachedHeight, placeholder.estimatedHeight)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun sectionGeometryIsUsedWhenAggregateGeometryIsMissing() = runTest {
        val cachedHeight = 777f
        val assets = multiMonthAssets()
        var state = coordinatorState(
            assets = assets,
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = true)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            readPersistentArtifacts = { _, _, _ ->
                detailArtifacts(
                    ownerAssets = assets,
                    sectionIndex = 2,
                    sectionKey = "month:2026-01",
                    sectionAssets = assets.filter { it.id.startsWith("jan_") },
                    placeholderHeight = cachedHeight,
                    includeAggregateGeometry = false,
                    includeDisplayCache = false
                )
            }
        )

        coordinator.setScrollInProgress(true)
        coordinator.setVisibleBucketIndexes(listOf(0))
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        val placeholder = state.displayItems
            .filterIsInstance<PlaceholderItem>()
            .first { it.bucketIndex == 2 }
        assertEquals(cachedHeight, placeholder.estimatedHeight)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheDisabledDoesNotReadPersistentArtifactsAndStillComputesRuntimeMosaic() = runTest {
        var readCount = 0
        var writeCount = 0
        var state = coordinatorState(
            assets = List(8) { index -> asset("a$index") },
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            readPersistentArtifacts = { _, _, _ ->
                readCount++
                DetailMosaicArtifacts()
            },
            upsertPersistentArtifacts = {
                writeCount++
            }
        )

        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        assertEquals(0, readCount)
        assertEquals(0, writeCount)
        assertEquals(true, state.displayItems.hasMosaicFallbackRows())
        assertTrue(state.displayItems.any { it is MosaicBandItem || it is PlaceholderItem || it is RowItem })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun incompleteRuntimeMosaicGroupResumesFromCheckpointWhenScrollSettles() = runTest {
        val mosaicComputer = CancelOnceMosaicSectionComputer()
        var state = coordinatorState(
            assets = List(12) { index -> asset("a$index") },
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            mosaicEngine = mosaicComputer
        )

        coordinator.setScrollInProgress(true)
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        assertEquals(2, mosaicComputer.computeCalls)
        assertEquals(true, mosaicComputer.receivedResumeCheckpoint)

        coordinator.setScrollInProgress(false)
        advanceUntilIdle()

        assertEquals(2, mosaicComputer.computeCalls)
        assertEquals(true, mosaicComputer.receivedResumeCheckpoint)
        assertEquals(true, state.displayItems.hasMosaicFallbackRows())
        assertTrue(state.displayItems.any { it is MosaicBandItem || it is PlaceholderItem || it is RowItem })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun retryableRuntimeFallbackIsRecomputedInsteadOfBecomingFinalDisplayCache() = runTest {
        val mosaicComputer = FailOnceMosaicSectionComputer()
        var state = coordinatorState(
            assets = List(12) { index -> asset("a$index") },
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = false)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            mosaicEngine = mosaicComputer
        )

        coordinator.setScrollInProgress(true)
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        assertEquals(2, mosaicComputer.computeCalls)
        assertEquals(true, state.displayItems.hasMosaicFallbackRows())

        coordinator.setScrollInProgress(false)
        advanceUntilIdle()

        assertEquals(2, mosaicComputer.computeCalls)
        assertEquals(true, state.displayItems.hasMosaicFallbackRows())
        assertTrue(state.displayItems.any { it is MosaicBandItem || it is PlaceholderItem || it is RowItem })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stalePersistentArtifactsForAnotherColumnCountDoNotProvidePlaceholderHeight() = runTest {
        val staleHeight = 777f
        val assets = multiMonthAssets()
        var state = coordinatorState(
            assets = assets,
            viewConfig = ViewConfig(mosaicEnabled = true, cacheMosaicResults = true, mosaicColumnCount = 4)
        )
        val coordinator = coordinator(
            scope = this,
            scheduler = testScheduler,
            getState = { state },
            updateState = { transform -> state = transform(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            readPersistentArtifacts = { _, _, _ ->
                detailArtifacts(
                    ownerAssets = assets,
                    sectionIndex = 2,
                    sectionKey = "month:2026-01",
                    sectionAssets = assets.filter { it.id.startsWith("jan_") },
                    placeholderHeight = staleHeight,
                    columnCount = 3
                )
            }
        )

        coordinator.setScrollInProgress(true)
        coordinator.setVisibleBucketIndexes(listOf(0))
        coordinator.setAvailableViewportHeight(600f)
        coordinator.setAvailableWidth(360f)
        coordinator.handleAssetEmission(state.assets)
        advanceUntilIdle()

        val placeholder = state.displayItems
            .filterIsInstance<PlaceholderItem>()
            .first { it.bucketIndex == 2 }
        assertNotEquals(staleHeight, placeholder.estimatedHeight)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun preemptedSchedulerTokenRetainsTheLastCheckpointForTheSameLayout() = runTest {
        val scheduler = MosaicWorkScheduler(scope = this)
        val computer = PausingMosaicSectionComputer()
        var state = coordinatorState(List(12) { asset("a$it") }, ViewConfig(cacheMosaicResults = false))
        val coordinator = coordinator(this, testScheduler, { state }, { state = it(state) },
            mosaicEngine = computer, workScheduler = scheduler)
        coordinator.setAvailableWidth(360f)
        runCurrent()
        computer.started.await()
        scheduler.cancelOwner("test")
        advanceUntilIdle()
        assertEquals(2, computer.calls)
        assertTrue(checkNotNull(computer.pausedCheckpoint).sourceIndex > 0)
        assertEquals(computer.pausedCheckpoint, computer.resumedCheckpoint)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun invalidatedSessionGenerationCannotPublishItsLateCheckpoint() = runTest {
        val computer = PausingMosaicSectionComputer()
        val sessions = SessionStateRepository()
        var state = coordinatorState(List(12) { asset("a$it") }, ViewConfig(cacheMosaicResults = false))
        val coordinator = coordinator(this, testScheduler, { state }, { state = it(state) },
            mosaicEngine = computer, sessionOperationRunner = RunSessionOperationAction(sessions))
        coordinator.setAvailableWidth(360f)
        runCurrent()
        computer.started.await()

        // Failed replacement keeps the owner but invalidates all work from its former generation.
        val failure = runCatching { sessions.mutate { error("replacement failed") } }
        assertTrue(failure.isFailure)
        assertTrue(state.displayItems.none { it is MosaicBandItem || it is RowItem })
        coordinator.activateForegroundMosaic()
        advanceUntilIdle()
        assertEquals(2, computer.calls)
        assertEquals(0, computer.resumedCheckpoint?.sourceIndex)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun supersededArtifactReadCannotPruneReplacementGroupsOrStartGroupWork() = runTest {
        val release = CompletableDeferred<Unit>()
        val reading = CompletableDeferred<Unit>()
        val computed = mutableListOf<Float>()
        var state = coordinatorState(multiMonthAssets(), ViewConfig())
        val coordinator = coordinator(this, testScheduler, { state }, { state = it(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            readPersistentArtifacts = { _, _, _ ->
                if (!reading.isCompleted) {
                    reading.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
                DetailMosaicArtifacts()
            },
            mosaicEngine = CallbackMosaicSectionComputer { computed += it.displayLayoutSpec.availableWidth })
        coordinator.setAvailableWidth(360f)
        runCurrent()
        reading.await()
        coordinator.setAvailableWidth(480f)
        runCurrent()
        assertEquals(listOf(480f, 480f), computed)
        release.complete(Unit)
        runCurrent()
        // The offscreen group keeps the full display cache incomplete. Re-entering must hit
        // the two replacement group caches, even after the old width's read returns.
        coordinator.activateForegroundMosaic()
        advanceUntilIdle()
        assertEquals(listOf(480f, 480f), computed)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun placeholderHeadersRetainDisplayLabelsAndArtifactReadsUseTheFullOwnerFingerprint() = runTest {
        val assets = multiMonthAssets() + asset("undated", createdAt = "")
        val lookups = mutableListOf<Triple<String, Int, Int>>()
        var state = coordinatorState(assets, ViewConfig())
        val coordinator = coordinator(this, testScheduler, { state }, { state = it(state) },
            cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
            readPersistentArtifacts = { lookup, version, fingerprint ->
                lookups += Triple(fingerprint, version, lookup.displayVersion)
                DetailMosaicArtifacts()
            })
        coordinator.setAvailableWidth(360f)
        advanceUntilIdle()
        val pending = state.displayItems.filterIsInstance<PlaceholderItem>().map { it.bucketIndex }.toSet()
        val headers = state.displayItems.filterIsInstance<HeaderItem>()
        assertEquals(4, headers.size)
        assertEquals(4, headers.distinctBy { it.bucketIndex }.size)
        assertEquals(listOf(AssetGroupDisplayLabel.Month(2026, 1), AssetGroupDisplayLabel.UnknownDate),
            headers.filter { it.bucketIndex in pending }.map { it.assetGroupDisplayLabel })

        val runtimeReads = lookups.size
        assertTrue(runtimeReads > 0)
        coordinator.prepareMosaicViewConfig(ViewConfig()).getOrThrow()
        assertTrue(lookups.size > runtimeReads)
        assertEquals(listOf(Triple(assets.detailPersistentFingerprint(), 2, 2)), lookups.distinct())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun visibilityWakesSleepingRetryWithoutShorteningFailedGroupDeadline() = runTest {
        val attempts = mutableListOf<Pair<Int, Long>>()
        val engine = CallbackMosaicSectionComputer { request ->
            attempts += request.bucketIndex to testScheduler.currentTime
            if (attempts.size == 1) error("retry the first group")
        }
        var state = coordinatorState(multiMonthAssets(), ViewConfig(cacheMosaicResults = false))
        val coordinator = coordinator(this, testScheduler, { state }, { state = it(state) }, mosaicEngine = engine)
        coordinator.setAvailableWidth(360f)
        runCurrent()
        assertEquals(listOf(0 to 0L, 1 to 0L), attempts)
        advanceTimeBy(40)
        coordinator.setVisibleBucketIndexes(listOf(1, 2))
        runCurrent()
        assertEquals(2 to 40L, attempts.last())
        advanceTimeBy(209)
        runCurrent()
        assertEquals(listOf(0L), attempts.filter { it.first == 0 }.map { it.second })
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(0L, 250L), attempts.filter { it.first == 0 }.map { it.second })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun coordinator(
        scope: CoroutineScope,
        scheduler: TestCoroutineScheduler,
        getState: () -> TestDetailState,
        updateState: ((TestDetailState) -> TestDetailState) -> Unit,
        cacheOwnerType: DetailMosaicCacheOwnerType? = null,
        isPersistentCacheComplete: () -> Boolean = { true },
        readPersistentCache: suspend (DetailMosaicCacheLookup) -> List<DetailMosaicCacheEntry> = { emptyList() },
        upsertPersistentCache: suspend (DetailMosaicCacheEntry) -> Unit = {},
        readPersistentArtifacts: suspend (DetailMosaicCacheLookup, Int, String) -> DetailMosaicArtifacts = { lookup, _, _ ->
            DetailMosaicArtifacts(displayCache = readPersistentCache(lookup))
        },
        upsertPersistentArtifacts: suspend (DetailMosaicArtifactsUpsert) -> Unit = { artifacts ->
            artifacts.displayCache.forEach { upsertPersistentCache(it) }
        },
        mosaicEngine: MosaicSectionComputer = MosaicRenderEngine(),
        persistViewConfig: suspend (ViewConfig) -> Unit = {},
        persistTargetRowHeight: suspend (RowHeightScope, Float) -> Unit = { _, _ -> },
        mosaicConfigPreparationCoordinator: MosaicConfigPreparationCoordinator = MosaicConfigPreparationCoordinator(),
        sessionOperationRunner: SessionOperationRunner? = null,
        mosaicRuntimeStateMutex: Mutex = Mutex(),
        workScheduler: MosaicWorkScheduler = MosaicWorkScheduler(scope = scope)
    ): PhotoGridDetailLayoutCoordinator<TestDetailState> =
        PhotoGridDetailLayoutCoordinator(
            scope = scope,
            hasSavedTargetRowHeight = true,
            savedTargetRowHeight = DEFAULT_TARGET_ROW_HEIGHT,
            targetRowHeightScope = RowHeightScope.ALBUM_DETAIL,
            ownerKey = "test",
            logTag = "PhotoGridDetailLayoutCoordinatorTest",
            mosaicConfigPreparationCoordinator = mosaicConfigPreparationCoordinator,
            mosaicWorkScheduler = workScheduler,
            getState = getState,
            updateState = updateState,
            snapshotOf = { it.asCoordinatorSnapshot() },
            withAvailableWidth = { state, width, target -> state.copy(availableWidth = width, targetRowHeight = target) },
            withViewportHeight = { state, target, bounds -> state.copy(targetRowHeight = target, rowHeightBounds = bounds) },
            withTargetRowHeight = { state, target -> state.copy(targetRowHeight = target) },
            withGroupSize = { state, groupSize -> state.copy(groupSize = groupSize) },
            withViewConfig = { state, viewConfig -> state.copy(viewConfig = viewConfig) },
            withDisplayItems = { state, items -> state.withDisplayItems(items) },
            persistTargetRowHeight = persistTargetRowHeight,
            persistViewConfig = persistViewConfig,
            cacheOwnerType = cacheOwnerType,
            cacheOwnerId = "test",
            isPersistentCacheComplete = isPersistentCacheComplete,
            readPersistentCache = readPersistentCache,
            upsertPersistentCache = upsertPersistentCache,
            readPersistentArtifacts = readPersistentArtifacts,
            upsertPersistentArtifacts = upsertPersistentArtifacts,
            mosaicEngine = mosaicEngine,
            layoutRunner = PhotoGridLayoutRunner(scope, StandardTestDispatcher(scheduler)),
            rowHeightPersistenceRunner = PhotoGridLayoutRunner(scope, StandardTestDispatcher(scheduler)),
            backgroundDispatcher = StandardTestDispatcher(scheduler),
            ioDispatcher = StandardTestDispatcher(scheduler),
            sessionOperationRunner = sessionOperationRunner
                ?: com.udnahc.immichgallery.domain.action.auth.DirectSessionOperationRunner,
            mosaicRuntimeStateMutex = mosaicRuntimeStateMutex,
            timeSource = scheduler.timeSource
        ).also { it.activateForegroundMosaic() }

    private fun TestDetailState.asCoordinatorSnapshot(): PhotoGridDetailLayoutSnapshot =
        PhotoGridDetailLayoutSnapshot(
            assets = assets,
            availableWidth = availableWidth,
            targetRowHeight = targetRowHeight,
            rowHeightBounds = rowHeightBounds,
            groupSize = groupSize,
            viewConfig = viewConfig,
            displayItems = displayItems
        )

    private fun TestDetailState.withDisplayItems(items: List<PhotoGridDisplayItem>): TestDetailState =
        copy(
            displayItems = items,
            displayIndex = buildPhotoGridDisplayIndex(items)
        )

    private fun coordinatorState(
        assets: List<Asset>,
        viewConfig: ViewConfig = ViewConfig(mosaicEnabled = false)
    ): TestDetailState =
        TestDetailState(assets = assets, viewConfig = viewConfig)

    private fun multiMonthAssets(): List<Asset> =
        listOf(
            List(6) { index -> asset("jan_$index", createdAt = "2026-01-15T12:00:00Z") },
            List(6) { index -> asset("feb_$index", createdAt = "2026-02-15T12:00:00Z") },
            List(6) { index -> asset("mar_$index", createdAt = "2026-03-15T12:00:00Z") }
        ).flatten()

    private fun detailCacheEntry(
        sectionIndex: Int,
        sectionKey: String,
        assets: List<Asset>,
        placeholderHeight: Float,
        columnCount: Int = 4
    ): DetailMosaicCacheEntry =
        DetailMosaicCacheEntry(
            ownerType = DetailMosaicCacheOwnerType.ALBUM,
            ownerId = "test",
            groupSize = GroupSize.MONTH,
            columnCount = columnCount,
            sectionIndex = sectionIndex,
            sectionKey = sectionKey,
            familiesKey = "four|five|six",
            assetFingerprint = assets.detailPersistentFingerprint(),
            availableWidthKey = 360,
            cellHeightKey = 6000,
            maxRowHeightKey = 60000,
            spacingKey = 400,
            displayVersion = DETAIL_MOSAIC_DISPLAY_CACHE_VERSION,
            displayRecords = listOf(
                MosaicDisplayItemRecord(
                    kind = MosaicDisplayItemRecordKind.MOSAIC_FALLBACK_ROW,
                    sourceStartIndex = 0,
                    sourceCount = assets.size,
                    height = placeholderHeight,
                    assetIds = assets.map { it.id }
                )
            ),
            displayItemCount = 1,
            placeholderHeight = placeholderHeight,
            updatedAt = 0L
        )

    private fun detailArtifacts(
        ownerAssets: List<Asset>,
        sectionIndex: Int,
        sectionKey: String,
        sectionAssets: List<Asset>,
        placeholderHeight: Float,
        columnCount: Int = 4,
        includeDisplayCache: Boolean = true,
        includeAggregateGeometry: Boolean = true
    ): DetailMosaicArtifacts {
        val sectionFingerprint = sectionAssets.detailPersistentFingerprint()
        return DetailMosaicArtifacts(
            assignments = listOf(
                DetailMosaicAssignmentEntry(
                    ownerType = DetailMosaicCacheOwnerType.ALBUM,
                    ownerId = "test",
                    groupSize = GroupSize.MONTH,
                    columnCount = columnCount,
                    sectionIndex = sectionIndex,
                    sectionKey = sectionKey,
                    familiesKey = "four|five|six",
                    assetFingerprint = sectionFingerprint,
                    assignments = emptyList(),
                    updatedAt = 0L
                )
            ),
            displayCache = if (includeDisplayCache) listOf(
                detailCacheEntry(
                    sectionIndex = sectionIndex,
                    sectionKey = sectionKey,
                    assets = sectionAssets,
                    placeholderHeight = placeholderHeight,
                    columnCount = columnCount
                )
            ) else emptyList(),
            sectionGeometry = listOf(
                DetailMosaicSectionGeometryEntry(
                    ownerType = DetailMosaicCacheOwnerType.ALBUM,
                    ownerId = "test",
                    groupSize = GroupSize.MONTH,
                    columnCount = columnCount,
                    sectionIndex = sectionIndex,
                    sectionKey = sectionKey,
                    familiesKey = "four|five|six",
                    assetFingerprint = sectionFingerprint,
                    availableWidthKey = 360,
                    cellHeightKey = 6000,
                    maxRowHeightKey = 60000,
                    spacingKey = 400,
                    geometryVersion = DETAIL_MOSAIC_GEOMETRY_VERSION,
                    placeholderHeight = placeholderHeight,
                    displayItemCount = 1,
                    ranges = listOf(
                        MosaicSectionGeometryRange(
                            sourceStartIndex = 0,
                            sourceCount = sectionAssets.size,
                            height = placeholderHeight
                        )
                    ),
                    updatedAt = 0L
                )
            ),
            aggregateGeometry = if (includeAggregateGeometry) DetailMosaicAggregateGeometryEntry(
                ownerType = DetailMosaicCacheOwnerType.ALBUM,
                ownerId = "test",
                groupSize = GroupSize.MONTH,
                columnCount = columnCount,
                familiesKey = "four|five|six",
                assetFingerprint = ownerAssets.detailPersistentFingerprint(),
                availableWidthKey = 360,
                cellHeightKey = 6000,
                maxRowHeightKey = 60000,
                spacingKey = 400,
                geometryVersion = DETAIL_MOSAIC_GEOMETRY_VERSION,
                placeholderHeight = placeholderHeight,
                displayItemCount = 1,
                updatedAt = 0L
            ) else null
        )
    }

    private fun List<Asset>.detailPersistentFingerprint(): String {
        var hash = -3750763034362895579L
        forEach { asset ->
            hash = hash.update(asset.id)
            hash = hash.update(asset.type.name)
            hash = hash.update(asset.fileName)
            hash = hash.update(asset.createdAt)
            hash = hash.update(asset.isFavorite.toString())
            hash = hash.update(asset.stackCount.toString())
            hash = hash.update(asset.aspectRatio.toString())
            hash = hash.update(asset.isEdited.toString())
        }
        return hash.toULong().toString(16)
    }

    private fun Long.update(value: String): Long {
        var hash = this
        value.forEach { char ->
            hash = hash xor char.code.toLong()
            hash *= 1099511628211L
        }
        hash = hash xor '|'.code.toLong()
        hash *= 1099511628211L
        return hash
    }

    private fun asset(
        id: String,
        createdAt: String = "2026-01-01T00:00:00Z"
    ): Asset =
        Asset(
            id = id,
            type = AssetType.IMAGE,
            fileName = "$id.jpg",
            createdAt = createdAt,
            thumbnailUrl = "thumb/$id",
            originalUrl = "original/$id",
            aspectRatio = 1f
        )
}

private data class TestDetailState(
    val assets: List<Asset>,
    val availableWidth: Float = 0f,
    val targetRowHeight: Float = DEFAULT_TARGET_ROW_HEIGHT,
    val rowHeightBounds: RowHeightBounds = rowHeightBoundsForViewport(0f),
    val groupSize: GroupSize = GroupSize.MONTH,
    val viewConfig: ViewConfig = ViewConfig(mosaicEnabled = false),
    val displayItems: List<PhotoGridDisplayItem> = emptyList(),
    val displayIndex: TimelineDisplayIndex = TimelineDisplayIndex()
)

private class CallbackMosaicSectionComputer(
    private val onReady: (MosaicSectionRequest) -> Unit
) : DelegatingTestMosaicSectionComputer() {
    override suspend fun computeSection(
        request: MosaicSectionRequest,
        resumeCheckpoint: MosaicAssignmentCheckpoint?,
        onProgressChunk: suspend (ProgressChunk) -> Unit,
        onCheckpoint: suspend (MosaicAssignmentCheckpoint) -> Unit,
        shouldContinue: () -> Unit
    ): MosaicSectionResult =
        super.computeSection(request, resumeCheckpoint, onProgressChunk, onCheckpoint, shouldContinue)
            .also { onReady(request) }
}

private class PausingMosaicSectionComputer : DelegatingTestMosaicSectionComputer() {
    val started = CompletableDeferred<Unit>()
    var calls = 0
    var pausedCheckpoint: MosaicAssignmentCheckpoint? = null
    var resumedCheckpoint: MosaicAssignmentCheckpoint? = null

    override suspend fun computeSection(
        request: MosaicSectionRequest,
        resumeCheckpoint: MosaicAssignmentCheckpoint?,
        onProgressChunk: suspend (ProgressChunk) -> Unit,
        onCheckpoint: suspend (MosaicAssignmentCheckpoint) -> Unit,
        shouldContinue: () -> Unit
    ): MosaicSectionResult {
        calls++
        if (calls > 1) resumedCheckpoint = resumeCheckpoint
        return super.computeSection(request, resumeCheckpoint, onProgressChunk, { checkpoint ->
            if (calls == 1) {
                pausedCheckpoint = checkpoint
                if (started.complete(Unit)) {
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) { onCheckpoint(checkpoint) }
                    }
                }
            }
            onCheckpoint(checkpoint)
        }, shouldContinue)
    }
}

private class CancelOnceMosaicSectionComputer : DelegatingTestMosaicSectionComputer() {
    var computeCalls = 0
        private set
    var receivedResumeCheckpoint = false
        private set

    override suspend fun computeSection(
        request: MosaicSectionRequest,
        resumeCheckpoint: MosaicAssignmentCheckpoint?,
        onProgressChunk: suspend (ProgressChunk) -> Unit,
        onCheckpoint: suspend (MosaicAssignmentCheckpoint) -> Unit,
        shouldContinue: () -> Unit
    ): MosaicSectionResult {
        computeCalls++
        receivedResumeCheckpoint = receivedResumeCheckpoint || resumeCheckpoint != null
        if (computeCalls == 1) {
            emitPartial(request, onCheckpoint, onProgressChunk)
            throw MosaicWorkCancelledException("test cancellation")
        }
        return super.computeSection(request, resumeCheckpoint, onProgressChunk, onCheckpoint, shouldContinue)
    }
}

private class FailOnceMosaicSectionComputer : DelegatingTestMosaicSectionComputer() {
    var computeCalls = 0
        private set

    override suspend fun computeSection(
        request: MosaicSectionRequest,
        resumeCheckpoint: MosaicAssignmentCheckpoint?,
        onProgressChunk: suspend (ProgressChunk) -> Unit,
        onCheckpoint: suspend (MosaicAssignmentCheckpoint) -> Unit,
        shouldContinue: () -> Unit
    ): MosaicSectionResult {
        computeCalls++
        if (computeCalls == 1) {
            emitPartial(request, onCheckpoint, onProgressChunk)
            throw IllegalStateException("test failure")
        }
        return super.computeSection(request, resumeCheckpoint, onProgressChunk, onCheckpoint, shouldContinue)
    }
}

private class RecordingMosaicSectionComputer : DelegatingTestMosaicSectionComputer() {
    val groupIndexes = mutableListOf<Int>()

    override suspend fun computeSection(
        request: MosaicSectionRequest,
        resumeCheckpoint: MosaicAssignmentCheckpoint?,
        onProgressChunk: suspend (ProgressChunk) -> Unit,
        onCheckpoint: suspend (MosaicAssignmentCheckpoint) -> Unit,
        shouldContinue: () -> Unit
    ): MosaicSectionResult {
        groupIndexes.add(request.bucketIndex)
        return super.computeSection(request, resumeCheckpoint, onProgressChunk, onCheckpoint, shouldContinue)
    }
}

private class LateProgressMosaicSectionComputer : DelegatingTestMosaicSectionComputer() {
    val executionStarted = CompletableDeferred<Unit>()
    val releaseExecution = CompletableDeferred<Unit>()
    val progressCallbackAttempted = CompletableDeferred<Unit>()
    val executionFinished = CompletableDeferred<Unit>()

    override suspend fun computeSection(
        request: MosaicSectionRequest,
        resumeCheckpoint: MosaicAssignmentCheckpoint?,
        onProgressChunk: suspend (ProgressChunk) -> Unit,
        onCheckpoint: suspend (MosaicAssignmentCheckpoint) -> Unit,
        shouldContinue: () -> Unit
    ): MosaicSectionResult {
        executionStarted.complete(Unit)
        try {
            return withContext(NonCancellable) {
                releaseExecution.await()
                progressCallbackAttempted.complete(Unit)
                onProgressChunk(
                    ProgressChunk(
                        keyScope = request.keyScope,
                        sectionLabel = request.sectionLabel,
                        sourceStartIndex = 0,
                        sourceEndExclusive = minOf(4, request.assets.size),
                        assignments = emptyList()
                    )
                )
                error("Cancelled Mosaic work accepted late progress")
            }
        } finally {
            executionFinished.complete(Unit)
        }
    }
}

private class GatedSessionOperationRunner(
    private val gatedInvocation: Int
) : SessionOperationRunner {
    private var invocationCount = 0
    private val gated = CompletableDeferred<Unit>()
    private val released = CompletableDeferred<Unit>()

    override suspend fun <T> run(block: suspend () -> T): T {
        invocationCount += 1
        if (invocationCount == gatedInvocation) {
            gated.complete(Unit)
            released.await()
        }
        return block()
    }

    override suspend fun <T> runForGeneration(
        generation: Long,
        block: suspend () -> T
    ): T = run(block)

    override fun generationSnapshot(): Long = 0L

    suspend fun awaitGatedInvocation() {
        gated.await()
    }

    fun release() {
        released.complete(Unit)
    }
}

private fun List<PhotoGridDisplayItem>.hasMosaicFallbackRows(): Boolean =
    any { item -> item is RowItem && item.kind == RowItemKind.MOSAIC_FALLBACK }

private open class DelegatingTestMosaicSectionComputer : MosaicSectionComputer {
    private val delegate = MosaicRenderEngine()

    protected suspend fun emitPartial(
        request: MosaicSectionRequest,
        onCheckpoint: suspend (MosaicAssignmentCheckpoint) -> Unit,
        onProgressChunk: suspend (ProgressChunk) -> Unit
    ) {
        val sourceEnd = minOf(4, request.assets.size)
        val checkpoint = MosaicAssignmentCheckpoint(
            assignments = emptyList(),
            sourceIndex = sourceEnd,
            bandIndex = 0,
            chunkStartIndex = sourceEnd,
            lastEmittedBandCount = 0
        )
        onCheckpoint(checkpoint)
        onProgressChunk(
            ProgressChunk(
                keyScope = request.keyScope,
                sectionLabel = request.sectionLabel,
                sourceStartIndex = 0,
                sourceEndExclusive = sourceEnd,
                assignments = emptyList()
            )
        )
    }

    override suspend fun computeSection(
        request: MosaicSectionRequest,
        resumeCheckpoint: MosaicAssignmentCheckpoint?,
        onProgressChunk: suspend (ProgressChunk) -> Unit,
        onCheckpoint: suspend (MosaicAssignmentCheckpoint) -> Unit,
        shouldContinue: () -> Unit
    ): MosaicSectionResult =
        delegate.computeSection(request, resumeCheckpoint, onProgressChunk, onCheckpoint, shouldContinue)

    override fun projectPartialSectionWithPlaceholders(
        assets: List<Asset>,
        chunks: List<ProgressChunk>,
        bucketIndex: Int,
        sectionLabel: String,
        layoutSpec: MosaicLayoutSpec,
        spacing: Float,
        maxRowHeight: Float
    ): List<PhotoGridDisplayItem> =
        delegate.projectPartialSectionWithPlaceholders(
            assets = assets,
            chunks = chunks,
            bucketIndex = bucketIndex,
            sectionLabel = sectionLabel,
            layoutSpec = layoutSpec,
            spacing = spacing,
            maxRowHeight = maxRowHeight
        )

    override fun projectPartialSectionWithGeometry(
        assets: List<Asset>,
        chunks: List<ProgressChunk>,
        geometryRanges: List<MosaicSectionGeometryRange>,
        bucketIndex: Int,
        sectionLabel: String,
        layoutSpec: MosaicLayoutSpec,
        spacing: Float,
        maxRowHeight: Float
    ): List<PhotoGridDisplayItem>? =
        delegate.projectPartialSectionWithGeometry(
            assets = assets,
            chunks = chunks,
            geometryRanges = geometryRanges,
            bucketIndex = bucketIndex,
            sectionLabel = sectionLabel,
            layoutSpec = layoutSpec,
            spacing = spacing,
            maxRowHeight = maxRowHeight
        )

    override fun projectSection(
        assets: List<Asset>,
        assignments: List<MosaicBandAssignment>,
        bucketIndex: Int,
        sectionLabel: String,
        layoutSpec: MosaicLayoutSpec,
        spacing: Float,
        maxRowHeight: Float
    ): List<PhotoGridDisplayItem> =
        delegate.projectSection(assets, assignments, bucketIndex, sectionLabel, layoutSpec, spacing, maxRowHeight)

    override fun projectReadySection(
        assets: List<Asset>,
        assignments: List<MosaicBandAssignment>,
        bucketIndex: Int,
        sectionLabel: String,
        layoutSpec: MosaicLayoutSpec,
        spacing: Float,
        maxRowHeight: Float
    ): List<PhotoGridDisplayItem> =
        delegate.projectReadySection(assets, assignments, bucketIndex, sectionLabel, layoutSpec, spacing, maxRowHeight)

    override fun projectPartialSection(
        assets: List<Asset>,
        chunks: List<ProgressChunk>,
        bucketIndex: Int,
        sectionLabel: String,
        layoutSpec: MosaicLayoutSpec,
        spacing: Float,
        maxRowHeight: Float
    ): List<PhotoGridDisplayItem> =
        delegate.projectPartialSection(assets, chunks, bucketIndex, sectionLabel, layoutSpec, spacing, maxRowHeight)

    override fun computeSectionGeometry(
        keyScope: com.udnahc.immichgallery.domain.model.MosaicKeyScope,
        displayItems: List<PhotoGridDisplayItem>,
        spacing: Float
    ): SectionGeometry =
        delegate.computeSectionGeometry(keyScope, displayItems, spacing)

    override fun computeAggregateGeometry(
        owner: MosaicOwnerKey,
        key: String,
        sectionGeometries: List<SectionGeometry>,
        headerCount: Int,
        headerEstimatedHeight: Float,
        spacing: Float
    ): AggregateGeometry =
        delegate.computeAggregateGeometry(owner, key, sectionGeometries, headerCount, headerEstimatedHeight, spacing)
}
