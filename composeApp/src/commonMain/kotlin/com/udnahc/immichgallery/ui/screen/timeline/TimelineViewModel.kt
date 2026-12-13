package com.udnahc.immichgallery.ui.screen.timeline

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.udnahc.immichgallery.data.remote.TimelineApiCompatibilityException
import com.udnahc.immichgallery.data.repository.SessionOperationRejectedException
import com.udnahc.immichgallery.data.repository.SessionOperationStamp
import com.udnahc.immichgallery.data.repository.StaleSessionOperationException
import com.udnahc.immichgallery.domain.action.auth.DirectSessionOperationRunner
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.domain.action.settings.SetTargetRowHeightAction
import com.udnahc.immichgallery.domain.action.settings.SetTimelineGroupSizeAction
import com.udnahc.immichgallery.domain.action.settings.SetViewConfigAction
import com.udnahc.immichgallery.domain.action.timeline.LoadBucketAssetsAction
import com.udnahc.immichgallery.domain.action.timeline.PrepareTimelineMosaicCacheAction
import com.udnahc.immichgallery.domain.action.timeline.RepairTimelineMosaicCacheAction
import com.udnahc.immichgallery.domain.action.timeline.SyncAllTimelineAssetsAction
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncCoordinator
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncEvent
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncRequest
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncResult
import com.udnahc.immichgallery.domain.action.timeline.applyIfCurrentToTimelineOwner
import com.udnahc.immichgallery.domain.action.timeline.matchesActiveRequest
import com.udnahc.immichgallery.domain.action.timeline.requestId
import com.udnahc.immichgallery.domain.action.timeline.sessionStamp
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetDetail
import com.udnahc.immichgallery.domain.model.AssetGroupDisplayLabel
import com.udnahc.immichgallery.domain.model.DEFAULT_GRID_COLUMN_COUNT
import com.udnahc.immichgallery.domain.model.DEFAULT_TARGET_ROW_HEIGHT
import com.udnahc.immichgallery.domain.model.ErrorItem
import com.udnahc.immichgallery.domain.model.GRID_SPACING_DP
import com.udnahc.immichgallery.domain.model.HeaderItem
import com.udnahc.immichgallery.domain.model.MOSAIC_FALLBACK_MIN_COMPLETE_ROW_PHOTOS
import com.udnahc.immichgallery.domain.model.MOSAIC_FALLBACK_PROMOTE_WIDE_IMAGES
import com.udnahc.immichgallery.domain.model.MosaicAssignmentCheckpoint
import com.udnahc.immichgallery.domain.model.MosaicBandAssignment
import com.udnahc.immichgallery.domain.model.MosaicBandItem
import com.udnahc.immichgallery.domain.model.MosaicDisplayItemRecord
import com.udnahc.immichgallery.domain.model.MosaicKeyScope
import com.udnahc.immichgallery.domain.model.MosaicLayoutSpec
import com.udnahc.immichgallery.domain.model.MosaicOwnerKey
import com.udnahc.immichgallery.domain.model.MosaicOwnerScope
import com.udnahc.immichgallery.domain.model.MosaicRenderEngine
import com.udnahc.immichgallery.domain.model.MosaicSectionRequest
import com.udnahc.immichgallery.domain.model.MosaicSectionResult
import com.udnahc.immichgallery.domain.model.MosaicSectionGeometryRange
import com.udnahc.immichgallery.domain.model.MosaicTemplateFamily
import com.udnahc.immichgallery.domain.model.PlaceholderItem
import com.udnahc.immichgallery.domain.model.RowHeightBounds
import com.udnahc.immichgallery.domain.model.RowHeightScope
import com.udnahc.immichgallery.domain.model.RowItem
import com.udnahc.immichgallery.domain.model.TimelineAssetSyncCompatibilityException
import com.udnahc.immichgallery.domain.model.TimelineAssetSyncResult
import com.udnahc.immichgallery.domain.model.TimelineBucket
import com.udnahc.immichgallery.domain.model.TimelineBucketSyncResult
import com.udnahc.immichgallery.domain.model.TimelineCacheException
import com.udnahc.immichgallery.domain.model.TimelineDateTarget
import com.udnahc.immichgallery.domain.model.TimelineDisplayIndex
import com.udnahc.immichgallery.domain.model.TimelineDisplayItem
import com.udnahc.immichgallery.domain.model.TimelineGroupSize
import com.udnahc.immichgallery.domain.model.TimelineMosaicGeometryRequest
import com.udnahc.immichgallery.domain.model.TimelineMosaicProgressChunk
import com.udnahc.immichgallery.domain.model.TimelineMosaicRepairSectionInput
import com.udnahc.immichgallery.domain.model.TimelineMosaicGeometrySummary
import com.udnahc.immichgallery.domain.model.TimelinePageIndex
import com.udnahc.immichgallery.domain.model.TimelineScrollTarget
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.model.buildPhotoGridPlaceholderItems
import com.udnahc.immichgallery.domain.model.buildPhotoGridPlaceholderItemsForGeometryRanges
import com.udnahc.immichgallery.domain.model.buildPhotoGridPlaceholderItemsForHeight
import com.udnahc.immichgallery.domain.model.buildTimelineDisplayIndex
import com.udnahc.immichgallery.domain.model.defaultTargetRowHeightForWidth
import com.udnahc.immichgallery.domain.model.displayRecordsCoverOrderedAssets
import com.udnahc.immichgallery.domain.model.estimatePhotoGridDisplayItemsHeight
import com.udnahc.immichgallery.domain.model.mosaicFallbackRowHeight
import com.udnahc.immichgallery.domain.model.mosaicLayoutSpecFor
import com.udnahc.immichgallery.domain.model.mosaicLayoutSpecForColumnCount
import com.udnahc.immichgallery.domain.model.mergeRetryResult
import com.udnahc.immichgallery.domain.model.normalizedMosaicFamilies
import com.udnahc.immichgallery.domain.model.packIntoRows
import com.udnahc.immichgallery.domain.model.resolvedSectionDisplayRecordsOrEmpty
import com.udnahc.immichgallery.domain.model.rowHeightBoundsForViewport
import com.udnahc.immichgallery.domain.model.timelineAssetForDate
import com.udnahc.immichgallery.domain.model.timelineDatePickerYearRange
import com.udnahc.immichgallery.domain.model.timelineBucketForDate
import com.udnahc.immichgallery.domain.model.timelineScrollTargetForFraction
import com.udnahc.immichgallery.domain.model.timelineDaySections
import com.udnahc.immichgallery.domain.model.timelineDayDisplayLabel
import com.udnahc.immichgallery.domain.model.toPhotoGridDisplayItems
import com.udnahc.immichgallery.domain.usecase.settings.GetTargetRowHeightUseCase
import com.udnahc.immichgallery.domain.usecase.settings.GetTimelineGroupSizeUseCase
import com.udnahc.immichgallery.domain.usecase.settings.GetViewConfigUseCase
import com.udnahc.immichgallery.domain.usecase.timeline.GetBucketAssetsUseCase
import com.udnahc.immichgallery.domain.usecase.timeline.GetTimelineBucketsUseCase
import com.udnahc.immichgallery.domain.usecase.timeline.GetTimelineMosaicCacheStatusUseCase
import com.udnahc.immichgallery.domain.usecase.timeline.GetTimelineMosaicSkeletonUseCase
import com.udnahc.immichgallery.runSuspendCatching
import com.udnahc.immichgallery.ui.component.SlideshowCandidateStatus
import com.udnahc.immichgallery.ui.model.ConnectionUiMessage
import com.udnahc.immichgallery.ui.model.TimelineUiMessage
import com.udnahc.immichgallery.ui.model.UiMessage
import com.udnahc.immichgallery.ui.util.MosaicConfigPreparationCoordinator
import com.udnahc.immichgallery.ui.util.PhotoGridLayoutRunner
import com.udnahc.immichgallery.ui.util.SyncActivityKey
import com.udnahc.immichgallery.ui.util.SyncActivityTracker
import com.udnahc.immichgallery.ui.util.TimelineMosaicDispatcherProvider
import com.udnahc.immichgallery.ui.util.TimelineManualSyncStarter
import com.udnahc.immichgallery.ui.util.TimelineMosaicQueueActor
import com.udnahc.immichgallery.ui.util.TimelineMosaicQueueCommand
import com.udnahc.immichgallery.ui.util.TimelineMosaicQueueEffect
import com.udnahc.immichgallery.ui.util.TimelineMosaicQueueRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.datetime.LocalDate
import org.koin.mp.KoinPlatformTools
import org.koin.mp.Lockable
import org.lighthousegames.logging.logging
import kotlin.time.TimeSource
import com.udnahc.immichgallery.domain.model.MosaicSectionState as RuntimeMosaicState
import com.udnahc.immichgallery.domain.action.timeline.TimelineMosaicRepairRequiredException
import com.udnahc.immichgallery.domain.model.TIMELINE_MOSAIC_PRECOMPUTE_GROUP_SIZES
import com.udnahc.immichgallery.domain.model.TimelineMosaicBucketSkeleton
import com.udnahc.immichgallery.domain.model.TimelineMosaicPrecomputeResult
import com.udnahc.immichgallery.domain.model.RowItemKind
import com.udnahc.immichgallery.domain.model.mosaicAssignmentLayoutSpec
import com.udnahc.immichgallery.domain.model.timelineMosaicCacheWidth
import com.udnahc.immichgallery.domain.model.timelineMosaicGroupingZoneId
import com.udnahc.immichgallery.domain.model.timelineDaySectionDisplayLabel

@Immutable
data class YearMarker(
    val fraction: Float,
    val year: String
)

@Immutable
data class DayGroup(
    val sectionKey: String,
    val label: AssetGroupDisplayLabel,
    val assets: List<Asset>
)

@Immutable
data class TimelineState(
    val groupSize: TimelineGroupSize = TimelineGroupSize.MONTH,
    val targetRowHeight: Float = DEFAULT_TARGET_ROW_HEIGHT,
    val rowHeightBounds: RowHeightBounds = rowHeightBoundsForViewport(0f),
    val isLoading: Boolean = false,
    val isSourceReady: Boolean = false,
    val error: String? = null,
    val displayItems: List<TimelineDisplayItem> = emptyList(),
    val displayIndex: TimelineDisplayIndex = TimelineDisplayIndex(),
    val sectionLabelsByKey: Map<String, AssetGroupDisplayLabel> = emptyMap(),
    val yearMarkers: List<YearMarker> = emptyList(),
    val totalItemCount: Int = 0,
    val cumulativeItemCounts: List<Int> = emptyList(),
    val bucketDisplayLabels: List<AssetGroupDisplayLabel> = emptyList(),
    val pageIndex: TimelinePageIndex = TimelinePageIndex(),
    val buckets: List<TimelineBucket> = emptyList(),
    val viewConfig: ViewConfig = ViewConfig(),
    val bannerError: UiMessage? = null,
    val bannerSuccess: ConnectionUiMessage? = null,
    val lastSyncedAt: Long? = null,
    val isSyncing: Boolean = false,
    val hasVerifiedCatalog: Boolean = false,
    val hasPendingMonths: Boolean = false
)

@Immutable
data class TimelineOverlayState(
    val pageIndex: TimelinePageIndex = TimelinePageIndex(),
    val buckets: List<TimelineBucket> = emptyList(),
    val bucketStatuses: Map<String, SlideshowCandidateStatus> = emptyMap(),
    val assetRevisions: Map<String, Int> = emptyMap(),
    val materializationRevisions: Map<String, Int> = emptyMap()
)

enum class TimelineBucketTargetReason {
    VisibleScroll,
    ScrollSettled,
    ScrollbarDrag,
    ScrollbarStop,
    DateNavigation
}

private fun Throwable.timelineMessageOr(fallback: ConnectionUiMessage): UiMessage =
    when {
        this is TimelineCacheException -> TimelineUiMessage.CacheLoadFailed
        this is TimelineApiCompatibilityException ||
            (this is TimelineAssetSyncCompatibilityException &&
                compatibilityCause is TimelineApiCompatibilityException) -> ConnectionUiMessage.IncompatibleTimelineApi
        else -> fallback
    }

private fun TimelineAssetSyncResult.failureMessage(fallback: ConnectionUiMessage): UiMessage? =
    when {
        failedBucketIds.isEmpty() -> null
        cacheFailedBucketIds.containsAll(failedBucketIds) -> TimelineUiMessage.CacheLoadFailed
        else -> fallback
    }

// Temporary local experiment: when true, a completed cold Timeline cache is
// refreshed only by explicit manual sync. Cached launch, visible/target loads,
// retry, and Mosaic settings preparation use Room cache only.
private const val DISABLE_TIMELINE_NON_MANUAL_SERVER_SYNC = true
private val timelineMosaicConfigPrepOwnerId = MutableStateFlow(0L)

internal data class TimelineDisplayCacheLayout(
    val groupSize: TimelineGroupSize,
    val dayGroupingZoneId: String,
    val availableWidth: Float,
    val targetRowHeight: Float,
    val maxRowHeight: Float,
    val mosaicColumnCount: Int,
    val viewConfig: ViewConfig,
    val bucketOrder: List<String>
)

internal class TimelineDisplayItemsCache {
    private var layout: TimelineDisplayCacheLayout? = null
    var bucketItems: Map<String, List<TimelineDisplayItem>> = emptyMap()
        private set
    private var flatItems: List<TimelineDisplayItem> = emptyList()

    fun updateLayout(next: TimelineDisplayCacheLayout): Boolean {
        if (layout == next) return false
        layout = next
        store(emptyMap(), emptyList())
        return true
    }

    fun reuseFlatItems(
        newBucketItems: Map<String, List<TimelineDisplayItem>>,
        anyChanged: Boolean
    ): List<TimelineDisplayItem>? {
        if (anyChanged || flatItems.isEmpty() || newBucketItems.size != bucketItems.size) return null
        bucketItems = newBucketItems
        return flatItems
    }

    fun store(bucketItems: Map<String, List<TimelineDisplayItem>>, flatItems: List<TimelineDisplayItem>) {
        this.bucketItems = bucketItems
        this.flatItems = flatItems
    }
}

internal fun timelineDayHeader(timeBucket: String, bucketIndex: Int, group: DayGroup): HeaderItem =
    HeaderItem(
        gridKey = "dh_${timeBucket}_${group.sectionKey}",
        bucketIndex = bucketIndex,
        sectionLabel = group.sectionKey,
        label = group.sectionKey,
        assetGroupDisplayLabel = group.label
    )

internal class TimelineMosaicPublication {
    internal val buffer = TimelineMosaicPublishBuffer()
    val repairRequired = MutableStateFlow<Set<MosaicCacheKey>>(emptySet())
    // A recompute derives geometry from its own items, so a repeat would loop.
    val recomputedRepair = MutableStateFlow<Set<MosaicCacheKey>>(emptySet())

    fun markRepairRequired(keys: Set<MosaicCacheKey>, assetRevisions: Map<String, Int>): Set<MosaicCacheKey> {
        val recomputed = recomputedRepair.value
        val current = keys.filterTo(mutableSetOf()) {
            it.assetRevision == (assetRevisions[it.timeBucket] ?: 0) && it !in recomputed
        }
        if (current.isNotEmpty()) repairRequired.update { it + current }
        return current
    }

    fun trackRecomputedReady(key: MosaicCacheKey, recomputedRepairKeys: MutableSet<MosaicCacheKey>) {
        if (key in repairRequired.value) recomputedRepairKeys.add(key)
    }

    inline fun applyMosaicPublishBatch(
        pending: List<PendingMosaicPublish>,
        generation: TimelineRuntimeGenerationSnapshot,
        apply: (PendingMosaicPublish) -> Boolean
    ): PendingMosaicPublish? {
        val publish = buffer.coalesceCurrent(
            pending = pending,
            currentGlobalGeneration = generation.globalGeneration,
            currentBucketGenerations = generation.bucketGenerations
        ) ?: return null
        if (!apply(publish)) return null
        publish.completeRecomputedRepairs(repairRequired, recomputedRepair)
        return publish
    }
}

private data class TimelineSectionLabelsKey(
    val buckets: List<TimelineBucket>,
    val groupSize: TimelineGroupSize,
    val groupingZoneId: String,
    val assetRevisions: Map<String, Int>,
    val materializationRevisions: Map<String, Int>,
    val loadedBuckets: Set<String>,
    val skeletonSectionKeys: Map<String, List<String>>
)

internal enum class TimelineStartupMode {
    Cold,
    CachedLaunch,
    ManualRefresh
}

internal class TimelineColdSyncRecovery(private val markComplete: suspend () -> Unit) {
    private val stateMutex = Mutex()
    private var generation = 0L
    private val retryFailure = MutableStateFlow<UiMessage?>(null)
    private val initialStartupResolved = MutableStateFlow(false)
    val isBuilding = MutableStateFlow(false)
    val failure = MutableStateFlow<UiMessage?>(null)

    suspend fun runAttempt(block: suspend (Long) -> Unit) {
        val token = stateMutex.withLock {
            generation += 1
            // A known cold failure shows the loader even while the retry is registering.
            if (retryFailure.value != null) beginLocked()
            generation
        }
        try {
            block(token)
        } finally {
            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (generation == token && isBuilding.value) {
                        finishLocked(retryFailure.value ?: ConnectionUiMessage.NoConnectionToServer)
                    }
                }
            }
        }
    }

    suspend fun begin(token: Long) = stateMutex.withLock {
        ensureCurrentLocked(token)
        beginLocked()
    }

    private fun beginLocked() {
        if (isBuilding.value) return
        isBuilding.value = true
        failure.value = null
        initialStartupResolved.value = true
    }

    suspend fun finish(token: Long, error: UiMessage? = null) = stateMutex.withLock {
        ensureCurrentLocked(token)
        finishLocked(error)
    }

    private suspend fun ensureCurrentLocked(token: Long) {
        currentCoroutineContext().ensureActive()
        if (token != generation) throw CancellationException("Timeline cold build was superseded")
    }

    private fun finishLocked(error: UiMessage?) {
        retryFailure.value = error
        failure.value = error
        initialStartupResolved.value = true
        isBuilding.value = false
    }

    suspend fun complete(token: Long, publish: suspend () -> Unit, afterMarker: suspend () -> Unit): Boolean =
        try {
            publish()
            stateMutex.withLock { ensureCurrentLocked(token) }
            markComplete()
            afterMarker()
            finish(token)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            finish(token, TimelineUiMessage.CacheLoadFailed)
            false
        }

    // Dismissing a banner must leave an incomplete cold sync eligible for retry.
    fun dismissFailure(message: UiMessage): Boolean = failure.compareAndSet(message, null)

    fun retry(syncJobActive: Boolean, startColdSync: () -> Unit, startManualSync: () -> Unit) {
        if (!initialStartupResolved.value) {
            // A failed logout can leave the same owner with an interrupted startup check.
            if (!syncJobActive) startColdSync()
            return
        }
        if (isBuilding.value) return
        if (retryFailure.value != null) {
            startColdSync()
        } else {
            startManualSync()
        }
    }
}

internal fun timelineStartupMode(
    hasCachedBuckets: Boolean,
    hasCompletedColdSync: Boolean,
    isFullRefresh: Boolean
): TimelineStartupMode {
    val hasWarmTimelineCache = hasCachedBuckets && hasCompletedColdSync
    return when {
        !hasWarmTimelineCache -> TimelineStartupMode.Cold
        isFullRefresh -> TimelineStartupMode.ManualRefresh
        else -> TimelineStartupMode.CachedLaunch
    }
}

internal enum class TimelineRefreshQueuePriority {
    Normal,
    Visible,
    ScrollbarDrag,
    ScrollbarStop
}

internal enum class TimelineServerRefreshSource {
    ColdSync,
    ManualRefresh,
    CachedLaunch,
    Visible,
    Target,
    Retry,
    ExplicitBucketLoad,
    BlockingMosaicPrepare
}

internal fun allowTimelineServerRefresh(
    disableNonManualServerSync: Boolean,
    source: TimelineServerRefreshSource
): Boolean =
    !disableNonManualServerSync ||
            source == TimelineServerRefreshSource.ColdSync ||
            source == TimelineServerRefreshSource.ManualRefresh

private fun allowTimelineServerRefresh(source: TimelineServerRefreshSource): Boolean =
    allowTimelineServerRefresh(DISABLE_TIMELINE_NON_MANUAL_SERVER_SYNC, source)

internal enum class TimelineMosaicWorkSource {
    RenderDemand,
    SyncPrecompute
}

internal fun shouldComputeRuntimeTimelineMosaic(
    cacheMosaicResults: Boolean,
    source: TimelineMosaicWorkSource
): Boolean =
    !cacheMosaicResults && source == TimelineMosaicWorkSource.RenderDemand

internal fun timelineBucketsChanged(
    current: List<TimelineBucket>,
    next: List<TimelineBucket>
): Boolean =
    current != next

internal data class TimelineRefreshQueueOrdering(
    val pendingBuckets: List<String>,
    val pendingDragBuckets: Set<String>
)

internal data class TimelineMosaicScrollSelection(
    val runnableBuckets: List<String>,
    val deferredBuckets: List<String>
)

internal fun selectTimelineMosaicBucketsForScroll(
    requestedBuckets: List<String>,
    visibleOrTargetBuckets: List<String>,
    cacheMosaicResults: Boolean,
    isScrollActive: Boolean
): TimelineMosaicScrollSelection {
    val orderedRequested = requestedBuckets.distinct()
    if (!isScrollActive) {
        return TimelineMosaicScrollSelection(
            runnableBuckets = orderedRequested,
            deferredBuckets = emptyList()
        )
    }
    if (!cacheMosaicResults) {
        return TimelineMosaicScrollSelection(
            runnableBuckets = emptyList(),
            deferredBuckets = orderedRequested
        )
    }
    val visibleSet = visibleOrTargetBuckets.toSet()
    val runnable = orderedRequested.filter { it in visibleSet }
    return TimelineMosaicScrollSelection(
        runnableBuckets = runnable,
        deferredBuckets = orderedRequested.filter { it !in visibleSet }
    )
}

internal fun orderedTimelineBucketIndexesForMosaic(
    visibleBucketIndexes: List<Int>,
    targetBucketIndex: Int?,
    fallbackVisibleBucketIndexes: List<Int>,
    bucketCount: Int,
    radius: Int
): List<Int> {
    if (bucketCount <= 0) return emptyList()
    val seeds = buildList {
        visibleBucketIndexes.forEach { index ->
            if (index in 0 until bucketCount && index !in this) add(index)
        }
        targetBucketIndex?.let { target ->
            if (target in 0 until bucketCount && target !in this) add(target)
        }
        if (isEmpty()) {
            fallbackVisibleBucketIndexes.forEach { index ->
                if (index in 0 until bucketCount && index !in this) add(index)
            }
        }
    }
    return buildList {
        seeds.forEach { seed ->
            if (seed !in this) add(seed)
        }
        seeds.forEach { seed ->
            for (distance in 1..radius) {
                val before = seed - distance
                val after = seed + distance
                if (before in 0 until bucketCount && before !in this) add(before)
                if (after in 0 until bucketCount && after !in this) add(after)
            }
        }
    }
}

internal fun orderedSettledTimelineBucketIndexes(
    targetBucketIndex: Int?,
    visibleBucketIndexes: List<Int>,
    fallbackVisibleBucketIndexes: List<Int>,
    bucketCount: Int
): List<Int> {
    if (bucketCount <= 0) return emptyList()
    return buildList {
        targetBucketIndex?.takeIf { it in 0 until bucketCount }?.let(::add)
        val visible = visibleBucketIndexes.ifEmpty { fallbackVisibleBucketIndexes }
        visible.forEach { index ->
            if (index in 0 until bucketCount && index !in this) add(index)
        }
    }
}

internal fun timelineCachedMaterializationChunks(
    requestedBuckets: List<String>,
    priorityBuckets: List<String>,
    prefetchChunkSize: Int
): List<List<String>> {
    if (requestedBuckets.isEmpty()) return emptyList()
    val orderedRequested = requestedBuckets.distinct()
    val priorityChunk = priorityBuckets
        .filter { it in orderedRequested }
        .distinct()
    val remaining = orderedRequested.filter { it !in priorityChunk }
    val boundedChunkSize = prefetchChunkSize.coerceAtLeast(1)
    return buildList {
        if (priorityChunk.isNotEmpty()) add(priorityChunk)
        remaining.chunked(boundedChunkSize).forEach(::add)
    }
}

internal fun timelineCachedMaterializationClaims(
    requestedBuckets: List<String>,
    cachedBuckets: Set<String>,
    loadedBuckets: Set<String>,
    materializingBuckets: Set<String>,
    inMemoryBuckets: Set<String>
): List<String> =
    requestedBuckets.filter { timeBucket ->
        timeBucket !in materializingBuckets &&
                (timeBucket !in inMemoryBuckets || timeBucket !in loadedBuckets) &&
                (timeBucket in cachedBuckets || timeBucket in loadedBuckets)
    }

internal fun mergeTimelineMosaicRequestOrder(
    priorityBuckets: List<String>,
    deferredBuckets: Collection<String>
): List<String> =
    buildList {
        priorityBuckets.forEach { bucket ->
            if (bucket !in this) add(bucket)
        }
        deferredBuckets.forEach { bucket ->
            if (bucket !in this) add(bucket)
        }
    }

internal fun reorderTimelineRefreshQueue(
    pendingBuckets: List<String>,
    pendingDragBuckets: Set<String>,
    bucketsToQueue: List<String>,
    priority: TimelineRefreshQueuePriority
): TimelineRefreshQueueOrdering {
    val queuedSet = bucketsToQueue.toSet()
    val pending = pendingBuckets.toMutableList()
    val dragBuckets = pendingDragBuckets.toMutableSet()
    pending.removeAll(queuedSet)
    when (priority) {
        TimelineRefreshQueuePriority.Normal -> {
            dragBuckets.removeAll(queuedSet)
            pending.addAll(bucketsToQueue)
        }

        TimelineRefreshQueuePriority.Visible -> {
            dragBuckets.removeAll(queuedSet)
            pending.addAll(0, bucketsToQueue)
        }

        TimelineRefreshQueuePriority.ScrollbarDrag -> {
            val olderDragBuckets = pending.filter { it in dragBuckets }
            pending.removeAll(olderDragBuckets.toSet())
            pending.addAll(0, bucketsToQueue)
            pending.addAll(olderDragBuckets)
            dragBuckets.addAll(bucketsToQueue)
        }

        TimelineRefreshQueuePriority.ScrollbarStop -> {
            val olderDragBuckets = pending.filter { it in dragBuckets && it !in queuedSet }
            pending.removeAll(olderDragBuckets.toSet())
            dragBuckets.removeAll(queuedSet)
            pending.addAll(0, bucketsToQueue)
            val insertIndex = bucketsToQueue.size.coerceAtMost(pending.size)
            pending.addAll(insertIndex, olderDragBuckets)
        }
    }
    return TimelineRefreshQueueOrdering(
        pendingBuckets = pending,
        pendingDragBuckets = dragBuckets
    )
}

@Immutable
internal data class BucketData(
    val buckets: List<TimelineBucket> = emptyList(),
    val isSourceReady: Boolean = false,
    val hasVerifiedCatalog: Boolean = false,
    val hasPendingMonths: Boolean = false,
    val verifiedFingerprints: Map<String, String> = emptyMap(),
    // Verified months include empty payloads; materialization is tracked separately.
    val cachedBuckets: Set<String> = emptySet(),
    val geometryReadyBuckets: Set<MosaicCacheKey> = emptySet(),
    val loadedBuckets: Set<String> = emptySet(),
    val loadingBuckets: Set<String> = emptySet(),
    val failedBuckets: Set<String> = emptySet(),
    // Render revisions track in-memory materialization. They intentionally do
    // not participate in Mosaic artifact keys; persisted Mosaic cache identity
    // remains tied to ordered content revisions.
    val materializationRevisions: Map<String, Int> = emptyMap(),
    val materializationPublishOwners: Map<String, TimelineMaterializedBucketPublishOwner> = emptyMap(),
    // Content revisions are per bucket on purpose. Launch sync can refresh
    // every bucket successfully while changing none of them; a global revision
    // would make every packed row and Mosaic assignment look stale anyway.
    val assetRevisions: Map<String, Int> = emptyMap()
)

internal data class TimelineMaterializedBucketPublishOwner(
    val bucketGenerationStamp: TimelineRuntimeBucketGenerationStamp,
    val materializationRevision: Int
)

internal data class TimelineMaterializedBucketRollbackState(
    val wasCached: Boolean,
    val wasLoaded: Boolean,
    val wasFailed: Boolean,
    val materializationRevision: Int?,
    val previousPublishOwner: TimelineMaterializedBucketPublishOwner?,
    val publishedOwner: TimelineMaterializedBucketPublishOwner
)

private data class ProgressiveMosaicFlushRequest(
    val sequence: Long = 0L,
    val immediateSequence: Long = 0L
)

private data class TimelineMosaicRuntimeResetRequest(
    val completion: CompletableDeferred<Unit>,
    val mode: TimelineMosaicRuntimeResetMode
)

private data class TimelineMosaicFailurePublish(
    val sessionStamp: SessionOperationStamp,
    val timeBuckets: Set<String>,
    val groupSize: TimelineGroupSize,
    val columnCount: Int,
    val families: Set<MosaicTemplateFamily>,
    val mosaicEnabled: Boolean,
    val cacheMosaicResults: Boolean,
    val geometryRequest: TimelineMosaicGeometryRequest?,
    val stamp: TimelineMosaicPublishStamp,
    val assetRevisions: Map<String, Int>
)

internal data class TimelineManualMosaicRuntimeOrigin(
    val requestId: Long,
    val generationSnapshot: TimelineRuntimeGenerationSnapshot,
    val assetRevisions: Map<String, Int>
) {
    fun isCurrentFor(
        timeBuckets: Set<String>,
        currentGenerationSnapshot: TimelineRuntimeGenerationSnapshot,
        currentAssetRevisions: Map<String, Int>
    ): Boolean =
        generationSnapshot.globalGeneration == currentGenerationSnapshot.globalGeneration &&
                timeBuckets.all { timeBucket ->
                    generationSnapshot.bucketGenerationStampFor(timeBucket) ==
                            currentGenerationSnapshot.bucketGenerationStampFor(timeBucket) &&
                            (assetRevisions[timeBucket] ?: 0) ==
                            (currentAssetRevisions[timeBucket] ?: 0)
                }
}

// Queue claims outlive the initiating coroutine when the platform owns a manual sync.
internal class TimelineManualRefreshClaims(private val queueMutex: Mutex) {
    class Claim(val origin: TimelineManualMosaicRuntimeOrigin?)

    private val claims = mutableSetOf<Claim>()

    fun isActiveLocked(ownedRequestId: Long?): Boolean =
        claims.any { it.origin == null || it.origin.requestId == ownedRequestId }

    fun originForLocked(requestId: Long): TimelineManualMosaicRuntimeOrigin? =
        claims.firstOrNull { it.origin?.requestId == requestId }?.origin

    fun releaseRequestLocked(requestId: Long) {
        claims.removeAll { it.origin?.requestId == requestId }
    }

    suspend fun begin(origin: TimelineManualMosaicRuntimeOrigin?, pauseQueueLocked: () -> Job?): Claim {
        val claim = Claim(origin)
        val visibleJob = queueMutex.withLock {
            val running = pauseQueueLocked()
            if (origin != null) claims.removeAll { it.origin != null }
            claims.add(claim)
            running
        }
        try {
            visibleJob?.join()
            currentCoroutineContext().ensureActive()
            return claim
        } catch (cancelled: CancellationException) {
            release(claim)
            throw cancelled
        }
    }

    suspend fun release(claim: Claim) {
        withContext(NonCancellable) {
            queueMutex.withLock { claims.remove(claim) }
        }
    }
}

private data class TimelineManualMosaicPublicationOrigin(
    val stamp: TimelineMosaicPublishStamp,
    val assetRevisions: Map<String, Int>
)

private data class TimelineManualSyncStart(
    val request: TimelineManualSyncRequest,
    val mosaicRuntimeOrigin: TimelineManualMosaicRuntimeOrigin
)

internal data class TimelineMosaicReadyMemo(
    val displayRecordsRef: List<MosaicDisplayItemRecord>,
    val assignmentsRef: List<MosaicBandAssignment>,
    val assetsRef: List<Asset>,
    val items: List<TimelineDisplayItem>
)

internal fun MutableMap<MosaicCacheKey, TimelineMosaicReadyMemo>.readyItems(
    key: MosaicCacheKey,
    state: RuntimeMosaicState.Ready,
    assets: List<Asset>,
    project: () -> List<TimelineDisplayItem>
): List<TimelineDisplayItem> {
    val memo = this[key]
    if (memo != null && memo.displayRecordsRef === state.displayRecords &&
        memo.assignmentsRef === state.assignments && memo.assetsRef === assets
    ) return memo.items
    val items = project()
    this[key] = TimelineMosaicReadyMemo(state.displayRecords, state.assignments, assets, items)
    return items
}

internal fun MutableMap<MosaicCacheKey, TimelineMosaicReadyMemo>.pruneObsoleteRevisions(revisions: Map<String, Int>) {
    keys.removeAll { key -> key.assetRevision != (revisions[key.timeBucket] ?: 0) }
}

private fun BucketData.assetRevisionFor(timeBucket: String): Int =
    assetRevisions[timeBucket] ?: 0

internal fun BucketData.matchesAssetRevisions(
    timeBuckets: Set<String>,
    expectedRevisions: Map<String, Int>
): Boolean = timeBuckets.all { assetRevisionFor(it) == (expectedRevisions[it] ?: 0) }

private fun timelineBucketHeaderKey(timeBucket: String): String = "h_$timeBucket"

private fun BucketData.materializationRevisionFor(timeBucket: String): Int =
    materializationRevisions[timeBucket] ?: 0

private fun Map<String, Int>.incrementRevision(timeBucket: String): Map<String, Int> =
    this + (timeBucket to ((this[timeBucket] ?: 0) + 1))

private fun Map<String, Int>.incrementRevisions(timeBuckets: Set<String>): Map<String, Int> {
    if (timeBuckets.isEmpty()) return this
    return buildMap {
        putAll(this@incrementRevisions)
        timeBuckets.forEach { timeBucket ->
            put(timeBucket, (this@incrementRevisions[timeBucket] ?: 0) + 1)
        }
    }
}

internal fun BucketData.publishAssetSyncBuckets(
    successfulBucketIds: Set<String>,
    failedBucketIds: Set<String>,
    changedSuccessfulBucketIds: Set<String>
): BucketData {
    val updated = copy(
        cachedBuckets = cachedBuckets + successfulBucketIds,
        loadedBuckets = loadedBuckets - changedSuccessfulBucketIds,
        loadingBuckets = loadingBuckets - successfulBucketIds - failedBucketIds,
        // A server result cannot certify that a previously unreadable Room month now renders.
        failedBuckets = (failedBuckets intersect cachedBuckets) +
                (failedBucketIds - successfulBucketIds - cachedBuckets),
        materializationPublishOwners = materializationPublishOwners - changedSuccessfulBucketIds,
        assetRevisions = assetRevisions.incrementRevisions(changedSuccessfulBucketIds)
    )
    return if (updated == this) this else updated
}

internal fun BucketData.publishMaterializedBucketsWithStamps(
    publishStamps: Map<String, TimelineRuntimeBucketGenerationStamp>
): Pair<BucketData, Map<String, TimelineMaterializedBucketRollbackState>> {
    if (publishStamps.isEmpty()) return this to emptyMap()
    val timeBuckets = publishStamps.keys
    val nextMaterializationRevisions = materializationRevisions.toMutableMap()
    val publishOwners = publishStamps.mapValues { (timeBucket, stamp) ->
        val nextRevision = (materializationRevisions[timeBucket] ?: 0) + 1
        nextMaterializationRevisions[timeBucket] = nextRevision
        TimelineMaterializedBucketPublishOwner(
            bucketGenerationStamp = stamp,
            materializationRevision = nextRevision
        )
    }
    val rollbackStates = timeBuckets.associateWith { timeBucket ->
        TimelineMaterializedBucketRollbackState(
            wasCached = timeBucket in cachedBuckets,
            wasLoaded = timeBucket in loadedBuckets,
            wasFailed = timeBucket in failedBuckets,
            materializationRevision = materializationRevisions[timeBucket],
            previousPublishOwner = materializationPublishOwners[timeBucket],
            publishedOwner = publishOwners.getValue(timeBucket)
        )
    }
    val next = copy(
        cachedBuckets = cachedBuckets + timeBuckets,
        loadedBuckets = loadedBuckets + timeBuckets,
        failedBuckets = failedBuckets - timeBuckets,
        materializationRevisions = nextMaterializationRevisions,
        materializationPublishOwners = materializationPublishOwners + publishOwners
    )
    return next to rollbackStates
}

internal fun BucketData.rollbackMaterializedBucketsIfStillOwned(
    rollbackStates: Map<String, TimelineMaterializedBucketRollbackState>
): BucketData {
    val ownedStates = rollbackStates.filter { (timeBucket, rollbackState) ->
        materializationPublishOwners[timeBucket] == rollbackState.publishedOwner
    }
    if (ownedStates.isEmpty()) return this
    val nextCachedBuckets = cachedBuckets.toMutableSet()
    val nextLoadedBuckets = loadedBuckets.toMutableSet()
    val nextFailedBuckets = failedBuckets.toMutableSet()
    val nextMaterializationRevisions = materializationRevisions.toMutableMap()
    val nextMaterializationPublishOwners = materializationPublishOwners.toMutableMap()
    ownedStates.forEach { (timeBucket, rollbackState) ->
        if (rollbackState.wasCached) {
            nextCachedBuckets.add(timeBucket)
        } else {
            nextCachedBuckets.remove(timeBucket)
        }
        if (rollbackState.wasLoaded) {
            nextLoadedBuckets.add(timeBucket)
        } else {
            nextLoadedBuckets.remove(timeBucket)
        }
        if (rollbackState.wasFailed) {
            nextFailedBuckets.add(timeBucket)
        } else {
            nextFailedBuckets.remove(timeBucket)
        }
        val previousRevision = rollbackState.materializationRevision
        if (previousRevision == null) {
            nextMaterializationRevisions.remove(timeBucket)
        } else {
            nextMaterializationRevisions[timeBucket] = previousRevision
        }
        val previousOwner = rollbackState.previousPublishOwner
        if (previousOwner == null) {
            nextMaterializationPublishOwners.remove(timeBucket)
        } else {
            nextMaterializationPublishOwners[timeBucket] = previousOwner
        }
    }
    return copy(
        cachedBuckets = nextCachedBuckets,
        loadedBuckets = nextLoadedBuckets,
        failedBuckets = nextFailedBuckets,
        materializationRevisions = nextMaterializationRevisions,
        materializationPublishOwners = nextMaterializationPublishOwners
    )
}

@Immutable
private data class UiConfig(
    val groupSize: TimelineGroupSize = TimelineGroupSize.MONTH,
    val targetRowHeight: Float = DEFAULT_TARGET_ROW_HEIGHT,
    val rowHeightBounds: RowHeightBounds = rowHeightBoundsForViewport(0f),
    val availableWidth: Float = 0f,
    val availableHeight: Float = 0f,
    val isLoading: Boolean = false,
    val error: String? = null,
    val bannerError: UiMessage? = null,
    val bannerSuccess: ConnectionUiMessage? = null,
    val lastSyncedAt: Long? = null,
    val isSyncing: Boolean = false,
    val mosaicColumnCount: Int = ViewConfig().mosaicColumnCount,
    val viewConfig: ViewConfig = ViewConfig()
)

@OptIn(ExperimentalCoroutinesApi::class)
class TimelineViewModel(
    private val getTimelineBucketsUseCase: GetTimelineBucketsUseCase,
    private val getBucketAssetsUseCase: GetBucketAssetsUseCase,
    private val loadBucketAssetsAction: LoadBucketAssetsAction,
    private val syncAllTimelineAssetsAction: SyncAllTimelineAssetsAction,
    private val prepareTimelineMosaicCacheAction: PrepareTimelineMosaicCacheAction,
    private val repairTimelineMosaicCacheAction: RepairTimelineMosaicCacheAction,
    private val getTimelineMosaicCacheStatusUseCase: GetTimelineMosaicCacheStatusUseCase,
    private val getTimelineMosaicSkeletonUseCase: GetTimelineMosaicSkeletonUseCase,
    private val overlayCoordinator: TimelineOverlayCoordinator,
    private val getTimelineGroupSizeUseCase: GetTimelineGroupSizeUseCase,
    private val getTargetRowHeightUseCase: GetTargetRowHeightUseCase,
    private val getViewConfigUseCase: GetViewConfigUseCase,
    private val setTimelineGroupSizeAction: SetTimelineGroupSizeAction,
    private val setTargetRowHeightAction: SetTargetRowHeightAction,
    private val setViewConfigAction: SetViewConfigAction,
    private val timelineMosaicDispatcherProvider: TimelineMosaicDispatcherProvider,
    private val timelineManualSyncCoordinator: TimelineManualSyncCoordinator,
    private val timelineManualSyncStarter: TimelineManualSyncStarter,
    private val mosaicConfigPreparationCoordinator: MosaicConfigPreparationCoordinator,
    private val syncActivityTracker: SyncActivityTracker,
    private val sessionOperationRunner: SessionOperationRunner = DirectSessionOperationRunner,
    private val syncBucketMetadata: suspend () -> Result<TimelineBucketSyncResult> = getTimelineBucketsUseCase::sync
) : ViewModel() {

    val apiKey: String = overlayCoordinator.apiKey

    val overlayReturnTarget: TimelineOverlayReturnTarget?
        get() = overlayCoordinator.returnTarget

    fun rememberOverlayReturnTarget(
        assetId: String?,
        bucketTimeBucket: String?
    ): TimelineOverlayReturnTarget? =
        overlayCoordinator.rememberReturnTarget(assetId, bucketTimeBucket)

    suspend fun getAssetDetail(assetId: String): Result<AssetDetail> =
        overlayCoordinator.getDetail(assetId)

    suspend fun getAssetStack(assetId: String) =
        overlayCoordinator.getStack(assetId)

    suspend fun getAssetFileName(
        assetId: String,
        fallback: String
    ): Result<String> =
        overlayCoordinator.getFileName(assetId, fallback)

    override fun onCleared() {
        super.onCleared()
        val requestId = ownedManualSyncRequestId.getAndUpdate { null }
        if (requestId != null) timelineManualSyncCoordinator.retireRequests(listOf(requestId))
        KoinPlatformTools.synchronized(timelineMosaicResetLock) {
            isTimelineMosaicResetClosed = true
            timelineMosaicQueue.close()
            val requests = timelineMosaicResetRequests.values.toList()
            timelineMosaicResetRequests.clear()
            requests.forEach { it.completion.complete(Unit) }
        }
        mosaicConfigPreparationCoordinator.unregister(timelineMosaicConfigPrepOwnerKey)
        timelineMosaicDispatcherProvider.close()
        mosaicPublishSignalBuffer.close()
        mosaicRepairSignalBuffer.close()
        deferredTimelineDrainSignal.close()
    }

    private val log = logging("TimelineViewModel")
    private val ownerSessionEpoch = sessionOperationRunner.ownerEpochSnapshot()
    private var syncJob: Job? = null
    private val rowHeightPersistenceRunner = PhotoGridLayoutRunner(viewModelScope)
    private var visibleBucketIndexes: List<Int> = emptyList()
    private var lastVisibleBucketIndexes: List<Int> = emptyList()
    private var lastTargetBucketIndex: Int? = null
    private var lastLoggedZoomColumnCount: Int? = null
    private var hasSavedTargetRowHeight = false
    private var savedTargetRowHeight: Float = DEFAULT_TARGET_ROW_HEIGHT
    private val runtimeStateStore = TimelineRuntimeStateStore()
    private val mosaicRenderEngine = MosaicRenderEngine()

    private val _bucketData = MutableStateFlow(BucketData())
    private val verificationRequests = MutableStateFlow(0L)
    private val _verificationFailed = MutableStateFlow(false)
    internal val verificationFailed = _verificationFailed.asStateFlow()
    private val _uiConfig: MutableStateFlow<UiConfig>
    private val _mosaicStates =
        MutableStateFlow<Map<MosaicCacheKey, RuntimeMosaicState>>(emptyMap())
    private val _mosaicGeometryStates =
        MutableStateFlow<Map<MosaicCacheKey, TimelineMosaicSectionGeometry>>(emptyMap())
    private val _bucketGeometryStates = MutableStateFlow<Map<MosaicCacheKey, Float>>(emptyMap())
    private val _timelineSkeleton = MutableStateFlow(TimelineSkeletonState())
    internal val timelineSkeleton = _timelineSkeleton.asStateFlow()
    private val mosaicPublication = TimelineMosaicPublication()
    private val progressiveMosaicBuffer = TimelineProgressiveMosaicBuffer()
    private val progressiveMosaicFlushRequests = MutableStateFlow(ProgressiveMosaicFlushRequest())

    // Exposed directly (not through debounced pipeline) so UI sees it immediately
    private val coldSync = TimelineColdSyncRecovery(getTimelineBucketsUseCase::markColdTimelineSyncComplete)
    val isBuilding: StateFlow<Boolean> = coldSync.isBuilding.asStateFlow()
    private val _buildError = MutableStateFlow<TimelineUiMessage?>(null)
    val buildError: StateFlow<UiMessage?> = combine(coldSync.failure, _buildError) { cold, warm ->
        cold ?: warm
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // Single owner for `timeBucket -> assets`, shared between the grid's
    // buildDisplayItems pipeline and the overlay's pager. Runtime producers
    // must capture a cache Origin before Room IO and publish only if the
    // runtime bucket generation is still current.
    private val bucketAssetsCache = TimelineBucketAssetsRuntimeCache()

    // Derived-item caches are layout-dependent, still single-threaded on Default.
    private val displayItemsCache = TimelineDisplayItemsCache()
    private var cachedPageIndexKey: TimelinePageIndexCacheKey? = null
    private var cachedPageIndex: TimelinePageIndex = TimelinePageIndex()
    private var cachedScrollbarDataKey: TimelineScrollbarDataCacheKey? = null
    private var cachedScrollbarData: ScrollbarData = ScrollbarData()
    private var cachedDisplayIndexItems: List<TimelineDisplayItem>? = null
    private var cachedDisplayIndex: TimelineDisplayIndex = TimelineDisplayIndex()
    private var cachedSectionLabelsKey: TimelineSectionLabelsKey? = null
    private var cachedSectionLabelsSkeletons: Map<String, TimelineMosaicBucketSkeleton>? = null
    private var cachedSectionLabelsByKey: Map<String, AssetGroupDisplayLabel> = emptyMap()
    private val refreshQueueMutex = Mutex()
    private val pendingVisibleRefreshBuckets = mutableListOf<String>()
    private val pendingScrollbarDragRefreshBuckets = mutableSetOf<String>()
    private val materializationOwners = mutableMapOf<String, Job>()
    private val serverRefreshedBucketIds = mutableSetOf<String>()
    private val staleBucketIds = mutableSetOf<String>()
    private val refreshingBucketIds = mutableSetOf<String>()
    private var visibleRefreshJob: Job? = null
    private val timelineMosaicQueue = TimelineMosaicQueueActor(viewModelScope)
    private val timelineMosaicWorkerMutex = Mutex()
    private val timelineRuntimePublicationMutex = Mutex()
    private val timelineMosaicConfigPrepOwnerKey = "timeline_${timelineMosaicConfigPrepOwnerId.updateAndGet { it + 1 }}"
    private val timelineMosaicResetLock = Lockable()
    private var isTimelineMosaicResetClosed = false
    private val activeTimelineMosaicJobs = mutableMapOf<Long, Job>()
    private var nextTimelineMosaicResetId = 0L
    private val timelineMosaicResetRequests = mutableMapOf<Long, TimelineMosaicRuntimeResetRequest>()
    private val isTimelineScrollActive = MutableStateFlow(false)
    private var isLazyListScrollActive = false
    private var isScrollbarDragActive = false
    private var idleNeighborWarmupJob: Job? = null
    // Coalesces per-bucket publishMosaicUpdates calls so the state combine
    // fires once per drain cycle instead of once per bucket. The keyed signal
    // buffer keeps the newest value per section/repair key and one conflated
    // wakeup instead of one channel entry per publish.
    private val mosaicPublishSignalBuffer = TimelineMosaicPublishSignalBuffer()
    private val mosaicRepairSignalBuffer = TimelineMosaicRepairSignalBuffer()
    private val deferredTimelineDrainSignal = Channel<Unit>(Channel.CONFLATED)

    private val readyMosaicMemoByKey = mutableMapOf<MosaicCacheKey, TimelineMosaicReadyMemo>()
    private var memoAssetRevisions: Map<String, Int> = emptyMap()
    // Ready sections whose completed items disagree with their geometry ranges, collected during a build.
    private val pendingRepairRequiredMosaicKeys = mutableSetOf<MosaicCacheKey>()
    private var skeletonLoadJob: Job? = null
    private var skeletonLoadGeneration = 0L
    private var lastBuiltTimelineState: TimelineState? = null
    private var lastBuiltFingerprints = emptyMap<String, String>()

    // Closed (false) until a coordinated bucket+section geometry read completes
    // for the current cached buckets. The mosaic queue's first request waits on
    // this gate so placeholders use exact per-band heights before bands arrive.
    private val timelineGeometryReady = MutableStateFlow(false)
    private val geometryReadyWaiter = PhotoGridLayoutRunner(viewModelScope, Dispatchers.Default)
    private val preparedGeometryCoordinator = TimelinePreparedGeometryCoordinator(
        skeletonState = _timelineSkeleton,
        bucketGeometryStates = _bucketGeometryStates,
        mosaicGeometryStates = _mosaicGeometryStates,
        timelineGeometryReady = timelineGeometryReady,
        updateGeometryReadyBuckets = { transform ->
            _bucketData.update { data ->
                data.copy(geometryReadyBuckets = transform(data.geometryReadyBuckets))
            }
        }
    )
    private val manualRefreshClaims = TimelineManualRefreshClaims(refreshQueueMutex)
    private val ownedManualSyncRequestId = MutableStateFlow<Long?>(null)

    val state: StateFlow<TimelineState>
    val overlayState: StateFlow<TimelineOverlayState>

    init {
        val saved = getTimelineGroupSizeUseCase()
        val initialSize = TimelineGroupSize.entries.find { it.apiValue == saved }
            ?: TimelineGroupSize.MONTH
        hasSavedTargetRowHeight = getTargetRowHeightUseCase.hasSavedValue(RowHeightScope.TIMELINE)
        savedTargetRowHeight = getTargetRowHeightUseCase(RowHeightScope.TIMELINE)
        val initialTargetRowHeight = savedTargetRowHeight
        val initialViewConfig = getViewConfigUseCase()

        _uiConfig = MutableStateFlow(
            UiConfig(
                groupSize = initialSize,
                targetRowHeight = initialTargetRowHeight,
                mosaicColumnCount = initialViewConfig.mosaicColumnCount,
                viewConfig = initialViewConfig
            )
        )

        mosaicConfigPreparationCoordinator.register(timelineMosaicConfigPrepOwnerKey) {
            cancelObsoleteTimelineMosaicWorkForConfigPrepare()
        }

        viewModelScope.launch(Dispatchers.Default) {
            getTimelineGroupSizeUseCase.observe().collect { saved ->
                val size = TimelineGroupSize.entries.find { it.apiValue == saved }
                    ?: TimelineGroupSize.MONTH
                val invalidated = applyTimelineMosaicConfigMutation { config ->
                    config.copy(groupSize = size)
                }
                if (invalidated) {
                    requestPersistedBucketGeometryForCachedBuckets()
                    requestVisibleTimelineMosaicCacheRead()
                }
            }
        }

        viewModelScope.launch(Dispatchers.Default) {
            getViewConfigUseCase.observe().collect { saved ->
                val config = saved.normalized
                val invalidated = applyTimelineMosaicConfigMutation { current ->
                    current.copy(
                        viewConfig = config,
                        mosaicColumnCount = config.mosaicColumnCount
                    )
                }
                if (invalidated) {
                    requestPersistedBucketGeometryForCachedBuckets()
                    requestVisibleTimelineMosaicCacheRead()
                }
            }
        }

        // Bucket-load signals must propagate to displayItems IMMEDIATELY so
        // the grid has the dismissed asset's RowItem composed before the
        // shared-element exit animation starts. Layout changes (pinch-to-zoom
        // spamming targetRowHeight updates) stay debounced so we don't rebuild
        // on every intermediate frame. Combining them at the StateFlow level
        // means _bucketData updates bypass the debounce.
        val geometryInputs = combine(
            _mosaicGeometryStates,
            _bucketGeometryStates,
            _timelineSkeleton
        ) { mosaicGeometryStates, bucketGeometryStates, skeleton ->
            TimelineGeometryInputs(mosaicGeometryStates, bucketGeometryStates, skeleton)
        }
        viewModelScope.launch(Dispatchers.Default) {
            combine(_bucketData, _uiConfig, _timelineSkeleton, ::loadedSkeletonNeedsRepair)
                .distinctUntilChanged().filter { it }.collect {
                    // A load can still be publishing when the expected set of buckets grows.
                    mutateTimelineRuntime { skeletonLoadJob }?.join()
                    if (loadedSkeletonNeedsRepair(_bucketData.value, _uiConfig.value, _timelineSkeleton.value)) {
                        requestPersistedBucketGeometryForCachedBuckets(onlyIfIdle = true)
                    }
                }
        }
        @OptIn(FlowPreview::class)
        state = combine(
            _bucketData,
            _uiConfig.debounce(200),
            _mosaicStates,
            geometryInputs
        ) { data, config, mosaicStates, geometry ->
            buildTimelineState(
                data,
                config,
                mosaicStates,
                geometry
            )
        }
            .flowOn(Dispatchers.Default)
            .stateIn(
                viewModelScope, SharingStarted.WhileSubscribed(5_000), TimelineState(
                    groupSize = initialSize,
                    targetRowHeight = initialTargetRowHeight,
                    viewConfig = initialViewConfig
                )
            )

        overlayState = combine(state, _bucketData) { timeline, data ->
            TimelineOverlayState(pageIndex = timeline.pageIndex, buckets = timeline.buckets,
                bucketStatuses = timeline.buckets.associate { bucket ->
                    bucket.timeBucket to timelineSlideshowBucketStatus(
                        loading = bucket.timeBucket in data.loadingBuckets,
                        failed = bucket.timeBucket in data.failedBuckets,
                        cached = bucket.timeBucket in data.cachedBuckets || bucket.timeBucket in data.loadedBuckets,
                        cacheOnly = !allowTimelineServerRefresh(TimelineServerRefreshSource.ExplicitBucketLoad),
                        sourceReady = timeline.isSourceReady && !timeline.isSyncing
                    )
                }, assetRevisions = data.assetRevisions, materializationRevisions = data.materializationRevisions)
        }
            .flowOn(Dispatchers.Default)
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TimelineOverlayState())

        viewModelScope.launch(Dispatchers.Default) {
            for (effect in timelineMosaicQueue.effects) {
                handleTimelineMosaicQueueEffect(effect)
            }
        }

        viewModelScope.launch(Dispatchers.Default) {
            while (true) {
                val pending = mosaicPublishSignalBuffer.receiveBatch() ?: break
                pending.groupBy { it.sessionStamp }.values.forEach { sessionPending ->
                    runTimelineMosaicSessionSink(
                        sessionOperationRunner = sessionOperationRunner,
                        sessionStamp = sessionPending.first().sessionStamp
                    ) publication@{
                        mutateTimelineRuntime {
                            val currentSessionPending = sessionPending.filter(::isCurrentMosaicPublishOrigin)
                            val published = mosaicPublication.applyMosaicPublishBatch(
                                pending = currentSessionPending,
                                generation = runtimeStateStore.generationSnapshot()
                            ) { publish ->
                                if (isTimelineScrollActive.value) {
                                    runtimeStateStore.requeueMosaicPublishes(currentSessionPending)
                                    requestDeferredTimelineDrainIfSettled()
                                    return@applyMosaicPublishBatch false
                                }
                                if (publish.geometryUpdates.isNotEmpty()) {
                                    _mosaicGeometryStates.update { states -> states + publish.geometryUpdates }
                                }
                                if (publish.stateUpdates.isNotEmpty()) {
                                    _mosaicStates.update { states ->
                                        timelineMergeMosaicStateUpdatesPreservingReady(states, publish.stateUpdates)
                                    }
                                    progressiveMosaicBuffer.clearKeys(publish.stateUpdates.keys)
                                }
                                true
                            } ?: return@mutateTimelineRuntime
                            if (published.geometryUpdates.isNotEmpty()) {
                                scheduleProgressiveMosaicFlush(immediate = true)
                            }
                            published.repairRequests.forEach(mosaicRepairSignalBuffer::offer)
                        }
                    }
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                val requests = mosaicRepairSignalBuffer.receiveBatch() ?: break
                processTimelineMosaicRepairBatch(requests)
            }
        }

        viewModelScope.launch(Dispatchers.Default) {
            while (deferredTimelineDrainSignal.receiveCatching().isSuccess) {
                drainDeferredTimelineUpdatesIfSettled()
            }
        }

        viewModelScope.launch(Dispatchers.Default) {
            runProgressiveMosaicFlushOwner()
        }

        viewModelScope.launch(Dispatchers.IO) {
            verificationRequests.collectLatest { observeVerification() }
        }

        viewModelScope.launch(Dispatchers.IO) {
            timelineManualSyncCoordinator.events.collect { event ->
                if (event is TimelineManualSyncEvent.Started) handleManualSyncEvent(event)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            ownedManualSyncRequestId.collectLatest { requestId ->
                if (requestId == null) return@collectLatest
                try {
                    val event = timelineManualSyncCoordinator.terminalEvents
                        .map { it[requestId] }.filterNotNull().first()
                    handleManualSyncEvent(event)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    reportManualSyncHandlingFailure(requestId, error)
                } finally {
                    retireManualSyncRequest(requestId)
                }
            }
        }

        // Initial sync from network
        syncFromServer()
    }

    private suspend fun observeVerification() {
        val pendingReloads = mutableSetOf<String>()
        while (ownerSessionEpoch == sessionOperationRunner.ownerEpochSnapshot()) {
            val generation = sessionOperationRunner.generationSnapshot()
            try {
                collectVerification(pendingReloads)
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                val admitted = sessionOperationRunner.awaitAdmittedStamp()
                if (admitted.ownerEpoch != ownerSessionEpoch) return
                if (admitted.generation != generation) continue
            } catch (error: Exception) {
                log.e { "Timeline verification read failed" }
            }
            // An ended observation without a new admission needs explicit Retry.
            if (ownerSessionEpoch == sessionOperationRunner.ownerEpochSnapshot()) {
                _verificationFailed.value = true
            }
            return
        }
    }

    // Logout cancels and joins registered readers. Keep the waiter outside that job.
    private suspend fun collectVerification(pendingReloads: MutableSet<String>) = coroutineScope {
        async {
            getTimelineBucketsUseCase.observeVerification().collect { verification ->
                if (ownerSessionEpoch != sessionOperationRunner.ownerEpochSnapshot()) return@collect
                val buckets = verification.buckets
                val bucketIds = buckets.mapTo(mutableSetOf()) { it.timeBucket }
                val before = _bucketData.value
                val removed = before.verifiedFingerprints.keys - bucketIds
                val changed = verification.fingerprints.keys.filterTo(mutableSetOf()) { key ->
                    val old = before.verifiedFingerprints[key]
                    old != null && old != verification.fingerprints[key]
                }
                mutateTimelineRuntime {
                    // The next materialization suspends. Retire an older full
                    // read before it can report failure for the new fingerprint.
                    if (changed.isNotEmpty()) cancelSkeletonLoadLocked()
                    (changed + removed).forEach { invalidateRuntimeMosaicAssignmentsLocked(it) }
                    if (removed.isNotEmpty()) {
                        invalidatePreparedSkeletonBucketsLocked(removed, removedBuckets = removed)
                    }
                    _bucketData.update { data ->
                        data.copy(
                            buckets = buckets,
                            isSourceReady = true,
                            hasVerifiedCatalog = verification.catalogVerified,
                            hasPendingMonths = verification.hasPendingMonths,
                            verifiedFingerprints = verification.fingerprints,
                            cachedBuckets = bucketIds,
                            geometryReadyBuckets = data.geometryReadyBuckets.filter { it.timeBucket in bucketIds }
                                .toSet(),
                            loadedBuckets = (data.loadedBuckets intersect bucketIds) - changed,
                            loadingBuckets = data.loadingBuckets intersect bucketIds,
                            failedBuckets = (data.failedBuckets intersect data.cachedBuckets intersect bucketIds) - changed,
                            materializationRevisions = data.materializationRevisions.filterKeys { it in bucketIds },
                            materializationPublishOwners = data.materializationPublishOwners
                                .filterKeys { it in bucketIds && it !in changed },
                            assetRevisions = data.assetRevisions.filterKeys { it in bucketIds }
                                .incrementRevisions(changed)
                        )
                    }
                }
                _verificationFailed.value = false
                // A crop or a sibling transfer can change Room without a new viewport event.
                val visible = orderedVisibleOrTargetTimelineBuckets()
                // A cancelled read may already have published the new fingerprint.
                pendingReloads.retainAll(bucketIds)
                changed.filterTo(pendingReloads) {
                    it in before.loadedBuckets || it in before.failedBuckets || it in visible
                }
                if (pendingReloads.isNotEmpty()) {
                    materializeCachedBucketsIfAvailable(pendingReloads.toList())
                    pendingReloads.clear()
                }
                val catalogBecameVerified = verification.catalogVerified && !before.hasVerifiedCatalog
                if (catalogBecameVerified || !before.isSourceReady ||
                    timelineBucketsChanged(before.buckets, buckets) || changed.isNotEmpty()
                ) {
                    requestPersistedBucketGeometryForCachedBuckets(
                        onlyIfIdle = before.isSourceReady && !catalogBecameVerified
                    )
                    requestVisibleTimelineMosaicCacheRead()
                }
            }
        }.await()
    }

    internal fun retryVerification() {
        verificationRequests.update { it + 1L }
    }

    fun dismissBannerError(message: UiMessage) {
        _uiConfig.update { config ->
            if (config.bannerError == message) config.copy(bannerError = null) else config
        }
    }

    internal fun dismissColdFailure(message: UiMessage) {
        coldSync.dismissFailure(message)
    }

    fun dismissBannerSuccess() {
        _uiConfig.update { it.copy(bannerSuccess = null) }
    }

    fun retryBuild() = coldSync.retry(
        syncJobActive = syncJob?.isActive == true,
        startColdSync = { syncFromServer(isFullRefresh = false) },
        startManualSync = ::startManualSync
    )

    fun refreshAll() = retryBuild()

    internal fun retryMosaicLayout() {
        viewModelScope.launch {
            if (_timelineSkeleton.value.status != TimelineSkeletonLoadStatus.Failed) return@launch
            _buildError.value = null
            requestPersistedBucketGeometryForCachedBuckets().join()
            requestVisibleTimelineMosaicCacheRead()
        }
    }

    private fun startManualSync() {
        val requestId = timelineManualSyncCoordinator.nextRequestId()
        ownedManualSyncRequestId.getAndUpdate { requestId }
            ?.let(timelineManualSyncCoordinator::acknowledgeOrRetire)
        syncJob?.cancel()
        syncJob = viewModelScope.launch(Dispatchers.IO) {
            _buildError.value = null
            val start = try {
                captureManualSyncStart(requestId)
            } catch (cancelled: CancellationException) {
                retireManualSyncRequest(requestId)
                throw cancelled
            } catch (error: Exception) {
                try {
                    reportManualSyncHandlingFailure(requestId, error)
                } finally {
                    retireManualSyncRequest(requestId)
                }
                return@launch
            }
            val request = start.request
            try {
                beginManualRefresh(start.mosaicRuntimeOrigin)
                if (!markManualSyncStarted(requestId)) return@launch
                if (!timelineManualSyncStarter.start(request)) {
                    timelineManualSyncCoordinator.run(request)
                }
            } catch (error: Exception) {
                timelineManualSyncCoordinator.reportStartFailureIfUnclaimed(request, error)
                if (error is CancellationException) throw error
            }
        }
    }

    fun setGroupSize(size: TimelineGroupSize) {
        if (size == _uiConfig.value.groupSize) return
        setTimelineGroupSizeAction(size.apiValue)
        viewModelScope.launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            val invalidated = applyTimelineMosaicConfigMutation { config ->
                config.copy(groupSize = size)
            }
            if (invalidated) {
                requestPersistedBucketGeometryForCachedBuckets()
                requestVisibleTimelineMosaicCacheRead()
            }
        }
    }

    fun setViewConfig(config: ViewConfig) {
        val normalized = config.normalized
        if (normalized == _uiConfig.value.viewConfig) return
        setViewConfigAction(normalized)
        viewModelScope.launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            val invalidated = applyTimelineMosaicConfigMutation { current ->
                current.copy(
                    viewConfig = normalized,
                    mosaicColumnCount = normalized.mosaicColumnCount
                )
            }
            if (invalidated) {
                requestPersistedBucketGeometryForCachedBuckets()
                requestVisibleTimelineMosaicCacheRead()
            }
        }
    }

    suspend fun prepareMosaicViewConfig(config: ViewConfig): Result<Unit> =
        withContext(Dispatchers.Default) {
            syncActivityTracker.track(SyncActivityKey.MosaicPreparation) {
                prepareMosaicViewConfigTracked(config)
            }
        }

    fun setAvailableWidth(widthDp: Float) {
        val current = _uiConfig.value
        setTimelineLayoutMetrics(
            widthDp = widthDp,
            viewportHeightDp = current.availableHeight,
            mosaicColumnCount = current.mosaicColumnCount
        )
    }

    fun setMosaicColumnCount(columnCount: Int) {
        val current = _uiConfig.value
        setTimelineLayoutMetrics(
            widthDp = current.availableWidth,
            viewportHeightDp = current.availableHeight,
            mosaicColumnCount = columnCount
        )
    }

    fun setAvailableViewportHeight(heightDp: Float) {
        val current = _uiConfig.value
        setTimelineLayoutMetrics(
            widthDp = current.availableWidth,
            viewportHeightDp = heightDp,
            mosaicColumnCount = current.mosaicColumnCount
        )
    }

    fun setTimelineLayoutMetrics(
        widthDp: Float,
        viewportHeightDp: Float,
        mosaicColumnCount: Int
    ) {
        val current = _uiConfig.value
        val widthChanged = widthDp != current.availableWidth
        val heightChanged = viewportHeightDp != current.availableHeight
        val columnChanged = mosaicColumnCount != current.mosaicColumnCount
        if (!widthChanged && !heightChanged && !columnChanged) return
        viewModelScope.launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            val invalidated = applyTimelineMosaicConfigMutation { latest ->
                val bounds = rowHeightBoundsForViewport(viewportHeightDp)
                latest.copy(
                    availableWidth = widthDp,
                    availableHeight = viewportHeightDp,
                    rowHeightBounds = bounds,
                    targetRowHeight = targetRowHeightForConfig(widthDp, bounds),
                    mosaicColumnCount = mosaicColumnCount
                )
            }
            if (invalidated) {
                requestPersistedBucketGeometryForCachedBuckets()
                requestVisibleTimelineMosaicCacheRead()
            }
            log.d {
                "Timeline layout metrics updated widthChanged=<redacted> heightChanged=<redacted> " +
                        "columnChanged=<redacted> mosaicInvalidated=<redacted> elapsed=<redacted>"
            }
        }
    }

    fun setTargetRowHeight(height: Float) {
        val current = _uiConfig.value
        if (current.viewConfig.mosaicEnabled) return
        val clamped = current.rowHeightBounds.clamp(height)
        if (clamped == current.targetRowHeight) return
        val previousLayoutSpec =
            mosaicLayoutSpecFor(current.availableWidth, current.targetRowHeight)
        val previousColumnCount = previousLayoutSpec?.columnCount ?: DEFAULT_GRID_COLUMN_COUNT
        val previousUseMosaic = shouldUseMosaicLayout(previousLayoutSpec, current.viewConfig)
        val nextLayoutSpec = mosaicLayoutSpecFor(current.availableWidth, clamped)
        val nextColumnCount = nextLayoutSpec?.columnCount ?: DEFAULT_GRID_COLUMN_COUNT
        val nextUseMosaic = shouldUseMosaicLayout(nextLayoutSpec, current.viewConfig)
        hasSavedTargetRowHeight = true
        savedTargetRowHeight = clamped
        rowHeightPersistenceRunner.launch(debounce = true) {
            setTargetRowHeightAction(RowHeightScope.TIMELINE, clamped)
        }
        if (nextColumnCount != lastLoggedZoomColumnCount) {
            lastLoggedZoomColumnCount = nextColumnCount
            log.d {
                "Timeline zoom columnCount=<redacted> targetRowHeight=<redacted> " +
                        "availableWidth=<redacted> effectiveMosaicEnabled=<redacted>"
            }
        }
        _uiConfig.update { it.copy(targetRowHeight = clamped) }
        if (previousColumnCount != nextColumnCount || previousUseMosaic != nextUseMosaic) {
            requestVisibleTimelineMosaicCacheRead()
        }
    }

    private fun targetRowHeightForConfig(
        availableWidth: Float,
        bounds: RowHeightBounds
    ): Float {
        val preferred = if (hasSavedTargetRowHeight) {
            savedTargetRowHeight
        } else {
            defaultTargetRowHeightForWidth(availableWidth)
        }
        return bounds.clamp(preferred)
    }

    fun loadBucketAssets(
        timeBucket: String,
        force: Boolean = false
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            enqueueVisibleBucketRefreshes(
                timeBuckets = listOf(timeBucket),
                force = force,
                source = TimelineServerRefreshSource.ExplicitBucketLoad
            )
        }
    }

    fun onVisibleBucketsChanged(
        bucketIndexes: List<Int>,
        reason: TimelineBucketTargetReason = TimelineBucketTargetReason.VisibleScroll
    ) {
        val snapshot = state.value
        val validBucketIndexes = bucketIndexes
            .filter { it in snapshot.buckets.indices }
            .distinct()
        if (validBucketIndexes.isEmpty()) return
        if (validBucketIndexes == lastVisibleBucketIndexes && reason == TimelineBucketTargetReason.VisibleScroll) {
            return
        }
        lastVisibleBucketIndexes = validBucketIndexes
        visibleBucketIndexes = validBucketIndexes
        log.d { "Timeline visible buckets changed reason=<redacted> buckets=<redacted>" }
        if (isTimelineScrollActive.value) return
        scheduleSettledTimelineWork()
    }

    fun onViewportBucketTargeted(
        bucketIndex: Int,
        reason: TimelineBucketTargetReason = TimelineBucketTargetReason.ScrollbarStop
    ) {
        val snapshot = state.value
        if (bucketIndex !in snapshot.buckets.indices) return
        lastTargetBucketIndex = bucketIndex
        log.d { "Timeline target bucket changed reason=<redacted> bucket=<redacted>" }
        if (isTimelineScrollActive.value) return
        scheduleSettledTimelineWork()
    }

    fun onScrollInProgressChanged(inProgress: Boolean) {
        if (inProgress == isLazyListScrollActive) return
        if (inProgress && !isScrollbarDragActive) {
            lastTargetBucketIndex = null
        }
        isLazyListScrollActive = inProgress
        updateTimelineInteractiveScrollState()
    }

    fun onScrollbarDragInProgressChanged(inProgress: Boolean) {
        if (inProgress == isScrollbarDragActive) return
        isScrollbarDragActive = inProgress
        updateTimelineInteractiveScrollState()
    }

    private fun updateTimelineInteractiveScrollState() {
        viewModelScope.launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            var settledPriorityIndexes: List<Int> = emptyList()
            var appliedInProgress: Boolean? = null
            mutateTimelineRuntime {
                val latestInProgress = isLazyListScrollActive || isScrollbarDragActive
                if (latestInProgress == isTimelineScrollActive.value) return@mutateTimelineRuntime
                isTimelineScrollActive.value = latestInProgress
                appliedInProgress = latestInProgress
                if (latestInProgress) {
                    idleNeighborWarmupJob?.cancel()
                    idleNeighborWarmupJob = null
                    timelineMosaicQueue.send(TimelineMosaicQueueCommand.PauseForScroll)
                    log.d { "Timeline Mosaic work paused for active scroll" }
                } else {
                    settledPriorityIndexes = settledTimelineBucketIndexes()
                    val priorityBuckets = timelineBucketsForIndexes(settledPriorityIndexes)
                    deferredTimelineDrainSignal.trySend(Unit)
                    val loadedBuckets = priorityBuckets.filter { it in _bucketData.value.loadedBuckets }
                    timelineMosaicQueue.send(
                        TimelineMosaicQueueCommand.ResumeAfterScroll(
                            priorityBuckets = loadedBuckets,
                            sessionStamp = sessionOperationRunner.stampForOwner(ownerSessionEpoch)
                        )
                    )
                    log.d { "Timeline Mosaic work resumed after scroll priorityBuckets=<redacted>" }
                    scheduleProgressiveMosaicFlush(immediate = true)
                }
            }
            if (appliedInProgress == false && !isTimelineScrollActive.value) {
                scheduleSettledTimelineWork(settledPriorityIndexes)
            }
        }
    }

    private fun scheduleSettledTimelineWork(
        priorityIndexes: List<Int> = settledTimelineBucketIndexes()
    ) {
        if (priorityIndexes.isEmpty() || isTimelineScrollActive.value) return
        val priorityBuckets = timelineBucketsForIndexes(priorityIndexes)
        loadBucketIndexes(
            bucketIndexes = priorityIndexes,
            priority = if (lastTargetBucketIndex != null) {
                TimelineRefreshQueuePriority.ScrollbarStop
            } else {
                TimelineRefreshQueuePriority.Visible
            },
            source = if (lastTargetBucketIndex != null) {
                TimelineServerRefreshSource.Target
            } else {
                TimelineServerRefreshSource.Visible
            }
        )
        val loadedPriorityBuckets = priorityBuckets.filter { it in _bucketData.value.loadedBuckets }
        requestTimelineMosaicCacheReadForBuckets(
            timeBuckets = loadedPriorityBuckets,
            source = TimelineMosaicWorkSource.RenderDemand
        )
        scheduleProgressiveMosaicFlush(immediate = true)
        scheduleIdleNeighborWarmup(priorityIndexes)
    }

    private fun scheduleIdleNeighborWarmup(priorityIndexes: List<Int>) {
        idleNeighborWarmupJob?.cancel()
        idleNeighborWarmupJob = viewModelScope.launch(Dispatchers.Default) {
            delay(TIMELINE_IDLE_NEIGHBOR_WARMUP_DELAY_MS)
            if (isTimelineScrollActive.value) return@launch
            val config = _uiConfig.value
            if (config.viewConfig.mosaicEnabled && !config.viewConfig.cacheMosaicResults) {
                warmCacheOffMosaicWindow(priorityIndexes, config)
                return@launch
            }
            val bucketCount = state.value.buckets.size
            val neighbors = priorityIndexes
                .flatMap(::bucketIndexesNearPriority)
                .filter { it in 0 until bucketCount && it !in priorityIndexes }
                .distinct()
            if (neighbors.isEmpty()) return@launch
            loadBucketIndexes(
                bucketIndexes = neighbors,
                priority = TimelineRefreshQueuePriority.Visible,
                source = TimelineServerRefreshSource.Visible
            )
        }
    }

    // Cache-off has no persisted geometry, so exact layout must be computed before buckets reach the viewport.
    private fun warmCacheOffMosaicWindow(priorityIndexes: List<Int>, config: UiConfig) {
        val snapshot = state.value
        val bucketHeights = timelineBucketDisplayHeights(snapshot.displayItems, snapshot.buckets.size)
        val window = selectCacheOffWarmupBucketIndexes(
            settledIndexes = priorityIndexes,
            bucketHeights = bucketHeights,
            viewportHeight = config.availableHeight,
            screensPerDirection = TIMELINE_CACHE_OFF_WARMUP_SCREENS,
            maxBucketsPerDirection = TIMELINE_CACHE_OFF_WARMUP_MAX_BUCKETS_PER_DIRECTION,
            isComputed = { index ->
                snapshot.buckets.getOrNull(index)?.timeBucket?.let(::isTimelineBucketMosaicComputed) == true
            }
        )
        if (window.isEmpty()) return
        val loadedBuckets = _bucketData.value.loadedBuckets
        val windowBuckets = window.mapNotNull { index -> snapshot.buckets.getOrNull(index)?.timeBucket }
        val (loaded, unloaded) = windowBuckets.partition { it in loadedBuckets && assetsForRender(it) != null }
        if (unloaded.isNotEmpty()) {
            loadBucketIndexes(
                bucketIndexes = window.filter { snapshot.buckets.getOrNull(it)?.timeBucket in unloaded },
                priority = TimelineRefreshQueuePriority.Visible,
                source = TimelineServerRefreshSource.Visible
            )
        }
        // Materialization only enqueues newly published buckets; loaded neighbors need explicit demand.
        requestTimelineMosaicCacheReadForBuckets(
            timeBuckets = loaded,
            source = TimelineMosaicWorkSource.RenderDemand
        )
        log.d { "Timeline cache-off Mosaic warmup window=<redacted> loaded=<redacted> unloaded=<redacted>" }
    }

    private fun isTimelineBucketMosaicComputed(timeBucket: String): Boolean {
        val config = _uiConfig.value
        val assets = assetsForRender(timeBucket) ?: return false
        if (assets.isEmpty()) return true
        val assetRevision = _bucketData.value.assetRevisionFor(timeBucket)
        return runtimeMosaicSections(timeBucket, config.groupSize, assetRevision, assets).all { section ->
            isCurrentRuntimeMosaicSection(
                mosaicCacheKey(
                    timeBucket = timeBucket,
                    sectionKey = section.sectionKey,
                    columnCount = config.mosaicColumnCount,
                    assetRevision = assetRevision,
                    families = config.viewConfig.mosaicFamilies
                )
            )
        }
    }

    private fun isCurrentRuntimeMosaicSection(key: MosaicCacheKey): Boolean =
        _mosaicStates.value[key] is RuntimeMosaicState.Ready &&
                _mosaicGeometryStates.value[key] != null &&
                key !in mosaicPublication.repairRequired.value

    private fun settledTimelineBucketIndexes(): List<Int> =
        orderedSettledTimelineBucketIndexes(
            targetBucketIndex = lastTargetBucketIndex,
            visibleBucketIndexes = visibleBucketIndexes,
            fallbackVisibleBucketIndexes = lastVisibleBucketIndexes,
            bucketCount = state.value.buckets.size
        )

    private fun timelineBucketsForIndexes(indexes: List<Int>): List<String> {
        val buckets = state.value.buckets
        return indexes.mapNotNull { index -> buckets.getOrNull(index)?.timeBucket }.distinct()
    }

    private suspend fun drainDeferredScrollMaterialization(priorityBuckets: Set<String>) {
        val pending = runtimeStateStore.drainDeferredMaterializedBuckets(priorityBuckets)
        pending.entries
            .groupBy { (_, stamp) -> stamp.sessionStamp }
            .forEach { (sessionStamp, entries) ->
                runTimelineMosaicSessionSink(
                    sessionOperationRunner = sessionOperationRunner,
                    sessionStamp = sessionStamp
                ) {
                    publishMaterializedCachedBuckets(
                        timeBuckets = entries.map { it.key }.toSet(),
                        expectedGenerations = entries.associate { it.key to it.value }
                    )
                }
            }
    }

    private fun requestDeferredTimelineDrainIfSettled() {
        if (!isTimelineScrollActive.value) {
            deferredTimelineDrainSignal.trySend(Unit)
        }
    }

    private suspend fun drainDeferredTimelineUpdatesIfSettled() {
        if (isTimelineScrollActive.value) return
        val priorityBuckets = timelineBucketsForIndexes(settledTimelineBucketIndexes()).toSet()
        drainDeferredScrollMaterialization(priorityBuckets)
        publishDeferredScrollMosaicUpdates(priorityBuckets)
        scheduleProgressiveMosaicFlush(immediate = true)
    }

    fun datePickerYearRange(today: LocalDate): IntRange =
        timelineDatePickerYearRange(state.value.buckets, today)

    suspend fun resolveDateTarget(date: LocalDate): Result<TimelineDateTarget?> =
        runSuspendCatching {
            sessionOperationRunner.runForOwner(ownerSessionEpoch) {
                val bucket = withContext(Dispatchers.Default) {
                    timelineBucketForDate(state.value.buckets, date)
                } ?: return@runForOwner null
                val snapshot = getBucketAssetsUseCase.verifiedSnapshot(bucket.timeBucket)
                    ?: return@runForOwner null
                withContext(Dispatchers.Default) {
                    TimelineDateTarget(
                        timeBucket = bucket.timeBucket,
                        assetId = timelineAssetForDate(bucket.timeBucket, snapshot.assets, date)?.id
                    )
                }
            }
        }

    fun scrollTargetForFraction(fraction: Float): TimelineScrollTarget? {
        val snapshot = state.value
        return timelineScrollTargetForFraction(snapshot.pageIndex, snapshot.displayIndex, fraction)
    }

    private fun advanceTimelineMosaicRuntimeGeneration(reason: String) {
        runtimeStateStore.advanceGlobalGeneration()
        log.d { "Timeline Mosaic runtime generation advanced reason=<redacted> generation=<redacted>" }
    }

    private fun advanceTimelineMosaicBucketGeneration(
        timeBucket: String,
        reason: String
    ) {
        runtimeStateStore.invalidateBucket(timeBucket)
        log.d {
            "Timeline Mosaic bucket generation advanced bucket=<redacted> reason=<redacted> " +
                    "generation=<redacted>"
        }
    }

    private suspend fun applyTimelineMosaicConfigMutation(
        transform: (UiConfig) -> UiConfig
    ): Boolean {
        val resetMode = mutateTimelineRuntime {
            var current: UiConfig
            var next: UiConfig
            do {
                current = _uiConfig.value
                next = transform(current)
                if (next == current) return@mutateTimelineRuntime null
            } while (!_uiConfig.compareAndSet(current, next))

            val configChanged = activeMosaicConfigFor(current) != activeMosaicConfigFor(next)
            if (!configChanged && timelineMosaicGeometryRequest(current) == timelineMosaicGeometryRequest(next)) {
                return@mutateTimelineRuntime null
            }
            val mode = if (!configChanged && next.viewConfig.mosaicEnabled && next.viewConfig.cacheMosaicResults) {
                TimelineMosaicRuntimeResetMode.ReprojectReady
            } else {
                TimelineMosaicRuntimeResetMode.ClearPublished
            }

            cancelSkeletonLoadLocked()
            mosaicPublication.repairRequired.value = emptySet()
            mosaicPublication.recomputedRepair.value = emptySet()
            advanceTimelineMosaicRuntimeGeneration("applied-config")
            progressiveMosaicBuffer.clearAll()
            _mosaicStates.value = timelineMosaicStatesAfterReset(_mosaicStates.value, mode)
            _mosaicGeometryStates.value = emptyMap()
            _bucketGeometryStates.value = emptyMap()
            _bucketData.update { data ->
                data.copy(geometryReadyBuckets = emptySet())
            }
            if (!restorePreparedSkeletonForActiveConfigLocked()) {
                timelineGeometryReady.value = timelineSkeletonIdentity(next) == null
            }
            mode
        }
        if (resetMode != null) {
            while (true) {
                try {
                    beginTimelineMosaicRuntimeReset(resetMode)
                    break
                } catch (_: StaleSessionOperationException) {
                    // A failed session mutation keeps this owner mounted. Wait
                    // for admission to reopen and retry the reset for the
                    // already-applied config instead of stranding placeholders.
                } catch (_: SessionOperationRejectedException) {
                    // The reset raced closed admission before it registered.
                }
                val admittedStamp = sessionOperationRunner.awaitAdmittedStamp()
                if (admittedStamp.ownerEpoch != ownerSessionEpoch) return false
            }
        }
        return resetMode != null
    }

    private suspend fun cancelObsoleteTimelineMosaicWorkForConfigPrepare() {
        beginTimelineMosaicRuntimeReset(TimelineMosaicRuntimeResetMode.PreservePublished)
    }

    private suspend fun beginTimelineMosaicRuntimeReset(mode: TimelineMosaicRuntimeResetMode) {
        val completion = CompletableDeferred<Unit>()
        val enqueued = KoinPlatformTools.synchronized(timelineMosaicResetLock) {
            if (isTimelineMosaicResetClosed) return@synchronized false
            val next = nextTimelineMosaicResetId + 1L
            nextTimelineMosaicResetId = next
            timelineMosaicResetRequests[next] = TimelineMosaicRuntimeResetRequest(
                completion = completion,
                mode = mode
            )
            timelineMosaicQueue.send(TimelineMosaicQueueCommand.BeginReset(next))
            true
        }
        if (enqueued) completion.await()
    }

    private suspend fun completeTimelineMosaicRuntimeReset(resetId: Long) {
        val resetMode = KoinPlatformTools.synchronized(timelineMosaicResetLock) {
            timelineMosaicResetRequests[resetId]?.mode
        } ?: TimelineMosaicRuntimeResetMode.PreservePublished
        val resetResult = runIsolatedTimelineRuntimeReset {
            sessionOperationRunner.runForOwner(ownerSessionEpoch) {
                mutateTimelineRuntime {
                    advanceTimelineMosaicRuntimeGeneration("progressive-clear")
                    progressiveMosaicBuffer.clearAll()
                    _mosaicStates.update { states ->
                        timelineMosaicStatesAfterReset(states, resetMode)
                    }
                    if (resetMode != TimelineMosaicRuntimeResetMode.PreservePublished) {
                        _mosaicGeometryStates.value = emptyMap()
                        _bucketGeometryStates.value = emptyMap()
                        _bucketData.update { data ->
                            data.copy(geometryReadyBuckets = emptySet())
                        }
                        restorePreparedSkeletonForActiveConfigLocked()
                    }
                }
            }
        }
        resetResult.onFailure { error ->
            if (error !is CancellationException) {
                log.e { "Timeline Mosaic runtime reset failed" }
            }
        }
        timelineMosaicQueue.send(TimelineMosaicQueueCommand.EndReset(resetId))
        val (resetRequest, staleRequests) = KoinPlatformTools.synchronized(timelineMosaicResetLock) {
            val request = timelineMosaicResetRequests.remove(resetId)
            val stale = timelineMosaicResetRequests.keys
                .filter { it < resetId }
                .mapNotNull(timelineMosaicResetRequests::remove)
            request to stale
        }
        staleRequests.forEach { it.completion.complete(Unit) }
        resetRequest?.completion?.let { completion ->
            resetResult.fold(
                onSuccess = { completion.complete(Unit) },
                onFailure = { error -> completion.completeExceptionally(error) }
            )
        }
    }

    private suspend fun <T> mutateTimelineRuntime(block: suspend () -> T): T =
        timelineRuntimePublicationMutex.withLock {
            block()
        }

    private suspend fun <T> commitTimelineRuntime(
        requireSettled: Boolean = true,
        isCurrent: suspend () -> Boolean = { true },
        block: suspend () -> T
    ): T? =
        timelineRuntimePublicationMutex.withLock {
            if (requireSettled && isTimelineScrollActive.value) {
                null
            } else if (!isCurrent()) {
                null
            } else {
                block()
            }
        }

    private fun loadBucketIndexes(
        bucketIndexes: List<Int>,
        priority: TimelineRefreshQueuePriority = TimelineRefreshQueuePriority.Normal,
        source: TimelineServerRefreshSource = TimelineServerRefreshSource.Visible
    ) {
        val buckets = state.value.buckets
        val timeBuckets = bucketIndexes
            .filter { it in buckets.indices }
            .distinct()
            .map { index -> buckets[index].timeBucket }
        viewModelScope.launch(Dispatchers.IO) {
            enqueueVisibleBucketRefreshes(
                timeBuckets = timeBuckets,
                force = false,
                priority = priority,
                source = source
            )
        }
    }

    private fun bucketIndexesNear(bucketIndex: Int): List<Int> {
        val bucketCount = state.value.buckets.size
        return ((bucketIndex - PREFETCH_BUCKET_RADIUS)..(bucketIndex + PREFETCH_BUCKET_RADIUS))
            .filter { it in 0 until bucketCount }
    }

    private fun bucketIndexesNearPriority(bucketIndex: Int): List<Int> =
        buildList {
            add(bucketIndex)
            for (distance in 1..PREFETCH_BUCKET_RADIUS) {
                add(bucketIndex - distance)
                add(bucketIndex + distance)
            }
        }
            .filter { it in 0 until state.value.buckets.size }
            .distinct()

    fun retryBucket(timeBucket: String) {
        viewModelScope.launch(Dispatchers.IO) {
            log.d { "Retrying bucket: <redacted>" }
            if (_verificationFailed.value) retryVerification()
            if (timeBucket in _bucketData.value.cachedBuckets) {
                materializeCachedBucketIfAvailable(timeBucket)
                return@launch
            }
            loadBucketAssetsIfNeeded(
                timeBucket = timeBucket,
                force = true,
                keepCachedRowsOnFailure = false,
                source = TimelineServerRefreshSource.Retry
            )
        }
    }

    /**
     * Resolve a scroll-back target for the grid after returning from the pager.
     * Use the materialized asset's index when available, then its bucket header
     * while the bucket's rows are still loading.
     */
    fun getDisplayItemIndexForReturn(
        assetId: String?,
        bucketTimeBucket: String?
    ): Int? {
        val index = state.value.displayIndex
        return assetId?.let(index.assetDisplayIndexById::get)
            ?: bucketTimeBucket?.let { index.displayIndexByGridKey[timelineBucketHeaderKey(it)] }
    }

    suspend fun getGlobalPhotoIndex(assetId: String): Int? {
        val pages = state.value.pageIndex
        pages.loadedAssetPageIndexes[assetId]?.let { return it }
        if (pages.totalPages == 0) return null
        return runSuspendCatching { verifiedPhotoIndex(assetId) }.getOrElse {
            _verificationFailed.value = true
            null
        }
    }

    // The open pager may choose a successor only after a successful lookup returns null.
    internal suspend fun verifiedPhotoIndex(assetId: String): Int? {
        val s = state.value
        return sessionOperationRunner.runForOwner(ownerSessionEpoch) {
            getBucketAssetsUseCase.verifiedPage(assetId, s.buckets, s.pageIndex)
        }
    }

    // --- Private ---

    private suspend fun captureManualSyncStart(requestId: Long): TimelineManualSyncStart =
        mutateTimelineRuntime {
            val snapshot = _uiConfig.value
            val geometryRequest =
                if (snapshot.viewConfig.mosaicEnabled && snapshot.viewConfig.cacheMosaicResults) {
                    timelineMosaicGeometryRequest(snapshot, snapshot.mosaicColumnCount)
                } else {
                    null
                }
            TimelineManualSyncStart(
                request = TimelineManualSyncRequest(
                    requestId = requestId,
                    coordinatorInstanceId = timelineManualSyncCoordinator.instanceId,
                    sessionStamp = sessionOperationRunner.stampForOwner(ownerSessionEpoch),
                    groupSize = snapshot.groupSize,
                    columnCount = snapshot.mosaicColumnCount,
                    families = snapshot.viewConfig.mosaicFamilies,
                    mosaicEnabled = snapshot.viewConfig.mosaicEnabled,
                    cacheMosaicResults = snapshot.viewConfig.cacheMosaicResults,
                    geometryRequest = geometryRequest,
                    hadBannerError = snapshot.bannerError is ConnectionUiMessage
                ),
                mosaicRuntimeOrigin = TimelineManualMosaicRuntimeOrigin(
                    requestId = requestId,
                    generationSnapshot = runtimeStateStore.generationSnapshot(),
                    assetRevisions = _bucketData.value.assetRevisions
                )
            )
        }

    private suspend fun handleManualSyncEvent(event: TimelineManualSyncEvent) {
        if (!isActiveManualSyncRequest(event)) return
        event.applyIfCurrentToTimelineOwner(
            sessionOperationRunner = sessionOperationRunner,
            ownerEpoch = ownerSessionEpoch
        ) applyEvent@{
            if (!isActiveManualSyncRequest(event)) return@applyEvent
            applyManualSyncEvent(event)
        }
    }

    private suspend fun applyManualSyncEvent(event: TimelineManualSyncEvent) {
        when (event) {
            is TimelineManualSyncEvent.Started -> {
                markManualSyncStarted(event.requestId)
            }

            is TimelineManualSyncEvent.Completed -> {
                handleManualSyncCompleted(event.result)
            }

            is TimelineManualSyncEvent.Failed -> {
                log.e { "Manual Timeline sync failed" }
                publishPartialAssetSyncFailure(event.cause)
                val completed = completeActiveManualSyncRequest(event.requestId) {
                    it.copy(
                        isSyncing = false,
                        bannerError = event.cause.timelineMessageOr(ConnectionUiMessage.CannotConnectToServer)
                    )
                }
                if (completed) {
                    if (shouldRepairTimelineSkeletonAfterSync(
                            skeletonIdentity = timelineSkeletonIdentity(_uiConfig.value),
                            skeletonState = _timelineSkeleton.value,
                            timelineGeometryReady = timelineGeometryReady.value,
                            requiredBuckets = expectedSkeletonBuckets(_bucketData.value)
                        )
                    ) {
                        requestPersistedBucketGeometryForCachedBuckets(event.sessionStamp)
                        requestVisibleTimelineMosaicCacheRead(event.sessionStamp)
                    }
                    enqueueCurrentVisibleBucketRefreshes()
                }
            }

            is TimelineManualSyncEvent.SessionCancelled -> {
                val completed = completeActiveManualSyncRequest(event.requestId) {
                    it.copy(isSyncing = false)
                }
                if (completed) enqueueCurrentVisibleBucketRefreshes()
            }
        }
    }

    private suspend fun handleManualSyncCompleted(result: TimelineManualSyncResult) {
        val assetResult = result.assetSyncResult
        val changedSuccessfulBucketIds =
            assetResult.changedBucketIds intersect assetResult.successfulBucketIds
        val mosaicResult = result.mosaicPrecomputeResult
        val mosaicBuckets = mosaicResult?.let { precomputeResult ->
            precomputeResult.successfulBucketIds + precomputeResult.failedBucketIds
        }.orEmpty()
        val manualMosaicRuntimeOrigin =
            if (mosaicBuckets.isEmpty()) null else {
                manualMosaicRuntimeOriginFor(result.request.requestId)
            }
        val bucketResult = result.bucketSyncResult
        rememberBucketMetadataChanges(
            bucketResult.staleBucketIds,
            bucketResult.removedBucketIds
        )
        invalidateRemovedBuckets(bucketResult.removedBucketIds)
        val mosaicPublicationOrigin = publishAssetSyncResult(
            successfulBucketIds = assetResult.successfulBucketIds,
            failedBucketIds = assetResult.failedBucketIds,
            changedBucketIds = assetResult.changedBucketIds,
            manualMosaicRuntimeOrigin = manualMosaicRuntimeOrigin,
            manualMosaicBuckets = mosaicBuckets
        )
        assetResult.successfulBucketIds.forEach { timeBucket ->
            markBucketServerRefreshed(timeBucket)
        }
        if (mosaicResult != null && result.request.geometryRequest != null) {
            if (mosaicPublicationOrigin == null) {
                requestTimelineMosaicCacheReadForBuckets(
                    timeBuckets = changedSuccessfulBucketIds,
                    source = TimelineMosaicWorkSource.RenderDemand,
                    sessionStamp = result.request.sessionStamp
                )
            } else {
                publishPrecomputedMosaicResult(
                    result = mosaicResult,
                    primaryGroupSize = result.request.groupSize,
                    columnCount = result.request.columnCount,
                    families = result.request.families,
                    geometryRequest = result.request.geometryRequest,
                    originStamp = mosaicPublicationOrigin.stamp,
                    originConfig = ActiveMosaicConfig(
                        groupSize = result.request.groupSize,
                        columnCount = result.request.columnCount,
                        families = result.request.families,
                        mosaicEnabled = result.request.mosaicEnabled,
                        cacheMosaicResults = result.request.cacheMosaicResults
                    ),
                    originAssetRevisions = mosaicPublicationOrigin.assetRevisions,
                    sessionStamp = result.request.sessionStamp
                )
                requestTimelineMosaicCacheReadForBuckets(
                    timeBuckets = changedSuccessfulBucketIds,
                    source = TimelineMosaicWorkSource.SyncPrecompute,
                    sessionStamp = result.request.sessionStamp
                )
                failurePublishFor(
                    timeBuckets = mosaicResult.failedBucketIds,
                    sessionStamp = result.request.sessionStamp,
                    groupSize = result.request.groupSize,
                    columnCount = result.request.columnCount,
                    families = result.request.families,
                    mosaicEnabled = result.request.mosaicEnabled,
                    cacheMosaicResults = result.request.cacheMosaicResults,
                    geometryRequest = result.request.geometryRequest,
                    stamp = mosaicPublicationOrigin.stamp,
                    revisions = mosaicPublicationOrigin.assetRevisions
                )?.let { markTimelineMosaicFailedForBuckets(it) }
            }
        }
        if (shouldRepairTimelineSkeletonAfterSync(
                skeletonIdentity = timelineSkeletonIdentity(_uiConfig.value),
                skeletonState = _timelineSkeleton.value,
                timelineGeometryReady = timelineGeometryReady.value,
                requiredBuckets = expectedSkeletonBuckets(_bucketData.value)
            )
        ) {
            requestPersistedBucketGeometryForCachedBuckets(result.request.sessionStamp).join()
            requestVisibleTimelineMosaicCacheRead(result.request.sessionStamp)
        }
        val skeletonFailed = shouldRepairTimelineSkeletonAfterSync(
            skeletonIdentity = timelineSkeletonIdentity(_uiConfig.value),
            skeletonState = _timelineSkeleton.value,
            timelineGeometryReady = timelineGeometryReady.value,
            requiredBuckets = expectedSkeletonBuckets(_bucketData.value)
        )
        val assetFailure = assetResult.failureMessage(ConnectionUiMessage.CannotConnectToServer)
        val completed = completeActiveManualSyncRequest(result.request.requestId) {
            it.copy(
                isSyncing = false,
                bannerError = assetFailure ?: it.bannerError as? TimelineUiMessage,
                bannerSuccess = if (assetFailure == null && !skeletonFailed && result.request.hadBannerError) {
                    ConnectionUiMessage.ConnectedToServer
                } else {
                    null
                }
            )
        }
        if (!completed) return
        log.d {
            "Timeline manual refresh finished successful=<redacted> " +
                    "failed=<redacted> changed=<redacted>"
        }
        enqueueCurrentVisibleBucketRefreshes()
    }

    private suspend fun prepareMosaicViewConfigTracked(config: ViewConfig): Result<Unit> =
        sessionOperationRunner.runForOwner(ownerSessionEpoch) {
            prepareMosaicViewConfigTrackedForSession(config)
        }

    private suspend fun prepareMosaicViewConfigTrackedForSession(config: ViewConfig): Result<Unit> {
        val normalized = config.normalized
        if (!normalized.cacheMosaicResults || !normalized.mosaicEnabled) return Result.success(Unit)
        val snapshot = _uiConfig.value
        val data = _bucketData.value
        val buckets = data.buckets
        if (buckets.isEmpty()) return Result.success(Unit)
        mosaicConfigPreparationCoordinator.cancelObsoleteWork()
        val geometryRequest = timelineMosaicGeometryRequest(
            availableWidth = snapshot.availableWidth,
            maxRowHeight = snapshot.rowHeightBounds.max,
            columnCount = normalized.mosaicColumnCount
        )
            ?: return Result.failure(IllegalStateException("Timeline geometry metrics are not ready"))
        log.d {
            "Blocking Timeline Mosaic prepare started buckets=<redacted> " +
                    "group=<redacted> columns=<redacted> " +
                    "families=<redacted>"
        }
        val claim = beginManualRefresh()
        try {
            val assetResult =
                if (allowTimelineServerRefresh(TimelineServerRefreshSource.BlockingMosaicPrepare)) {
                    syncAllTimelineAssetsWithRetry(buckets, context = "blocking-mosaic-prepare")
                        .getOrElse { return Result.failure(it) }
                } else {
                    log.d { "Blocking Timeline Mosaic prepare using cached bucket assets; server sync disabled by experiment" }
                    TimelineAssetSyncResult(
                        successfulBucketIds = buckets.map { it.timeBucket }.toSet(),
                        failedBucketIds = emptySet()
                    )
                }
            if (assetResult.failedBucketIds.isNotEmpty()) {
                return Result.failure(
                    IllegalStateException(
                        "Failed to sync Timeline buckets=${assetResult.failedBucketIds.size}"
                    )
                )
            }
            val changedSuccessfulBucketIds =
                assetResult.changedBucketIds intersect assetResult.successfulBucketIds
            val positiveCountBuckets = buckets.asSequence()
                .filter { it.timeBucket in assetResult.successfulBucketIds && it.count > 0 }
                .mapTo(linkedSetOf()) { it.timeBucket }
            val precomputeResult = prepareTimelineMosaicCacheAction(
                timeBuckets = assetResult.successfulBucketIds,
                groupSize = snapshot.groupSize,
                groupSizes = TIMELINE_MOSAIC_PRECOMPUTE_GROUP_SIZES,
                columnCount = normalized.mosaicColumnCount,
                families = normalized.mosaicFamilies,
                geometryRequest = geometryRequest,
                cacheDisplayResults = true
            ).getOrElse { return Result.failure(it) }
            if (precomputeResult.failedBucketIds.isNotEmpty() ||
                !precomputeResult.isCompleteFor(
                    expectedBucketIds = positiveCountBuckets,
                    requiredGroupSizes = TIMELINE_MOSAIC_PRECOMPUTE_GROUP_SIZES
                )
            ) {
                return Result.failure(
                    IllegalStateException(
                        "Failed to prepare Timeline Mosaic buckets=${precomputeResult.failedBucketIds.size}"
                    )
                )
            }
            publishBlockingMosaicPrepareResult(
                result = precomputeResult,
                changedBucketIds = changedSuccessfulBucketIds,
                primaryGroupSize = snapshot.groupSize,
                columnCount = normalized.mosaicColumnCount,
                families = normalized.mosaicFamilies,
                geometryRequest = geometryRequest
            )
            log.d {
                "Blocking Timeline Mosaic prepare completed buckets=<redacted>"
            }
            return Result.success(Unit)
        } finally {
            manualRefreshClaims.release(claim)
        }
    }

    private fun syncFromServer(isFullRefresh: Boolean = false) {
        syncJob?.cancel()
        syncJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            coldSync.runAttempt { token -> syncTimelineForOwner(isFullRefresh, token) }
        }
    }

    private suspend fun syncTimelineForOwner(isFullRefresh: Boolean, token: Long) {
        sessionOperationRunner.runStampedForOwner(ownerSessionEpoch) { sessionStamp ->
            withContext(Dispatchers.IO) sessionOperation@{
                syncActivityTracker.begin(SyncActivityKey.Timeline)
                var isColdSync = true
                try {
                val hasCachedBuckets = getTimelineBucketsUseCase.hasCachedBuckets()
                val hasCompletedColdSync = getTimelineBucketsUseCase.hasCompletedColdTimelineSync()
                // Complete the local reads before resolving startup so Retry repeats a failed read.
                val lastSync = getTimelineBucketsUseCase.getLastSyncedAt()
                val startupMode = timelineStartupMode(
                    hasCachedBuckets = hasCachedBuckets,
                    hasCompletedColdSync = hasCompletedColdSync,
                    isFullRefresh = isFullRefresh
                )
                isColdSync = startupMode == TimelineStartupMode.Cold
                val isCachedManualRefresh = startupMode == TimelineStartupMode.ManualRefresh
                val syncMode = when (startupMode) {
                    TimelineStartupMode.Cold -> "cold"
                    TimelineStartupMode.CachedLaunch -> "cached-launch"
                    TimelineStartupMode.ManualRefresh -> "manual-refresh"
                }

                val hadBannerError = _uiConfig.value.bannerError is ConnectionUiMessage
                val cacheOnlyLaunch = startupMode == TimelineStartupMode.CachedLaunch &&
                    !allowTimelineServerRefresh(TimelineServerRefreshSource.CachedLaunch)
                log.d {
                    "Timeline sync started mode=<redacted> hasCachedBuckets=<redacted> " +
                            "hasCompletedColdSync=<redacted> isFullRefresh=<redacted>"
                }

                if (isColdSync) {
                    coldSync.begin(token)
                    _buildError.value = null
                    log.d { "Timeline cold sync waiting for full-screen metrics before server sync" }
                    val metrics = _uiConfig
                        .filter { it.availableWidth > 0f }
                        .first()
                    log.d {
                        "Timeline cold sync metrics ready width=<redacted> " +
                                "height=<redacted> targetRowHeight=<redacted> " +
                                "mosaicColumns=<redacted>"
                    }
                } else {
                    // Another owner may already have completed the cache by the time Retry reads its marker.
                    coldSync.finish(token)
                    _uiConfig.update {
                        if (cacheOnlyLaunch) {
                            it.copy(isSyncing = true)
                        } else {
                            it.copy(isSyncing = true, bannerError = null, bannerSuccess = null)
                        }
                    }
                }

                _uiConfig.update { it.copy(lastSyncedAt = lastSync) }
                log.d { "Timeline sync lastSyncedAt=<redacted> mode=<redacted>" }

                if (cacheOnlyLaunch) {
                    if (shouldRepairTimelineSkeletonAfterSync(
                            skeletonIdentity = timelineSkeletonIdentity(_uiConfig.value),
                            skeletonState = _timelineSkeleton.value,
                            timelineGeometryReady = timelineGeometryReady.value,
                            requiredBuckets = expectedSkeletonBuckets(_bucketData.value)
                        )
                    ) {
                        requestPersistedBucketGeometryForCachedBuckets(sessionStamp).join()
                        requestVisibleTimelineMosaicCacheRead(sessionStamp)
                    }
                    _uiConfig.update { it.copy(isSyncing = false) }
                    log.d { "Timeline cached launch server sync skipped by cache-only warm launch experiment" }
                    return@sessionOperation
                }

                val claim = if (isCachedManualRefresh) {
                    log.d { "Timeline manual refresh waiting for visible refresh queue to pause" }
                    beginManualRefresh()
                } else null
                try {
                    log.d { "Timeline bucket metadata sync started mode=<redacted>" }
                    syncBucketMetadata().fold(
                        onSuccess = { syncResult ->
                            val buckets = syncResult.buckets
                            log.d {
                                "Timeline bucket metadata sync completed mode=<redacted> buckets=<redacted> " +
                                        "stale=<redacted> removed=<redacted>"
                            }
                            rememberBucketMetadataChanges(
                                syncResult.staleBucketIds,
                                syncResult.removedBucketIds
                            )
                            invalidateRemovedBuckets(
                                syncResult.removedBucketIds,
                                sessionStamp
                            )

                            if (isColdSync) {
                                log.d { "Timeline cold asset sync started buckets=<redacted>" }
                                val coldConfig = _uiConfig.value
                                val shouldPrepareMosaic = coldConfig.viewConfig.mosaicEnabled &&
                                        coldConfig.viewConfig.cacheMosaicResults
                                val geometryRequest = if (shouldPrepareMosaic) {
                                    timelineMosaicGeometryRequest(
                                        coldConfig,
                                        coldConfig.mosaicColumnCount
                                    )
                                } else {
                                    null
                                }
                                if (shouldPrepareMosaic && geometryRequest == null) {
                                    log.e { "Timeline cold sync cannot start without Mosaic geometry request" }
                                    failColdMosaic(token, sessionStamp)
                                } else {
                                    syncAllTimelineAssetsWithRetry(
                                        buckets,
                                        context = "cold-sync"
                                    ).fold(
                                        onSuccess = coldAssetSuccess@{ assetResult ->
                                            log.d {
                                                "Timeline cold asset sync completed successful=<redacted> " +
                                                        "failed=<redacted> changed=<redacted>"
                                            }
                                            val assetFailure = assetResult.failureMessage(ConnectionUiMessage.NoConnectionToServer)
                                            if (assetFailure != null) {
                                                coldSync.finish(token, assetFailure)
                                                _uiConfig.update { it.copy(isSyncing = false) }
                                                log.d {
                                                    "Timeline cold sync finished with failed buckets=<redacted> " +
                                                            "after retry"
                                                }
                                            } else {
                                                if (!shouldPrepareMosaic) {
                                                    val completed = finishColdSync(token, assetResult.successfulBucketIds) {
                                                        publishColdSyncAssetsOnly(assetResult.successfulBucketIds)
                                                    }
                                                    if (completed) {
                                                        requestVisibleTimelineMosaicCacheRead(
                                                            sessionStamp
                                                        )
                                                        log.d {
                                                            "Timeline cold sync finished without Mosaic cache prepare buckets=<redacted>"
                                                        }
                                                    }
                                                    return@coldAssetSuccess
                                                }
                                                val requiredGeometryRequest =
                                                    geometryRequest ?: run {
                                                        log.e { "Timeline cold sync lost Mosaic geometry request" }
                                                        failColdMosaic(token, sessionStamp)
                                                        return@coldAssetSuccess
                                                    }
                                                prepareTimelineMosaicCacheAction(
                                                    timeBuckets = assetResult.successfulBucketIds,
                                                    groupSize = coldConfig.groupSize,
                                                    groupSizes = TIMELINE_MOSAIC_PRECOMPUTE_GROUP_SIZES,
                                                    columnCount = coldConfig.mosaicColumnCount,
                                                    families = coldConfig.viewConfig.mosaicFamilies,
                                                    geometryRequest = requiredGeometryRequest,
                                                    cacheDisplayResults = coldConfig.viewConfig.cacheMosaicResults
                                                ).fold(
                                                    onSuccess = { mosaicResult ->
                                                        val positiveCountBuckets = if (assetResult.successfulBucketIds.isEmpty()) {
                                                            emptySet()
                                                        } else {
                                                            val verifiedBuckets = runSuspendCatching {
                                                                getTimelineBucketsUseCase.getVerifiedBuckets()
                                                            }.getOrElse {
                                                                failColdMosaic(token, sessionStamp)
                                                                return@fold
                                                            }
                                                            verifiedBuckets
                                                                .filter { it.timeBucket in assetResult.successfulBucketIds && it.count > 0 }
                                                                .mapTo(linkedSetOf()) { it.timeBucket }
                                                        }
                                                        val isComplete = mosaicResult.failedBucketIds.isEmpty() &&
                                                            mosaicResult.isCompleteFor(
                                                                expectedBucketIds = positiveCountBuckets,
                                                                requiredGroupSizes = TIMELINE_MOSAIC_PRECOMPUTE_GROUP_SIZES
                                                            )
                                                        if (!isComplete) {
                                                            failColdMosaic(token, sessionStamp)
                                                            log.d {
                                                                "Timeline cold sync finished with mosaicFailed=<redacted> " +
                                                                        "missingGeometry=<redacted>"
                                                            }
                                                            return@fold
                                                        }
                                                        val completed = finishColdSync(token, assetResult.successfulBucketIds) {
                                                            publishColdSyncResult(
                                                                result = mosaicResult,
                                                                verifiedEmptyCatalog = buckets.isEmpty(),
                                                                primaryGroupSize = coldConfig.groupSize,
                                                                columnCount = coldConfig.mosaicColumnCount,
                                                                families = coldConfig.viewConfig.mosaicFamilies,
                                                                geometryRequest = requiredGeometryRequest
                                                            )
                                                        }
                                                        if (completed) {
                                                            log.d { "Timeline cold sync finished successfully buckets=<redacted>" }
                                                        }
                                                    },
                                                    onFailure = {
                                                        log.e { "Failed cold Timeline Mosaic prepare" }
                                                        failColdMosaic(token, sessionStamp)
                                                    }
                                                )
                                            }
                                        },
                                        onFailure = { e ->
                                            log.e { "Failed full first timeline asset sync" }
                                            coldSync.finish(token, e.timelineMessageOr(ConnectionUiMessage.NoConnectionToServer))
                                            _uiConfig.update { it.copy(isSyncing = false) }
                                            log.d { "Timeline cold sync finished with asset-sync failure" }
                                        }
                                    )
                                }
                            } else if (isFullRefresh) {
                                log.d { "Timeline manual refresh asset sync starting buckets=<redacted>" }
                                syncCachedBucketsManually(buckets, hadBannerError, sessionStamp)
                            } else {
                                // Cached launch only refreshes bucket metadata. Asset
                                // requests are deferred to the visible-bucket queue
                                // so launch sync does not compete with scrolling.
                                if (shouldRepairTimelineSkeletonAfterSync(
                                        skeletonIdentity = timelineSkeletonIdentity(_uiConfig.value),
                                        skeletonState = _timelineSkeleton.value,
                                        timelineGeometryReady = timelineGeometryReady.value,
                                        requiredBuckets = expectedSkeletonBuckets(_bucketData.value)
                                    )
                                ) {
                                    requestPersistedBucketGeometryForCachedBuckets(sessionStamp, onlyIfIdle = true)
                                    requestVisibleTimelineMosaicCacheRead(sessionStamp)
                                }
                                _uiConfig.update {
                                    it.copy(
                                        isSyncing = false,
                                        bannerSuccess = if (hadBannerError) ConnectionUiMessage.ConnectedToServer else null
                                    )
                                }
                                log.d { "Timeline cached launch metadata sync finished; enqueueing visible bucket refreshes" }
                                enqueueCurrentVisibleBucketRefreshes()
                            }
                        },
                        onFailure = { e ->
                            log.e { "Failed to sync buckets from server" }
                            if (isColdSync) {
                                coldSync.finish(token, e.timelineMessageOr(ConnectionUiMessage.NoConnectionToServer))
                                log.d { "Timeline cold sync finished with bucket metadata failure" }
                            } else {
                                _uiConfig.update {
                                    it.copy(
                                        isSyncing = false,
                                        bannerError = e.timelineMessageOr(
                                            ConnectionUiMessage.CannotConnectToServer
                                        )
                                    )
                                }
                                log.d { "Timeline cached sync finished with bucket metadata failure mode=<redacted>" }
                            }
                        }
                    )
                } finally {
                    if (claim != null) {
                        manualRefreshClaims.release(claim)
                        log.d { "Timeline manual refresh finished; resuming visible refresh queue" }
                        enqueueCurrentVisibleBucketRefreshes()
                    }
                }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (isColdSync) {
                        coldSync.finish(token, error.timelineMessageOr(ConnectionUiMessage.NoConnectionToServer))
                        _uiConfig.update { it.copy(isSyncing = false) }
                    } else {
                        _uiConfig.update {
                            it.copy(
                                isSyncing = false,
                                bannerError = error.timelineMessageOr(ConnectionUiMessage.CannotConnectToServer)
                            )
                        }
                    }
                } finally {
                    syncActivityTracker.end(SyncActivityKey.Timeline)
                }
            }
        }
    }

    private suspend fun failColdMosaic(token: Long, sessionStamp: SessionOperationStamp) {
        coldSync.finish(token, TimelineUiMessage.MosaicLayoutFailed)
        _uiConfig.update { it.copy(isSyncing = false) }
        requestPersistedBucketGeometryForCachedBuckets(sessionStamp, onlyIfIdle = true)
        requestVisibleTimelineMosaicCacheRead(sessionStamp)
    }

    private suspend fun finishColdSync(
        token: Long,
        successfulBucketIds: Set<String>,
        publish: suspend () -> Unit
    ): Boolean {
        val completed = coldSync.complete(token, publish) {
            successfulBucketIds.forEach { markBucketServerRefreshed(it) }
            _buildError.value = null
        }
        if (!completed) log.e { "Failed to publish or mark Timeline cold sync complete" }
        _uiConfig.update { it.copy(isSyncing = false) }
        return completed
    }

    private suspend fun beginManualRefresh(origin: TimelineManualMosaicRuntimeOrigin? = null) =
        manualRefreshClaims.begin(origin) {
            if (origin != null && origin.requestId != ownedManualSyncRequestId.value) {
                throw CancellationException("Manual Timeline refresh was retired")
            }
            pendingVisibleRefreshBuckets.clear()
            pendingScrollbarDragRefreshBuckets.clear()
            visibleRefreshJob
        }

    private suspend fun retireManualSyncRequest(requestId: Long) {
        withContext(NonCancellable) {
            refreshQueueMutex.withLock {
                manualRefreshClaims.releaseRequestLocked(requestId)
                if (ownedManualSyncRequestId.compareAndSet(requestId, null)) {
                    _uiConfig.update { it.copy(isSyncing = false) }
                }
            }
            timelineManualSyncCoordinator.acknowledgeOrRetire(requestId)
        }
    }

    private fun isActiveManualSyncRequest(event: TimelineManualSyncEvent): Boolean =
        event.matchesActiveRequest(ownedManualSyncRequestId.value)

    private suspend fun manualMosaicRuntimeOriginFor(
        requestId: Long
    ): TimelineManualMosaicRuntimeOrigin? = refreshQueueMutex.withLock {
        manualRefreshClaims.originForLocked(requestId)
    }

    private suspend fun markManualSyncStarted(requestId: Long): Boolean = refreshQueueMutex.withLock {
        if (ownedManualSyncRequestId.value != requestId ||
            requestId in timelineManualSyncCoordinator.terminalEvents.value
        ) return@withLock false
        _uiConfig.update { it.copy(isSyncing = true, bannerError = null, bannerSuccess = null) }
        true
    }

    private suspend fun reportManualSyncHandlingFailure(requestId: Long, error: Exception) {
        completeActiveManualSyncRequest(requestId) {
            it.copy(isSyncing = false, bannerError = error.timelineMessageOr(ConnectionUiMessage.CannotConnectToServer))
        }
    }

    private suspend fun completeActiveManualSyncRequest(
        requestId: Long,
        transform: (UiConfig) -> UiConfig
    ): Boolean = refreshQueueMutex.withLock {
        if (ownedManualSyncRequestId.value != requestId) return@withLock false
        _uiConfig.update(transform)
        manualRefreshClaims.releaseRequestLocked(requestId)
        true
    }

    private suspend fun syncAllTimelineAssetsWithRetry(
        buckets: List<TimelineBucket>,
        context: String
    ): Result<TimelineAssetSyncResult> {
        val first = syncAllTimelineAssetsAction(buckets).getOrElse { error ->
            publishPartialAssetSyncFailure(error)
            return Result.failure(error)
        }
        if (first.failedBucketIds.isEmpty()) return Result.success(first)
        val retryBuckets = buckets.filter { it.timeBucket in first.failedBucketIds }
        log.d { "Timeline asset sync retry context=<redacted> buckets=<redacted>" }
        val retry = syncAllTimelineAssetsAction(retryBuckets).getOrElse { error ->
            val compatibilityFailure = error as? TimelineAssetSyncCompatibilityException
            if (compatibilityFailure != null) {
                val combined = first.mergeRetryResult(compatibilityFailure.partialResult)
                publishAssetSyncResult(
                    successfulBucketIds = combined.successfulBucketIds,
                    failedBucketIds = combined.failedBucketIds,
                    changedBucketIds = combined.changedBucketIds
                )
                return Result.failure(compatibilityFailure.withPartialResult(combined))
            }
            return Result.failure(error)
        }
        return Result.success(first.mergeRetryResult(retry))
    }

    private suspend fun publishPartialAssetSyncFailure(error: Throwable) {
        val partialResult =
            (error as? TimelineAssetSyncCompatibilityException)?.partialResult ?: return
        publishAssetSyncResult(
            successfulBucketIds = partialResult.successfulBucketIds,
            failedBucketIds = partialResult.failedBucketIds,
            changedBucketIds = partialResult.changedBucketIds
        )
    }

    private suspend fun rememberBucketMetadataChanges(
        staleBuckets: Set<String>,
        removedBuckets: Set<String>
    ) {
        refreshQueueMutex.withLock {
            staleBucketIds.removeAll(removedBuckets)
            staleBucketIds.addAll(staleBuckets)
            serverRefreshedBucketIds.removeAll(staleBuckets + removedBuckets)
            pendingVisibleRefreshBuckets.removeAll(removedBuckets)
            pendingScrollbarDragRefreshBuckets.removeAll(removedBuckets)
            materializationOwners.keys.removeAll(removedBuckets)
        }
        val invalidGeometryBuckets = removedBuckets
        if (invalidGeometryBuckets.isNotEmpty()) {
            mutateTimelineRuntime {
                invalidatePreparedSkeletonBucketsLocked(
                    timeBuckets = invalidGeometryBuckets,
                    removedBuckets = removedBuckets
                )
                _bucketData.update { data ->
                    data.copy(
                        geometryReadyBuckets = data.geometryReadyBuckets
                            .filter { it.timeBucket !in invalidGeometryBuckets }
                            .toSet()
                    )
                }
                _bucketGeometryStates.update { states ->
                    states.filterKeys { it.timeBucket !in invalidGeometryBuckets }
                }
            }
        }
    }

    private suspend fun markBucketServerRefreshed(timeBucket: String) {
        refreshQueueMutex.withLock {
            serverRefreshedBucketIds.add(timeBucket)
            staleBucketIds.remove(timeBucket)
            pendingVisibleRefreshBuckets.remove(timeBucket)
            pendingScrollbarDragRefreshBuckets.remove(timeBucket)
        }
    }

    private suspend fun enqueueCurrentVisibleBucketRefreshes() {
        val buckets = state.value.buckets
        val timeBuckets = visibleBucketIndexes
            .flatMap(::bucketIndexesNear)
            .distinct()
            .mapNotNull { index -> buckets.getOrNull(index)?.timeBucket }
        enqueueVisibleBucketRefreshes(
            timeBuckets = timeBuckets,
            force = false,
            priority = TimelineRefreshQueuePriority.Visible,
            source = TimelineServerRefreshSource.Visible
        )
    }

    private suspend fun enqueueVisibleBucketRefreshes(
        timeBuckets: List<String>,
        force: Boolean,
        priority: TimelineRefreshQueuePriority = TimelineRefreshQueuePriority.Normal,
        source: TimelineServerRefreshSource
    ) {
        if (timeBuckets.isEmpty()) return
        val requestedBuckets = timeBuckets.distinct()
        materializeCachedBucketsIfAvailable(requestedBuckets)
        if (!allowTimelineServerRefresh(source)) {
            log.d {
                "Timeline server bucket refresh skipped by cache-only warm launch experiment " +
                        "source=<redacted> buckets=<redacted>"
            }
            return
        }
        refreshQueueMutex.withLock {
            if (!manualRefreshClaims.isActiveLocked(ownedManualSyncRequestId.value)) {
                val data = _bucketData.value
                val bucketsToQueue = requestedBuckets.filter { timeBucket ->
                    shouldQueueVisibleBucketRefresh(timeBucket, data, force)
                }
                if (bucketsToQueue.isNotEmpty()) {
                    reorderPendingVisibleRefreshBuckets(bucketsToQueue, priority)
                }
                val shouldStartQueue = pendingVisibleRefreshBuckets.isNotEmpty() &&
                        (visibleRefreshJob == null || visibleRefreshJob?.isCompleted == true)
                if (shouldStartQueue) {
                    visibleRefreshJob = viewModelScope.launch(Dispatchers.IO) {
                        drainVisibleRefreshQueue()
                    }
                }
            }
        }
    }

    private fun reorderPendingVisibleRefreshBuckets(
        bucketsToQueue: List<String>,
        priority: TimelineRefreshQueuePriority
    ) {
        val ordering = reorderTimelineRefreshQueue(
            pendingBuckets = pendingVisibleRefreshBuckets,
            pendingDragBuckets = pendingScrollbarDragRefreshBuckets,
            bucketsToQueue = bucketsToQueue,
            priority = priority
        )
        pendingVisibleRefreshBuckets.clear()
        pendingVisibleRefreshBuckets.addAll(ordering.pendingBuckets)
        pendingScrollbarDragRefreshBuckets.clear()
        pendingScrollbarDragRefreshBuckets.addAll(ordering.pendingDragBuckets)
    }

    private fun shouldQueueVisibleBucketRefresh(
        timeBucket: String,
        data: BucketData,
        force: Boolean
    ): Boolean {
        if (timeBucket in refreshingBucketIds) return false
        if (timeBucket in data.loadingBuckets) return false
        if (!force &&
            timeBucket in data.failedBuckets &&
            timeBucket !in data.loadedBuckets &&
            timeBucket !in data.cachedBuckets
        ) {
            return false
        }
        if (force) return true
        if (timeBucket in staleBucketIds) return true
        if (timeBucket !in data.loadedBuckets) return true
        return timeBucket !in serverRefreshedBucketIds
    }

    private suspend fun drainVisibleRefreshQueue() {
        while (true) {
            val nextBucket = refreshQueueMutex.withLock {
                if (manualRefreshClaims.isActiveLocked(ownedManualSyncRequestId.value)) {
                    visibleRefreshJob = null
                    return
                }
                if (pendingVisibleRefreshBuckets.isEmpty()) {
                    visibleRefreshJob = null
                    return
                }
                pendingVisibleRefreshBuckets.removeAt(0)
            }
            loadBucketAssetsIfNeeded(
                timeBucket = nextBucket,
                force = true,
                keepCachedRowsOnFailure = true,
                source = TimelineServerRefreshSource.Visible
            )
        }
    }

    private suspend fun loadBucketAssetsIfNeeded(
        timeBucket: String,
        force: Boolean = false,
        keepCachedRowsOnFailure: Boolean = false,
        source: TimelineServerRefreshSource
    ): Boolean {
        val materializedCachedRows = materializeCachedBucketIfAvailable(timeBucket)
        if (!allowTimelineServerRefresh(source)) {
            log.d {
                "Timeline bucket server refresh skipped by cache-only warm launch experiment " +
                        "source=<redacted> bucket=<redacted> materializedCachedRows=<redacted>"
            }
            return materializedCachedRows
        }
        val showRenderLoading = timeBucket !in _bucketData.value.loadedBuckets
        return sessionOperationRunner.runStampedForOwner(ownerSessionEpoch) { sessionStamp ->
            if (!claimBucketRefresh(timeBucket, force, showRenderLoading)) return@runStampedForOwner false
            loadBucketAssetsForSession(
                timeBucket = timeBucket,
                keepCachedRowsOnFailure = keepCachedRowsOnFailure || materializedCachedRows,
                showRenderLoading = showRenderLoading,
                sessionStamp = sessionStamp
            )
        }
    }

    private suspend fun materializeCachedBucketIfAvailable(timeBucket: String): Boolean {
        if (timeBucket in _bucketData.value.loadedBuckets && hasCurrentBucketAssetsCache(timeBucket)) {
            return true
        }
        return timeBucket in materializeCachedBucketsIfAvailable(listOf(timeBucket))
    }

    fun assetsForRender(timeBucket: String): List<Asset>? =
        bucketAssetsCache.assetsForRender(timeBucket, ::currentBucketAssetGeneration)

    private fun currentBucketAssetGeneration(timeBucket: String): TimelineRuntimeBucketGenerationStamp =
        runtimeStateStore.generationSnapshot().bucketGenerationStampFor(timeBucket)

    private suspend fun removeBucketAssetsCache(timeBucket: String) {
        bucketAssetsCache.invalidate(timeBucket, currentBucketAssetGeneration(timeBucket))
    }

    private suspend fun getOrLoadBucketAssetsCache(
        timeBucket: String,
        expectedGeneration: TimelineRuntimeBucketGenerationStamp? = null
    ): List<Asset>? {
        val generation = expectedGeneration ?: currentBucketAssetGeneration(timeBucket)
        val origin = cacheOriginIfCurrent(timeBucket, generation) ?: return null
        bucketAssetsCache.getCurrent(timeBucket, generation)?.let { return it }
        val fetched = readCachedBucketAssets(timeBucket, generation) ?: return null
        return bucketAssetsCache.putIfCurrent(origin, fetched)?.installedEntry?.assets
            ?: bucketAssetsCache.getCurrent(timeBucket, generation)
    }

    private suspend fun readCachedBucketAssets(
        timeBucket: String,
        generation: TimelineRuntimeBucketGenerationStamp
    ): List<Asset>? {
        val fingerprint = _bucketData.value.verifiedFingerprints[timeBucket] ?: return null
        val snapshot = runSuspendCatching {
            getBucketAssetsUseCase.verifiedSnapshot(timeBucket, fingerprint)
        }.getOrNull()
        if (snapshot != null) return snapshot.assets
        log.e { "Failed to materialize cached Timeline bucket=<redacted>" }
        publishBucketLoadFailure(
            timeBucket = timeBucket,
            keepCachedRows = false,
            showRenderLoading = true,
            expectedGeneration = generation
        )
        return null
    }

    private suspend fun cacheOriginIfCurrent(
        timeBucket: String,
        expectedGeneration: TimelineRuntimeBucketGenerationStamp
    ): TimelineBucketAssetsRuntimeCache.Origin? =
        mutateTimelineRuntime {
            if (!runtimeStateStore.generationSnapshot().matches(expectedGeneration, timeBucket)) {
                return@mutateTimelineRuntime null
            }
            bucketAssetsCache.acceptCurrentGeneration(timeBucket, expectedGeneration)
            bucketAssetsCache.originFor(timeBucket, expectedGeneration)
        }

    private suspend fun hasCurrentBucketAssetsCache(timeBucket: String): Boolean =
        bucketAssetsCache.containsCurrent(timeBucket, ::currentBucketAssetGeneration)

    private suspend fun cachedBucketAssetsIfCurrent(
        timeBucket: String,
        expectedGeneration: TimelineRuntimeBucketGenerationStamp
    ): List<Asset>? =
        bucketAssetsCache.getCurrent(timeBucket, expectedGeneration)

    private suspend fun putMaterializedBucketAssetsCacheIfCurrent(
        origin: TimelineBucketAssetsRuntimeCache.Origin?,
        assets: List<Asset>,
    ): Pair<Boolean, TimelineBucketAssetsRuntimeCache.CacheWrite?> {
        val write = origin?.let { bucketAssetsCache.putIfCurrent(it, assets) }
        return (write != null) to write
    }

    private suspend fun restoreMaterializedBucketAssetsCacheIfStillOwned(
        write: TimelineBucketAssetsRuntimeCache.CacheWrite?
    ) {
        if (write != null) bucketAssetsCache.restoreIfOwned(write)
    }

    private suspend fun materializeCachedBucketsIfAvailable(timeBuckets: List<String>): Set<String> =
        sessionOperationRunner.runStampedForOwner(ownerSessionEpoch) { sessionStamp ->
            materializeCachedBucketsForSession(timeBuckets, sessionStamp)
        }

    private suspend fun materializeCachedBucketsForSession(
        timeBuckets: List<String>,
        sessionStamp: SessionOperationStamp
    ): Set<String> {
        if (timeBuckets.isEmpty()) return emptySet()
        // Materialization runs Room reads, writes bucketAssetsCache, and
        // publishes _bucketData updates. Each publish fires the combine flow
        // and triggers buildDisplayItems + LazyColumn re-measurement on Main —
        // the dominant cause of jank during fast list scrolling. Mosaic queue
        // work is already paused during active scroll; defer materialization
        // the same way. When the scroll settles, TimelineScreen's
        // ScrollSettled visibility callback re-routes through
        // onVisibleBucketsChanged → enqueueVisibleBucketRefreshes →
        // materializeCachedBucketsIfAvailable, which then does the work.
        // Unloaded buckets render exact aggregate-geometry placeholders during
        // scroll so the visible content height stays stable.
        if (isTimelineScrollActive.value) return emptySet()
        val requestedBuckets = timeBuckets.distinct()
        val chunks = timelineCachedMaterializationChunks(
            requestedBuckets = requestedBuckets,
            priorityBuckets = orderedVisibleOrTargetTimelineBuckets(),
            prefetchChunkSize = CACHED_BUCKET_MATERIALIZATION_CHUNK_SIZE
        )
        val materialized = mutableSetOf<String>()
        var roomReadCount = 0
        var publishChunkCount = 0
        // The first chunk is the visible/target priority chunk — publishing it
        // immediately keeps on-screen content responsive. Subsequent prefetch
        // chunks are offscreen, so we accumulate their loaded buckets and
        // publish them in one trailing _bucketData.update at the end of the
        // run. This collapses the warmup wave from N chunk publishes into 2,
        // dropping per-chunk combine emissions during the hot scroll window.
        val deferredPublishBuckets = linkedSetOf<String>()
        val deferredPublishGenerations = linkedMapOf<String, TimelineDeferredMaterializedBucketStamp>()
        val owner = currentCoroutineContext().job
        chunks.forEachIndexed { chunkIndex, chunk ->
            val claimed = claimCachedMaterializationBuckets(chunk, owner)
            if (claimed.isEmpty()) {
                if (chunkIndex < chunks.lastIndex) yield()
                return@forEachIndexed
            }
            try {
                val materializationGenerationSnapshot = runtimeStateStore.generationSnapshot()
                val loadedAssets = linkedMapOf<String, List<Asset>>()
                val loadedAssetGenerations = linkedMapOf<String, TimelineDeferredMaterializedBucketStamp>()
                val loadedAssetOrigins =
                    linkedMapOf<String, TimelineBucketAssetsRuntimeCache.Origin>()
                for (timeBucket in claimed) {
                    val materializationStamp = TimelineDeferredMaterializedBucketStamp(
                        sessionStamp = sessionStamp,
                        bucketGenerationStamp = materializationGenerationSnapshot
                            .bucketGenerationStampFor(timeBucket)
                    )
                    val materializationOrigin = cacheOriginIfCurrent(
                        timeBucket = timeBucket,
                        expectedGeneration = materializationStamp.bucketGenerationStamp
                    ) ?: continue
                    val cachedAssets = cachedBucketAssetsIfCurrent(
                        timeBucket = timeBucket,
                        expectedGeneration = materializationStamp.bucketGenerationStamp
                    )
                    val assets = if (cachedAssets != null) {
                        cachedAssets
                    } else {
                        roomReadCount++
                        readCachedBucketAssets(timeBucket, materializationStamp.bucketGenerationStamp) ?: continue
                    }
                    loadedAssets[timeBucket] = assets
                    loadedAssetGenerations[timeBucket] = materializationStamp
                    loadedAssetOrigins[timeBucket] = materializationOrigin
                }
                if (loadedAssets.isNotEmpty()) {
                    val currentGenerationSnapshot = runtimeStateStore.generationSnapshot()
                    val currentLoadedAssets = loadedAssets.filter { (timeBucket, _) ->
                        loadedAssetGenerations[timeBucket]?.let { expected ->
                            currentGenerationSnapshot.matches(expected.bucketGenerationStamp, timeBucket)
                        } == true
                    }
                    val installedWrites =
                        linkedMapOf<String, TimelineBucketAssetsRuntimeCache.CacheWrite?>()
                    val installedLoadedBuckets = linkedSetOf<String>()
                    currentLoadedAssets.forEach { (timeBucket, assets) ->
                        val (installed, write) = putMaterializedBucketAssetsCacheIfCurrent(
                            origin = loadedAssetOrigins[timeBucket],
                            assets = assets,
                        )
                        if (installed) {
                            installedLoadedBuckets.add(timeBucket)
                            installedWrites[timeBucket] = write
                        }
                    }
                    val postWriteGenerationSnapshot = runtimeStateStore.generationSnapshot()
                    val staleWrittenBuckets = installedLoadedBuckets.filter { timeBucket ->
                        loadedAssetGenerations[timeBucket]?.let { expected ->
                            !postWriteGenerationSnapshot.matches(expected.bucketGenerationStamp, timeBucket)
                        } ?: true
                    }
                    staleWrittenBuckets.forEach { timeBucket ->
                        restoreMaterializedBucketAssetsCacheIfStillOwned(
                            write = installedWrites[timeBucket]
                        )
                    }
                    val postWriteLoadedBuckets = installedLoadedBuckets - staleWrittenBuckets.toSet()
                    val loadedBuckets = postWriteLoadedBuckets
                    if (chunkIndex == 0) {
                        val published = publishMaterializedCachedBuckets(
                            timeBuckets = loadedBuckets,
                            expectedGenerations = loadedAssetGenerations
                        )
                        if (published.isNotEmpty()) {
                            materialized.addAll(published)
                            publishChunkCount++
                            if (_uiConfig.value.viewConfig.mosaicEnabled) {
                                requestTimelineMosaicCacheReadForBuckets(
                                    timeBuckets = published,
                                    sessionStamp = sessionStamp
                                )
                            }
                        }
                    } else {
                        deferredPublishBuckets.addAll(loadedBuckets)
                        loadedBuckets.forEach { timeBucket ->
                            loadedAssetGenerations[timeBucket]?.let { generation ->
                                deferredPublishGenerations[timeBucket] = generation
                            }
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) { releaseCachedMaterializationBuckets(claimed, owner) }
            }
            if (chunkIndex < chunks.lastIndex) yield()
        }
        if (deferredPublishBuckets.isNotEmpty()) {
            val deferredGenerations = deferredPublishBuckets
                .mapNotNull { timeBucket ->
                    deferredPublishGenerations[timeBucket]?.let { generation ->
                        timeBucket to generation
                    }
                }
                .toMap()
            val published = publishMaterializedCachedBuckets(
                timeBuckets = deferredPublishBuckets,
                expectedGenerations = deferredGenerations
            )
            if (published.isNotEmpty()) {
                materialized.addAll(published)
                publishChunkCount++
                if (_uiConfig.value.viewConfig.mosaicEnabled) {
                    requestTimelineMosaicCacheReadForBuckets(
                        timeBuckets = published,
                        sessionStamp = sessionStamp
                    )
                }
            }
        }
        if (materialized.isNotEmpty() || roomReadCount > 0) {
            log.d {
                "Timeline cached materialization completed requested=<redacted> " +
                        "materialized=<redacted> roomReads=<redacted> " +
                        "publishChunks=<redacted> elapsed=<redacted>"
            }
        }
        return materialized
    }

    private suspend fun claimCachedMaterializationBuckets(timeBuckets: List<String>, owner: Job): List<String> =
        refreshQueueMutex.withLock {
            val data = _bucketData.value
            timelineCachedMaterializationClaims(
                requestedBuckets = timeBuckets,
                cachedBuckets = data.cachedBuckets,
                loadedBuckets = data.loadedBuckets,
                materializingBuckets = materializationOwners.keys,
                inMemoryBuckets = bucketAssetsCache.currentKeys(::currentBucketAssetGeneration)
            ).also { claimed ->
                claimed.forEach { materializationOwners[it] = owner }
            }
        }

    private suspend fun releaseCachedMaterializationBuckets(timeBuckets: Collection<String>, owner: Job) {
        refreshQueueMutex.withLock {
            timeBuckets.forEach { if (materializationOwners[it] === owner) materializationOwners.remove(it) }
        }
    }

    private suspend fun publishMaterializedCachedBuckets(
        timeBuckets: Set<String>,
        expectedGenerations: Map<String, TimelineDeferredMaterializedBucketStamp>? = null
    ): Set<String> {
        if (timeBuckets.isEmpty()) return emptySet()
        val currentBuckets = expectedGenerations?.let { generations ->
            val generationSnapshot = runtimeStateStore.generationSnapshot()
            timeBuckets.filterTo(mutableSetOf()) { timeBucket ->
                generations[timeBucket]?.let { expected ->
                    generationSnapshot.matches(expected.bucketGenerationStamp, timeBucket)
                } == true
            }
        } ?: timeBuckets
        if (currentBuckets.isEmpty()) return emptySet()
        val currentGenerations = expectedGenerations ?: runtimeStateStore
            .generationSnapshot()
            .let { snapshot ->
                currentBuckets.associateWith { timeBucket ->
                    TimelineDeferredMaterializedBucketStamp(
                        sessionStamp = sessionOperationRunner.stampForOwner(ownerSessionEpoch),
                        bucketGenerationStamp = snapshot.bucketGenerationStampFor(timeBucket)
                    )
                }
            }
        return mutateTimelineRuntime {
            // If a materialization run finishes while the user is actively
            // scrolling, the _bucketData.update would otherwise fire combine
            // mid-gesture and cause LazyColumn re-measurement during scroll. Defer
            // the publish to onScrollInProgressChanged(false) where it drains
            // alongside mosaic publishes — same pattern.
            if (isTimelineScrollActive.value) {
                if (runtimeStateStore.deferMaterializedBuckets(currentBuckets, currentGenerations)) {
                    requestDeferredTimelineDrainIfSettled()
                }
                return@mutateTimelineRuntime emptySet()
            }
            var publishedBuckets: Set<String>? = null
            while (publishedBuckets == null) {
                val generationSnapshot = runtimeStateStore.generationSnapshot()
                val publishBuckets = currentBuckets.filterTo(mutableSetOf()) { timeBucket ->
                    currentGenerations[timeBucket]?.let { expected ->
                        generationSnapshot.matches(expected.bucketGenerationStamp, timeBucket)
                    } == true
                }
                if (publishBuckets.isEmpty()) {
                    publishedBuckets = emptySet()
                    break
                }
                val publishStamps = publishBuckets.associateWith { timeBucket ->
                    currentGenerations.getValue(timeBucket).bucketGenerationStamp
                }
                val data = _bucketData.value
                val (next, rollbackStates) = data.publishMaterializedBucketsWithStamps(publishStamps)
                if (_bucketData.compareAndSet(data, next)) {
                    val postPublishGenerationSnapshot = runtimeStateStore.generationSnapshot()
                    val stalePublishedBuckets = publishBuckets.filterTo(mutableSetOf()) { timeBucket ->
                        currentGenerations[timeBucket]?.let { expected ->
                            !postPublishGenerationSnapshot.matches(expected.bucketGenerationStamp, timeBucket)
                        } ?: true
                    }
                    if (stalePublishedBuckets.isEmpty()) {
                        publishedBuckets = publishBuckets
                        continue
                    }
                    _bucketData.update { current ->
                        current.rollbackMaterializedBucketsIfStillOwned(
                            rollbackStates.filterKeys { it in stalePublishedBuckets }
                        )
                    }
                    publishedBuckets = publishBuckets - stalePublishedBuckets
                }
            }
            publishedBuckets.orEmpty()
        }
    }

    private suspend fun claimBucketRefresh(
        timeBucket: String,
        force: Boolean = false,
        showRenderLoading: Boolean
    ): Boolean {
        val claimed = refreshQueueMutex.withLock {
            val data = _bucketData.value
            if (timeBucket in refreshingBucketIds ||
                (!force && showRenderLoading && (
                        timeBucket in data.loadedBuckets ||
                                timeBucket in data.loadingBuckets ||
                                timeBucket in data.failedBuckets
                        ))
            ) {
                false
            } else {
                refreshingBucketIds.add(timeBucket)
                true
            }
        }
        if (claimed && showRenderLoading) {
            _bucketData.update { data ->
                data.copy(
                    loadingBuckets = data.loadingBuckets + timeBucket,
                    failedBuckets = data.failedBuckets - timeBucket
                )
            }
        }
        return claimed
    }

    private suspend fun releaseBucketRefresh(timeBucket: String) {
        refreshQueueMutex.withLock {
            refreshingBucketIds.remove(timeBucket)
            clearBucketLoadingState(timeBucket)
        }
    }

    private suspend fun loadBucketAssetsForSession(
        timeBucket: String,
        keepCachedRowsOnFailure: Boolean,
        showRenderLoading: Boolean,
        sessionStamp: SessionOperationStamp
    ): Boolean {
        val hadCachedRows = timeBucket in _bucketData.value.loadedBuckets
        val hadAssetCache = assetsForRender(timeBucket) != null
        val loadGeneration = currentBucketAssetGeneration(timeBucket)
        log.d { "Syncing assets for bucket: <redacted>" }
        try {
            return loadBucketAssetsAction(timeBucket).fold(
                onSuccess = { syncResult ->
                    log.d { "Synced assets for bucket: <redacted>" }
                    // Sync success and content change are intentionally
                    // separate. Cached background refreshes should not move the
                    // render-facing state unless ordered persisted assets
                    // changed, but a newly visible cached bucket still needs to
                    // be marked materialized once its Room rows are available.
                    var publishedLoadResult = false
                    var shouldPublishLoadResult = false
                    var shouldRequestMosaicRead = false
                    var publishLoadGeneration: TimelineRuntimeBucketGenerationStamp? = null
                    val failedMosaicPublish = when {
                        syncResult.changed -> {
                            invalidateRuntimeMosaicAssignments(timeBucket)
                            val expectedGeneration = currentBucketAssetGeneration(timeBucket)
                            getOrLoadBucketAssetsCache(
                                timeBucket = timeBucket,
                                expectedGeneration = expectedGeneration
                            ) ?: return@fold false
                            if (!publishLoadedBucketResult(
                                    timeBucket = timeBucket,
                                    changed = true,
                                    expectedGeneration = expectedGeneration
                                )
                            ) {
                                return@fold false
                            }
                            publishedLoadResult = true
                            shouldRequestMosaicRead = true
                            val failedPublish = precomputeTimelineMosaicForBuckets(
                                setOf(timeBucket),
                                sessionStamp
                            )
                            failedPublish
                        }

                        assetsForRender(timeBucket) == null -> {
                            val expectedGeneration = currentBucketAssetGeneration(timeBucket)
                            getOrLoadBucketAssetsCache(
                                timeBucket = timeBucket,
                                expectedGeneration = expectedGeneration
                            ) ?: return@fold false
                            publishLoadGeneration = expectedGeneration
                            shouldPublishLoadResult = true
                            shouldRequestMosaicRead = true
                            null
                        }

                        hadCachedRows && hadAssetCache -> {
                            clearBucketLoadingState(timeBucket)
                            log.d { "Timeline bucket unchanged; render state preserved bucket=<redacted>" }
                            null
                        }

                        else -> {
                            publishLoadGeneration = currentBucketAssetGeneration(timeBucket)
                            shouldPublishLoadResult = true
                            shouldRequestMosaicRead = true
                            null
                        }
                    }
                    if (!publishedLoadResult && shouldPublishLoadResult) {
                        val expectedGeneration = publishLoadGeneration
                            ?: currentBucketAssetGeneration(timeBucket)
                        if (!publishLoadedBucketResult(
                                timeBucket = timeBucket,
                                changed = syncResult.changed,
                                expectedGeneration = expectedGeneration
                            )
                        ) {
                            return@fold false
                        }
                    }
                    if (shouldRequestMosaicRead && _uiConfig.value.viewConfig.mosaicEnabled) {
                        requestTimelineMosaicCacheReadForBuckets(
                            timeBuckets = setOf(timeBucket),
                            source = TimelineMosaicWorkSource.SyncPrecompute,
                            sessionStamp = sessionStamp
                        )
                    }
                    failedMosaicPublish?.let { markTimelineMosaicFailedForBuckets(it) }
                    if (shouldRepairTimelineSkeletonAfterSync(
                            skeletonIdentity = timelineSkeletonIdentity(_uiConfig.value),
                            skeletonState = _timelineSkeleton.value,
                            timelineGeometryReady = timelineGeometryReady.value,
                            requiredBuckets = expectedSkeletonBuckets(_bucketData.value)
                        )
                    ) {
                        requestPersistedBucketGeometryForCachedBuckets(sessionStamp, onlyIfIdle = true)
                    }
                    markBucketServerRefreshed(timeBucket)
                    true
                },
                onFailure = { e ->
                    log.e { "Failed to sync assets for bucket: <redacted>" }
                    publishBucketLoadFailure(
                        timeBucket = timeBucket,
                        keepCachedRows = keepCachedRowsOnFailure && hadCachedRows,
                        showRenderLoading = showRenderLoading,
                        expectedGeneration = loadGeneration
                    )
                    false
                }
            )
        } finally {
            withContext(NonCancellable) { releaseBucketRefresh(timeBucket) }
        }
    }

    private fun clearBucketLoadingState(timeBucket: String) {
        _bucketData.update { data ->
            if (timeBucket in data.loadingBuckets) {
                data.copy(loadingBuckets = data.loadingBuckets - timeBucket)
            } else {
                data
            }
        }
    }

    private suspend fun publishLoadedBucketResult(
        timeBucket: String,
        changed: Boolean,
        expectedGeneration: TimelineRuntimeBucketGenerationStamp
    ): Boolean =
        commitTimelineRuntime(
            requireSettled = false,
            isCurrent = {
                runtimeStateStore.generationSnapshot().matches(expectedGeneration, timeBucket) &&
                        bucketAssetsCache.containsCurrent(timeBucket, expectedGeneration)
            }
        ) {
            _bucketData.update { data ->
                data.copy(
                    cachedBuckets = data.cachedBuckets + timeBucket,
                    loadingBuckets = data.loadingBuckets - timeBucket,
                    loadedBuckets = data.loadedBuckets + timeBucket,
                    failedBuckets = data.failedBuckets - timeBucket,
                    materializationPublishOwners = data.materializationPublishOwners + (
                            timeBucket to TimelineMaterializedBucketPublishOwner(
                                bucketGenerationStamp = expectedGeneration,
                                materializationRevision = data.materializationRevisionFor(timeBucket)
                            )
                            ),
                    assetRevisions = if (changed) {
                        data.assetRevisions.incrementRevision(timeBucket)
                    } else {
                        data.assetRevisions
                    }
                )
            }
            true
        } == true

    private suspend fun publishBucketLoadFailure(
        timeBucket: String,
        keepCachedRows: Boolean,
        showRenderLoading: Boolean,
        expectedGeneration: TimelineRuntimeBucketGenerationStamp
    ) {
        if (!showRenderLoading) return
        commitTimelineRuntime(
            requireSettled = false,
            isCurrent = {
                runtimeStateStore.generationSnapshot().matches(expectedGeneration, timeBucket)
            }
        ) {
            _bucketData.update { data ->
                data.copy(
                    loadingBuckets = data.loadingBuckets - timeBucket,
                    failedBuckets = if (keepCachedRows ||
                        (timeBucket in data.loadedBuckets && assetsForRender(timeBucket) != null)
                    ) {
                        data.failedBuckets - timeBucket
                    } else {
                        data.failedBuckets + timeBucket
                    }
                )
            }
        }
    }

    private suspend fun invalidateRemovedBuckets(
        timeBuckets: Set<String>,
        sessionStamp: SessionOperationStamp =
            sessionOperationRunner.stampForOwner(ownerSessionEpoch)
    ) {
        if (timeBuckets.isEmpty()) return
        timeBuckets.forEach { timeBucket ->
            invalidateRuntimeMosaicAssignments(timeBucket)
        }
        _bucketData.update { data ->
            data.copy(
                cachedBuckets = data.cachedBuckets - timeBuckets,
                geometryReadyBuckets = data.geometryReadyBuckets
                    .filter { it.timeBucket !in timeBuckets }
                    .toSet(),
                loadedBuckets = data.loadedBuckets - timeBuckets,
                loadingBuckets = data.loadingBuckets - timeBuckets,
                failedBuckets = data.failedBuckets - timeBuckets,
                materializationRevisions = data.materializationRevisions.filterKeys { it !in timeBuckets },
                materializationPublishOwners = data.materializationPublishOwners
                    .filterKeys { it !in timeBuckets },
                // Bucket-count changes alter placeholder height even before
                // assets are loaded, so structural bucket invalidation also
                // bumps the per-bucket content revision.
                assetRevisions = data.assetRevisions.incrementRevisions(timeBuckets)
            )
        }
        requestVisibleTimelineMosaicCacheRead(sessionStamp)
    }

    private fun expectedSkeletonBuckets(data: BucketData): Set<String> {
        val knownBuckets = data.cachedBuckets + data.loadedBuckets
        return data.buckets.asSequence()
            .filter { bucket ->
                bucket.timeBucket in knownBuckets &&
                        bucket.timeBucket !in data.failedBuckets &&
                        bucket.count > 0
            }
            .mapTo(linkedSetOf()) { it.timeBucket }
    }

    private fun loadedSkeletonNeedsRepair(data: BucketData, config: UiConfig, skeleton: TimelineSkeletonState): Boolean {
        if (skeleton.status != TimelineSkeletonLoadStatus.Loaded) return false
        val identity = timelineSkeletonIdentity(config) ?: return false
        return skeleton.identity == identity && !timelineSkeletonGateOpen(skeleton, identity, expectedSkeletonBuckets(data))
    }

    private fun buildTimelineState(
        data: BucketData,
        config: UiConfig,
        mosaicStates: Map<MosaicCacheKey, RuntimeMosaicState>,
        geometry: TimelineGeometryInputs
    ): TimelineState {
        val skeletonIdentity = timelineSkeletonIdentity(config)
        val requiredSkeletonBuckets = expectedSkeletonBuckets(data)
        if (memoAssetRevisions !== data.assetRevisions) {
            readyMosaicMemoByKey.pruneObsoleteRevisions(data.assetRevisions)
            memoAssetRevisions = data.assetRevisions
        }
        // Config is debounced, but clearing geometry emits immediately. Never publish
        // a projection built by combining a retired viewport with the new runtime.
        if ((skeletonIdentity != null && skeletonIdentity != timelineSkeletonIdentity(_uiConfig.value)) ||
            !timelineSkeletonGateOpen(geometry.skeleton, skeletonIdentity, requiredSkeletonBuckets)
        ) {
            return heldTimelineState(data, config, geometry.skeleton)
        }
        val mark = TimeSource.Monotonic.markNow()
        val mosaicLayoutSpec = timelineMosaicLayoutSpec(config)
        val skeletonBuckets = geometry.skeleton.buckets.takeIf {
            geometry.skeleton.identity == skeletonIdentity
        }.orEmpty()
        val displayItems = buildDisplayItems(
            data,
            config.groupSize,
            config.availableWidth,
            config.targetRowHeight,
            config.rowHeightBounds.max,
            mosaicLayoutSpec,
            config.viewConfig,
            mosaicStates,
            geometry.sections,
            geometry.buckets,
            skeletonBuckets
        )
        dispatchRepairRequiredMosaicKeys()
        val pageIndex = pageIndexForState(data)
        val scrollbarData = scrollbarDataForState(data.buckets, pageIndex)
        val displayIndex = displayIndexForItems(
            displayItems,
            data.buckets.map { bucket ->
                "${bucket.timeBucket}#${data.assetRevisionFor(bucket.timeBucket)}#" +
                        "${config.groupSize.apiValue}#${config.mosaicColumnCount}"
            }
        )
        val sectionLabelsByKey = timelineSectionLabels(data, config.groupSize, skeletonBuckets)
        val elapsed = mark.elapsedNow()
        if (elapsed.inWholeMilliseconds >= TIMELINE_REBUILD_LOG_THRESHOLD_MS) {
            log.d {
                "Timeline state rebuilt buckets=<redacted> loaded=<redacted> " +
                        "items=<redacted> rowMode=<redacted> elapsed=<redacted>"
            }
        }

        return TimelineState(
            groupSize = config.groupSize,
            targetRowHeight = config.targetRowHeight,
            rowHeightBounds = config.rowHeightBounds,
            isLoading = config.isLoading,
            isSourceReady = data.isSourceReady,
            hasVerifiedCatalog = data.hasVerifiedCatalog,
            hasPendingMonths = data.hasPendingMonths,
            error = config.error,
            displayItems = displayItems,
            displayIndex = displayIndex,
            sectionLabelsByKey = sectionLabelsByKey,
            yearMarkers = scrollbarData.yearMarkers,
            totalItemCount = scrollbarData.totalItemCount,
            cumulativeItemCounts = scrollbarData.cumulativeItemCounts,
            bucketDisplayLabels = scrollbarData.bucketDisplayLabels,
            pageIndex = pageIndex,
            buckets = data.buckets,
            viewConfig = config.viewConfig,
            bannerError = config.bannerError,
            bannerSuccess = config.bannerSuccess,
            lastSyncedAt = config.lastSyncedAt,
            isSyncing = config.isSyncing
        ).also {
            lastBuiltTimelineState = it
            lastBuiltFingerprints = data.verifiedFingerprints
        }
    }

    // Never expose an estimated cached layout: keep the last layout until the exact skeleton loads.
    private fun heldTimelineState(
        data: BucketData,
        config: UiConfig,
        skeleton: TimelineSkeletonState
    ): TimelineState =
        lastBuiltTimelineState?.takeIf { previous ->
            if (previous.pageIndex.totalPages == 0 && data.buckets.any { it.count > 0 }) {
                return@takeIf false
            }
            (previous.buckets.isNotEmpty() || data.buckets.isEmpty()) && previous.buckets.all { bucket ->
                val key = bucket.timeBucket
                key in data.verifiedFingerprints && data.verifiedFingerprints[key] == lastBuiltFingerprints[key]
            }
        }?.copy(
            isLoading = config.isLoading,
            isSourceReady = data.isSourceReady,
            hasVerifiedCatalog = data.hasVerifiedCatalog,
            hasPendingMonths = data.hasPendingMonths,
            error = config.error,
            bannerError = config.bannerError,
            bannerSuccess = config.bannerSuccess,
            lastSyncedAt = config.lastSyncedAt,
            isSyncing = config.isSyncing
        ) ?: TimelineState(
            groupSize = config.groupSize,
            targetRowHeight = config.targetRowHeight,
            rowHeightBounds = config.rowHeightBounds,
            isLoading = skeleton.status != TimelineSkeletonLoadStatus.Failed && _buildError.value == null,
            isSourceReady = data.isSourceReady,
            hasVerifiedCatalog = data.hasVerifiedCatalog,
            hasPendingMonths = data.hasPendingMonths,
            error = config.error,
            pageIndex = pageIndexForState(data),
            buckets = data.buckets,
            viewConfig = config.viewConfig,
            bannerError = config.bannerError,
            bannerSuccess = config.bannerSuccess,
            lastSyncedAt = config.lastSyncedAt,
            isSyncing = config.isSyncing
        )

    private fun dispatchRepairRequiredMosaicKeys() {
        if (pendingRepairRequiredMosaicKeys.isEmpty()) return
        val keys = pendingRepairRequiredMosaicKeys.toSet()
        pendingRepairRequiredMosaicKeys.clear()
        val newKeys = keys - mosaicPublication.repairRequired.value
        if (newKeys.isEmpty()) return
        viewModelScope.launch(Dispatchers.Default) {
            markTimelineMosaicRepairRequired(newKeys)
        }
    }

    private fun pageIndexForState(data: BucketData): TimelinePageIndex {
        val key = TimelinePageIndexCacheKey(
            bucketKeys = data.buckets.map { bucket ->
                val assets = assetsForRender(bucket.timeBucket)
                TimelinePageBucketKey(
                    timeBucket = bucket.timeBucket,
                    count = bucket.count,
                    assetRevision = data.assetRevisionFor(bucket.timeBucket),
                    materializationRevision = data.materializationRevisionFor(bucket.timeBucket),
                    loaded = assets != null
                )
            }
        )
        if (key == cachedPageIndexKey) return cachedPageIndex
        return computePageIndex(data.buckets).also { pageIndex ->
            cachedPageIndexKey = key
            cachedPageIndex = pageIndex
        }
    }

    private fun computePageIndex(buckets: List<TimelineBucket>): TimelinePageIndex {
        val starts = ArrayList<Int>(buckets.size)
        val counts = ArrayList<Int>(buckets.size)
        val assetIndexes = mutableMapOf<String, Int>()
        var start = 0
        for (bucket in buckets) {
            starts.add(start)
            val count = bucket.count
            val assets = assetsForRender(bucket.timeBucket)?.takeIf { it.size == count }
            counts.add(count)
            assets?.forEachIndexed { index, asset ->
                assetIndexes[asset.id] = start + index
            }
            start += count
        }
        return TimelinePageIndex(
            bucketStartPages = starts,
            bucketPageCounts = counts,
            totalPages = start,
            loadedAssetPageIndexes = assetIndexes
        )
    }

    private fun scrollbarDataForState(
        buckets: List<TimelineBucket>,
        pageIndex: TimelinePageIndex
    ): ScrollbarData {
        val key = TimelineScrollbarDataCacheKey(
            bucketTimeBuckets = buckets.map { it.timeBucket },
            pageIndex = pageIndex
        )
        if (key == cachedScrollbarDataKey) return cachedScrollbarData
        return computeScrollbarData(buckets, pageIndex).also { scrollbarData ->
            cachedScrollbarDataKey = key
            cachedScrollbarData = scrollbarData
        }
    }

    private fun displayIndexForItems(
        displayItems: List<TimelineDisplayItem>,
        bucketIdentities: List<String>
    ): TimelineDisplayIndex {
        if (displayItems === cachedDisplayIndexItems) {
            if (cachedDisplayIndex.bucketIdentityByIndex != bucketIdentities) {
                cachedDisplayIndex = cachedDisplayIndex.copy(bucketIdentityByIndex = bucketIdentities)
            }
            return cachedDisplayIndex
        }
        return buildTimelineDisplayIndex(displayItems).copy(bucketIdentityByIndex = bucketIdentities).also { displayIndex ->
            cachedDisplayIndexItems = displayItems
            cachedDisplayIndex = displayIndex
        }
    }

    private fun timelineSectionLabels(
        data: BucketData,
        groupSize: TimelineGroupSize,
        skeletonBuckets: Map<String, TimelineMosaicBucketSkeleton>
    ): Map<String, AssetGroupDisplayLabel> {
        val groupByDay = groupSize == TimelineGroupSize.DAY
        val sectionKeys = when {
            !groupByDay -> emptyMap()
            cachedSectionLabelsSkeletons === skeletonBuckets ->
                cachedSectionLabelsKey?.skeletonSectionKeys.orEmpty()
            else -> skeletonBuckets.mapValues { (_, skeleton) -> skeleton.sections.map { it.sectionKey } }
        }
        cachedSectionLabelsSkeletons = skeletonBuckets.takeIf { groupByDay }
        val key = TimelineSectionLabelsKey(
            buckets = data.buckets,
            groupSize = groupSize,
            groupingZoneId = timelineMosaicGroupingZoneId(groupSize),
            assetRevisions = if (groupByDay) data.assetRevisions else emptyMap(),
            materializationRevisions = if (groupByDay) data.materializationRevisions else emptyMap(),
            loadedBuckets = if (groupByDay) data.loadedBuckets else emptySet(),
            skeletonSectionKeys = sectionKeys
        )
        if (cachedSectionLabelsKey == key) return cachedSectionLabelsByKey

        val labels = buildMap {
            data.buckets.forEach { bucket ->
                put(
                    monthMosaicSectionKey(bucket.timeBucket),
                    bucket.displayLabel
                )
                if (groupSize == TimelineGroupSize.DAY) {
                    skeletonBuckets[bucket.timeBucket]?.sections?.forEach { section ->
                        timelineDaySectionDisplayLabel(section.sectionKey)?.let { put(section.sectionKey, it) }
                    }
                    val assets = assetsForRender(bucket.timeBucket) ?: return@forEach
                    dayGroupsForBucket(
                        timeBucket = bucket.timeBucket,
                        assetRevision = data.assetRevisionFor(bucket.timeBucket),
                        assets = assets
                    ).forEach { group -> put(group.sectionKey, group.label) }
                }
            }
        }
        cachedSectionLabelsKey = key
        cachedSectionLabelsByKey = labels
        return labels
    }

    /**
     * Runs exclusively on Dispatchers.Default (via flowOn in the combine pipeline).
     * Derived layout cache reads/writes are confined to this thread context;
     * the shared asset cache owns its own cross-dispatcher synchronization.
     */
    private fun buildDisplayItems(
        data: BucketData,
        groupSize: TimelineGroupSize,
        availableWidth: Float,
        targetRowHeight: Float,
        maxRowHeight: Float,
        mosaicLayoutSpec: MosaicLayoutSpec?,
        viewConfig: ViewConfig,
        mosaicStates: Map<MosaicCacheKey, RuntimeMosaicState>,
        mosaicGeometryStates: Map<MosaicCacheKey, TimelineMosaicSectionGeometry>,
        bucketGeometryStates: Map<MosaicCacheKey, Float>,
        skeletonBuckets: Map<String, TimelineMosaicBucketSkeleton>
    ): List<TimelineDisplayItem> {
        val mosaicColumnCount = mosaicLayoutSpec?.columnCount ?: DEFAULT_GRID_COLUMN_COUNT
        val bucketOrder = data.buckets.map { it.timeBucket }
        // Layout change invalidates only the DERIVED display items (which are
        // sized against width/rowHeight/groupSize). The raw bucket assets in
        // bucketAssetsCache are layout-independent and must survive pinch-to-
        // zoom without forcing a Room re-query for every bucket.
        //
        // Bucket order is also part of the derived cache identity because every
        // display item stores bucketIndex. Reusing old items after insert/remove
        // or reorder would leave click, scroll, and return targeting pointing at
        // the wrong bucket even when the bucket's own assets did not change.
        val layout = TimelineDisplayCacheLayout(
            groupSize = groupSize,
            dayGroupingZoneId = timelineMosaicGroupingZoneId(groupSize),
            availableWidth = availableWidth,
            targetRowHeight = targetRowHeight,
            maxRowHeight = maxRowHeight,
            mosaicColumnCount = mosaicColumnCount,
            viewConfig = viewConfig,
            bucketOrder = bucketOrder
        )
        if (displayItemsCache.updateLayout(layout)) readyMosaicMemoByKey.clear()

        val bucketGeometryRequest = timelineMosaicGeometryRequest(
            availableWidth = mosaicLayoutSpec?.availableWidth ?: availableWidth,
            maxRowHeight = maxRowHeight,
            columnCount = mosaicColumnCount
        )
        var anyChanged = false
        val newCache = mutableMapOf<String, List<TimelineDisplayItem>>()

        for ((index, bucket) in data.buckets.withIndex()) {
            val timeBucket = bucket.timeBucket
            val useMosaic = shouldUseMosaicLayout(mosaicLayoutSpec, viewConfig)
            val assetRevision = data.assetRevisionFor(timeBucket)
            val bucketGeometryKey = bucketGeometryRequest?.let {
                bucketGeometryCacheKey(
                    timeBucket = timeBucket,
                    groupSize = groupSize,
                    columnCount = mosaicColumnCount,
                    assetRevision = assetRevision,
                    families = viewConfig.mosaicFamilies,
                    geometryRequest = it
                )
            }
            val isRenderReady =
                timeBucket in data.loadedBuckets && assetsForRender(timeBucket) != null
            val materializationRevision = data.materializationRevisionFor(timeBucket)
            val stateKey = when {
                timeBucket in data.failedBuckets -> "failed"
                isRenderReady -> "loaded"
                useMosaic && bucketGeometryKey != null && bucketGeometryKey in data.geometryReadyBuckets -> "geometry_ready"
                else -> "placeholder"
            }
            val layoutKey = mosaicLayoutKeyForBucket(
                timeBucket = timeBucket,
                isLoaded = isRenderReady,
                isFailed = timeBucket in data.failedBuckets,
                groupSize = groupSize,
                mosaicColumnCount = mosaicColumnCount,
                assetRevision = assetRevision,
                viewConfig = viewConfig,
                useMosaic = useMosaic,
                mosaicStates = mosaicStates
            )
            val geometryKey = mosaicGeometryLayoutKeyForBucket(
                timeBucket = timeBucket,
                isLoaded = isRenderReady,
                groupSize = groupSize,
                mosaicColumnCount = mosaicColumnCount,
                assetRevision = assetRevision,
                viewConfig = viewConfig,
                useMosaic = useMosaic,
                mosaicGeometryStates = mosaicGeometryStates,
                bucketGeometryStates = bucketGeometryStates,
                bucketGeometryRequest = bucketGeometryRequest
            )
            val skeletonKey = skeletonBuckets[timeBucket]?.contentToken ?: "none"
            val cacheKey =
                "${timeBucket}_${stateKey}_${assetRevision}_${materializationRevision}_${layoutKey}_${geometryKey}_$skeletonKey"

            val cached = displayItemsCache.bucketItems[cacheKey]
            if (cached != null) {
                newCache[cacheKey] = cached
            } else {
                anyChanged = true
                val bucketItems = buildBucketItems(
                    data,
                    index,
                    bucket,
                    groupSize,
                    availableWidth,
                    targetRowHeight,
                    maxRowHeight,
                    mosaicLayoutSpec,
                    viewConfig,
                    useMosaic,
                    mosaicStates,
                    mosaicGeometryStates,
                    bucketGeometryStates,
                    bucketGeometryRequest,
                    skeletonBuckets[timeBucket]
                )
                newCache[cacheKey] = bucketItems
            }
        }

        displayItemsCache.reuseFlatItems(newCache, anyChanged)?.let { return it }

        val totalSize = newCache.values.sumOf { it.size }
        val items = ArrayList<TimelineDisplayItem>(totalSize)
        for ((index, bucket) in data.buckets.withIndex()) {
            val timeBucket = bucket.timeBucket
            val useMosaic = shouldUseMosaicLayout(mosaicLayoutSpec, viewConfig)
            val assetRevision = data.assetRevisionFor(timeBucket)
            val bucketGeometryKey = bucketGeometryRequest?.let {
                bucketGeometryCacheKey(
                    timeBucket = timeBucket,
                    groupSize = groupSize,
                    columnCount = mosaicColumnCount,
                    assetRevision = assetRevision,
                    families = viewConfig.mosaicFamilies,
                    geometryRequest = it
                )
            }
            val isRenderReady =
                timeBucket in data.loadedBuckets && assetsForRender(timeBucket) != null
            val materializationRevision = data.materializationRevisionFor(timeBucket)
            val stateKey = when {
                timeBucket in data.failedBuckets -> "failed"
                isRenderReady -> "loaded"
                useMosaic && bucketGeometryKey != null && bucketGeometryKey in data.geometryReadyBuckets -> "geometry_ready"
                else -> "placeholder"
            }
            val layoutKey = mosaicLayoutKeyForBucket(
                timeBucket = timeBucket,
                isLoaded = isRenderReady,
                isFailed = timeBucket in data.failedBuckets,
                groupSize = groupSize,
                mosaicColumnCount = mosaicColumnCount,
                assetRevision = assetRevision,
                viewConfig = viewConfig,
                useMosaic = useMosaic,
                mosaicStates = mosaicStates
            )
            val geometryKey = mosaicGeometryLayoutKeyForBucket(
                timeBucket = timeBucket,
                isLoaded = isRenderReady,
                groupSize = groupSize,
                mosaicColumnCount = mosaicColumnCount,
                assetRevision = assetRevision,
                viewConfig = viewConfig,
                useMosaic = useMosaic,
                mosaicGeometryStates = mosaicGeometryStates,
                bucketGeometryStates = bucketGeometryStates,
                bucketGeometryRequest = bucketGeometryRequest
            )
            val skeletonKey = skeletonBuckets[timeBucket]?.contentToken ?: "none"
            val cacheKey =
                "${timeBucket}_${stateKey}_${assetRevision}_${materializationRevision}_${layoutKey}_${geometryKey}_$skeletonKey"
            newCache[cacheKey]?.let { items.addAll(it) }
        }

        displayItemsCache.store(newCache, items)
        return items
    }

    private fun mosaicLayoutKeyForBucket(
        timeBucket: String,
        isLoaded: Boolean,
        isFailed: Boolean,
        groupSize: TimelineGroupSize,
        mosaicColumnCount: Int,
        assetRevision: Int,
        viewConfig: ViewConfig,
        useMosaic: Boolean,
        mosaicStates: Map<MosaicCacheKey, RuntimeMosaicState>
    ): String {
        if (!useMosaic || !isLoaded || isFailed) return "rows"
        val familiesKey = mosaicFamiliesKey(viewConfig.mosaicFamilies)
        if (groupSize != TimelineGroupSize.DAY) {
            val key = MosaicCacheKey(
                timeBucket = timeBucket,
                sectionKey = monthMosaicSectionKey(timeBucket),
                columnCount = mosaicColumnCount,
                assetRevision = assetRevision,
                familiesKey = familiesKey
            )
            return "mosaic_${mosaicStates[key].cacheToken()}"
        }
        val assets = assetsForRender(timeBucket) ?: return "mosaic_days_unloaded"
        val dayGroups = dayGroupsForBucket(timeBucket, assetRevision, assets)
        if (dayGroups.isEmpty()) return "mosaic_empty_days"
        return dayGroups.joinToString(
            separator = ";",
            prefix = "mosaic_days_"
        ) { dayGroup ->
            val key = MosaicCacheKey(
                timeBucket = timeBucket,
                sectionKey = dayGroup.sectionKey,
                columnCount = mosaicColumnCount,
                assetRevision = assetRevision,
                familiesKey = familiesKey
            )
            "${dayGroup.sectionKey}:${mosaicStates[key].cacheToken()}"
        }
    }

    private fun bucketGeometryCacheKey(
        timeBucket: String,
        groupSize: TimelineGroupSize,
        columnCount: Int,
        assetRevision: Int,
        families: Set<MosaicTemplateFamily>,
        geometryRequest: TimelineMosaicGeometryRequest
    ): MosaicCacheKey =
        mosaicCacheKey(
            timeBucket = timeBucket,
            sectionKey = timelineBucketGeometrySectionKey(timeBucket, groupSize, geometryRequest),
            columnCount = columnCount,
            assetRevision = assetRevision,
            families = families
        )

    private fun mosaicGeometryLayoutKeyForBucket(
        timeBucket: String,
        isLoaded: Boolean,
        groupSize: TimelineGroupSize,
        mosaicColumnCount: Int,
        assetRevision: Int,
        viewConfig: ViewConfig,
        useMosaic: Boolean,
        mosaicGeometryStates: Map<MosaicCacheKey, TimelineMosaicSectionGeometry>,
        bucketGeometryStates: Map<MosaicCacheKey, Float>,
        bucketGeometryRequest: TimelineMosaicGeometryRequest?
    ): String {
        if (!useMosaic) return "geometry_off"
        val familiesKey = mosaicFamiliesKey(viewConfig.mosaicFamilies)
        if (!isLoaded) {
            val request = bucketGeometryRequest ?: return "bucket_geometry_missing_request"
            val key = bucketGeometryCacheKey(
                timeBucket = timeBucket,
                groupSize = groupSize,
                columnCount = mosaicColumnCount,
                assetRevision = assetRevision,
                families = viewConfig.mosaicFamilies,
                geometryRequest = request
            )
            return "bucket_geometry_${bucketGeometryStates[key] ?: "missing"}"
        }
        if (groupSize != TimelineGroupSize.DAY) {
            val key = MosaicCacheKey(
                timeBucket = timeBucket,
                sectionKey = monthMosaicSectionKey(timeBucket),
                columnCount = mosaicColumnCount,
                assetRevision = assetRevision,
                familiesKey = familiesKey
            )
            return "geometry_${mosaicGeometryStates[key]?.contentToken ?: "missing"}"
        }
        val assets = assetsForRender(timeBucket) ?: return "geometry_days_unloaded"
        val dayGroups = dayGroupsForBucket(timeBucket, assetRevision, assets)
        return dayGroups.joinToString(
            separator = ";",
            prefix = "geometry_days_"
        ) { dayGroup ->
            val key = MosaicCacheKey(
                timeBucket = timeBucket,
                sectionKey = dayGroup.sectionKey,
                columnCount = mosaicColumnCount,
                assetRevision = assetRevision,
                familiesKey = familiesKey
            )
            "${dayGroup.sectionKey}:${mosaicGeometryStates[key]?.contentToken ?: "missing"}"
        }
    }

    private fun buildBucketItems(
        data: BucketData,
        index: Int,
        bucket: TimelineBucket,
        groupSize: TimelineGroupSize,
        availableWidth: Float,
        targetRowHeight: Float,
        maxRowHeight: Float,
        mosaicLayoutSpec: MosaicLayoutSpec?,
        viewConfig: ViewConfig,
        useMosaic: Boolean,
        mosaicStates: Map<MosaicCacheKey, RuntimeMosaicState>,
        mosaicGeometryStates: Map<MosaicCacheKey, TimelineMosaicSectionGeometry>,
        bucketGeometryStates: Map<MosaicCacheKey, Float>,
        bucketGeometryRequest: TimelineMosaicGeometryRequest?,
        skeleton: TimelineMosaicBucketSkeleton?
    ): List<TimelineDisplayItem> {
        val timeBucket = bucket.timeBucket
        val useAlignedMosaic = useMosaic && mosaicLayoutSpec != null
        val isFailed = timeBucket in data.failedBuckets
        val isLoaded = timeBucket in data.loadedBuckets && assetsForRender(timeBucket) != null
        val items = mutableListOf<TimelineDisplayItem>()

        items.add(
            HeaderItem(
                gridKey = timelineBucketHeaderKey(timeBucket),
                bucketIndex = index,
                sectionLabel = monthMosaicSectionKey(timeBucket),
                label = timeBucket,
                assetGroupDisplayLabel = bucket.displayLabel
            )
        )

        when {
            isFailed -> {
                items.add(
                    ErrorItem(
                        gridKey = "err_$timeBucket",
                        bucketIndex = index,
                        sectionLabel = monthMosaicSectionKey(timeBucket),
                        timeBucket = timeBucket
                    )
                )
            }

            !isLoaded -> {
                val cachedAssets = assetsForRender(timeBucket)
                val bucketGeometryKey = bucketGeometryRequest?.let {
                    bucketGeometryCacheKey(
                        timeBucket = timeBucket,
                        groupSize = groupSize,
                        columnCount = mosaicLayoutSpec?.columnCount ?: DEFAULT_GRID_COLUMN_COUNT,
                        assetRevision = data.assetRevisionFor(timeBucket),
                        families = viewConfig.mosaicFamilies,
                        geometryRequest = it
                    )
                }
                val bucketGeometryHeight = bucketGeometryKey?.let { bucketGeometryStates[it] }
                if (useAlignedMosaic && skeleton != null) {
                    items.addAll(timelineSkeletonBucketItems(timeBucket, index, groupSize, skeleton))
                } else if (useMosaic && bucketGeometryHeight != null) {
                    addGeometryPlaceholderItems(
                        items = items,
                        timeBucket = timeBucket,
                        sectionKey = timelinePlaceholderSectionKey(timeBucket, groupSize),
                        bucketIndex = index,
                        sectionLabel = monthMosaicSectionKey(timeBucket),
                        placeholderHeight = bucketGeometryHeight,
                        ordinalCount = bucket.count
                    )
                } else if (useMosaic && bucketGeometryKey != null && bucketGeometryKey in data.geometryReadyBuckets) {
                    // Exact geometry is known to be empty for this bucket.
                } else if (useMosaic && mosaicLayoutSpec != null && !viewConfig.cacheMosaicResults &&
                    !cachedAssets.isNullOrEmpty()
                ) {
                    addProjectedMosaicPlaceholderItems(
                        items = items,
                        timeBucket = timeBucket,
                        sectionKey = timelinePlaceholderSectionKey(timeBucket, groupSize),
                        bucketIndex = index,
                        sectionLabel = monthMosaicSectionKey(timeBucket),
                        assets = cachedAssets,
                        assignments = null,
                        mosaicLayoutSpec = mosaicLayoutSpec,
                        maxRowHeight = maxRowHeight
                    )
                } else {
                    addPlaceholderItems(
                        items = items,
                        timeBucket = timeBucket,
                        sectionKey = timelinePlaceholderSectionKey(timeBucket, groupSize),
                        bucketIndex = index,
                        sectionLabel = monthMosaicSectionKey(timeBucket),
                        assetCount = bucket.count,
                        groupSize = groupSize,
                        availableWidth = availableWidth,
                        targetRowHeight = if (useMosaic && mosaicLayoutSpec != null) {
                            mosaicLayoutSpec.cellHeight
                        } else {
                            targetRowHeight
                        }
                    )
                }
            }

            else -> {
                // Projection is deliberately cache-only. If cached Room refs
                // exist but the visible-bucket materializer has not published
                // assets into memory yet, this branch is not entered and the
                // bucket renders placeholders instead of blocking on Room.
                val assets = assetsForRender(timeBucket).orEmpty()
                if (assets.isNotEmpty()) {
                    val assetRevision = data.assetRevisionFor(timeBucket)
                    val dayGroupList = if (groupSize == TimelineGroupSize.DAY) {
                        dayGroupsForBucket(timeBucket, assetRevision, assets)
                    } else null
                    val aggregateGeometryHeight = bucketGeometryRequest?.let {
                        bucketGeometryStates[
                            bucketGeometryCacheKey(
                                timeBucket = timeBucket,
                                groupSize = groupSize,
                                columnCount = mosaicLayoutSpec?.columnCount
                                    ?: DEFAULT_GRID_COLUMN_COUNT,
                                assetRevision = assetRevision,
                                families = viewConfig.mosaicFamilies,
                                geometryRequest = it
                            )
                        ]
                    }

                    if (!dayGroupList.isNullOrEmpty()) {
                        val daySectionStates = dayGroupList.map { dayGroup ->
                            mosaicStates[
                                mosaicCacheKey(
                                    timeBucket = timeBucket,
                                    sectionKey = dayGroup.sectionKey,
                                    columnCount = mosaicLayoutSpec?.columnCount
                                        ?: DEFAULT_GRID_COLUMN_COUNT,
                                    assetRevision = assetRevision,
                                    families = viewConfig.mosaicFamilies
                                )
                            ]
                        }
                        val aggregatePlaceholderHeight = timelineAggregateGeometryPlaceholderHeight(
                            aggregateGeometryHeight = aggregateGeometryHeight,
                            sectionStates = daySectionStates
                        )
                        if (useMosaic && mosaicLayoutSpec != null && aggregatePlaceholderHeight != null &&
                            skeleton == null
                        ) {
                            addGeometryPlaceholderItems(
                                items = items,
                                timeBucket = timeBucket,
                                sectionKey = timelinePlaceholderSectionKey(timeBucket, groupSize),
                                bucketIndex = index,
                                sectionLabel = monthMosaicSectionKey(timeBucket),
                                placeholderHeight = aggregatePlaceholderHeight,
                                ordinalCount = assets.size
                            )
                            return items
                        }
                        var nextDayOrdinalBase = 0
                        for (dayGroup in dayGroupList) {
                            val dayOrdinalBase = nextDayOrdinalBase
                            nextDayOrdinalBase += dayGroup.assets.size
                            val daySectionKey = dayGroup.sectionKey
                            items.add(timelineDayHeader(timeBucket, index, dayGroup))
                            val dayMosaicKey = mosaicCacheKey(
                                timeBucket = timeBucket,
                                sectionKey = daySectionKey,
                                columnCount = mosaicLayoutSpec?.columnCount
                                    ?: DEFAULT_GRID_COLUMN_COUNT,
                                assetRevision = assetRevision,
                                families = viewConfig.mosaicFamilies
                            )
                            val dayMosaicState = mosaicStates[dayMosaicKey]
                            if (useAlignedMosaic &&
                                addAlignedMosaicSectionItems(
                                    items = items,
                                    timeBucket = timeBucket,
                                    sectionKey = daySectionKey,
                                    bucketIndex = index,
                                    sectionLabel = daySectionKey,
                                    assets = dayGroup.assets,
                                    state = dayMosaicState,
                                    cacheKey = dayMosaicKey,
                                    stateGeometry = mosaicGeometryStates[dayMosaicKey],
                                    skeletonSection = skeleton.sectionFor(daySectionKey, dayGroup.assets.size),
                                    mosaicLayoutSpec = mosaicLayoutSpec,
                                    maxRowHeight = maxRowHeight,
                                    families = viewConfig.mosaicFamilies
                                )
                            ) {
                                continue
                            }
                            when {
                                useMosaic &&
                                        mosaicLayoutSpec != null &&
                                        (dayMosaicState == null || dayMosaicState == RuntimeMosaicState.Pending) -> {
                                    addStrictMosaicPlaceholderItems(
                                        items = items,
                                        timeBucket = timeBucket,
                                        sectionKey = daySectionKey,
                                        bucketIndex = index,
                                        sectionLabel = daySectionKey,
                                        assets = dayGroup.assets,
                                        mosaicLayoutSpec = mosaicLayoutSpec,
                                        sectionGeometry = mosaicGeometryStates[dayMosaicKey],
                                        ordinalBase = dayOrdinalBase
                                    )
                                }

                                useMosaic && dayMosaicState is RuntimeMosaicState.Partial && mosaicLayoutSpec != null -> {
                                    addPartialMosaicItems(
                                        items = items,
                                        timeBucket = timeBucket,
                                        sectionKey = daySectionKey,
                                        bucketIndex = index,
                                        sectionLabel = daySectionKey,
                                        assets = dayGroup.assets,
                                        partial = dayMosaicState,
                                        mosaicLayoutSpec = mosaicLayoutSpec,
                                        maxRowHeight = maxRowHeight,
                                        sectionGeometry = mosaicGeometryStates[dayMosaicKey]
                                    )
                                }

                                useMosaic &&
                                        dayMosaicState is RuntimeMosaicState.Ready &&
                                        mosaicLayoutSpec != null &&
                                        mosaicGeometryStates[dayMosaicKey] != null -> {
                                    items.addAll(
                                        remapTimelineMosaicBandKeys(
                                            items = readyMosaicDisplayItems(
                                                cacheKey = dayMosaicKey,
                                                assets = dayGroup.assets,
                                                state = dayMosaicState,
                                                bucketIndex = index,
                                                sectionLabel = daySectionKey,
                                                mosaicLayoutSpec = mosaicLayoutSpec,
                                                maxRowHeight = maxRowHeight,
                                                families = viewConfig.mosaicFamilies
                                            ),
                                            timeBucket = timeBucket,
                                            sectionKey = daySectionKey
                                        )
                                    )
                                }

                                useMosaic && dayMosaicState == RuntimeMosaicState.Failed && mosaicLayoutSpec != null -> {
                                    addStrictMosaicPlaceholderItems(
                                        items = items,
                                        timeBucket = timeBucket,
                                        sectionKey = daySectionKey,
                                        bucketIndex = index,
                                        sectionLabel = daySectionKey,
                                        assets = dayGroup.assets,
                                        mosaicLayoutSpec = mosaicLayoutSpec,
                                        sectionGeometry = mosaicGeometryStates[dayMosaicKey],
                                        ordinalBase = dayOrdinalBase
                                    )
                                }

                                useMosaic -> {
                                    addPlaceholderItems(
                                        items = items,
                                        timeBucket = timeBucket,
                                        sectionKey = daySectionKey,
                                        bucketIndex = index,
                                        sectionLabel = daySectionKey,
                                        assetCount = dayGroup.assets.size,
                                        groupSize = TimelineGroupSize.MONTH,
                                        availableWidth = availableWidth,
                                        targetRowHeight = mosaicLayoutSpec?.cellHeight ?: targetRowHeight,
                                        ordinalBase = dayOrdinalBase
                                    )
                                }

                                else -> {
                                    items.addAll(
                                        packIntoRows(
                                            dayGroup.assets, index, daySectionKey,
                                            availableWidth,
                                            if (useMosaic && mosaicLayoutSpec != null) {
                                                mosaicFallbackRowHeight(
                                                    layoutSpec = mosaicLayoutSpec,
                                                    assetCount = dayGroup.assets.size,
                                                    maxRowHeight = maxRowHeight
                                                )
                                            } else {
                                                targetRowHeight
                                            },
                                            GRID_SPACING_DP,
                                            maxRowHeight,
                                            promoteWideImages = if (viewConfig.mosaicEnabled) {
                                                MOSAIC_FALLBACK_PROMOTE_WIDE_IMAGES
                                            } else {
                                                true
                                            },
                                            minCompleteRowPhotos = if (viewConfig.mosaicEnabled) {
                                                MOSAIC_FALLBACK_MIN_COMPLETE_ROW_PHOTOS
                                            } else {
                                                1
                                            }
                                        )
                                    )
                                }
                            }
                        }
                    } else {
                        val monthSectionKey = monthMosaicSectionKey(timeBucket)
                        val monthMosaicKey = mosaicCacheKey(
                            timeBucket = timeBucket,
                            sectionKey = monthSectionKey,
                            columnCount = mosaicLayoutSpec?.columnCount
                                ?: DEFAULT_GRID_COLUMN_COUNT,
                            assetRevision = assetRevision,
                            families = viewConfig.mosaicFamilies
                        )
                        val monthMosaicState = mosaicStates[monthMosaicKey]
                        val aggregatePlaceholderHeight = timelineAggregateGeometryPlaceholderHeight(
                            aggregateGeometryHeight = aggregateGeometryHeight,
                            sectionStates = listOf(monthMosaicState)
                        )
                        if (useMosaic && mosaicLayoutSpec != null && aggregatePlaceholderHeight != null &&
                            skeleton == null
                        ) {
                            addGeometryPlaceholderItems(
                                items = items,
                                timeBucket = timeBucket,
                                sectionKey = timelinePlaceholderSectionKey(timeBucket, groupSize),
                                bucketIndex = index,
                                sectionLabel = monthSectionKey,
                                placeholderHeight = aggregatePlaceholderHeight,
                                ordinalCount = assets.size
                            )
                            return items
                        }
                        if (useAlignedMosaic &&
                            addAlignedMosaicSectionItems(
                                items = items,
                                timeBucket = timeBucket,
                                sectionKey = monthSectionKey,
                                bucketIndex = index,
                                sectionLabel = monthSectionKey,
                                assets = assets,
                                state = monthMosaicState,
                                cacheKey = monthMosaicKey,
                                stateGeometry = mosaicGeometryStates[monthMosaicKey],
                                skeletonSection = skeleton.sectionFor(monthSectionKey, assets.size),
                                mosaicLayoutSpec = mosaicLayoutSpec,
                                maxRowHeight = maxRowHeight,
                                families = viewConfig.mosaicFamilies
                            )
                        ) {
                            return items
                        }
                        if (useMosaic &&
                            mosaicLayoutSpec != null &&
                            (monthMosaicState == null || monthMosaicState == RuntimeMosaicState.Pending)
                        ) {
                            addStrictMosaicPlaceholderItems(
                                items = items,
                                timeBucket = timeBucket,
                                sectionKey = monthSectionKey,
                                bucketIndex = index,
                                sectionLabel = monthSectionKey,
                                assets = assets,
                                mosaicLayoutSpec = mosaicLayoutSpec,
                                sectionGeometry = mosaicGeometryStates[monthMosaicKey]
                            )
                            return items
                        }
                        if (useMosaic && monthMosaicState is RuntimeMosaicState.Partial && mosaicLayoutSpec != null) {
                            addPartialMosaicItems(
                                items = items,
                                timeBucket = timeBucket,
                                sectionKey = monthSectionKey,
                                bucketIndex = index,
                                sectionLabel = monthSectionKey,
                                assets = assets,
                                partial = monthMosaicState,
                                mosaicLayoutSpec = mosaicLayoutSpec,
                                maxRowHeight = maxRowHeight,
                                sectionGeometry = mosaicGeometryStates[monthMosaicKey]
                            )
                            return items
                        }
                        if (useMosaic &&
                            monthMosaicState is RuntimeMosaicState.Ready &&
                            mosaicLayoutSpec != null &&
                            mosaicGeometryStates[monthMosaicKey] != null
                        ) {
                            items.addAll(
                                remapTimelineMosaicBandKeys(
                                    items = readyMosaicDisplayItems(
                                        cacheKey = monthMosaicKey,
                                        assets = assets,
                                        state = monthMosaicState,
                                        bucketIndex = index,
                                        sectionLabel = monthSectionKey,
                                        mosaicLayoutSpec = mosaicLayoutSpec,
                                        maxRowHeight = maxRowHeight,
                                        families = viewConfig.mosaicFamilies
                                    ),
                                    timeBucket = timeBucket,
                                    sectionKey = monthSectionKey
                                )
                            )
                        } else if (useMosaic && monthMosaicState == RuntimeMosaicState.Failed && mosaicLayoutSpec != null) {
                            addStrictMosaicPlaceholderItems(
                                items = items,
                                timeBucket = timeBucket,
                                sectionKey = monthSectionKey,
                                bucketIndex = index,
                                sectionLabel = monthSectionKey,
                                assets = assets,
                                mosaicLayoutSpec = mosaicLayoutSpec,
                                sectionGeometry = mosaicGeometryStates[monthMosaicKey]
                            )
                        } else if (useMosaic) {
                            addPlaceholderItems(
                                items = items,
                                timeBucket = timeBucket,
                                sectionKey = monthSectionKey,
                                bucketIndex = index,
                                sectionLabel = monthSectionKey,
                                assetCount = assets.size,
                                groupSize = TimelineGroupSize.MONTH,
                                availableWidth = availableWidth,
                                targetRowHeight = mosaicLayoutSpec?.cellHeight ?: targetRowHeight
                            )
                        } else {
                            items.addAll(
                                packIntoRows(
                                    assets, index, monthSectionKey,
                                    availableWidth,
                                    targetRowHeight,
                                    GRID_SPACING_DP,
                                    maxRowHeight,
                                    promoteWideImages = true,
                                    minCompleteRowPhotos = 1
                                )
                            )
                        }
                    }
                } else {
                    // Loaded but empty — show header only (no placeholder trap)
                }
            }
        }
        return items
    }

    // Emits exactly one keyed item per geometry range: the completed band/row when it matches, else a placeholder.
    private fun addAlignedMosaicSectionItems(
        items: MutableList<TimelineDisplayItem>,
        timeBucket: String,
        sectionKey: String,
        bucketIndex: Int,
        sectionLabel: String,
        assets: List<Asset>,
        state: RuntimeMosaicState?,
        cacheKey: MosaicCacheKey,
        stateGeometry: TimelineMosaicSectionGeometry?,
        skeletonSection: TimelineMosaicGeometrySummary?,
        mosaicLayoutSpec: MosaicLayoutSpec,
        maxRowHeight: Float,
        families: Set<MosaicTemplateFamily>
    ): Boolean {
        val ranges = stateGeometry?.ranges?.takeIf { it.isNotEmpty() }
            ?: skeletonSection?.ranges?.takeIf { it.isNotEmpty() }
            ?: return false
        val completedItems = when (state) {
            is RuntimeMosaicState.Ready -> readyMosaicDisplayItems(
                cacheKey = cacheKey,
                assets = assets,
                state = state,
                bucketIndex = bucketIndex,
                sectionLabel = sectionLabel,
                mosaicLayoutSpec = mosaicLayoutSpec,
                maxRowHeight = maxRowHeight,
                families = families
            )

            is RuntimeMosaicState.Partial -> mosaicRenderEngine.projectPartialSectionWithGeometry(
                assets = assets,
                chunks = state.chunks,
                geometryRanges = ranges,
                bucketIndex = bucketIndex,
                sectionLabel = sectionLabel,
                layoutSpec = mosaicLayoutSpec,
                spacing = GRID_SPACING_DP,
                maxRowHeight = maxRowHeight
            ).orEmpty()

            else -> emptyList()
        }
        val aligned = mosaicRenderEngine.alignToGeometryRanges(completedItems, ranges)
        if (state is RuntimeMosaicState.Ready && !aligned.allMatched) {
            pendingRepairRequiredMosaicKeys.add(cacheKey)
        }
        items.addAll(timelineGeometryAlignedItems(timeBucket, sectionKey, bucketIndex, sectionLabel, aligned))
        return true
    }

    private fun TimelineMosaicBucketSkeleton?.sectionFor(
        sectionKey: String,
        assetCount: Int
    ): TimelineMosaicGeometrySummary? =
        this?.sections
            ?.firstOrNull { it.sectionKey == sectionKey }
            ?.takeIf { section -> section.ranges.sumOf { it.sourceCount } == assetCount }

    private fun addPlaceholderItems(
        items: MutableList<TimelineDisplayItem>,
        timeBucket: String,
        sectionKey: String,
        bucketIndex: Int,
        sectionLabel: String,
        assetCount: Int,
        groupSize: TimelineGroupSize,
        availableWidth: Float,
        targetRowHeight: Float,
        ordinalBase: Int = 0
    ) {
        val estimatedDayHeaders = if (groupSize == TimelineGroupSize.DAY) {
            (assetCount / 3).coerceAtLeast(1)
        } else {
            0
        }
        items.addAll(
            remapTimelinePlaceholderKeys(
                placeholders = buildPhotoGridPlaceholderItems(
                    bucketIndex = bucketIndex,
                    sectionLabel = sectionLabel,
                    assetCount = assetCount,
                    availableWidth = availableWidth,
                    targetRowHeight = targetRowHeight,
                    estimatedHeaderCount = estimatedDayHeaders
                ),
                prefix = "pl",
                timeBucket = timeBucket,
                sectionKey = sectionKey
            ).withBucketOrdinals(ordinalBase, assetCount)
        )
    }

    private fun addProjectedMosaicPlaceholderItems(
        items: MutableList<TimelineDisplayItem>,
        timeBucket: String,
        sectionKey: String,
        bucketIndex: Int,
        sectionLabel: String,
        assets: List<Asset>,
        assignments: List<MosaicBandAssignment>?,
        mosaicLayoutSpec: MosaicLayoutSpec?,
        maxRowHeight: Float
    ) {
        if (assets.isNotEmpty() && mosaicLayoutSpec != null) {
            val projectedItems = if (assignments != null) {
                mosaicRenderEngine.projectSection(
                    assets = assets,
                    assignments = assignments,
                    bucketIndex = bucketIndex,
                    sectionLabel = sectionLabel,
                    layoutSpec = mosaicLayoutSpec,
                    spacing = GRID_SPACING_DP,
                    maxRowHeight = maxRowHeight
                )
            } else {
                mosaicRenderEngine.projectSection(
                    assets = assets,
                    bucketIndex = bucketIndex,
                    sectionLabel = sectionLabel,
                    assignments = emptyList(),
                    layoutSpec = mosaicLayoutSpec,
                    spacing = GRID_SPACING_DP,
                    maxRowHeight = maxRowHeight
                )
            }
            val projectedHeight =
                estimatePhotoGridDisplayItemsHeight(projectedItems, GRID_SPACING_DP)
            if (projectedHeight > 0f) {
                items.addAll(
                    remapTimelinePlaceholderKeys(
                        placeholders = buildPhotoGridPlaceholderItemsForHeight(
                            bucketIndex = bucketIndex,
                            sectionLabel = sectionLabel,
                            estimatedHeight = projectedHeight
                        ),
                        prefix = "pl",
                        timeBucket = timeBucket,
                        sectionKey = sectionKey
                    ).withBucketOrdinals(0, assets.size)
                )
                return
            }
        }
        addPlaceholderItems(
            items = items,
            timeBucket = timeBucket,
            sectionKey = sectionKey,
            bucketIndex = bucketIndex,
            sectionLabel = sectionLabel,
            assetCount = assets.size,
            groupSize = TimelineGroupSize.MONTH,
            availableWidth = mosaicLayoutSpec?.availableWidth ?: 0f,
            targetRowHeight = mosaicLayoutSpec?.cellHeight ?: DEFAULT_TARGET_ROW_HEIGHT
        )
    }

    private fun readyMosaicDisplayItems(
        cacheKey: MosaicCacheKey,
        assets: List<Asset>,
        state: RuntimeMosaicState.Ready,
        bucketIndex: Int,
        sectionLabel: String,
        mosaicLayoutSpec: MosaicLayoutSpec,
        maxRowHeight: Float,
        families: Set<MosaicTemplateFamily>
    ): List<TimelineDisplayItem> = readyMosaicMemoByKey.readyItems(cacheKey, state, assets) {
        val cachedItems = state.displayRecords.toPhotoGridDisplayItems(
            assets = assets,
            bucketIndex = bucketIndex,
            sectionLabel = sectionLabel
        )
        val covers = state.displayRecords.displayRecordsCoverOrderedAssets(assets)
        if (covers && cachedItems.isNotEmpty()) {
            cachedItems
        } else {
            projectReadyMosaicItems(
                assets = assets,
                assignments = state.assignments,
                bucketIndex = bucketIndex,
                sectionLabel = sectionLabel,
                mosaicLayoutSpec = mosaicLayoutSpec,
                maxRowHeight = maxRowHeight,
                families = families
            )
        }
    }

    private fun projectReadyMosaicItems(
        assets: List<Asset>,
        assignments: List<MosaicBandAssignment>,
        bucketIndex: Int,
        sectionLabel: String,
        mosaicLayoutSpec: MosaicLayoutSpec,
        maxRowHeight: Float,
        families: Set<MosaicTemplateFamily>
    ): List<TimelineDisplayItem> {
        if (assets.isEmpty()) return emptyList()
        return mosaicRenderEngine.projectReadySection(
            assets = assets,
            assignments = assignments,
            bucketIndex = bucketIndex,
            sectionLabel = sectionLabel,
            layoutSpec = mosaicLayoutSpec,
            spacing = GRID_SPACING_DP,
            maxRowHeight = maxRowHeight
        )
    }

    private fun addPartialMosaicItems(
        items: MutableList<TimelineDisplayItem>,
        timeBucket: String,
        sectionKey: String,
        bucketIndex: Int,
        sectionLabel: String,
        assets: List<Asset>,
        partial: RuntimeMosaicState.Partial,
        mosaicLayoutSpec: MosaicLayoutSpec,
        maxRowHeight: Float,
        sectionGeometry: TimelineMosaicSectionGeometry?
    ) {
        val geometry = sectionGeometry
        if (geometry == null) {
            addPlaceholderItems(
                items = items,
                timeBucket = timeBucket,
                sectionKey = sectionKey,
                bucketIndex = bucketIndex,
                sectionLabel = sectionLabel,
                assetCount = assets.size,
                groupSize = TimelineGroupSize.MONTH,
                availableWidth = mosaicLayoutSpec.availableWidth,
                targetRowHeight = mosaicLayoutSpec.cellHeight
            )
            return
        }
        val exactPartialItems = geometry
            .takeIf { it.ranges.isNotEmpty() }
            ?.let {
                mosaicRenderEngine.projectPartialSectionWithGeometry(
                    assets = assets,
                    chunks = partial.chunks,
                    geometryRanges = it.ranges,
                    bucketIndex = bucketIndex,
                    sectionLabel = sectionLabel,
                    layoutSpec = mosaicLayoutSpec,
                    spacing = GRID_SPACING_DP,
                    maxRowHeight = maxRowHeight
                )
            }
        if (exactPartialItems == null) {
            addGeometryPlaceholderItems(
                items = items,
                timeBucket = timeBucket,
                sectionKey = sectionKey,
                bucketIndex = bucketIndex,
                sectionLabel = sectionLabel,
                placeholderHeight = geometry.placeholderHeight
            )
            return
        }
        items.addAll(
            remapTimelineMosaicBandKeys(
                items = exactPartialItems,
                timeBucket = timeBucket,
                sectionKey = sectionKey
            )
        )
    }

    private fun addStrictMosaicPlaceholderItems(
        items: MutableList<TimelineDisplayItem>,
        timeBucket: String,
        sectionKey: String,
        bucketIndex: Int,
        sectionLabel: String,
        assets: List<Asset>,
        mosaicLayoutSpec: MosaicLayoutSpec,
        sectionGeometry: TimelineMosaicSectionGeometry?,
        ordinalBase: Int = 0
    ) {
        val ranges = sectionGeometry?.ranges.orEmpty()
        if (ranges.isNotEmpty()) {
            addGeometryRangePlaceholderItems(
                items = items,
                timeBucket = timeBucket,
                sectionKey = sectionKey,
                bucketIndex = bucketIndex,
                sectionLabel = sectionLabel,
                ranges = ranges
            )
            return
        }
        val height = sectionGeometry?.placeholderHeight
        if (height != null && height > 0f) {
            addGeometryPlaceholderItems(
                items = items,
                timeBucket = timeBucket,
                sectionKey = sectionKey,
                bucketIndex = bucketIndex,
                sectionLabel = sectionLabel,
                placeholderHeight = height,
                ordinalCount = assets.size,
                ordinalBase = ordinalBase
            )
            return
        }
        addPlaceholderItems(
            items = items,
            timeBucket = timeBucket,
            sectionKey = sectionKey,
            bucketIndex = bucketIndex,
            sectionLabel = sectionLabel,
            assetCount = assets.size,
            groupSize = TimelineGroupSize.MONTH,
            availableWidth = mosaicLayoutSpec.availableWidth,
            targetRowHeight = mosaicLayoutSpec.cellHeight,
            ordinalBase = ordinalBase
        )
    }

    private fun addGeometryRangePlaceholderItems(
        items: MutableList<TimelineDisplayItem>,
        timeBucket: String,
        sectionKey: String,
        bucketIndex: Int,
        sectionLabel: String,
        ranges: List<MosaicSectionGeometryRange>
    ) {
        items.addAll(
            remapTimelinePlaceholderKeys(
                placeholders = buildPhotoGridPlaceholderItemsForGeometryRanges(
                    bucketIndex = bucketIndex,
                    sectionLabel = sectionLabel,
                    ranges = ranges,
                    externalSpacing = GRID_SPACING_DP,
                    keyPrefix = "timeline_geom"
                ),
                prefix = "pl",
                timeBucket = timeBucket,
                sectionKey = sectionKey
            )
        )
    }

    private fun addGeometryPlaceholderItems(
        items: MutableList<TimelineDisplayItem>,
        timeBucket: String,
        sectionKey: String,
        bucketIndex: Int,
        sectionLabel: String,
        placeholderHeight: Float,
        ordinalCount: Int = 0,
        ordinalBase: Int = 0
    ) {
        items.addAll(
            remapTimelinePlaceholderKeys(
                placeholders = buildPhotoGridPlaceholderItemsForHeight(
                    bucketIndex = bucketIndex,
                    sectionLabel = sectionLabel,
                    estimatedHeight = placeholderHeight,
                    externalSpacing = GRID_SPACING_DP
                ),
                prefix = "pl",
                timeBucket = timeBucket,
                sectionKey = sectionKey
            ).withBucketOrdinals(ordinalBase, ordinalCount)
        )
    }

    private fun remapTimelinePlaceholderKeys(
        placeholders: List<PlaceholderItem>,
        prefix: String,
        timeBucket: String,
        sectionKey: String
    ): List<PlaceholderItem> =
        placeholders.mapIndexed { chunkIndex, item ->
            item.copy(
                gridKey = "${timelinePlaceholderGridKey(prefix, timeBucket, sectionKey, chunkIndex)}|${item.gridKey}"
            )
        }

    private fun remapTimelineMosaicBandKeys(
        items: List<TimelineDisplayItem>,
        timeBucket: String,
        sectionKey: String
    ): List<TimelineDisplayItem> =
        items.mapIndexed { index, item ->
            when (item) {
                is MosaicBandItem -> item.copy(
                    gridKey = timelineMosaicRangeGridKey(
                        timeBucket,
                        sectionKey,
                        item.sourceStartIndex,
                        item.sourceCount
                    )
                )

                is RowItem -> if (item.kind == RowItemKind.MOSAIC_FALLBACK) {
                    item.copy(
                        gridKey = timelineMosaicRangeGridKey(
                            timeBucket,
                            sectionKey,
                            item.sourceStartIndex,
                            item.sourceCount
                        )
                    )
                } else {
                    item
                }

                is PlaceholderItem -> item.copy(
                    gridKey = timelinePlaceholderGridKey("plp", timeBucket, sectionKey, index)
                )

                else -> item
            }
        }

    private fun timelinePlaceholderSectionKey(
        timeBucket: String,
        groupSize: TimelineGroupSize
    ): String =
        "$timeBucket|placeholder|${groupSize.apiValue}"

    private suspend fun syncCachedBucketsManually(
        buckets: List<TimelineBucket>,
        hadBannerError: Boolean,
        sessionStamp: SessionOperationStamp = sessionOperationRunner.stampForOwner(ownerSessionEpoch)
    ) {
        var failed = false
        for (bucket in buckets) {
            val success = loadBucketAssetsIfNeeded(
                timeBucket = bucket.timeBucket,
                force = true,
                keepCachedRowsOnFailure = true,
                source = TimelineServerRefreshSource.ManualRefresh
            )
            if (!success) failed = true
        }
        if (shouldRepairTimelineSkeletonAfterSync(
                skeletonIdentity = timelineSkeletonIdentity(_uiConfig.value),
                skeletonState = _timelineSkeleton.value,
                timelineGeometryReady = timelineGeometryReady.value,
                requiredBuckets = expectedSkeletonBuckets(_bucketData.value)
            )
        ) {
            requestPersistedBucketGeometryForCachedBuckets(sessionStamp).join()
            requestVisibleTimelineMosaicCacheRead(sessionStamp)
        }
        val skeletonFailed = shouldRepairTimelineSkeletonAfterSync(
            skeletonIdentity = timelineSkeletonIdentity(_uiConfig.value),
            skeletonState = _timelineSkeleton.value,
            timelineGeometryReady = timelineGeometryReady.value,
            requiredBuckets = expectedSkeletonBuckets(_bucketData.value)
        )
        _uiConfig.update {
            it.copy(
                isSyncing = false,
                bannerError = if (failed) {
                    ConnectionUiMessage.CannotConnectToServer
                } else {
                    it.bannerError as? TimelineUiMessage
                },
                bannerSuccess = if (!failed && !skeletonFailed && hadBannerError) ConnectionUiMessage.ConnectedToServer else null
            )
        }
    }

    private suspend fun publishColdSyncResult(
        result: TimelineMosaicPrecomputeResult,
        verifiedEmptyCatalog: Boolean,
        primaryGroupSize: TimelineGroupSize,
        columnCount: Int,
        families: Set<MosaicTemplateFamily>,
        geometryRequest: TimelineMosaicGeometryRequest
    ) {
        val successfulBucketIds = result.successfulBucketIds
        _bucketData.update { data ->
            data.copy(
                isSourceReady = true,
                cachedBuckets = data.cachedBuckets + successfulBucketIds,
                loadingBuckets = data.loadingBuckets - successfulBucketIds,
                failedBuckets = data.failedBuckets - successfulBucketIds
            )
        }
        publishPrecomputedMosaicResult(
            result = result,
            primaryGroupSize = primaryGroupSize,
            columnCount = columnCount,
            families = families,
            geometryRequest = geometryRequest,
            verifiedEmptyCatalog = verifiedEmptyCatalog
        )
    }

    private suspend fun publishColdSyncAssetsOnly(successfulBucketIds: Set<String>) {
        _bucketData.update { data ->
            data.copy(
                isSourceReady = true,
                cachedBuckets = data.cachedBuckets + successfulBucketIds,
                loadingBuckets = data.loadingBuckets - successfulBucketIds,
                failedBuckets = data.failedBuckets - successfulBucketIds
            )
        }
    }

    private suspend fun publishAssetSyncResultWithMosaic(
        successfulBucketIds: Set<String>,
        failedBucketIds: Set<String>,
        changedBucketIds: Set<String>,
        sessionStamp: SessionOperationStamp
    ) {
        val changedSuccessfulBucketIds = changedBucketIds intersect successfulBucketIds
        log.d {
            "Timeline publishing asset sync result successful=<redacted> " +
                    "failed=<redacted> changed=<redacted> " +
                    "changedSuccessful=<redacted>"
        }
        publishAssetSyncResult(successfulBucketIds, failedBucketIds, changedBucketIds)
        val failedMosaicPublish = precomputeTimelineMosaicForBuckets(
            changedSuccessfulBucketIds,
            sessionStamp
        )
        requestTimelineMosaicCacheReadForBuckets(
            timeBuckets = changedSuccessfulBucketIds,
            source = TimelineMosaicWorkSource.SyncPrecompute,
            sessionStamp = sessionStamp
        )
        failedMosaicPublish?.let { markTimelineMosaicFailedForBuckets(it) }
        log.d {
            "Timeline asset sync result published mosaicFailed=<redacted>"
        }
    }

    private suspend fun publishBlockingMosaicPrepareResult(
        result: TimelineMosaicPrecomputeResult,
        changedBucketIds: Set<String>,
        primaryGroupSize: TimelineGroupSize,
        columnCount: Int,
        families: Set<MosaicTemplateFamily>,
        geometryRequest: TimelineMosaicGeometryRequest
    ) {
        val successfulBucketIds = result.successfulBucketIds
        val changedSuccessfulBucketIds = changedBucketIds intersect successfulBucketIds
        changedSuccessfulBucketIds.forEach { timeBucket ->
            invalidateRuntimeMosaicAssignments(timeBucket)
        }
        _bucketData.update { data ->
            data.copy(
                cachedBuckets = data.cachedBuckets + successfulBucketIds,
                loadingBuckets = data.loadingBuckets - successfulBucketIds,
                failedBuckets = data.failedBuckets - successfulBucketIds,
                materializationPublishOwners = data.materializationPublishOwners -
                        changedSuccessfulBucketIds,
                assetRevisions = data.assetRevisions.incrementRevisions(changedSuccessfulBucketIds)
            )
        }
        publishPrecomputedMosaicResult(
            result = result,
            primaryGroupSize = primaryGroupSize,
            columnCount = columnCount,
            families = families,
            geometryRequest = geometryRequest
        )
    }

    private suspend fun publishAssetSyncResult(
        successfulBucketIds: Set<String>,
        failedBucketIds: Set<String>,
        changedBucketIds: Set<String>,
        manualMosaicRuntimeOrigin: TimelineManualMosaicRuntimeOrigin? = null,
        manualMosaicBuckets: Set<String> = emptySet()
    ): TimelineManualMosaicPublicationOrigin? = mutateTimelineRuntime {
        val changedSuccessfulBucketIds = changedBucketIds intersect successfulBucketIds
        val acceptsManualMosaicResult = manualMosaicRuntimeOrigin?.isCurrentFor(
            timeBuckets = manualMosaicBuckets,
            currentGenerationSnapshot = runtimeStateStore.generationSnapshot(),
            currentAssetRevisions = _bucketData.value.assetRevisions
        ) == true
        changedSuccessfulBucketIds.forEach { timeBucket ->
            invalidateRuntimeMosaicAssignmentsLocked(timeBucket)
        }
        _bucketData.update { data ->
            data.publishAssetSyncBuckets(successfulBucketIds, failedBucketIds, changedSuccessfulBucketIds)
        }
        if (acceptsManualMosaicResult) {
            TimelineManualMosaicPublicationOrigin(
                stamp = runtimeStateStore.publishStampForBuckets(manualMosaicBuckets),
                assetRevisions = manualMosaicBuckets.associateWith { timeBucket ->
                    _bucketData.value.assetRevisionFor(timeBucket)
                }
            )
        } else {
            null
        }
    }

    private suspend fun invalidateRuntimeMosaicAssignments(timeBucket: String) {
        mutateTimelineRuntime {
            invalidateRuntimeMosaicAssignmentsLocked(timeBucket)
        }
    }

    private fun invalidatePreparedSkeletonBucketsLocked(
        timeBuckets: Set<String>,
        removedBuckets: Set<String> = emptySet()
    ) {
        val data = _bucketData.value
        val activeRequired = (expectedSkeletonBuckets(data) + (timeBuckets - removedBuckets)) - removedBuckets
        preparedGeometryCoordinator.invalidateBuckets(
            timeBuckets = timeBuckets,
            requiredBuckets = activeRequired,
            isSourceReady = data.isSourceReady,
            assetRevisions = data.assetRevisions
        )
    }

    private suspend fun invalidateRuntimeMosaicAssignmentsLocked(timeBucket: String) {
        advanceTimelineMosaicBucketGeneration(timeBucket, "bucket-invalidate")
        removeBucketAssetsCache(timeBucket)
        timelineMosaicQueue.send(TimelineMosaicQueueCommand.InvalidateBucket(timeBucket))
        progressiveMosaicBuffer.clearBuckets(setOf(timeBucket))
        invalidatePreparedSkeletonBucketsLocked(setOf(timeBucket))
        _mosaicStates.update { states ->
            states.filterKeys { it.timeBucket != timeBucket }
        }
        _mosaicGeometryStates.update { states ->
            states.filterKeys { it.timeBucket != timeBucket }
        }
        _bucketGeometryStates.update { states ->
            states.filterKeys { it.timeBucket != timeBucket }
        }
        _bucketData.update { data ->
            data.copy(
                geometryReadyBuckets = data.geometryReadyBuckets
                    .filterNot { it.timeBucket == timeBucket }
                    .toSet()
            )
        }
        mosaicPublication.repairRequired.update { keys -> keys.filterNot { it.timeBucket == timeBucket }.toSet() }
        mosaicPublication.recomputedRepair.update { keys -> keys.filterNot { it.timeBucket == timeBucket }.toSet() }
    }

    private suspend fun markTimelineMosaicRepairRequired(keys: Set<MosaicCacheKey>) {
        val currentKeys = mutateTimelineRuntime {
            mosaicPublication.markRepairRequired(keys, _bucketData.value.assetRevisions)
        }
        if (currentKeys.isEmpty()) return
        log.w { "Timeline Mosaic sections disagree with persisted geometry; recomputing sections=<redacted>" }
        requestTimelineMosaicCacheReadForBuckets(
            timeBuckets = currentKeys.map { it.timeBucket }.distinct(),
            source = TimelineMosaicWorkSource.RenderDemand
        )
    }

    private fun requestVisibleTimelineMosaicCacheRead(
        sessionStamp: SessionOperationStamp =
            sessionOperationRunner.stampForOwner(ownerSessionEpoch)
    ) {
        fun enqueueVisibleBuckets() = requestTimelineMosaicCacheReadForBuckets(
            timeBuckets = orderedVisibleLoadedTimelineBuckets(),
            source = TimelineMosaicWorkSource.RenderDemand,
            sessionStamp = sessionStamp
        )
        if (timelineGeometryReady.value) {
            geometryReadyWaiter.cancel()
            enqueueVisibleBuckets()
            return
        }
        geometryReadyWaiter.launch { generation ->
            timelineGeometryReady.first { it }
            if (geometryReadyWaiter.isCurrent(generation)) enqueueVisibleBuckets()
        }
    }

    private fun orderedVisibleOrTargetLoadedTimelineBuckets(): List<String> {
        val loadedBuckets = _bucketData.value.loadedBuckets
        return orderedVisibleOrTargetTimelineBuckets()
            .filter { timeBucket -> timeBucket in loadedBuckets }
            .distinct()
    }

    private fun orderedVisibleOrTargetTimelineBuckets(): List<String> {
        val snapshot = state.value
        val indexes = buildList {
            visibleBucketIndexes.forEach { index ->
                if (index !in this) add(index)
            }
            lastTargetBucketIndex?.let { target ->
                if (target !in this) add(target)
            }
        }.ifEmpty { lastVisibleBucketIndexes }
        return indexes
            .mapNotNull { index -> snapshot.buckets.getOrNull(index)?.timeBucket }
            .distinct()
    }

    private fun restorePreparedSkeletonForActiveConfigLocked(): Boolean {
        val config = _uiConfig.value
        val identity = timelineSkeletonIdentity(config)
        val data = _bucketData.value
        val restored = preparedGeometryCoordinator.restorePreparedForIdentity(
            identity = identity,
            requiredBuckets = expectedSkeletonBuckets(data),
            isSourceReady = data.isSourceReady,
            assetRevisions = data.assetRevisions
        )
        if (restored) {
            clearMosaicLayoutError()
        }
        return restored
    }

    private fun cancelSkeletonLoadLocked() {
        skeletonLoadGeneration++
        skeletonLoadJob?.cancel()
        skeletonLoadJob = null
    }

    internal suspend fun requestPersistedBucketGeometryForCachedBuckets(
        sessionStamp: SessionOperationStamp =
            sessionOperationRunner.stampForOwner(ownerSessionEpoch),
        onlyIfIdle: Boolean = false
    ): Job = mutateTimelineRuntime {
        val current = skeletonLoadJob
        if (onlyIfIdle && current != null && current.isActive) return@mutateTimelineRuntime current
        val generation = ++skeletonLoadGeneration
        current?.cancel()
        launchSkeletonLoad(generation, sessionStamp).also { skeletonLoadJob = it }
    }

    private fun launchSkeletonLoad(generation: Long, sessionStamp: SessionOperationStamp): Job {
        return viewModelScope.launch(Dispatchers.IO) {
            var identityForFinally: TimelineSkeletonIdentity? = null
            var originGlobalGenerationForFinally: Long? = null
            var handledCompletionLocked = false
            try {
                runTimelineMosaicSessionSink(
                    sessionOperationRunner = sessionOperationRunner,
                    sessionStamp = sessionStamp
                ) {
                    val (config, readOrigin) = mutateTimelineRuntime {
                        val activeConfig = _uiConfig.value
                        if (generation != skeletonLoadGeneration) return@mutateTimelineRuntime activeConfig to null
                        val identity = timelineSkeletonIdentity(activeConfig) ?: run {
                            timelineGeometryReady.value = true
                            clearMosaicLayoutError()
                            handledCompletionLocked = true
                            return@mutateTimelineRuntime activeConfig to null
                        }
                        val currentGenerationSnapshot = runtimeStateStore.generationSnapshot()
                        identityForFinally = identity
                        originGlobalGenerationForFinally = currentGenerationSnapshot.globalGeneration
                        val data = _bucketData.value
                        val origin = preparedGeometryCoordinator.beginFullLoad(
                            identity = identity,
                            requiredBuckets = expectedSkeletonBuckets(data),
                            isSourceReady = data.isSourceReady,
                            assetRevisions = data.assetRevisions,
                            generationSnapshot = currentGenerationSnapshot
                        )
                        if (origin == null) {
                            clearMosaicLayoutError()
                            handledCompletionLocked = true
                        }
                        activeConfig to origin
                    }
                    val origin = readOrigin ?: return@runTimelineMosaicSessionSink
                    val identity = origin.identity
                    val siblingIdentity = origin.siblingIdentity
                    val families = config.viewConfig.mosaicFamilies
                    val primaryResult = withContext(Dispatchers.IO) {
                        getTimelineMosaicSkeletonUseCase(
                            groupSize = identity.groupSize,
                            columnCount = identity.columnCount,
                            families = families,
                            geometryRequest = identity.geometryRequest
                        )
                    }
                    val siblingResult = withContext(Dispatchers.IO) {
                        getTimelineMosaicSkeletonUseCase(
                            groupSize = siblingIdentity.groupSize,
                            columnCount = siblingIdentity.columnCount,
                            families = families,
                            geometryRequest = siblingIdentity.geometryRequest
                        )
                    }
                    primaryResult.onFailure { error ->
                        if (error is CancellationException) throw error
                        log.e { "Failed to load primary Timeline Mosaic skeleton" }
                    }
                    siblingResult.onFailure { error ->
                        if (error is CancellationException) throw error
                        log.e { "Failed to load sibling Timeline Mosaic skeleton" }
                    }
                    val primaryReadSkeletons = primaryResult.getOrNull()?.buckets
                    val siblingReadSkeletons = siblingResult.getOrNull()?.buckets
                    val persistedReadsEmpty =
                        primaryReadSkeletons?.isEmpty() == true && siblingReadSkeletons?.isEmpty() == true

                    val repairOrigin = mutateTimelineRuntime {
                        if (generation != skeletonLoadGeneration) return@mutateTimelineRuntime null
                        val data = _bucketData.value
                        if (!data.hasVerifiedCatalog && persistedReadsEmpty) return@mutateTimelineRuntime null
                        val expectedBuckets = expectedSkeletonBuckets(data)
                        val missingBuckets = expectedBuckets.filterTo(linkedSetOf()) { bucket ->
                            primaryReadSkeletons?.containsKey(bucket) != true ||
                                siblingReadSkeletons?.containsKey(bucket) != true
                        }
                        preparedGeometryCoordinator.captureRepairOrigin(
                            readOrigin = origin,
                            missingBuckets = missingBuckets,
                            activeIdentity = timelineSkeletonIdentity(_uiConfig.value),
                            assetRevisions = data.assetRevisions,
                            generationSnapshot = runtimeStateStore.generationSnapshot()
                        )
                    }

                    var repairedPrimarySkeletons: Map<String, TimelineMosaicBucketSkeleton>? = null
                    var repairedSiblingSkeletons: Map<String, TimelineMosaicBucketSkeleton>? = null
                    if (repairOrigin != null) {
                        val repairBuckets = repairOrigin.requestedBuckets.orEmpty()
                        withContext(Dispatchers.IO) {
                            prepareTimelineMosaicCacheAction(
                                timeBuckets = repairBuckets,
                                groupSize = identity.groupSize,
                                groupSizes = TIMELINE_MOSAIC_PRECOMPUTE_GROUP_SIZES,
                                columnCount = identity.columnCount,
                                families = families,
                                geometryRequest = identity.geometryRequest,
                                cacheDisplayResults = config.viewConfig.cacheMosaicResults
                            )
                        }.onSuccess { repairResult ->
                            val repairedByGroup =
                                repairResult.resolvedBucketSkeletonsByGroup(identity.groupSize)
                            val primaryMap = LinkedHashMap<String, TimelineMosaicBucketSkeleton>()
                            val siblingMap = LinkedHashMap<String, TimelineMosaicBucketSkeleton>()
                            repairedByGroup[identity.groupSize]?.let { primaryMap.putAll(it) }
                            repairedByGroup[siblingIdentity.groupSize]?.let { siblingMap.putAll(it) }
                            val remainingPrimary = repairBuckets.filterTo(linkedSetOf()) {
                                it in repairResult.successfulBucketIds && it !in primaryMap
                            }
                            if (remainingPrimary.isNotEmpty()) {
                                withContext(Dispatchers.IO) {
                                    getTimelineMosaicSkeletonUseCase(
                                        groupSize = identity.groupSize,
                                        columnCount = identity.columnCount,
                                        families = families,
                                        geometryRequest = identity.geometryRequest,
                                        timeBuckets = remainingPrimary
                                    )
                                }.onSuccess { reloaded ->
                                    primaryMap.putAll(reloaded.buckets)
                                }
                            }
                            val remainingSibling = repairBuckets.filterTo(linkedSetOf()) {
                                it in repairResult.successfulBucketIds && it !in siblingMap
                            }
                            if (remainingSibling.isNotEmpty()) {
                                withContext(Dispatchers.IO) {
                                    getTimelineMosaicSkeletonUseCase(
                                        groupSize = siblingIdentity.groupSize,
                                        columnCount = siblingIdentity.columnCount,
                                        families = families,
                                        geometryRequest = siblingIdentity.geometryRequest,
                                        timeBuckets = remainingSibling
                                    )
                                }.onSuccess { reloaded ->
                                    siblingMap.putAll(reloaded.buckets)
                                }
                            }
                            repairedPrimarySkeletons = primaryMap
                            repairedSiblingSkeletons = siblingMap
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                            log.e { "Failed to repair missing Timeline Mosaic skeleton buckets=<redacted>" }
                        }
                    }

                    mutateTimelineRuntime {
                        if (generation != skeletonLoadGeneration) return@mutateTimelineRuntime
                        val data = _bucketData.value
                        val currentGenerationSnapshot = runtimeStateStore.generationSnapshot()
                        val activeIdentity = timelineSkeletonIdentity(_uiConfig.value)
                        if (!data.hasVerifiedCatalog && persistedReadsEmpty) {
                            handledCompletionLocked = true
                            return@mutateTimelineRuntime
                        }
                        val completed = preparedGeometryCoordinator.completeFullLoad(
                            readOrigin = origin,
                            primaryReadSkeletons = primaryReadSkeletons,
                            siblingReadSkeletons = siblingReadSkeletons,
                            repairOrigin = repairOrigin,
                            repairedPrimarySkeletons = repairedPrimarySkeletons,
                            repairedSiblingSkeletons = repairedSiblingSkeletons,
                            activeIdentity = activeIdentity,
                            requiredBuckets = expectedSkeletonBuckets(data),
                            isSourceReady = data.isSourceReady,
                            currentGenerationSnapshot = currentGenerationSnapshot,
                            currentAssetRevisions = data.assetRevisions
                        )
                        handledCompletionLocked = true
                        if (completed) {
                            clearMosaicLayoutError()
                        } else if (activeIdentity == identity &&
                            currentGenerationSnapshot.globalGeneration == origin.globalGeneration
                        ) {
                            failTimelineSkeletonLoadLocked(
                                identity = identity,
                                expectedGlobalGeneration = origin.globalGeneration,
                                currentGlobalGeneration = currentGenerationSnapshot.globalGeneration
                            )
                        }
                    }
                    log.d { "Timeline Mosaic skeleton load completed buckets=<redacted> elapsed=<redacted>" }
                }
            } finally {
                val failedIdentity = identityForFinally
                if (!handledCompletionLocked && failedIdentity != null) {
                    withContext(NonCancellable) {
                        runTimelineMosaicSessionSink(
                            sessionOperationRunner = sessionOperationRunner,
                            sessionStamp = sessionStamp
                        ) {
                            mutateTimelineRuntime {
                                if (!handledCompletionLocked &&
                                    generation == skeletonLoadGeneration &&
                                    !timelineGeometryReady.value &&
                                    _bucketData.value.isSourceReady &&
                                    timelineSkeletonIdentity(_uiConfig.value) == failedIdentity
                                ) {
                                    failTimelineSkeletonLoadLocked(
                                        identity = failedIdentity,
                                        expectedGlobalGeneration = originGlobalGenerationForFinally,
                                        currentGlobalGeneration = runtimeStateStore.generationSnapshot().globalGeneration
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun failTimelineSkeletonLoadLocked(
        identity: TimelineSkeletonIdentity,
        expectedGlobalGeneration: Long? = null,
        currentGlobalGeneration: Long? = null
    ) {
        if (timelineSkeletonIdentity(_uiConfig.value) != identity) return
        val markedFailed = preparedGeometryCoordinator.failFullLoad(
            identity = identity,
            expectedGlobalGeneration = expectedGlobalGeneration,
            currentGlobalGeneration = currentGlobalGeneration
        )
        if (!markedFailed) {
            return
        }
        if (lastBuiltTimelineState == null) {
            _buildError.value = TimelineUiMessage.MosaicLayoutFailed
        } else {
            _uiConfig.update { config ->
                if (config.bannerError != null) {
                    config
                } else {
                    config.copy(
                        bannerError = TimelineUiMessage.MosaicLayoutFailed,
                        bannerSuccess = null
                    )
                }
            }
        }
    }

    private fun clearMosaicLayoutError() {
        _buildError.value = null
        _uiConfig.update { config ->
            if (config.bannerError == TimelineUiMessage.MosaicLayoutFailed) {
                config.copy(bannerError = null)
            } else {
                config
            }
        }
    }

    private fun requestTimelineSkeletonBucketReload(
        timeBuckets: Set<String>,
        sessionStamp: SessionOperationStamp =
            sessionOperationRunner.stampForOwner(ownerSessionEpoch)
    ) {
        if (timeBuckets.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            runTimelineMosaicSessionSink(
                sessionOperationRunner = sessionOperationRunner,
                sessionStamp = sessionStamp
            ) {
                val (config, reloadOrigin) = mutateTimelineRuntime {
                    val activeConfig = _uiConfig.value
                    val identity = timelineSkeletonIdentity(activeConfig)
                        ?: return@mutateTimelineRuntime activeConfig to null
                    val data = _bucketData.value
                    val origin = preparedGeometryCoordinator.beginBucketReload(
                        identity = identity,
                        timeBuckets = timeBuckets,
                        assetRevisions = data.assetRevisions,
                        generationSnapshot = runtimeStateStore.generationSnapshot()
                    )
                    activeConfig to origin
                }
                val origin = reloadOrigin ?: return@runTimelineMosaicSessionSink
                val identity = origin.identity
                val siblingIdentity = origin.siblingIdentity
                val families = config.viewConfig.mosaicFamilies
                val primaryResult = withContext(Dispatchers.IO) {
                    getTimelineMosaicSkeletonUseCase(
                        groupSize = identity.groupSize,
                        columnCount = identity.columnCount,
                        families = families,
                        geometryRequest = identity.geometryRequest,
                        timeBuckets = timeBuckets
                    )
                }
                val siblingResult = withContext(Dispatchers.IO) {
                    getTimelineMosaicSkeletonUseCase(
                        groupSize = siblingIdentity.groupSize,
                        columnCount = siblingIdentity.columnCount,
                        families = families,
                        geometryRequest = siblingIdentity.geometryRequest,
                        timeBuckets = timeBuckets
                    )
                }
                primaryResult.onFailure { error ->
                    if (error is CancellationException) throw error
                    log.e { "Failed to reload Timeline Mosaic skeleton buckets=<redacted>" }
                }
                siblingResult.onFailure { error ->
                    if (error is CancellationException) throw error
                    log.e { "Failed to reload sibling Timeline Mosaic skeleton buckets=<redacted>" }
                }
                val primarySkeletons = primaryResult.getOrNull()?.buckets
                val siblingSkeletons = siblingResult.getOrNull()?.buckets
                val needsFullRepair = mutateTimelineRuntime {
                    val data = _bucketData.value
                    val completed = preparedGeometryCoordinator.completeBucketReload(
                        reloadOrigin = origin,
                        primaryReloadSkeletons = primarySkeletons,
                        siblingReloadSkeletons = siblingSkeletons,
                        activeIdentity = timelineSkeletonIdentity(_uiConfig.value),
                        requiredBuckets = expectedSkeletonBuckets(data),
                        isSourceReady = data.isSourceReady,
                        currentGenerationSnapshot = runtimeStateStore.generationSnapshot(),
                        currentAssetRevisions = data.assetRevisions
                    )
                    if (completed) {
                        clearMosaicLayoutError()
                    }
                    timelineSkeletonIdentity(_uiConfig.value) == identity &&
                        !timelineGeometryReady.value &&
                        skeletonLoadJob?.isActive != true
                }
                if (needsFullRepair) {
                    requestPersistedBucketGeometryForCachedBuckets(sessionStamp, onlyIfIdle = true)
                }
            }
        }
    }

    private fun timelineSkeletonIdentity(config: UiConfig): TimelineSkeletonIdentity? {
        if (!config.viewConfig.mosaicEnabled || !config.viewConfig.cacheMosaicResults) return null
        val geometryRequest = timelineMosaicGeometryRequest(config, config.mosaicColumnCount) ?: return null
        return TimelineSkeletonIdentity(
            groupSize = config.groupSize,
            columnCount = config.mosaicColumnCount,
            familiesKey = mosaicFamiliesKey(config.viewConfig.mosaicFamilies),
            geometryRequest = geometryRequest,
            groupingZoneId = timelineMosaicGroupingZoneId(config.groupSize)
        )
    }

    internal suspend fun publishPrecomputedMosaicResult(
        result: TimelineMosaicPrecomputeResult,
        primaryGroupSize: TimelineGroupSize,
        columnCount: Int,
        families: Set<MosaicTemplateFamily>,
        geometryRequest: TimelineMosaicGeometryRequest,
        assetRevisions: Map<String, Int> = _bucketData.value.assetRevisions,
        originStamp: TimelineMosaicPublishStamp? = null,
        originConfig: ActiveMosaicConfig? = null,
        originAssetRevisions: Map<String, Int> = assetRevisions,
        sessionStamp: SessionOperationStamp? = null,
        verifiedEmptyCatalog: Boolean = false
    ) {
        val summariesByGroup = result.resolvedBucketGeometrySummariesByGroup(primaryGroupSize)
        val sectionSummariesByGroup = result.resolvedSectionGeometrySummariesByGroup(primaryGroupSize)
        val skeletonsByGroup = result.resolvedBucketSkeletonsByGroup(primaryGroupSize)
        val emptyResult = summariesByGroup.values.all { it.isEmpty() } &&
                sectionSummariesByGroup.values.all { it.isEmpty() } &&
                skeletonsByGroup.values.all { it.isEmpty() }
        if (emptyResult && result.failedBucketIds.isNotEmpty()) return
        val publishBlock: suspend () -> Unit = {
            val missingSkeletonBuckets = mutateTimelineRuntime {
                if (originStamp != null) {
                    val buckets = buildSet {
                        summariesByGroup.values.forEach { list -> list.forEach { add(it.timeBucket) } }
                        sectionSummariesByGroup.values.forEach { list -> list.forEach { add(it.timeBucket) } }
                        skeletonsByGroup.values.forEach { map -> addAll(map.keys) }
                    }
                    if (!runtimeStateStore.isCurrent(originStamp)) return@mutateTimelineRuntime emptySet()
                    if (buckets.any { _bucketData.value.assetRevisionFor(it) != (originAssetRevisions[it] ?: 0) }) {
                        return@mutateTimelineRuntime emptySet()
                    }
                    val currentConfig = _uiConfig.value
                    val expectedConfig = originConfig ?: return@mutateTimelineRuntime emptySet()
                    if (activeMosaicConfigFor(currentConfig) != expectedConfig ||
                        timelineMosaicGeometryRequest(currentConfig, columnCount) != geometryRequest
                    ) {
                        return@mutateTimelineRuntime emptySet()
                    }
                }
                val data = _bucketData.value
                val requiredBuckets = expectedSkeletonBuckets(data)
                // A successful empty cold catalog can arrive before its Room observation.
                if (emptyResult && !verifiedEmptyCatalog &&
                    (!data.hasVerifiedCatalog || data.hasPendingMonths || data.buckets.isNotEmpty())
                ) {
                    return@mutateTimelineRuntime emptySet()
                }
                val activeIdentity = timelineSkeletonIdentity(_uiConfig.value)
                val missing = preparedGeometryCoordinator.publishPrecomputedResult(
                    summariesByGroup = summariesByGroup,
                    sectionSummariesByGroup = sectionSummariesByGroup,
                    skeletonsByGroup = skeletonsByGroup,
                    columnCount = columnCount,
                    families = families,
                    geometryRequest = geometryRequest,
                    assetRevisions = data.assetRevisions,
                    activeIdentity = activeIdentity,
                    requiredBuckets = requiredBuckets,
                    isSourceReady = data.isSourceReady
                )
                if (timelineGeometryReady.value) {
                    clearMosaicLayoutError()
                }
                if (activeIdentity != null &&
                    activeIdentity.columnCount == columnCount &&
                    activeIdentity.familiesKey == mosaicFamiliesKey(families) &&
                    activeIdentity.geometryRequest == geometryRequest &&
                    _mosaicGeometryStates.value.isNotEmpty()
                ) {
                    scheduleProgressiveMosaicFlush(immediate = true)
                }
                log.d {
                    "Timeline precomputed Mosaic geometry published groups=<redacted> columns=<redacted>"
                }
                missing
            }
            if (missingSkeletonBuckets.isNotEmpty()) {
                if (sessionStamp != null) {
                    requestTimelineSkeletonBucketReload(missingSkeletonBuckets, sessionStamp)
                } else {
                    requestTimelineSkeletonBucketReload(missingSkeletonBuckets)
                }
            }
        }
        if (sessionStamp == null) {
            publishBlock()
        } else {
            runTimelineMosaicSessionSink(
                sessionOperationRunner = sessionOperationRunner,
                sessionStamp = sessionStamp,
                block = publishBlock
            )
        }
    }

    private fun visibleLoadedTimelineBuckets(): Set<String> {
        return orderedVisibleLoadedTimelineBuckets().toSet()
    }

    private fun orderedVisibleLoadedTimelineBuckets(): List<String> {
        val snapshot = state.value
        val loadedBuckets = _bucketData.value.loadedBuckets
        return orderedTimelineBucketIndexesForMosaic(
            visibleBucketIndexes = visibleBucketIndexes,
            targetBucketIndex = lastTargetBucketIndex,
            fallbackVisibleBucketIndexes = lastVisibleBucketIndexes,
            bucketCount = snapshot.buckets.size,
            radius = PREFETCH_BUCKET_RADIUS
        )
            .mapNotNull { index -> snapshot.buckets.getOrNull(index)?.timeBucket }
            .filter { timeBucket -> timeBucket in loadedBuckets }
            .distinct()
    }

    private fun requestTimelineMosaicCacheReadForBuckets(
        timeBuckets: Collection<String>,
        source: TimelineMosaicWorkSource = TimelineMosaicWorkSource.RenderDemand,
        sessionStamp: SessionOperationStamp =
            sessionOperationRunner.stampForOwner(ownerSessionEpoch)
    ) {
        if (timeBuckets.isEmpty()) return
        val config = _uiConfig.value
        if (!config.viewConfig.mosaicEnabled) return
        if (!config.viewConfig.cacheMosaicResults && source != TimelineMosaicWorkSource.RenderDemand) {
            log.d { "Timeline Mosaic sync-source request skipped while cache results are off buckets=<redacted>" }
            return
        }
        val loadedBuckets = _bucketData.value.loadedBuckets
        val loadedRequestedBuckets = timeBuckets.filter { it in loadedBuckets }.distinct()
        if (loadedRequestedBuckets.isEmpty()) return
        val visibleOrTargetBuckets = orderedVisibleOrTargetLoadedTimelineBuckets()
        val selection = selectTimelineMosaicBucketsForScroll(
            requestedBuckets = loadedRequestedBuckets,
            visibleOrTargetBuckets = visibleOrTargetBuckets,
            cacheMosaicResults = config.viewConfig.cacheMosaicResults,
            isScrollActive = isTimelineScrollActive.value
        )
        if (selection.deferredBuckets.isNotEmpty()) {
            timelineMosaicQueue.send(
                TimelineMosaicQueueCommand.Defer(
                    selection.deferredBuckets.map {
                        TimelineMosaicQueueRequest(
                            timeBucket = it,
                            source = source,
                            sessionStamp = sessionStamp
                        )
                    }
                )
            )
            log.d { "Timeline Mosaic deferred during scroll buckets=<redacted>" }
        }
        val requestedBuckets = selection.runnableBuckets
        if (requestedBuckets.isEmpty()) return
        enqueueTimelineMosaicBucketsForRead(
            timeBuckets = requestedBuckets,
            visiblePriority = requestedBuckets.any { it in visibleOrTargetBuckets.toSet() },
            source = source,
            sessionStamp = sessionStamp
        )
    }

    private fun enqueueTimelineMosaicBucketsForRead(
        timeBuckets: List<String>,
        visiblePriority: Boolean,
        source: TimelineMosaicWorkSource,
        sessionStamp: SessionOperationStamp
    ) {
        val uniqueBuckets = timeBuckets.distinct()
        if (uniqueBuckets.isEmpty()) return
        timelineMosaicQueue.send(
            TimelineMosaicQueueCommand.Enqueue(
                requests = uniqueBuckets.map {
                    TimelineMosaicQueueRequest(
                        timeBucket = it,
                        source = source,
                        sessionStamp = sessionStamp
                    )
                },
                visiblePriority = visiblePriority,
                visibleOrTargetBuckets = orderedVisibleOrTargetLoadedTimelineBuckets().toSet()
            )
        )
    }

    private suspend fun handleTimelineMosaicQueueEffect(effect: TimelineMosaicQueueEffect) {
        when (effect) {
            is TimelineMosaicQueueEffect.StartWork -> startTimelineMosaicWorker(
                effect.request,
                effect.token
            )

            is TimelineMosaicQueueEffect.CancelWork -> cancelTimelineMosaicWorker(
                effect.request,
                effect.token
            )

            is TimelineMosaicQueueEffect.ResetBoundary -> completeTimelineMosaicRuntimeReset(effect.id)
        }
    }

    private suspend fun startTimelineMosaicWorker(
        request: TimelineMosaicQueueRequest,
        token: Long
    ) {
        val job = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                sessionOperationRunner.runForStamp(request.sessionStamp) {
                    runTimelineMosaicQueueWork(request, token)
                }
            } finally {
                withContext(NonCancellable) {
                    timelineMosaicWorkerMutex.withLock {
                        activeTimelineMosaicJobs.remove(token)
                    }
                    timelineMosaicQueue.send(TimelineMosaicQueueCommand.WorkerFinished(request, token))
                }
            }
        }
        timelineMosaicWorkerMutex.withLock {
            activeTimelineMosaicJobs[token] = job
        }
        job.start()
    }

    private suspend fun cancelTimelineMosaicWorker(
        request: TimelineMosaicQueueRequest,
        token: Long
    ) {
        val job = timelineMosaicWorkerMutex.withLock {
            activeTimelineMosaicJobs.remove(token)
        }
        job?.cancelAndJoin()
        log.d { "Timeline Mosaic worker cancelled bucket=<redacted> source=<redacted> token=<redacted>" }
    }

    private suspend fun isActiveTimelineMosaicWorker(token: Long?): Boolean {
        if (token == null) return true
        return timelineMosaicWorkerMutex.withLock {
            activeTimelineMosaicJobs[token]?.isActive == true
        }
    }

    private suspend fun runTimelineMosaicQueueWork(
        request: TimelineMosaicQueueRequest,
        token: Long
    ) {
        val timeBucket = request.timeBucket
        if (isTimelineScrollActive.value) {
            timelineMosaicQueue.send(TimelineMosaicQueueCommand.Defer(listOf(request), workerToken = token))
            return
        }
        val config = _uiConfig.value
        if (config.viewConfig.cacheMosaicResults) {
            // A rematerialized crop or scroll resume can request a render
            // while both groupings are rebuilding. A single-group runtime
            // repair would advance the bucket epoch and invalidate that work.
            if (request.source == TimelineMosaicWorkSource.RenderDemand && !timelineGeometryReady.value) {
                requestVisibleTimelineMosaicCacheRead(request.sessionStamp)
                return
            }
            loadPersistedMosaicAssignmentsForBuckets(
                timeBuckets = setOf(timeBucket),
                expectedWorkToken = token,
                expectedConfig = config,
                source = request.source,
                sessionStamp = request.sessionStamp
            )
        } else if (request.source == TimelineMosaicWorkSource.RenderDemand) {
            computeRuntimeTimelineMosaicForBuckets(
                timeBuckets = setOf(timeBucket),
                expectedWorkToken = token,
                expectedConfig = config,
                sessionStamp = request.sessionStamp
            )
        } else {
            log.d { "Timeline Mosaic sync-source queue item skipped while cache results are off bucket=<redacted>" }
        }
    }

    // Sync precompute persists cache artifacts; render-demand work is started
    // by TimelineMosaicQueueActor effects so queue state stays single-owner.
    private suspend fun precomputeTimelineMosaicForBuckets(
        timeBuckets: Set<String>,
        sessionStamp: SessionOperationStamp
    ): TimelineMosaicFailurePublish? {
        if (timeBuckets.isEmpty()) return null
        val originPublishStamp = runtimeStateStore.publishStampForBuckets(timeBuckets)
        val config = _uiConfig.value
        if (!config.viewConfig.mosaicEnabled) return null
        if (!config.viewConfig.cacheMosaicResults) {
            log.d { "Timeline Mosaic sync precompute skipped while cache results are off buckets=<redacted>" }
            return null
        }
        val geometryRequest = timelineMosaicGeometryRequest(config)
        log.d {
            "Timeline Mosaic precompute started buckets=<redacted> group=<redacted> " +
                    "columns=<redacted> families=<redacted> " +
                    "geometryWidth=<redacted> geometryMaxRowHeight=<redacted>"
        }
        val expectedRevisions = _bucketData.value.assetRevisions
        return syncActivityTracker.track(SyncActivityKey.MosaicPreparation) {
            prepareTimelineMosaicCacheAction(
                timeBuckets = timeBuckets,
                groupSize = config.groupSize,
                groupSizes = TIMELINE_MOSAIC_PRECOMPUTE_GROUP_SIZES,
                columnCount = config.mosaicColumnCount,
                families = config.viewConfig.mosaicFamilies,
                geometryRequest = geometryRequest,
                cacheDisplayResults = config.viewConfig.cacheMosaicResults,
                onProgressChunk = { chunk ->
                    publishProgressiveMosaicChunk(
                        chunk = chunk,
                        expectedConfig = config,
                        expectedGeometryRequest = geometryRequest,
                        expectedRevisions = expectedRevisions,
                        originPublishStamp = originPublishStamp,
                        sessionStamp = sessionStamp
                    )
                }
            )
        }.fold(
            onSuccess = { result ->
                if (result.failedBucketIds.isNotEmpty()) {
                    log.e { "Failed to precompute Timeline Mosaic buckets=<redacted>" }
                }
                if (geometryRequest != null) {
                    publishPrecomputedMosaicResult(
                        result = result,
                        primaryGroupSize = config.groupSize,
                        columnCount = config.mosaicColumnCount,
                        families = config.viewConfig.mosaicFamilies,
                        geometryRequest = geometryRequest,
                        assetRevisions = expectedRevisions,
                        originStamp = originPublishStamp,
                        originConfig = activeMosaicConfigFor(config),
                        originAssetRevisions = expectedRevisions,
                        sessionStamp = sessionStamp
                    )
                }
                log.d {
                    "Timeline Mosaic precompute completed requested=<redacted> " +
                            "successful=<redacted> failed=<redacted>"
                }
                failurePublishFor(
                    timeBuckets = result.failedBucketIds,
                    sessionStamp = sessionStamp,
                    config = config,
                    geometryRequest = geometryRequest,
                    stamp = originPublishStamp,
                    revisions = expectedRevisions
                )
            },
            onFailure = { e ->
                log.e { "Failed to precompute Timeline Mosaic assignments" }
                failurePublishFor(
                    timeBuckets = timeBuckets,
                    sessionStamp = sessionStamp,
                    config = config,
                    geometryRequest = geometryRequest,
                    stamp = originPublishStamp,
                    revisions = expectedRevisions
                )
            }
        )
    }

    private fun failurePublishFor(
        timeBuckets: Set<String>,
        sessionStamp: SessionOperationStamp,
        config: UiConfig,
        geometryRequest: TimelineMosaicGeometryRequest?,
        stamp: TimelineMosaicPublishStamp,
        revisions: Map<String, Int>
    ): TimelineMosaicFailurePublish? =
        failurePublishFor(
            timeBuckets = timeBuckets,
            sessionStamp = sessionStamp,
            groupSize = config.groupSize,
            columnCount = config.mosaicColumnCount,
            families = config.viewConfig.mosaicFamilies,
            mosaicEnabled = config.viewConfig.mosaicEnabled,
            cacheMosaicResults = config.viewConfig.cacheMosaicResults,
            geometryRequest = geometryRequest,
            stamp = stamp,
            revisions = revisions
        )

    private fun failurePublishFor(
        timeBuckets: Set<String>,
        sessionStamp: SessionOperationStamp,
        groupSize: TimelineGroupSize,
        columnCount: Int,
        families: Set<MosaicTemplateFamily>,
        mosaicEnabled: Boolean,
        cacheMosaicResults: Boolean,
        geometryRequest: TimelineMosaicGeometryRequest?,
        stamp: TimelineMosaicPublishStamp,
        revisions: Map<String, Int>
    ): TimelineMosaicFailurePublish? =
        if (timeBuckets.isEmpty()) {
            null
        } else {
            TimelineMosaicFailurePublish(
                sessionStamp = sessionStamp,
                timeBuckets = timeBuckets,
                groupSize = groupSize,
                columnCount = columnCount,
                families = families,
                mosaicEnabled = mosaicEnabled,
                cacheMosaicResults = cacheMosaicResults,
                geometryRequest = geometryRequest,
                stamp = TimelineMosaicPublishStamp(
                    globalGeneration = stamp.globalGeneration,
                    bucketGenerations = timeBuckets.associateWith { timeBucket ->
                        stamp.bucketGenerations[timeBucket] ?: 0L
                    }
                ),
                assetRevisions = timeBuckets.associateWith { timeBucket ->
                    revisions[timeBucket] ?: 0
                }
            )
        }

    private suspend fun publishProgressiveMosaicChunk(
        chunk: TimelineMosaicProgressChunk,
        expectedConfig: UiConfig,
        expectedGeometryRequest: TimelineMosaicGeometryRequest?,
        expectedRevisions: Map<String, Int>,
        originPublishStamp: TimelineMosaicPublishStamp,
        sessionStamp: SessionOperationStamp
    ) {
        val bucketGeneration = originPublishStamp.bucketGenerations[chunk.timeBucket] ?: return
        val generationStamp = TimelineRuntimeGenerationStamp(
            globalGeneration = originPublishStamp.globalGeneration,
            bucketGeneration = bucketGeneration
        )
        if (!runtimeStateStore.generationSnapshot().matches(generationStamp, chunk.timeBucket)) return
        val currentConfig = _uiConfig.value
        if (!sameMosaicReadConfig(expectedConfig, currentConfig)) return
        if (expectedGeometryRequest != null &&
            timelineMosaicGeometryRequest(
                currentConfig,
                expectedConfig.mosaicColumnCount
            ) != expectedGeometryRequest
        ) {
            return
        }
        val expectedRevision = expectedRevisions[chunk.timeBucket] ?: 0
        if (_bucketData.value.assetRevisionFor(chunk.timeBucket) != expectedRevision) return
        if (chunk.sourceEndExclusive <= chunk.sourceStartIndex || chunk.assignments.isEmpty()) return
        if (isTimelineScrollActive.value) {
            timelineMosaicQueue.send(
                TimelineMosaicQueueCommand.Defer(
                    listOf(
                        TimelineMosaicQueueRequest(
                            timeBucket = chunk.timeBucket,
                            source = TimelineMosaicWorkSource.SyncPrecompute,
                            sessionStamp = sessionStamp
                        )
                    )
                )
            )
            return
        }
        val key = mosaicCacheKey(
            timeBucket = chunk.timeBucket,
            sectionKey = chunk.sectionKey,
            columnCount = expectedConfig.mosaicColumnCount,
            assetRevision = expectedRevision,
            families = expectedConfig.viewConfig.mosaicFamilies
        )
        val runtimeChunk = RuntimeMosaicProgressChunk(
            keyScope = MosaicKeyScope(
                owner = MosaicOwnerKey(MosaicOwnerScope.TIMELINE_BUCKET, chunk.timeBucket),
                sectionKey = chunk.sectionKey,
                columnCount = expectedConfig.mosaicColumnCount,
                familiesKey = key.familiesKey,
                contentFingerprint = expectedRevision.toString(),
                generation = expectedRevisions.hashCode().toLong()
            ),
            sectionLabel = chunk.sectionLabel,
            sourceStartIndex = chunk.sourceStartIndex,
            sourceEndExclusive = chunk.sourceEndExclusive,
            assignments = chunk.assignments
        )
        val added = mutateTimelineRuntime {
            if (!runtimeStateStore.generationSnapshot().matches(generationStamp, chunk.timeBucket)) {
                return@mutateTimelineRuntime false
            }
            val gatedConfig = _uiConfig.value
            if (!sameMosaicReadConfig(expectedConfig, gatedConfig)) return@mutateTimelineRuntime false
            if (expectedGeometryRequest != null &&
                timelineMosaicGeometryRequest(
                    gatedConfig,
                    expectedConfig.mosaicColumnCount
                ) != expectedGeometryRequest
            ) {
                return@mutateTimelineRuntime false
            }
            if (_bucketData.value.assetRevisionFor(chunk.timeBucket) != expectedRevision) {
                return@mutateTimelineRuntime false
            }
            if (isTimelineScrollActive.value) {
                timelineMosaicQueue.send(
                    TimelineMosaicQueueCommand.Defer(
                        listOf(
                            TimelineMosaicQueueRequest(
                                timeBucket = chunk.timeBucket,
                                source = TimelineMosaicWorkSource.SyncPrecompute,
                                sessionStamp = sessionStamp
                            )
                        )
                    )
                )
                return@mutateTimelineRuntime false
            }
            progressiveMosaicBuffer.add(key, runtimeChunk, sessionStamp, generationStamp)
            true
        }
        if (added && chunk.timeBucket in visibleLoadedTimelineBuckets()) {
            scheduleProgressiveMosaicFlush(immediate = false)
        }
    }

    private fun scheduleProgressiveMosaicFlush(immediate: Boolean) {
        if (isTimelineScrollActive.value) return
        progressiveMosaicFlushRequests.update { request ->
            val nextSequence = request.sequence + 1L
            request.copy(
                sequence = nextSequence,
                immediateSequence = if (immediate) nextSequence else request.immediateSequence
            )
        }
    }

    private suspend fun runProgressiveMosaicFlushOwner() {
        var processedSequence = 0L
        progressiveMosaicFlushRequests.collect { emitted ->
            var request = emitted
            while (request.sequence > processedSequence) {
                val targetSequence = request.sequence
                val runImmediate = request.immediateSequence > processedSequence
                processedSequence = targetSequence
                if (!runImmediate) {
                    withTimeoutOrNull(PROGRESSIVE_MOSAIC_FLUSH_DELAY_MS) {
                        progressiveMosaicFlushRequests.first { it.immediateSequence > processedSequence }
                    }
                }
                flushProgressiveMosaicBuffer()
                request = progressiveMosaicFlushRequests.value
            }
        }
    }

    private suspend fun flushProgressiveMosaicBuffer() {
        val eligibleBuckets = visibleLoadedTimelineBuckets()
        val eligibleKeys = _mosaicGeometryStates.value
            .filter { (key, geometry) -> key.timeBucket in eligibleBuckets && geometry.ranges.isNotEmpty() }
            .keys
        val pendingPublishes = progressiveMosaicBuffer.drainEligibleKeys(eligibleKeys)
        if (pendingPublishes.isEmpty()) return
        pendingPublishes.forEach { publish ->
            runTimelineMosaicSessionSink(
                sessionOperationRunner = sessionOperationRunner,
                sessionStamp = publish.sessionStamp
            ) {
                mutateTimelineRuntime {
                    if (isTimelineScrollActive.value) {
                        publish.updatesByKey.forEach { (key, chunks) ->
                            val generationStamp = publish.generationStampsByKey[key]
                                ?: return@forEach
                            val clearOrigin = publish.clearOriginsByKey[key]
                                ?: return@forEach
                            chunks.forEach { chunk ->
                                progressiveMosaicBuffer.requeueIfCurrent(
                                    key = key,
                                    chunk = chunk,
                                    sessionStamp = publish.sessionStamp,
                                    generationStamp = generationStamp,
                                    clearOrigin = clearOrigin
                                )
                            }
                        }
                        if (!isTimelineScrollActive.value) {
                            scheduleProgressiveMosaicFlush(immediate = true)
                        }
                        return@mutateTimelineRuntime
                    }
                    val generationSnapshot = runtimeStateStore.generationSnapshot()
                    val currentUpdates = publish.updatesByKey.filterKeys { key ->
                        publish.generationStampsByKey[key]?.let { stamp ->
                            generationSnapshot.matches(stamp, key.timeBucket)
                        } == true &&
                                publish.clearOriginsByKey[key]?.let { origin ->
                                    progressiveMosaicBuffer.isCurrentOrigin(key, origin)
                                } == true
                    }
                    if (currentUpdates.isEmpty()) return@mutateTimelineRuntime
                    _mosaicStates.update { states ->
                        timelineProgressiveMosaicStateUpdates(states, currentUpdates)
                    }
                }
            }
        }
        log.d {
            "Timeline progressive Mosaic chunks flushed buckets=<redacted> " +
                    "sections=<redacted> chunks=<redacted>"
        }
    }

    private suspend fun computeRuntimeTimelineMosaicForBuckets(
        timeBuckets: Set<String>,
        expectedWorkToken: Long? = null,
        expectedConfig: UiConfig? = null,
        requestedSectionKeysByBucket: Map<String, Set<String>> = emptyMap(),
        seedStateUpdates: Map<MosaicCacheKey, RuntimeMosaicState> = emptyMap(),
        seedGeometryUpdates: Map<MosaicCacheKey, TimelineMosaicSectionGeometry> = emptyMap(),
        originPublishStamp: TimelineMosaicPublishStamp? = null,
        sessionStamp: SessionOperationStamp
    ): Set<String> {
        if (timeBuckets.isEmpty()) return emptySet()
        val capturedOriginPublishStamp =
            originPublishStamp ?: runtimeStateStore.publishStampForBuckets(timeBuckets)
        if (!runtimeStateStore.isCurrent(capturedOriginPublishStamp)) return emptySet()
        if (isTimelineScrollActive.value) {
            timelineMosaicQueue.send(
                TimelineMosaicQueueCommand.Defer(
                    timeBuckets.map {
                        TimelineMosaicQueueRequest(
                            timeBucket = it,
                            source = TimelineMosaicWorkSource.RenderDemand,
                            sessionStamp = sessionStamp
                        )
                    },
                    workerToken = expectedWorkToken
                )
            )
            return emptySet()
        }
        val config = _uiConfig.value
        if (!config.viewConfig.mosaicEnabled) return emptySet()
        if (expectedConfig != null && !sameMosaicReadConfig(
                expectedConfig,
                config
            )
        ) return emptySet()
        val layoutSpec =
            mosaicLayoutSpecForColumnCount(timelineMosaicLayoutWidth(config), config.mosaicColumnCount)
                ?: return emptySet()
        val columnCount = config.mosaicColumnCount
        val assignmentLayoutSpec = mosaicAssignmentLayoutSpec(columnCount) ?: layoutSpec
        val families = config.viewConfig.mosaicFamilies
        val revisions = _bucketData.value.assetRevisions
        val bucketIndexes =
            _bucketData.value.buckets.mapIndexed { index, bucket -> bucket.timeBucket to index }
                .toMap()
        if (!runtimeStateStore.isCurrent(capturedOriginPublishStamp)) return emptySet()
        val stateUpdates = seedStateUpdates.toMutableMap()
        val recomputedRepairKeys = mutableSetOf<MosaicCacheKey>()
        val geometryUpdates = seedGeometryUpdates.toMutableMap()
        val failedBuckets = mutableSetOf<String>()
        for (timeBucket in timeBuckets) {
            if (!isActiveTimelineMosaicWorker(expectedWorkToken)) return failedBuckets
            if (expectedConfig != null && !sameMosaicReadConfig(
                    expectedConfig,
                    _uiConfig.value
                )
            ) return failedBuckets
            val assetRevision = revisions[timeBucket] ?: 0
            val assets = getCachedOrLoadBucketAssets(
                timeBucket = timeBucket,
                expectedGeneration = TimelineRuntimeBucketGenerationStamp(
                    bucketGeneration = capturedOriginPublishStamp.bucketGenerations[timeBucket] ?: 0L
                )
            ) ?: continue
            if (assets.isEmpty()) continue
            val bucketIndex = bucketIndexes[timeBucket] ?: 0
            val sections = runtimeMosaicSections(
                timeBucket = timeBucket,
                groupSize = config.groupSize,
                assetRevision = assetRevision,
                assets = assets
            )
            val requestedSectionKeys = requestedSectionKeysByBucket[timeBucket]
            for (section in sections) {
                if (requestedSectionKeys != null && section.sectionKey !in requestedSectionKeys) continue
                val key = mosaicCacheKey(
                    timeBucket = timeBucket,
                    sectionKey = section.sectionKey,
                    columnCount = columnCount,
                    assetRevision = assetRevision,
                    families = families
                )
                if (isCurrentRuntimeMosaicSection(key)) continue
                val generationStamp = TimelineRuntimeGenerationStamp(
                    globalGeneration = capturedOriginPublishStamp.globalGeneration,
                    bucketGeneration = capturedOriginPublishStamp.bucketGenerations[timeBucket] ?: 0L
                )
                val resumeState = runtimeStateStore.resumeStateFor(
                    key = key,
                    sessionStamp = sessionStamp,
                    expectedStamp = generationStamp
                )
                var latestCheckpoint = resumeState?.checkpoint
                var progressChunks = resumeState?.chunks.orEmpty()
                val request = MosaicSectionRequest(
                    keyScope = MosaicKeyScope(
                        owner = MosaicOwnerKey(MosaicOwnerScope.TIMELINE_BUCKET, timeBucket),
                        sectionKey = section.sectionKey,
                        columnCount = columnCount,
                        familiesKey = key.familiesKey,
                        contentFingerprint = assetRevision.toString(),
                        generation = expectedWorkToken ?: 0L
                    ),
                    assets = section.assets,
                    bucketIndex = bucketIndex,
                    sectionLabel = section.sectionLabel,
                    assignmentLayoutSpec = assignmentLayoutSpec,
                    displayLayoutSpec = layoutSpec,
                    spacing = GRID_SPACING_DP,
                    maxRowHeight = config.rowHeightBounds.max,
                    enabledFamilies = families
                )
                try {
                    when (val result = withContext(timelineMosaicDispatcherProvider.dispatcher) {
                        mosaicRenderEngine.computeSection(
                            request = request,
                            resumeCheckpoint = latestCheckpoint,
                            onCheckpoint = { checkpoint -> latestCheckpoint = checkpoint },
                            onProgressChunk = progress@{ chunk ->
                                if (chunk.sourceEndExclusive <= chunk.sourceStartIndex || chunk.assignments.isEmpty()) {
                                    return@progress
                                }
                                val added = mutateTimelineRuntime {
                                    if (!isActiveTimelineMosaicWorker(expectedWorkToken)) {
                                        return@mutateTimelineRuntime false
                                    }
                                    if (!runtimeStateStore.generationSnapshot().matches(generationStamp, timeBucket)) {
                                        return@mutateTimelineRuntime false
                                    }
                                    if (expectedConfig != null &&
                                        !sameMosaicReadConfig(expectedConfig, _uiConfig.value)
                                    ) {
                                        return@mutateTimelineRuntime false
                                    }
                                    if (_bucketData.value.assetRevisionFor(timeBucket) != assetRevision) {
                                        return@mutateTimelineRuntime false
                                    }
                                    if (isTimelineScrollActive.value) return@mutateTimelineRuntime false
                                    progressChunks = (progressChunks + chunk)
                                        .distinctBy { it.sourceStartIndex to it.sourceEndExclusive }
                                        .sortedBy { it.sourceStartIndex }
                                    progressiveMosaicBuffer.add(key, chunk, sessionStamp, generationStamp)
                                    true
                                }
                                if (added && timeBucket in visibleLoadedTimelineBuckets()) {
                                    scheduleProgressiveMosaicFlush(immediate = false)
                                }
                            },
                            shouldContinue = { coroutineContext.ensureActive() }
                        )
                    }) {
                        is MosaicSectionResult.Ready -> {
                            runtimeStateStore.removeResumeState(
                                key = key,
                                expectedStamp = generationStamp,
                                sessionStamp = sessionStamp
                            )
                            mosaicPublication.trackRecomputedReady(key, recomputedRepairKeys)
                            stateUpdates[key] = RuntimeMosaicState.Ready(
                                assignments = result.value.assignments,
                                displayRecords = resolvedSectionDisplayRecordsOrEmpty(
                                    displayItems = result.value.displayItems,
                                    assets = section.assets
                                )
                            )
                            geometryUpdates[key] = TimelineMosaicSectionGeometry(
                                placeholderHeight = result.value.geometry.placeholderHeight,
                                ranges = result.value.geometry.ranges
                            )
                        }

                        is MosaicSectionResult.Failed -> {
                            runtimeStateStore.removeResumeState(
                                key = key,
                                expectedStamp = generationStamp,
                                sessionStamp = sessionStamp
                            )
                            stateUpdates[key] = RuntimeMosaicState.Failed
                            failedBuckets.add(timeBucket)
                        }
                    }
                } catch (e: CancellationException) {
                    latestCheckpoint?.let { checkpoint ->
                        val saved = runtimeStateStore.saveResumeState(
                            key = key,
                            resumeState = TimelineRuntimeMosaicResumeState(
                                sessionStamp = sessionStamp,
                                checkpoint = checkpoint,
                                chunks = progressChunks
                            ),
                            expectedStamp = generationStamp
                        )
                        if (saved) timelineMosaicQueue.send(
                            TimelineMosaicQueueCommand.Defer(
                                listOf(
                                    TimelineMosaicQueueRequest(
                                        timeBucket = timeBucket,
                                        source = TimelineMosaicWorkSource.RenderDemand,
                                        sessionStamp = sessionStamp
                                    )
                                ),
                                workerToken = expectedWorkToken
                            )
                        )
                        log.d { "Timeline runtime Mosaic checkpoint saved bucket=<redacted> section=<redacted>" }
                    }
                    throw e
                }
            }
        }
        if (!isActiveTimelineMosaicWorker(expectedWorkToken)) return failedBuckets
        val repairRequests = if (config.viewConfig.cacheMosaicResults) {
            buildRuntimeMosaicRepairRequests(
                timeBuckets = timeBuckets - failedBuckets,
                config = config,
                geometryRequest = timelineMosaicGeometryRequest(config, columnCount),
                stateUpdates = stateUpdates,
                geometryUpdates = geometryUpdates,
                sessionStamp = sessionStamp,
                publishStamp = capturedOriginPublishStamp
            )
        } else {
            emptyList()
        }
        currentCoroutineContext().ensureActive()
        publishMosaicUpdates(
            sessionStamp = sessionStamp,
            stateUpdates = stateUpdates,
            geometryUpdates = geometryUpdates,
            stamp = capturedOriginPublishStamp,
            originConfig = activeMosaicConfigFor(config),
            originGeometryRequest = timelineMosaicGeometryRequest(config, columnCount),
            originAssetRevisions = revisions.filterKeys { it in timeBuckets },
            repairRequests = repairRequests,
            recomputedRepairKeys = recomputedRepairKeys
        )
        return failedBuckets
    }

    private fun buildRuntimeMosaicRepairRequests(
        timeBuckets: Set<String>,
        config: UiConfig,
        geometryRequest: TimelineMosaicGeometryRequest?,
        stateUpdates: Map<MosaicCacheKey, RuntimeMosaicState>,
        geometryUpdates: Map<MosaicCacheKey, TimelineMosaicSectionGeometry>,
        sessionStamp: SessionOperationStamp,
        publishStamp: TimelineMosaicPublishStamp
    ): List<TimelineMosaicRepairRequest> {
        val request = geometryRequest ?: return emptyList()
        val states = _mosaicStates.value + stateUpdates
        val geometries = _mosaicGeometryStates.value + geometryUpdates
        val revisions = _bucketData.value.assetRevisions
        return timeBuckets.mapNotNull { timeBucket ->
            val assets = assetsForRender(timeBucket) ?: return@mapNotNull null
            val assetRevision = revisions[timeBucket] ?: 0
            val sections = runtimeMosaicSections(
                timeBucket,
                config.groupSize,
                assetRevision,
                assets
            )
            val inputs = sections.mapNotNull { section ->
                val key = mosaicCacheKey(
                    timeBucket,
                    section.sectionKey,
                    config.mosaicColumnCount,
                    assetRevision,
                    config.viewConfig.mosaicFamilies
                )
                val ready = states[key] as? RuntimeMosaicState.Ready ?: return@mapNotNull null
                val geometry = geometries[key] ?: return@mapNotNull null
                section.sectionKey to TimelineMosaicRepairSectionInput(
                    assignments = ready.assignments,
                    displayRecords = ready.displayRecords,
                    geometry = TimelineMosaicGeometrySummary(
                        timeBucket = timeBucket,
                        sectionKey = section.sectionKey,
                        placeholderHeight = geometry.placeholderHeight,
                        displayItemCount = geometry.ranges.size,
                        ranges = geometry.ranges
                    )
                )
            }.toMap()
            if (inputs.size != sections.size) return@mapNotNull null
            TimelineMosaicRepairRequest(
                sessionStamp = sessionStamp,
                timeBucket = timeBucket,
                groupSize = config.groupSize,
                columnCount = config.mosaicColumnCount,
                families = config.viewConfig.mosaicFamilies,
                geometryRequest = request,
                assetRevision = assetRevision,
                globalGeneration = publishStamp.globalGeneration,
                bucketGeneration = publishStamp.bucketGenerations[timeBucket] ?: 0L,
                sectionsByKey = inputs
            )
        }
    }

    private suspend fun processTimelineMosaicRepairBatch(
        firstRequests: List<TimelineMosaicRepairRequest>
    ) {
        val pending = firstRequests.toMutableList()
        pending.addAll(mosaicRepairSignalBuffer.drainAvailable())
        if (isTimelineScrollActive.value) {
            isTimelineScrollActive.first { active -> !active }
            pending.addAll(mosaicRepairSignalBuffer.drainAvailable())
        }
        val requests = coalesceTimelineMosaicRepairRequests(pending)
        requests.forEachIndexed { index, request ->
            if (isTimelineScrollActive.value) {
                mosaicRepairSignalBuffer.requeueCurrent(requests.drop(index), ::isCurrentTimelineMosaicRepair)
                return
            }
            try {
                coroutineScope {
                    async {
                        sessionOperationRunner.runForStamp(
                            request.sessionStamp
                        ) repairOperation@{
                            if (!isCurrentTimelineMosaicRepair(request)) return@repairOperation
                            val prepared = repairTimelineMosaicCacheAction.prepare(
                                timeBucket = request.timeBucket,
                                groupSize = request.groupSize,
                                columnCount = request.columnCount,
                                families = request.families,
                                geometryRequest = request.geometryRequest,
                                sectionsByKey = request.sectionsByKey
                            ).getOrElse { error ->
                                if (error is CancellationException) throw error
                                if (error is TimelineMosaicRepairRequiredException) {
                                    markTimelineMosaicRepairRequired(
                                        error.sectionKeys.map { sectionKey ->
                                            mosaicCacheKey(
                                                timeBucket = request.timeBucket,
                                                sectionKey = sectionKey,
                                                columnCount = request.columnCount,
                                                assetRevision = request.assetRevision,
                                                families = request.families
                                            )
                                        }.toSet()
                                    )
                                    return@repairOperation
                                }
                                log.e {
                                    "Timeline runtime Mosaic repair preparation failed bucket=<redacted>"
                                }
                                return@repairOperation
                            }
                            val commitOutcome = commitTimelineRuntime(requireSettled = false) {
                                commitCurrentTimelineMosaicRepair(
                                    isCurrent = { isCurrentTimelineMosaicRepair(request) },
                                    isScrollActive = { isTimelineScrollActive.value }
                                ) {
                                    repairTimelineMosaicCacheAction.commit(prepared).onFailure { error ->
                                        if (error is CancellationException) throw error
                                        log.e {
                                            "Timeline runtime Mosaic repair persistence failed bucket=<redacted>"
                                        }
                                    }.isSuccess
                                }
                            } ?: TimelineMosaicRepairCommitOutcome.Stale
                            when (commitOutcome) {
                                TimelineMosaicRepairCommitOutcome.PausedForScroll ->
                                    mosaicRepairSignalBuffer.requeueCurrent(
                                        listOf(request), ::isCurrentTimelineMosaicRepair
                                    )
                                TimelineMosaicRepairCommitOutcome.Stale -> Unit
                                is TimelineMosaicRepairCommitOutcome.Committed -> if (commitOutcome.succeeded) {
                                    log.d {
                                        "Timeline runtime Mosaic repair persisted bucket=<redacted> " +
                                                "elapsed=<redacted>"
                                    }
                                    requestTimelineSkeletonBucketReload(setOf(request.timeBucket), request.sessionStamp)
                                }
                            }
                            Unit
                        }
                    }.await()
                }
            } catch (_: StaleSessionOperationException) {
                // Session mutation cancelled this isolated repair child. The
                // long-lived channel consumer remains available if cleanup
                // fails and the current ViewModel stays mounted.
            } catch (_: SessionOperationRejectedException) {
                // Admission closed before the child registered. The stamped
                // request belongs to the generation being replaced.
            }
        }
    }

    private fun isCurrentTimelineMosaicRepair(request: TimelineMosaicRepairRequest): Boolean {
        val config = _uiConfig.value
        val generationSnapshot = runtimeStateStore.generationSnapshot()
        return config.viewConfig.mosaicEnabled &&
                config.viewConfig.cacheMosaicResults &&
                request.belongsToSession(
                    sessionOperationRunner.stampForOwner(ownerSessionEpoch)
                ) &&
                request.globalGeneration == generationSnapshot.globalGeneration &&
                request.bucketGeneration == (generationSnapshot.bucketGenerations[request.timeBucket] ?: 0L) &&
                request.assetRevision == (_bucketData.value.assetRevisions[request.timeBucket] ?: 0) &&
                request.groupSize == config.groupSize &&
                request.columnCount == config.mosaicColumnCount &&
                mosaicFamiliesKey(request.families) == mosaicFamiliesKey(config.viewConfig.mosaicFamilies) &&
                request.geometryRequest == timelineMosaicGeometryRequest(
                    config,
                    config.mosaicColumnCount
                )
    }

    private fun publishMosaicUpdates(
        sessionStamp: SessionOperationStamp,
        stateUpdates: Map<MosaicCacheKey, RuntimeMosaicState>,
        geometryUpdates: Map<MosaicCacheKey, TimelineMosaicSectionGeometry> = emptyMap(),
        stamp: TimelineMosaicPublishStamp,
        originConfig: ActiveMosaicConfig? = activeMosaicConfigFor(_uiConfig.value),
        originGeometryRequest: TimelineMosaicGeometryRequest? =
            timelineMosaicGeometryRequest(_uiConfig.value, _uiConfig.value.mosaicColumnCount),
        originAssetRevisions: Map<String, Int> = _bucketData.value.assetRevisions,
        repairRequests: List<TimelineMosaicRepairRequest> = emptyList(),
        recomputedRepairKeys: Set<MosaicCacheKey> = emptySet()
    ) {
        if (stateUpdates.isEmpty() && geometryUpdates.isEmpty() && repairRequests.isEmpty()) return
        val publishBuckets = stateUpdates.keys.map { it.timeBucket }.toSet() +
                geometryUpdates.keys.map { it.timeBucket }.toSet() +
                repairRequests.map { it.timeBucket }.toSet()
        val resolvedOriginAssetRevisions = publishBuckets.associateWith { timeBucket ->
            originAssetRevisions[timeBucket] ?: 0
        }
        val publish = PendingMosaicPublish(
            sessionStamp = sessionStamp,
            stateUpdates = stateUpdates,
            geometryUpdates = geometryUpdates,
            stamp = stamp,
            originConfig = originConfig,
            originGeometryRequest = originGeometryRequest,
            originAssetRevisions = resolvedOriginAssetRevisions,
            repairRequests = repairRequests,
            recomputedRepairKeys = recomputedRepairKeys
        )
        if (isTimelineScrollActive.value) {
            if (runtimeStateStore.deferMosaicPublish(publish)) {
                requestDeferredTimelineDrainIfSettled()
            }
            log.d {
                "Timeline Mosaic updates deferred during scroll states=<redacted> " +
                        "geometry=<redacted>"
            }
            return
        }
        mosaicPublishSignalBuffer.offer(publish)
    }

    private fun isCurrentMosaicPublishOrigin(publish: PendingMosaicPublish): Boolean {
        val originConfig = publish.originConfig
            ?: return false
        val currentConfig = activeMosaicConfigFor(_uiConfig.value)
        if (currentConfig != originConfig) return false
        val expectedGeometry = timelineMosaicGeometryRequest(_uiConfig.value, originConfig.columnCount)
        if (publish.originGeometryRequest != expectedGeometry) return false
        if (publish.originAssetRevisions.isEmpty()) return false
        val currentRevisions = _bucketData.value.assetRevisions
        return publish.originAssetRevisions.all { (timeBucket, revision) ->
            (currentRevisions[timeBucket] ?: 0) == revision
        }
    }

    private fun activeMosaicConfigFor(config: UiConfig): ActiveMosaicConfig =
        ActiveMosaicConfig(
            groupSize = config.groupSize,
            columnCount = config.mosaicColumnCount,
            families = config.viewConfig.mosaicFamilies,
            mosaicEnabled = config.viewConfig.mosaicEnabled,
            cacheMosaicResults = config.viewConfig.cacheMosaicResults
        )

    private suspend fun publishDeferredScrollMosaicUpdates(priorityBuckets: Set<String>) {
        if (!runtimeStateStore.hasDeferredMosaicWork()) {
            return
        }
        val pending = runtimeStateStore.drainDeferredMosaicPublishes(priorityBuckets)
        mutateTimelineRuntime {
            if (isTimelineScrollActive.value) {
                runtimeStateStore.requeueMosaicPublishes(pending)
                requestDeferredTimelineDrainIfSettled()
                return@mutateTimelineRuntime
            }
            mosaicPublishSignalBuffer.offerAll(pending)
        }
        log.d {
                    "Timeline deferred Mosaic updates filtered and published " +
                    "priorityBuckets=<redacted> states=<redacted> " +
                    "geometry=<redacted> repairs=<redacted>"
        }
    }

    private fun runtimeMosaicSections(
        timeBucket: String,
        groupSize: TimelineGroupSize,
        assetRevision: Int,
        assets: List<Asset>
    ): List<TimelineRuntimeMosaicSection> =
        if (groupSize == TimelineGroupSize.DAY) {
            dayGroupsForBucket(timeBucket, assetRevision, assets).map { dayGroup ->
                TimelineRuntimeMosaicSection(
                    sectionKey = dayGroup.sectionKey,
                    sectionLabel = dayGroup.sectionKey,
                    assets = dayGroup.assets
                )
            }
        } else {
            listOf(
                TimelineRuntimeMosaicSection(
                    sectionKey = monthMosaicSectionKey(timeBucket),
                    sectionLabel = timeBucket,
                    assets = assets
                )
            )
        }

    private suspend fun loadPersistedMosaicAssignmentsForBuckets(
        timeBuckets: Set<String>,
        expectedWorkToken: Long? = null,
        expectedConfig: UiConfig? = null,
        source: TimelineMosaicWorkSource = TimelineMosaicWorkSource.RenderDemand,
        sessionStamp: SessionOperationStamp
    ) {
        if (timeBuckets.isEmpty()) return
        val originPublishStamp = runtimeStateStore.publishStampForBuckets(timeBuckets)
        val config = _uiConfig.value
        if (!config.viewConfig.mosaicEnabled) return
        if (!config.viewConfig.cacheMosaicResults) {
            if (shouldComputeRuntimeTimelineMosaic(config.viewConfig.cacheMosaicResults, source)) {
                computeRuntimeTimelineMosaicForBuckets(
                    timeBuckets = timeBuckets,
                    expectedWorkToken = expectedWorkToken,
                    expectedConfig = expectedConfig,
                    sessionStamp = sessionStamp
                )
            } else {
                log.d { "Timeline persisted Mosaic sync-source read skipped while cache results are off buckets=<redacted>" }
            }
            return
        }
        val columnCount = config.mosaicColumnCount
        val families = config.viewConfig.mosaicFamilies
        val geometryRequest = timelineMosaicGeometryRequest(config, columnCount)
        log.d {
            "Timeline persisted Mosaic read started buckets=<redacted> group=<redacted> " +
                    "columns=<redacted> families=<redacted> geometryWidth=<redacted>"
        }
        val result = getTimelineMosaicCacheStatusUseCase(
            timeBuckets = timeBuckets,
            groupSize = config.groupSize,
            columnCount = columnCount,
            families = families,
            geometryRequest = geometryRequest,
            includeDisplayCache = config.viewConfig.cacheMosaicResults
        )
        result.onFailure { e ->
            if (e is CancellationException) throw e
            log.e { "Failed to load persisted Timeline Mosaic assignments" }
        }.onSuccess { status ->
            if (!isActiveTimelineMosaicWorker(expectedWorkToken)) {
                log.d { "Timeline persisted Mosaic read ignored due to inactive worker token=<redacted>" }
                return@onSuccess
            }
            if (expectedConfig != null && !sameMosaicReadConfig(expectedConfig, _uiConfig.value)) {
                log.d { "Timeline persisted Mosaic read ignored due to stale config" }
                return@onSuccess
            }
            if (!runtimeStateStore.isCurrent(originPublishStamp)) {
                log.d { "Timeline persisted Mosaic read ignored due to stale runtime generation" }
                return@onSuccess
            }
            val revisions = _bucketData.value.assetRevisions
            val publishableAssignments = status.assignments
            val geometryUpdates = status.geometrySummaries.associate { geometry ->
                mosaicCacheKey(
                    timeBucket = geometry.timeBucket,
                    sectionKey = geometry.sectionKey,
                    columnCount = columnCount,
                    assetRevision = revisions[geometry.timeBucket] ?: 0,
                    families = families
                ) to TimelineMosaicSectionGeometry(
                    placeholderHeight = geometry.placeholderHeight,
                    ranges = geometry.ranges
                )
            }
            val displayRecordsBySection =
                status.displaySections.associateBy { it.timeBucket to it.sectionKey }
            val cachedUpdates = publishableAssignments.associate { assignment ->
                mosaicCacheKey(
                    timeBucket = assignment.timeBucket,
                    sectionKey = assignment.sectionKey,
                    columnCount = columnCount,
                    assetRevision = revisions[assignment.timeBucket] ?: 0,
                    families = families
                ) to RuntimeMosaicState.Ready(
                    assignments = assignment.assignments,
                    displayRecords = displayRecordsBySection[assignment.timeBucket to assignment.sectionKey]
                        ?.displayRecords
                        .orEmpty()
                )
            }
            val repairRequiredKeys = mosaicPublication.repairRequired.value.filter { it in cachedUpdates.keys }.toSet()
            val updates = cachedUpdates - repairRequiredKeys
            val missingBucketIds = status.missingBucketIds + repairRequiredKeys.map { it.timeBucket }
            val missingSectionKeysByBucket = missingBucketIds.associateWith { bucket ->
                status.missingSectionKeysByBucket[bucket].orEmpty() +
                        repairRequiredKeys.filter { it.timeBucket == bucket }.map { it.sectionKey }
            }
            if (missingBucketIds.isNotEmpty()) {
                if (source == TimelineMosaicWorkSource.RenderDemand) {
                    log.d {
                        "Timeline persisted Mosaic cache miss using runtime compute buckets=<redacted>"
                    }
                    computeRuntimeTimelineMosaicForBuckets(
                        timeBuckets = missingBucketIds,
                        expectedWorkToken = expectedWorkToken,
                        expectedConfig = expectedConfig ?: config,
                        requestedSectionKeysByBucket = missingSectionKeysByBucket,
                        seedStateUpdates = updates,
                        seedGeometryUpdates = geometryUpdates,
                        originPublishStamp = originPublishStamp,
                        sessionStamp = sessionStamp
                    )
                } else {
                    publishMosaicUpdates(
                        sessionStamp = sessionStamp,
                        stateUpdates = updates,
                        geometryUpdates = geometryUpdates,
                        stamp = originPublishStamp,
                        originConfig = activeMosaicConfigFor(config),
                        originGeometryRequest = geometryRequest,
                        originAssetRevisions = revisions.filterKeys { it in timeBuckets }
                    )
                    log.d {
                        "Timeline persisted Mosaic cache miss left for render demand buckets=<redacted>"
                    }
                }
            } else {
                publishMosaicUpdates(
                    sessionStamp = sessionStamp,
                    stateUpdates = updates,
                    geometryUpdates = geometryUpdates,
                    stamp = originPublishStamp,
                    originConfig = activeMosaicConfigFor(config),
                    originGeometryRequest = geometryRequest,
                    originAssetRevisions = revisions.filterKeys { it in timeBuckets }
                )
            }
            log.d {
                "Timeline persisted Mosaic read completed requested=<redacted> " +
                        "assignments=<redacted> geometry=<redacted> " +
                        "display=<redacted> " +
                        "assignmentGeometryReady=<redacted> " +
                        "displayReady=<redacted> " +
                        "complete=<redacted> missing=<redacted>"
            }
        }
    }

    private fun sameMosaicReadConfig(
        expected: UiConfig,
        actual: UiConfig
    ): Boolean =
        expected.groupSize == actual.groupSize &&
                timelineMosaicLayoutWidth(expected) == timelineMosaicLayoutWidth(actual) &&
                expected.rowHeightBounds.max == actual.rowHeightBounds.max &&
                expected.mosaicColumnCount == actual.mosaicColumnCount &&
                expected.viewConfig.mosaicEnabled == actual.viewConfig.mosaicEnabled &&
                expected.viewConfig.cacheMosaicResults == actual.viewConfig.cacheMosaicResults &&
                expected.viewConfig.mosaicFamilies.normalizedMosaicFamilies() ==
                actual.viewConfig.mosaicFamilies.normalizedMosaicFamilies()

    private suspend fun markTimelineMosaicFailedForBuckets(failure: TimelineMosaicFailurePublish) {
        if (failure.timeBuckets.isEmpty()) return
        val updates = mutableMapOf<MosaicCacheKey, RuntimeMosaicState>()
        for (timeBucket in failure.timeBuckets) {
            val assetRevision = failure.assetRevisions[timeBucket] ?: 0
            if (failure.groupSize == TimelineGroupSize.DAY) {
                val assets = assetsForRender(timeBucket) ?: runSuspendCatching {
                    getBucketAssetsUseCase(timeBucket)
                }.getOrNull() ?: continue
                dayGroupsForBucket(timeBucket, assetRevision, assets).forEach { dayGroup ->
                    updates[mosaicCacheKey(
                        timeBucket = timeBucket,
                        sectionKey = dayGroup.sectionKey,
                        columnCount = failure.columnCount,
                        assetRevision = assetRevision,
                        families = failure.families
                    )] = RuntimeMosaicState.Failed
                }
            } else {
                updates[mosaicCacheKey(
                    timeBucket = timeBucket,
                    sectionKey = monthMosaicSectionKey(timeBucket),
                    columnCount = failure.columnCount,
                    assetRevision = assetRevision,
                    families = failure.families
                )] = RuntimeMosaicState.Failed
            }
        }
        if (updates.isNotEmpty()) {
            runTimelineMosaicSessionSink(
                sessionOperationRunner = sessionOperationRunner,
                sessionStamp = failure.sessionStamp
            ) {
                mutateTimelineRuntime {
                    val currentConfig = _uiConfig.value
                    if (currentConfig.groupSize != failure.groupSize ||
                        currentConfig.mosaicColumnCount != failure.columnCount ||
                        currentConfig.viewConfig.mosaicFamilies != failure.families ||
                        currentConfig.viewConfig.mosaicEnabled != failure.mosaicEnabled ||
                        currentConfig.viewConfig.cacheMosaicResults != failure.cacheMosaicResults ||
                        timelineMosaicGeometryRequest(currentConfig, failure.columnCount) != failure.geometryRequest
                    ) {
                        return@mutateTimelineRuntime
                    }
                    if (!runtimeStateStore.isCurrent(failure.stamp)) return@mutateTimelineRuntime
                    if (!_bucketData.value.matchesAssetRevisions(failure.timeBuckets, failure.assetRevisions)) {
                        return@mutateTimelineRuntime
                    }
                    _mosaicStates.update { states ->
                        timelineMergeMosaicStateUpdatesPreservingReady(states, updates)
                    }
                    progressiveMosaicBuffer.clearKeys(updates.keys)
                }
            }
        }
    }

    private fun timelineMosaicLayoutSpec(config: UiConfig): MosaicLayoutSpec? =
        if (config.viewConfig.mosaicEnabled) {
            mosaicLayoutSpecForColumnCount(
                timelineMosaicLayoutWidth(config),
                config.mosaicColumnCount
            )
        } else {
            mosaicLayoutSpecFor(config.availableWidth, config.targetRowHeight)
        }

    private fun timelineMosaicGeometryRequest(
        config: UiConfig,
        columnCount: Int = config.mosaicColumnCount
    ): TimelineMosaicGeometryRequest? =
        timelineMosaicGeometryRequest(
            availableWidth = config.availableWidth,
            maxRowHeight = config.rowHeightBounds.max,
            columnCount = columnCount
        )

    // Cached Mosaic geometry is keyed on a quantized width, so generation and replay must lay out at it.
    private fun timelineMosaicLayoutWidth(config: UiConfig): Float =
        if (config.viewConfig.mosaicEnabled && config.viewConfig.cacheMosaicResults) {
            timelineMosaicCacheWidth(config.availableWidth)
        } else {
            config.availableWidth
        }

    private fun timelineMosaicGeometryRequest(
        availableWidth: Float,
        maxRowHeight: Float,
        columnCount: Int
    ): TimelineMosaicGeometryRequest? {
        val cacheWidth = timelineMosaicCacheWidth(availableWidth)
        return if (cacheWidth > 0f) {
            TimelineMosaicGeometryRequest(
                availableWidth = cacheWidth,
                maxRowHeight = maxRowHeight,
                spacing = GRID_SPACING_DP
            ).takeIf { mosaicLayoutSpecForColumnCount(cacheWidth, columnCount) != null }
        } else {
            null
        }
    }

    private fun mosaicCacheKey(
        timeBucket: String,
        sectionKey: String,
        columnCount: Int,
        assetRevision: Int,
        families: Set<MosaicTemplateFamily>
    ): MosaicCacheKey =
        MosaicCacheKey(
            timeBucket = timeBucket,
            sectionKey = sectionKey,
            columnCount = columnCount,
            assetRevision = assetRevision,
            familiesKey = mosaicFamiliesKey(families)
        )

    private suspend fun getCachedOrLoadBucketAssets(
        timeBucket: String,
        expectedGeneration: TimelineRuntimeBucketGenerationStamp
    ): List<Asset>? =
        getOrLoadBucketAssetsCache(
            timeBucket = timeBucket,
            expectedGeneration = expectedGeneration
        )

    private fun shouldUseMosaicLayout(
        layoutSpec: MosaicLayoutSpec?,
        viewConfig: ViewConfig
    ): Boolean =
        viewConfig.mosaicEnabled && layoutSpec != null

    private fun dayGroupsForBucket(
        timeBucket: String,
        assetRevision: Int,
        assets: List<Asset>
    ): List<DayGroup> {
        val key = DayGroupsCacheKey(
            timeBucket, assetRevision, timelineMosaicGroupingZoneId(TimelineGroupSize.DAY)
        )
        return runtimeStateStore.dayGroupsFor(key) {
            computeDayGroups(timeBucket, assets)
        }
    }

    private fun computeDayGroups(timeBucket: String, assets: List<Asset>): List<DayGroup> {
        val sections = timelineDaySections(timeBucket = timeBucket, assets = assets)
        val unparseable = sections.firstOrNull { it.date == null }?.assets?.size ?: 0
        if (unparseable > 0) {
            log.w { "<redacted> assets have unparseable createdAt dates" }
        }
        return sections.map { section ->
            DayGroup(
                sectionKey = section.sectionKey,
                label = timelineDayDisplayLabel(section.date),
                assets = section.assets
            )
        }
    }

    companion object {
        private const val PREFETCH_BUCKET_RADIUS = 2
        private const val CACHED_BUCKET_MATERIALIZATION_CHUNK_SIZE = 2
        private const val PROGRESSIVE_MOSAIC_FLUSH_DELAY_MS = 250L
        private const val TIMELINE_IDLE_NEIGHBOR_WARMUP_DELAY_MS = 250L
        private const val TIMELINE_CACHE_OFF_WARMUP_SCREENS = 4f
        private const val TIMELINE_CACHE_OFF_WARMUP_MAX_BUCKETS_PER_DIRECTION = 6
        private const val TIMELINE_REBUILD_LOG_THRESHOLD_MS = 16L
    }
}
