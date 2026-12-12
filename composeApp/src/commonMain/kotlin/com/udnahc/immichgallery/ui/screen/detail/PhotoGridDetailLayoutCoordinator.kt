package com.udnahc.immichgallery.ui.screen.detail

import com.udnahc.immichgallery.runSuspendCatching
import com.udnahc.immichgallery.domain.action.auth.DirectSessionOperationRunner
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.DetailMosaicAggregateGeometryEntry
import com.udnahc.immichgallery.domain.model.DetailMosaicArtifacts
import com.udnahc.immichgallery.domain.model.DetailMosaicArtifactsUpsert
import com.udnahc.immichgallery.domain.model.DetailMosaicAssignmentEntry
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheEntry
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheLookup
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheOwnerType
import com.udnahc.immichgallery.domain.model.DetailMosaicSectionGeometryEntry
import com.udnahc.immichgallery.domain.model.GRID_SPACING_DP
import com.udnahc.immichgallery.domain.model.GroupSize
import com.udnahc.immichgallery.domain.model.HeaderItem
import com.udnahc.immichgallery.domain.model.MosaicAssignmentCheckpoint
import com.udnahc.immichgallery.domain.model.MosaicDisplayBandRecord
import com.udnahc.immichgallery.domain.model.MosaicKeyScope
import com.udnahc.immichgallery.domain.model.MosaicOwnerKey
import com.udnahc.immichgallery.domain.model.MosaicOwnerScope
import com.udnahc.immichgallery.domain.model.MosaicRenderEngine
import com.udnahc.immichgallery.domain.model.MosaicSectionComputer
import com.udnahc.immichgallery.domain.model.MosaicSectionRequest
import com.udnahc.immichgallery.domain.model.MosaicSectionResult
import com.udnahc.immichgallery.domain.model.PhotoGridDisplayItem
import com.udnahc.immichgallery.domain.model.ProgressChunk
import com.udnahc.immichgallery.domain.model.RowHeightBounds
import com.udnahc.immichgallery.domain.model.RowHeightScope
import com.udnahc.immichgallery.domain.model.SectionGeometry
import com.udnahc.immichgallery.domain.model.SectionReady
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.model.buildPhotoGridPlaceholderItems
import com.udnahc.immichgallery.domain.model.buildPhotoGridPlaceholderItemsForGeometryRanges
import com.udnahc.immichgallery.domain.model.buildPhotoGridPlaceholderItemsForHeight
import com.udnahc.immichgallery.domain.model.defaultTargetRowHeightForWidth
import com.udnahc.immichgallery.domain.model.estimatePhotoGridDisplayItemsHeight
import com.udnahc.immichgallery.domain.model.groupAssets
import com.udnahc.immichgallery.domain.model.mosaicDisplayCacheDimensionKey
import com.udnahc.immichgallery.domain.model.mosaicDisplayCacheFamiliesKey
import com.udnahc.immichgallery.domain.model.mosaicDisplayCacheWidthKey
import com.udnahc.immichgallery.domain.model.mosaicLayoutSpecForColumnCount
import com.udnahc.immichgallery.domain.model.packIntoRows
import com.udnahc.immichgallery.domain.model.resolvedRealDisplayBandsOrEmpty
import com.udnahc.immichgallery.domain.model.rowHeightBoundsForViewport
import com.udnahc.immichgallery.domain.model.toRealMosaicDisplayItems
import com.udnahc.immichgallery.ui.util.MosaicConfigPreparationCoordinator
import com.udnahc.immichgallery.ui.util.MosaicWorkCancelledException
import com.udnahc.immichgallery.ui.util.MosaicWorkPriority
import com.udnahc.immichgallery.ui.util.MosaicWorkScheduler
import com.udnahc.immichgallery.ui.util.PhotoGridLayoutRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.lighthousegames.logging.logging
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

data class PhotoGridDetailLayoutSnapshot(
    val assets: List<Asset>,
    val availableWidth: Float,
    val targetRowHeight: Float,
    val rowHeightBounds: RowHeightBounds,
    val groupSize: GroupSize,
    val viewConfig: ViewConfig,
    val displayItems: List<PhotoGridDisplayItem>
)

class PhotoGridDetailLayoutCoordinator<S>(
    private val scope: CoroutineScope,
    private var hasSavedTargetRowHeight: Boolean,
    private var savedTargetRowHeight: Float,
    private val targetRowHeightScope: RowHeightScope,
    private val ownerKey: String,
    private val logTag: String,
    private val mosaicConfigPreparationCoordinator: MosaicConfigPreparationCoordinator,
    private val mosaicWorkScheduler: MosaicWorkScheduler,
    private val getState: () -> S,
    private val updateState: ((S) -> S) -> Unit,
    private val snapshotOf: (S) -> PhotoGridDetailLayoutSnapshot,
    private val withAvailableWidth: (S, Float, Float) -> S,
    private val withViewportHeight: (S, Float, RowHeightBounds) -> S,
    private val withTargetRowHeight: (S, Float) -> S,
    private val withGroupSize: (S, GroupSize) -> S,
    private val withViewConfig: (S, ViewConfig) -> S,
    private val withDisplayItems: (S, List<PhotoGridDisplayItem>) -> S,
    private val persistTargetRowHeight: suspend (RowHeightScope, Float) -> Unit,
    private val persistViewConfig: suspend (ViewConfig) -> Unit,
    private val cacheOwnerType: DetailMosaicCacheOwnerType? = null,
    private val cacheOwnerId: String = "",
    private val isPersistentCacheComplete: () -> Boolean = { true },
    private val readPersistentCache: suspend (DetailMosaicCacheLookup) -> List<DetailMosaicCacheEntry> = { emptyList() },
    private val upsertPersistentCache: suspend (DetailMosaicCacheEntry) -> Unit = {},
    private val readPersistentArtifacts: suspend (DetailMosaicCacheLookup, Int, String) -> DetailMosaicArtifacts = { lookup, _, _ ->
        DetailMosaicArtifacts(displayCache = readPersistentCache(lookup))
    },
    private val upsertPersistentArtifacts: suspend (DetailMosaicArtifactsUpsert) -> Unit = { artifacts ->
        artifacts.displayCache.forEach { upsertPersistentCache(it) }
    },
    private val mosaicEngine: MosaicSectionComputer = MosaicRenderEngine(),
    private val layoutRunner: PhotoGridLayoutRunner = PhotoGridLayoutRunner(scope),
    private val rowHeightPersistenceRunner: PhotoGridLayoutRunner = PhotoGridLayoutRunner(scope),
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val sessionOperationRunner: SessionOperationRunner = DirectSessionOperationRunner,
    private val mosaicRuntimeStateMutex: Mutex = Mutex(),
    private val timeSource: TimeSource = TimeSource.Monotonic
) {
    private val ownerSessionEpoch = sessionOperationRunner.ownerEpochSnapshot()
    private val log = logging(logTag)
    private var availableViewportHeight = 0f
    private var mosaicLayoutGeneration = 0L
    private var assetRevision = 0
    private var pendingSyncedContentRevision = false
    private var renderedGroupFingerprints: List<DetailGroupFingerprint>? = null
    private var displayCache: CachedDisplayItems? = null
    private val groupDisplayCache =
        mutableMapOf<DetailGroupDisplayCacheKey, List<PhotoGridDisplayItem>>()
    private val groupDisplayBandCache =
        mutableMapOf<DetailGroupDisplayCacheKey, List<MosaicDisplayBandRecord>>()
    private val groupSectionGeometryCache =
        mutableMapOf<DetailGroupDisplayCacheKey, DetailResolvedSectionGeometry>()
    private var visibleBucketIndexes: List<Int> = listOf(0)
    private var visibilityRevision = 0L
    private var isScrollInProgress = false
    private val deferredMosaicGroupItems = mutableMapOf<Int, DetailMosaicGroupUpdate>()
    private val foregroundActive = MutableStateFlow(false)
    private var deferredMosaicFlushJob: Job? = null
    private var resumeMosaicJob: Job? = null
    private var resumeRequestedAgain = false
    private var sleepingUntil: TimeMark? = null
    private val persistentCacheRenderer = CachedPhotoGridMosaicRenderer()
    private val runtimeRenderer = RuntimePhotoGridMosaicRenderer()
    private val runtimeGroupStates =
        mutableMapOf<DetailGroupDisplayCacheKey, DetailRuntimeMosaicGroupState>()

    init {
        mosaicConfigPreparationCoordinator.register(ownerKey) {
            cancelObsoleteMosaicWorkForConfigPrepare()
        }
    }

    fun activateForegroundMosaic() {
        foregroundActive.value = true
        scope.launch(backgroundDispatcher) {
            mosaicRuntimeStateMutex.withLock {
                if (!foregroundActive.value) return@withLock
                mosaicWorkScheduler.setActiveForegroundOwner(ownerKey)
                val snapshot = snapshotOf(getState())
                if (snapshot.availableWidth > 0f && snapshot.assets.isNotEmpty()) {
                    scheduleDisplayItems()
                    // Full layouts preserve failed groups; rearm their cancelled
                    // backoff against the generation installed above.
                    val runnableIndexes = visibleBucketWindow()
                    for (entry in runtimeGroupStates.entries) {
                        val state = entry.value
                        if (entry.key.bucketIndex in runnableIndexes && state is DetailRuntimeMosaicGroupState.RetryableFailure) {
                            entry.setValue(state.copy(
                                retryAt = timeSource.markNow() + detailRetryDelayMs(state.attempts).milliseconds
                            ))
                        }
                    }
                    nextVisibleRetryDelayLocked()?.let { scheduleIncompleteMosaicResumeLocked(it) }
                }
            }
        }
    }

    fun deactivateForegroundMosaic() {
        // Close admission before cancellation can request another retry.
        foregroundActive.value = false
        scope.launch(backgroundDispatcher) {
            mosaicRuntimeStateMutex.withLock {
                if (foregroundActive.value) return@withLock
                resumeRequestedAgain = false
                layoutRunner.cancel()
                resumeMosaicJob?.cancel()
                deferredMosaicFlushJob?.cancel()
                deferredMosaicFlushJob = null
                mosaicWorkScheduler.clearActiveForegroundOwner(ownerKey)
                mosaicWorkScheduler.cancelOwner(ownerKey)
            }
        }
    }

    fun onCleared() {
        foregroundActive.value = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            mosaicRuntimeStateMutex.withLock { resumeMosaicJob?.cancel() }
        }
        mosaicConfigPreparationCoordinator.unregister(ownerKey)
        mosaicWorkScheduler.clearActiveForegroundOwnerAsync(ownerKey)
        mosaicWorkScheduler.cancelOwnerAsync(ownerKey)
    }

    fun setAvailableWidth(widthDp: Float) {
        enqueueLayoutInvalidation {
            val current = snapshotOf(getState())
            if (widthDp == current.availableWidth) {
                false
            } else {
                clearLayoutCachesLocked()
                updateState { state ->
                    val snapshot = snapshotOf(state)
                    withAvailableWidth(
                        state,
                        widthDp,
                        targetRowHeightForConfig(widthDp, snapshot.rowHeightBounds)
                    )
                }
                true
            }
        }
    }

    fun setAvailableViewportHeight(heightDp: Float) {
        enqueueLayoutInvalidation {
            if (heightDp == availableViewportHeight) {
                false
            } else {
                clearLayoutCachesLocked()
                availableViewportHeight = heightDp
                val bounds = rowHeightBoundsForViewport(heightDp)
                updateState { state ->
                    val snapshot = snapshotOf(state)
                    withViewportHeight(
                        state,
                        targetRowHeightForConfig(snapshot.availableWidth, bounds),
                        bounds
                    )
                }
                true
            }
        }
    }

    fun setTargetRowHeight(height: Float) {
        if (snapshotOf(getState()).viewConfig.mosaicEnabled) return
        enqueueLayoutInvalidation(debounce = true) {
            val snapshot = snapshotOf(getState())
            if (snapshot.viewConfig.mosaicEnabled) return@enqueueLayoutInvalidation false
            val clamped = snapshot.rowHeightBounds.clamp(height)
            if (clamped == snapshot.targetRowHeight) {
                false
            } else {
                clearLayoutCachesLocked()
                hasSavedTargetRowHeight = true
                savedTargetRowHeight = clamped
                rowHeightPersistenceRunner.launch(debounce = true) {
                    persistTargetRowHeight(targetRowHeightScope, clamped)
                }
                updateState { state -> withTargetRowHeight(state, clamped) }
                true
            }
        }
    }

    fun setGroupSize(size: GroupSize) {
        enqueueLayoutInvalidation {
            val snapshot = snapshotOf(getState())
            if (size == snapshot.groupSize) {
                false
            } else {
                clearLayoutCachesLocked()
                updateState { state -> withGroupSize(state, size) }
                val nextSnapshot = snapshotOf(getState())
                if (!pendingSyncedContentRevision && nextSnapshot.assets.isNotEmpty()) {
                    renderedGroupFingerprints = nextSnapshot.assets.detailGroupFingerprints(
                        size, usesAlbumSourceOrder(nextSnapshot)
                    )
                }
                true
            }
        }
    }

    suspend fun setViewConfig(config: ViewConfig) {
        applyLayoutInvalidation {
            val normalized = config.normalized
            if (normalized == snapshotOf(getState()).viewConfig) {
                false
            } else {
                persistViewConfig(normalized)
                updateViewConfigLocked(normalized)
                true
            }
        }
    }

    suspend fun prepareMosaicViewConfig(
        config: ViewConfig,
        completeAssetsOverride: List<Asset>? = null
    ): Result<Unit> =
        sessionOperationRunner.runForOwner(ownerSessionEpoch) {
            prepareMosaicViewConfigForSession(config, completeAssetsOverride)
        }

    private suspend fun prepareMosaicViewConfigForSession(
        config: ViewConfig,
        completeAssetsOverride: List<Asset>?
    ): Result<Unit> = withContext(backgroundDispatcher) {
        val normalized = config.normalized
        if (!normalized.cacheMosaicResults || !normalized.mosaicEnabled) return@withContext Result.success(Unit)
        val current = snapshotOf(getState())
        val snapshot = current.copy(assets = completeAssetsOverride ?: current.assets, viewConfig = normalized)
        if (snapshot.assets.isEmpty()) return@withContext Result.success(Unit)
        mosaicConfigPreparationCoordinator.cancelObsoleteWork()
        val complete = completeAssetsOverride != null || isPersistentCacheComplete()
        if (!complete) {
            return@withContext Result.failure(IllegalStateException("Detail Mosaic cache requires a complete owner snapshot"))
        }
        val layoutSpec =
            mosaicLayoutSpecForColumnCount(snapshot.availableWidth, normalized.mosaicColumnCount)
                ?: return@withContext Result.failure(IllegalStateException("Detail Mosaic metrics are not ready"))
        val lookup =
            persistentCacheLookup(snapshot, layoutSpec.cellHeight, complete)
                ?: return@withContext Result.failure(IllegalStateException("Detail Mosaic cache is unavailable"))
        val generation = mosaicRuntimeStateMutex.withLock { mosaicLayoutGeneration }
        runSuspendCatching {
            val groups = groupAssets(snapshot.assets, snapshot.groupSize)
            val ownerFingerprint = snapshot.assets.detailPersistentFingerprint()
            val existingArtifacts = readPersistentArtifacts(lookup, DETAIL_MOSAIC_GEOMETRY_VERSION, ownerFingerprint)
                .strictReadyDisplayCache(ownerFingerprint, lookup.columnCount)
            val groupItemsByIndex = mutableMapOf<Int, List<PhotoGridDisplayItem>>()
            groups.forEachIndexed { index, assetGroup ->
                val group = IndexedAssetGroup(
                    index = index,
                    label = assetGroup.label,
                    assets = assetGroup.assets,
                    displayLabel = assetGroup.displayLabel
                )
                val fingerprint = group.assets.detailPersistentFingerprint()
                val cachedItems = persistentCacheRenderer.cachedGroupItems(
                    group = group,
                    assetFingerprint = fingerprint,
                    cachedEntries = existingArtifacts
                )
                if (cachedItems != null) {
                    groupItemsByIndex[group.index] = cachedItems
                    return@forEachIndexed
                }
                val ready = withContext(backgroundDispatcher) {
                    val request = mosaicSectionRequest(
                        snapshot = snapshot,
                        group = group,
                        assetFingerprint = fingerprint,
                        layoutSpec = layoutSpec,
                        generation = generation
                    )
                    when (val result = mosaicEngine.computeSection(request)) {
                        is MosaicSectionResult.Ready -> result.value
                        is MosaicSectionResult.Failed -> throw result.value.cause
                    }
                }
                val groupItems = groupHeaderItems(group) + ready.displayItems
                groupItemsByIndex[group.index] = groupItems
                upsertPersistentArtifacts(
                    groupArtifactsUpsert(
                        group = group,
                        groupItems = groupItems,
                        assetFingerprint = fingerprint,
                        lookup = lookup,
                        ready = ready
                    )
                )
            }
            if (groupItemsByIndex.size == groups.size) {
                val orderedItems =
                    groupItemsByIndex.entries.sortedBy { it.key }.flatMap { it.value }
                upsertPersistentArtifacts(
                    DetailMosaicArtifactsUpsert(
                        aggregateGeometry = aggregateGeometryEntry(
                            snapshot = snapshot,
                            lookup = lookup,
                            ownerFingerprint = ownerFingerprint,
                            items = orderedItems
                        )
                    )
                )
            }
        }
    }

    fun onViewConfigObserved(config: ViewConfig) {
        enqueueLayoutInvalidation {
            val normalized = config.normalized
            if (normalized == snapshotOf(getState()).viewConfig) {
                false
            } else {
                updateViewConfigLocked(normalized)
                true
            }
        }
    }

    fun setVisibleBucketIndexes(indexes: List<Int>) {
        val next = indexes.distinct().ifEmpty { listOf(0) }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val revision = mosaicRuntimeStateMutex.withLock {
                if (next == visibleBucketIndexes) return@launch
                visibleBucketIndexes = next
                ++visibilityRevision
            }
            if (!snapshotOf(getState()).viewConfig.mosaicEnabled) return@launch
            withContext(backgroundDispatcher) {
                sessionOperationRunner.runForOwner(ownerSessionEpoch) {
                    mosaicWorkScheduler.reprioritizePending(
                        ownerKey = ownerKey,
                        visibleRequestKeys = next.map(::mosaicGroupRequestKey).toSet(),
                        visibilityRevision = revision
                    )
                    if (mosaicRuntimeStateMutex.withLock { revision == visibilityRevision }) {
                        flushDeferredMosaicGroups(visibleWindowOnly = true)
                        recoverVisiblePlaceholderMosaicWork()
                        scheduleIncompleteMosaicResume()
                    }
                }
            }
        }
    }

    fun setScrollInProgress(inProgress: Boolean) {
        scope.launch(backgroundDispatcher, start = CoroutineStart.UNDISPATCHED) {
            mosaicRuntimeStateMutex.withLock {
                if (inProgress == isScrollInProgress) return@withLock
                isScrollInProgress = inProgress
                if (inProgress) {
                    deferredMosaicFlushJob?.cancel()
                    deferredMosaicFlushJob = null
                } else {
                    scheduleDeferredMosaicFlushLocked()
                    scheduleIncompleteMosaicResumeLocked()
                }
            }
        }
    }

    fun handleAssetEmission(assets: List<Asset>, previous: List<Asset> = emptyList()) {
        // Edits can update cached geometry without a page sync. Membership
        // changes still go through the sync and initial-load paths.
        val geometryChanged = previous.size == assets.size && assets.indices.all { previous[it].id == assets[it].id } &&
            assets.indices.any { previous[it].aspectRatio != assets[it].aspectRatio || previous[it].isEdited != assets[it].isEdited }
        enqueueLayoutInvalidation {
            val snapshot = snapshotOf(getState())
            val fingerprint = assets.detailGroupFingerprints(snapshot.groupSize, usesAlbumSourceOrder(snapshot))
            when {
                renderedGroupFingerprints == null && assets.isNotEmpty() -> {
                    bumpAssetRevisionLocked(fingerprint)
                    true
                }

                (geometryChanged || pendingSyncedContentRevision) && fingerprint != renderedGroupFingerprints -> {
                    bumpAssetRevisionLocked(fingerprint)
                    true
                }

                else -> false
            }
        }
    }

    fun handleSyncedContentChange(changed: Boolean) {
        if (!changed) return
        enqueueLayoutInvalidation {
            val snapshot = snapshotOf(getState())
            val fingerprint = snapshot.assets.detailGroupFingerprints(snapshot.groupSize, usesAlbumSourceOrder(snapshot))
            if (fingerprint != renderedGroupFingerprints &&
                (fingerprint.isNotEmpty() || renderedGroupFingerprints != null)
            ) {
                bumpAssetRevisionLocked(fingerprint)
                true
            } else {
                pendingSyncedContentRevision = true
                false
            }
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

    private fun scheduleDisplayItems(debounce: Boolean = false) {
        val mosaicGeneration = ++mosaicLayoutGeneration
        val revision = assetRevision
        layoutRunner.launch(debounce = debounce) layout@{ generation ->
            // Already-admitted setters must finish before a layout enters the
            // session gate or reads persistent artifacts. Each newer setter can
            // then cancel this candidate without starting obsolete work.
            val isCurrent = mosaicRuntimeStateMutex.withLock {
                layoutRunner.isCurrent(generation) &&
                    mosaicGeneration == mosaicLayoutGeneration && revision == assetRevision
            }
            if (!isCurrent) return@layout
            sessionOperationRunner.runForOwner(ownerSessionEpoch) layoutOperation@{
                val snapshot = snapshotOf(getState())
                val layoutSpec = if (snapshot.viewConfig.mosaicEnabled) {
                    mosaicLayoutSpecForSnapshot(snapshot)
                } else {
                    null
                }
                val cacheKey = snapshot.displayCacheKey(revision)
                mosaicRuntimeStateMutex.withLock {
                    if (!isCurrentMosaicRun(generation, mosaicGeneration, revision)) return@layoutOperation
                    if (snapshot.viewConfig.mosaicEnabled && (layoutSpec == null || snapshot.assets.isEmpty())) {
                        updateState { state -> withDisplayItems(state, emptyList()) }
                        return@layoutOperation
                    }
                    displayCache?.takeIf { it.key == cacheKey }?.let { cached ->
                        updateState { state -> withDisplayItems(state, cached.items) }
                        return@layoutOperation
                    }
                }
                if (layoutSpec != null) {
                    buildMosaicDisplayItems(snapshot, layoutSpec, generation, mosaicGeneration, revision, cacheKey)
                } else {
                    val items = buildDisplayItems(snapshot)
                    mosaicRuntimeStateMutex.withLock {
                        if (!isCurrentMosaicRun(generation, mosaicGeneration, revision)) return@layoutOperation
                        displayCache = CachedDisplayItems(cacheKey, items)
                        updateState { state -> withDisplayItems(state, items) }
                    }
                }
            }
        }
    }

    private suspend fun buildMosaicDisplayItems(
        snapshot: PhotoGridDetailLayoutSnapshot,
        layoutSpec: com.udnahc.immichgallery.domain.model.MosaicLayoutSpec,
        runnerGeneration: Long,
        mosaicGeneration: Long,
        revision: Int,
        cacheKey: DetailDisplayCacheKey
    ) {
        val persistentCacheLookup = persistentCacheLookup(snapshot, layoutSpec.cellHeight)
        val ownerFingerprint = snapshot.assets.detailPersistentFingerprint()
        val persistentArtifacts = if (persistentCacheLookup != null) {
            runSuspendCatching {
                readPersistentArtifacts(
                    persistentCacheLookup,
                    DETAIL_MOSAIC_GEOMETRY_VERSION,
                    ownerFingerprint
                )
            }
                .onFailure { e -> log.e { "Failed to read Mosaic cache for <redacted> owner=<redacted>" } }
                .getOrDefault(DetailMosaicArtifacts())
        } else {
            DetailMosaicArtifacts()
        }
        val persistentCacheByGroup = persistentArtifacts.strictReadyDisplayCache(
            ownerFingerprint,
            persistentCacheLookup?.columnCount ?: 0
        )
        val persistentGeometryByGroup = persistentArtifacts.strictSectionGeometry(
            ownerFingerprint,
            persistentCacheLookup?.columnCount ?: 0
        )
        val keyedGroups = keyedGroupsForSnapshot(snapshot, layoutSpec)
        val currentKeys = keyedGroups.map { it.cacheKey }.toSet()
        mosaicRuntimeStateMutex.withLock {
            if (!isCurrentMosaicRun(runnerGeneration, mosaicGeneration, revision)) return
            val runnableIndexes = visibleBucketWindow()
            removeRuntimeGroupStatesLocked { it !in currentKeys }
            groupDisplayCache.keys.removeAll { it !in currentKeys }
            groupDisplayBandCache.keys.removeAll { it !in currentKeys }
            groupSectionGeometryCache.keys.removeAll { it !in currentKeys }
            val initialItems = keyedGroups.flatMap { keyed ->
                val persistentGroupKey = DetailPersistentGroupKey(
                    keyed.group.index,
                    keyed.group.label,
                    keyed.assetFingerprint
                )
                val sectionGeometry = groupSectionGeometryCache[keyed.cacheKey]
                    ?: persistentGeometryByGroup[persistentGroupKey]?.also {
                        groupSectionGeometryCache[keyed.cacheKey] = it.toResolvedSectionGeometry()
                    }?.toResolvedSectionGeometry()
                groupDisplayCache[keyed.cacheKey]
                    ?: resolvedBandItemsForGroup(keyed.group, groupDisplayBandCache[keyed.cacheKey])
                        ?.also { items -> groupDisplayCache[keyed.cacheKey] = items }
                    ?: persistentCacheRenderer.cachedGroup(
                        group = keyed.group,
                        assetFingerprint = keyed.assetFingerprint,
                        cachedEntries = persistentCacheByGroup
                    )?.also { cached ->
                        groupDisplayCache[keyed.cacheKey] = cached.items
                        if (cached.resolvedBands.isNotEmpty()) {
                            groupDisplayBandCache[keyed.cacheKey] = cached.resolvedBands
                        }
                    }?.items
                    ?: runtimeItemsForGroup(snapshot, layoutSpec, keyed, sectionGeometry)
                    ?: placeholderItemsForGroup(
                        group = keyed.group,
                        availableWidth = snapshot.availableWidth,
                        targetRowHeight = layoutSpec.cellHeight,
                        sectionGeometry = sectionGeometry
                    )
            }.also {
                keyedGroups
                    .filter { keyed ->
                        keyed.group.index !in runnableIndexes &&
                                groupDisplayCache[keyed.cacheKey] == null &&
                                runtimeGroupStates[keyed.cacheKey] == null
                    }
                    .forEach { keyed ->
                        runtimeGroupStates[keyed.cacheKey] =
                            DetailRuntimeMosaicGroupState.InFlight(
                                checkpoint = emptyMosaicCheckpoint(),
                                chunks = emptyList(),
                                attempts = 0
                            )
                    }
            }
            updateState { state -> withDisplayItems(state, initialItems) }
        }
        val remainingGroups = mosaicRuntimeStateMutex.withLock {
            if (!isCurrentMosaicRun(runnerGeneration, mosaicGeneration, revision)) return
            val runnableIndexes = visibleBucketWindow()
            keyedGroups
                .filter { keyed ->
                    groupDisplayCache[keyed.cacheKey] == null &&
                            keyed.group.index in runnableIndexes &&
                            runtimeGroupStates[keyed.cacheKey] !is DetailRuntimeMosaicGroupState.RetryableFailure
                }
                .toMutableList()
        }
        while (remainingGroups.isNotEmpty()) {
            val keyedGroup = mosaicRuntimeStateMutex.withLock {
                if (!isCurrentMosaicRun(runnerGeneration, mosaicGeneration, revision)) return
                nextMosaicGroup(remainingGroups)
            }
            remainingGroups.remove(keyedGroup)
            computeRuntimeMosaicGroup(
                snapshot = snapshot,
                layoutSpec = layoutSpec,
                keyedGroup = keyedGroup,
                runnerGeneration = runnerGeneration,
                mosaicGeneration = mosaicGeneration,
                revision = revision,
                persistentCacheLookup = persistentCacheLookup,
                ownerFingerprint = ownerFingerprint,
                keyedGroups = keyedGroups,
                allowRetryable = false
            )
        }
        mosaicRuntimeStateMutex.withLock {
            if (!isCurrentMosaicRun(runnerGeneration, mosaicGeneration, revision)) return
            cacheCurrentDisplayIfCompleteLocked(cacheKey, keyedGroups)
        }
    }

    private suspend fun computeRuntimeMosaicGroup(
        snapshot: PhotoGridDetailLayoutSnapshot,
        layoutSpec: com.udnahc.immichgallery.domain.model.MosaicLayoutSpec,
        keyedGroup: KeyedAssetGroup,
        runnerGeneration: Long?,
        mosaicGeneration: Long,
        revision: Int,
        persistentCacheLookup: DetailMosaicCacheLookup?,
        ownerFingerprint: String,
        keyedGroups: List<KeyedAssetGroup>,
        allowRetryable: Boolean
    ) = sessionOperationRunner.runForOwner(ownerSessionEpoch) {
        computeRuntimeMosaicGroupForSession(
            snapshot = snapshot,
            layoutSpec = layoutSpec,
            keyedGroup = keyedGroup,
            runnerGeneration = runnerGeneration,
            mosaicGeneration = mosaicGeneration,
            revision = revision,
            persistentCacheLookup = persistentCacheLookup,
            ownerFingerprint = ownerFingerprint,
            keyedGroups = keyedGroups,
            allowRetryable = allowRetryable
        )
    }

    private suspend fun computeRuntimeMosaicGroupForSession(
        snapshot: PhotoGridDetailLayoutSnapshot,
        layoutSpec: com.udnahc.immichgallery.domain.model.MosaicLayoutSpec,
        keyedGroup: KeyedAssetGroup,
        runnerGeneration: Long?,
        mosaicGeneration: Long,
        revision: Int,
        persistentCacheLookup: DetailMosaicCacheLookup?,
        ownerFingerprint: String,
        keyedGroups: List<KeyedAssetGroup>,
        allowRetryable: Boolean
    ) {
        if (!foregroundActive.value) return
        val publicationIdentity = DetailMosaicPublicationIdentity(snapshot.assets, mosaicGeneration, revision)
        val sessionStamp = sessionOperationRunner.stampForOwner(ownerSessionEpoch)
        fun isCurrent() = isCurrentMosaicRun(runnerGeneration, mosaicGeneration, revision)
        val existingState = mosaicRuntimeStateMutex.withLock {
            if (!isCurrent() || !foregroundActive.value || keyedGroup.cacheKey in groupDisplayCache) return
            val current = runtimeGroupStates[keyedGroup.cacheKey]
            if (current == null) {
                val checkpoint = emptyMosaicCheckpoint()
                runtimeGroupStates[keyedGroup.cacheKey] = DetailRuntimeMosaicGroupState.InFlight(
                    checkpoint = checkpoint,
                    chunks = emptyList(),
                    attempts = 0
                )
                runtimeGroupStates[keyedGroup.cacheKey]
            } else {
                current
            }
        }
        if (existingState is DetailRuntimeMosaicGroupState.RetryableFailure &&
            (!allowRetryable || !existingState.retryAt.hasPassedNow())
        ) return
        val group = keyedGroup.group
        var latestCheckpoint = existingState?.checkpoint
        var progressChunks = existingState?.chunks.orEmpty()
        val existingAttempts = existingState?.attempts ?: 0
        val priority = if (mosaicRuntimeStateMutex.withLock { group.index in visibleBucketIndexes }) {
            MosaicWorkPriority.ForegroundVisible
        } else {
            MosaicWorkPriority.ForegroundPrefetch
        }
        try {
            val ready = mosaicWorkScheduler.run(
                ownerKey = ownerKey,
                requestKey = mosaicGroupRequestKey(group.index),
                generation = mosaicGeneration,
                priority = priority
            ) { token ->
                mosaicRuntimeStateMutex.withLock {
                    if (!foregroundActive.value || !isCurrent()) throw MosaicWorkCancelledException("Detail Mosaic run is obsolete")
                }
                val request = mosaicSectionRequest(
                    snapshot = snapshot,
                    group = group,
                    assetFingerprint = keyedGroup.assetFingerprint,
                    layoutSpec = layoutSpec,
                    generation = mosaicGeneration
                )
                when (val result = mosaicEngine.computeSection(
                    request = request,
                    resumeCheckpoint = latestCheckpoint,
                    onCheckpoint = { checkpoint ->
                        latestCheckpoint = checkpoint
                        currentCoroutineContext().ensureActive()
                        token.ensureActive()
                        mosaicRuntimeStateMutex.withLock {
                            token.ensureActive()
                            if (isCurrent()) {
                                runtimeGroupStates[keyedGroup.cacheKey] = DetailRuntimeMosaicGroupState.InFlight(
                                    checkpoint, progressChunks, existingAttempts
                                )
                            }
                        }
                    },
                    onProgressChunk = progress@{ chunk ->
                        currentCoroutineContext().ensureActive()
                        token.ensureActive()
                        val mergedProgressChunks = mergeProgressChunks(progressChunks, listOf(chunk))
                        currentCoroutineContext().ensureActive()
                        token.ensureActive()
                        progressChunks = mergedProgressChunks
                        val checkpoint = latestCheckpoint ?: return@progress
                        val sectionGeometry = mosaicRuntimeStateMutex.withLock {
                            currentCoroutineContext().ensureActive()
                            token.ensureActive()
                            if (!isCurrent()) return@progress
                            runtimeGroupStates[keyedGroup.cacheKey] =
                                DetailRuntimeMosaicGroupState.Partial(
                                    checkpoint = checkpoint,
                                    chunks = progressChunks,
                                    attempts = existingAttempts
                                )
                            groupSectionGeometryCache[keyedGroup.cacheKey]
                        }
                        currentCoroutineContext().ensureActive()
                        token.ensureActive()
                        // Without exact geometry progress is only a checkpoint;
                        // constructing the same rough placeholders cannot improve output.
                        if (sectionGeometry == null) return@progress
                        publishOrDeferGroupItems(
                            identity = publicationIdentity,
                            groupIndex = group.index,
                            items = partialItemsForGroup(
                                snapshot,
                                layoutSpec,
                                group,
                                progressChunks,
                                sectionGeometry
                            )
                        )
                    },
                    shouldContinue = {
                        token.ensureActive()
                        if (!foregroundActive.value) throw MosaicWorkCancelledException("Detail owner is inactive")
                    }
                )) {
                    is MosaicSectionResult.Ready -> result.value
                    is MosaicSectionResult.Failed -> throw result.value.cause
                }
            }
            logMosaicAssignmentStats(
                group.label,
                group.assets.size,
                ready.assignments.sumOf { it.sourceCount },
                ready.assignments.size
            )
            val readyGroupItems = groupHeaderItems(group) + ready.displayItems
            val groupItems = if (readyGroupItems.isFinalMosaicGroupDisplay()) {
                readyGroupItems
            } else {
                readyItemsForGroup(snapshot, layoutSpec, group, ready.assignments)
            }
            if (!groupItems.isFinalMosaicGroupDisplay()) {
                val attempts = existingAttempts + 1
                mosaicRuntimeStateMutex.withLock {
                    if (!isCurrent()) return
                    runtimeGroupStates[keyedGroup.cacheKey] =
                        DetailRuntimeMosaicGroupState.RetryableFailure(
                            retryAt = timeSource.markNow() + detailRetryDelayMs(attempts).milliseconds,
                            checkpoint = latestCheckpoint ?: emptyMosaicCheckpoint(),
                            chunks = progressChunks,
                            attempts = attempts
                        )
                }
                publishOrDeferGroupItems(
                    identity = publicationIdentity,
                    groupIndex = group.index,
                    items = placeholderItemsForGroup(
                        group = group,
                        availableWidth = snapshot.availableWidth,
                        targetRowHeight = layoutSpec.cellHeight,
                        sectionGeometry = mosaicRuntimeStateMutex.withLock {
                            groupSectionGeometryCache[keyedGroup.cacheKey]
                        }
                    )
                )
                scheduleIncompleteMosaicResume(delayMs = detailRetryDelayMs(attempts))
                return
            }
            mosaicRuntimeStateMutex.withLock {
                if (!isCurrent()) return
                runtimeGroupStates.remove(keyedGroup.cacheKey)
                groupDisplayCache[keyedGroup.cacheKey] = groupItems
                groupSectionGeometryCache[keyedGroup.cacheKey] = ready.geometry.toResolvedSectionGeometry()
                val resolvedBands = resolvedBandsForGroupItems(group, groupItems)
                if (resolvedBands.isNotEmpty()) {
                    groupDisplayBandCache[keyedGroup.cacheKey] = resolvedBands
                } else {
                    groupDisplayBandCache.remove(keyedGroup.cacheKey)
                }
            }
            publishOrDeferGroupItems(publicationIdentity, group.index, groupItems)
            persistentCacheLookup?.let { lookup ->
                writeArtifacts(
                    artifacts = groupArtifactsUpsert(
                        group = group,
                        groupItems = groupItems,
                        assetFingerprint = keyedGroup.assetFingerprint,
                        lookup = lookup,
                        ready = ready
                    ),
                    onFailure = { e ->
                        log.e { "Failed to write Mosaic cache for <redacted> owner=<redacted> section=<redacted>" }
                    }
                )
                maybeWriteAggregateGeometry(
                    snapshot = snapshot,
                    lookup = lookup,
                    ownerFingerprint = ownerFingerprint,
                    keyedGroups = keyedGroups
                ) { e ->
                    log.e { "Failed to write Mosaic aggregate geometry for <redacted> owner=<redacted>" }
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                mosaicRuntimeStateMutex.withLock {
                    // A foreground pause cancels the runner but can resume the same layout.
                    if (!scope.isActive || !isCurrentMosaicRun(null, mosaicGeneration, revision) ||
                        snapshotOf(getState()).assets != snapshot.assets ||
                        groupDisplayCache.containsKey(keyedGroup.cacheKey)
                    ) return@withLock
                    sessionOperationRunner.runForStamp(sessionStamp) {
                        val checkpoint = latestCheckpoint ?: return@runForStamp
                        runtimeGroupStates[keyedGroup.cacheKey] = if (progressChunks.isEmpty()) {
                            DetailRuntimeMosaicGroupState.InFlight(checkpoint, progressChunks, existingAttempts)
                        } else {
                            DetailRuntimeMosaicGroupState.Partial(checkpoint, progressChunks, existingAttempts)
                        }
                        if (e is MosaicWorkCancelledException) scheduleIncompleteMosaicResumeLocked()
                    }
                }
            }
            if (e !is MosaicWorkCancelledException) throw e
        } catch (e: Exception) {
            log.e { "Mosaic assignments failed for <redacted> owner=<redacted> section=<redacted>" }
            val checkpoint = latestCheckpoint ?: emptyMosaicCheckpoint()
            val attempts = existingAttempts + 1
            mosaicRuntimeStateMutex.withLock {
                if (!isCurrent()) return
                runtimeGroupStates[keyedGroup.cacheKey] =
                    DetailRuntimeMosaicGroupState.RetryableFailure(
                        retryAt = timeSource.markNow() + detailRetryDelayMs(attempts).milliseconds,
                        checkpoint = checkpoint,
                        chunks = progressChunks,
                        attempts = attempts
                    )
            }
            publishOrDeferGroupItems(
                publicationIdentity,
                group.index,
                placeholderItemsForGroup(
                    group = group,
                    availableWidth = snapshot.availableWidth,
                    targetRowHeight = layoutSpec.cellHeight,
                    sectionGeometry = mosaicRuntimeStateMutex.withLock {
                        groupSectionGeometryCache[keyedGroup.cacheKey]
                    }
                )
            )
            if (mosaicRuntimeStateMutex.withLock { group.index in visibleBucketWindow() }) {
                scheduleIncompleteMosaicResume(delayMs = detailRetryDelayMs(attempts))
            }
        }
    }

    private suspend fun writeArtifacts(
        artifacts: DetailMosaicArtifactsUpsert,
        onFailure: (Throwable) -> Unit
    ) {
        withContext(ioDispatcher) {
            // A refresh can reject the cursor while a runtime group is computing.
            if (!isPersistentCacheComplete()) return@withContext
            runSuspendCatching { upsertPersistentArtifacts(artifacts) }.onFailure(onFailure)
        }
    }

    private fun keyedGroupsForSnapshot(
        snapshot: PhotoGridDetailLayoutSnapshot,
        layoutSpec: com.udnahc.immichgallery.domain.model.MosaicLayoutSpec
    ): List<KeyedAssetGroup> =
        groupAssets(snapshot.assets, snapshot.groupSize).mapIndexed { index, group ->
            val indexedGroup = IndexedAssetGroup(
                index = index,
                label = group.label,
                assets = group.assets,
                displayLabel = group.displayLabel
            )
            val assetFingerprint = group.assets.detailPersistentFingerprint()
            KeyedAssetGroup(
                group = indexedGroup,
                assetFingerprint = assetFingerprint,
                cacheKey = snapshot.groupDisplayCacheKey(
                    bucketIndex = indexedGroup.index,
                    sectionLabel = indexedGroup.label,
                    assets = indexedGroup.assets,
                    mosaicCellHeight = layoutSpec.cellHeight
                )
            )
        }

    private fun runtimeItemsForGroup(
        snapshot: PhotoGridDetailLayoutSnapshot,
        layoutSpec: com.udnahc.immichgallery.domain.model.MosaicLayoutSpec,
        keyed: KeyedAssetGroup,
        sectionGeometry: DetailResolvedSectionGeometry?
    ): List<PhotoGridDisplayItem>? =
        when (val state = runtimeGroupStates[keyed.cacheKey]) {
            is DetailRuntimeMosaicGroupState.InFlight ->
                placeholderItemsForGroup(
                    group = keyed.group,
                    availableWidth = snapshot.availableWidth,
                    targetRowHeight = layoutSpec.cellHeight,
                    sectionGeometry = sectionGeometry
                )

            is DetailRuntimeMosaicGroupState.Partial ->
                partialItemsForGroup(
                    snapshot,
                    layoutSpec,
                    keyed.group,
                    state.chunks,
                    sectionGeometry
                )

            is DetailRuntimeMosaicGroupState.RetryableFailure ->
                placeholderItemsForGroup(
                    group = keyed.group,
                    availableWidth = snapshot.availableWidth,
                    targetRowHeight = layoutSpec.cellHeight,
                    sectionGeometry = sectionGeometry
                )

            null -> null
        }

    private fun partialItemsForGroup(
        snapshot: PhotoGridDetailLayoutSnapshot,
        layoutSpec: com.udnahc.immichgallery.domain.model.MosaicLayoutSpec,
        group: IndexedAssetGroup,
        chunks: List<ProgressChunk>,
        sectionGeometry: DetailResolvedSectionGeometry? = null
    ): List<PhotoGridDisplayItem> {
        val exactItems = sectionGeometry?.ranges?.takeIf { it.isNotEmpty() }?.let { ranges ->
            mosaicEngine.projectPartialSectionWithGeometry(
                assets = group.assets,
                chunks = chunks,
                geometryRanges = ranges,
                bucketIndex = group.index,
                sectionLabel = group.label,
                layoutSpec = layoutSpec,
                spacing = GRID_SPACING_DP,
                maxRowHeight = snapshot.rowHeightBounds.max
            )
        }
        if (sectionGeometry != null && exactItems == null) {
            return placeholderItemsForGroup(
                group = group,
                availableWidth = snapshot.availableWidth,
                targetRowHeight = layoutSpec.cellHeight,
                sectionGeometry = sectionGeometry
            )
        }
        if (exactItems == null) {
            return placeholderItemsForGroup(
                group = group,
                availableWidth = snapshot.availableWidth,
                targetRowHeight = layoutSpec.cellHeight
            )
        }
        val projected = exactItems
        return groupHeaderItems(group) + projected
    }

    private fun readyItemsForGroup(
        snapshot: PhotoGridDetailLayoutSnapshot,
        layoutSpec: com.udnahc.immichgallery.domain.model.MosaicLayoutSpec,
        group: IndexedAssetGroup,
        assignments: List<com.udnahc.immichgallery.domain.model.MosaicBandAssignment>
    ): List<PhotoGridDisplayItem> =
        groupHeaderItems(group) + mosaicEngine.projectReadySection(
            assets = group.assets,
            assignments = assignments,
            bucketIndex = group.index,
            sectionLabel = group.label,
            layoutSpec = layoutSpec,
            spacing = GRID_SPACING_DP,
            maxRowHeight = snapshot.rowHeightBounds.max
        )

    private fun resolvedBandItemsForGroup(
        group: IndexedAssetGroup,
        resolvedBands: List<MosaicDisplayBandRecord>?
    ): List<PhotoGridDisplayItem>? {
        if (resolvedBands.isNullOrEmpty()) return null
        val bandItems = resolvedBands.toRealMosaicDisplayItems(
            assets = group.assets,
            bucketIndex = group.index,
            sectionLabel = group.label,
            keyPrefix = "detail_mosaic_memory"
        )
        if (resolvedRealDisplayBandsOrEmpty(bandItems, group.assets).isEmpty()) return null
        return groupHeaderItems(group) + bandItems
    }

    private fun resolvedBandsForGroupItems(
        group: IndexedAssetGroup,
        groupItems: List<PhotoGridDisplayItem>
    ): List<MosaicDisplayBandRecord> =
        resolvedRealDisplayBandsOrEmpty(
            displayItems = groupItems.filter { it !is HeaderItem },
            assets = group.assets
        )

    private suspend fun publishOrDeferGroupItems(
        identity: DetailMosaicPublicationIdentity,
        groupIndex: Int,
        items: List<PhotoGridDisplayItem>
    ) {
        currentCoroutineContext().ensureActive()
        mosaicRuntimeStateMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (!isCurrentPublication(identity)) return@withLock
            if (!items.isFinalMosaicGroupDisplay() && readyCachedItemsForGroupIndex(groupIndex) != null) {
                return@withLock
            }
            val update = DetailMosaicGroupUpdate(identity, items)
            if (shouldPublishMosaicGroupImmediately(groupIndex)) {
                deferredMosaicGroupItems.remove(groupIndex)
                publishMosaicGroupItemsLocked(mapOf(groupIndex to update))
            } else {
                deferredMosaicGroupItems[groupIndex] = update
                scheduleDeferredMosaicFlushLocked()
            }
        }
    }

    private fun isCurrentPublication(identity: DetailMosaicPublicationIdentity): Boolean =
        foregroundActive.value && identity.generation == mosaicLayoutGeneration &&
            identity.assetRevision == assetRevision && snapshotOf(getState()).assets == identity.assets

    private fun readyCachedItemsForGroupIndex(groupIndex: Int): List<PhotoGridDisplayItem>? =
        groupDisplayCache.values.firstOrNull { cachedItems ->
            cachedItems.isFinalMosaicGroupDisplay() && cachedItems.any { it.bucketIndex == groupIndex }
        }

    private fun isCurrentMosaicRun(
        runnerGeneration: Long?,
        mosaicGeneration: Long,
        revision: Int
    ): Boolean =
        (runnerGeneration == null || layoutRunner.isCurrent(runnerGeneration)) &&
                mosaicGeneration == mosaicLayoutGeneration &&
                revision == assetRevision

    private fun mergeProgressChunks(
        existing: List<ProgressChunk>,
        incoming: List<ProgressChunk>
    ): List<ProgressChunk> =
        (existing + incoming)
            .distinctBy { it.sourceStartIndex to it.sourceEndExclusive }
            .sortedBy { it.sourceStartIndex }

    private fun emptyMosaicCheckpoint(): MosaicAssignmentCheckpoint =
        MosaicAssignmentCheckpoint(
            assignments = emptyList(),
            sourceIndex = 0,
            bandIndex = 0,
            chunkStartIndex = 0,
            lastEmittedBandCount = 0
        )

    private fun cacheCurrentDisplayIfCompleteLocked(
        cacheKey: DetailDisplayCacheKey,
        keyedGroups: List<KeyedAssetGroup>
    ) {
        val currentKeys = keyedGroups.map { it.cacheKey }.toSet()
        val currentItems = snapshotOf(getState()).displayItems
        if (currentItems.any { it is com.udnahc.immichgallery.domain.model.PlaceholderItem }) return
        if (keyedGroups.any { groupDisplayCache[it.cacheKey] == null } ||
                runtimeGroupStates.keys.toList().any { it in currentKeys } ||
                deferredMosaicGroupItems.isNotEmpty()
        ) return
        val allPublished = keyedGroups.all { keyed ->
            val finalItems = groupDisplayCache[keyed.cacheKey] ?: return@all false
            if (!finalItems.isFinalMosaicGroupDisplay()) return@all false
            if (finalItems.any { it is com.udnahc.immichgallery.domain.model.PlaceholderItem }) return@all false
            val firstIndex = currentItems.indexOfFirst { it.bucketIndex == keyed.group.index }
            if (firstIndex < 0) return@all false
            val lastIndex = currentItems.indexOfLast { it.bucketIndex == keyed.group.index }
            currentItems.subList(firstIndex, lastIndex + 1) == finalItems
        }
        if (allPublished) {
            displayCache = CachedDisplayItems(cacheKey, currentItems)
        }
    }

    private fun scheduleIncompleteMosaicResume(delayMs: Long = 0L) {
        if (!foregroundActive.value) return
        scope.launch(backgroundDispatcher) {
            mosaicRuntimeStateMutex.withLock {
                scheduleIncompleteMosaicResumeLocked(delayMs)
            }
        }
    }

    private fun scheduleIncompleteMosaicResumeLocked(delayMs: Long = 0L) {
        if (!foregroundActive.value) return
        val wakeAt = timeSource.markNow() + delayMs.milliseconds
        if (resumeMosaicJob?.isActive == true) {
            val sleeping = sleepingUntil
            if (sleeping == null) {
                if (delayMs == 0L) resumeRequestedAgain = true
                return
            }
            if (-sleeping.elapsedNow() <= delayMs.milliseconds) return
            resumeMosaicJob?.cancel()
        }
        resumeRequestedAgain = false
        sleepingUntil = wakeAt.takeIf { delayMs > 0L }
        val resumeJob = scope.launch(backgroundDispatcher, start = CoroutineStart.LAZY) {
            val job = currentCoroutineContext()[Job]
            var completedCurrentPass = false
            try {
                sessionOperationRunner.runForOwner(ownerSessionEpoch) resumeOperation@{
                    if (delayMs > 0L) delay(-wakeAt.elapsedNow())
                    val (snapshot, generation, revision) = mosaicRuntimeStateMutex.withLock {
                        if (!foregroundActive.value || job !== resumeMosaicJob) return@resumeOperation
                        sleepingUntil = null
                        Triple(snapshotOf(getState()), mosaicLayoutGeneration, assetRevision)
                    }
                    val layoutSpec = mosaicLayoutSpecForSnapshot(snapshot) ?: return@resumeOperation
                    if (!snapshot.viewConfig.mosaicEnabled ||
                        snapshot.assets.isEmpty() ||
                        snapshot.availableWidth <= 0f
                    ) {
                        return@resumeOperation
                    }
                    val keyedGroups = keyedGroupsForSnapshot(snapshot, layoutSpec)
                    val keyedByKey = keyedGroups.associateBy { it.cacheKey }
                    val targets = mosaicRuntimeStateMutex.withLock {
                        if (!isCurrentMosaicRun(null, generation, revision)) return@resumeOperation
                        val runnableIndexes = visibleBucketWindow()
                        removeRuntimeGroupStatesLocked { it !in keyedByKey.keys }
                        runtimeGroupStates.mapNotNull { (key, state) ->
                            if (key in groupDisplayCache || key.bucketIndex !in runnableIndexes ||
                                (state is DetailRuntimeMosaicGroupState.RetryableFailure && !state.retryAt.hasPassedNow())
                            ) null else keyedByKey[key]
                        }.sortedWith(compareBy<KeyedAssetGroup> { it.group.index !in visibleBucketIndexes }
                            .thenBy { it.group.index })
                    }
                    val persistentLookup = persistentCacheLookup(snapshot, layoutSpec.cellHeight)
                    val ownerFingerprint = snapshot.assets.detailPersistentFingerprint()
                    targets.forEach { keyed ->
                        computeRuntimeMosaicGroup(
                            snapshot = snapshot,
                            layoutSpec = layoutSpec,
                            keyedGroup = keyed,
                            runnerGeneration = null,
                            mosaicGeneration = generation,
                            revision = revision,
                            persistentCacheLookup = persistentLookup,
                            ownerFingerprint = ownerFingerprint,
                            keyedGroups = keyedGroups,
                            allowRetryable = true
                        )
                        if (mosaicRuntimeStateMutex.withLock { keyed.group.index !in visibleBucketIndexes }) yield()
                    }
                    mosaicRuntimeStateMutex.withLock {
                        if (isCurrentMosaicRun(null, generation, revision)) {
                            cacheCurrentDisplayIfCompleteLocked(snapshot.displayCacheKey(revision), keyedGroups)
                            completedCurrentPass = true
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    mosaicRuntimeStateMutex.withLock {
                        // Admission and cleanup share the lock so cancelled
                        // cleanup cannot clear a replacement job or its flags.
                        if (resumeMosaicJob === job) {
                            val nextDelay = when {
                                !completedCurrentPass -> null
                                resumeRequestedAgain -> 0L
                                else -> nextVisibleRetryDelayLocked()
                            }
                            resumeRequestedAgain = false
                            sleepingUntil = null
                            resumeMosaicJob = null
                            if (nextDelay != null && job?.isActive == true) {
                                scheduleIncompleteMosaicResumeLocked(nextDelay)
                            }
                        }
                    }
                }
            }
        }
        resumeMosaicJob = resumeJob
        resumeJob.start()
    }

    private fun nextVisibleRetryDelayLocked(): Long? {
        val window = visibleBucketWindow()
        return runtimeGroupStates.mapNotNull { (key, state) ->
            if (key.bucketIndex !in window || state !is DetailRuntimeMosaicGroupState.RetryableFailure) null
            else (-state.retryAt.elapsedNow()).let { remaining ->
                if (remaining.isPositive()) remaining.inWholeMilliseconds.coerceAtLeast(1L) else 0L
            }
        }.minOrNull()
    }

    private suspend fun recoverVisiblePlaceholderMosaicWork() {
        val snapshot = snapshotOf(getState())
        if (!snapshot.viewConfig.mosaicEnabled || snapshot.assets.isEmpty() || snapshot.availableWidth <= 0f) return
        val layoutSpec = mosaicLayoutSpecForSnapshot(snapshot) ?: return
        val visible = mosaicRuntimeStateMutex.withLock { visibleBucketIndexes.toSet() }
        if (visible.isEmpty()) return
        val placeholderGroups = snapshot.displayItems
            .filterIsInstance<com.udnahc.immichgallery.domain.model.PlaceholderItem>()
            .mapTo(mutableSetOf()) { it.bucketIndex }
        if (placeholderGroups.isEmpty()) return
        val keyedGroups = keyedGroupsForSnapshot(snapshot, layoutSpec)
            .filter { keyed -> keyed.group.index in visible && keyed.group.index in placeholderGroups }
        if (keyedGroups.isEmpty()) return
        var created = 0
        mosaicRuntimeStateMutex.withLock {
            if (snapshotOf(getState()) != snapshot) return
            keyedGroups.forEach { keyed ->
                if (groupDisplayCache[keyed.cacheKey] != null) return@forEach
                if (deferredMosaicGroupItems[keyed.group.index]?.items?.isFinalMosaicGroupDisplay() == true) return@forEach
                if (runtimeGroupStates[keyed.cacheKey] != null) return@forEach
                runtimeGroupStates[keyed.cacheKey] = DetailRuntimeMosaicGroupState.InFlight(
                    checkpoint = emptyMosaicCheckpoint(),
                    chunks = emptyList(),
                    attempts = 0
                )
                created += 1
            }
        }
        if (created > 0) {
            log.d {
                "Detail Mosaic visible placeholder recovery scheduled owner=<redacted> " +
                        "visible=<redacted> placeholders=<redacted> created=<redacted>"
            }
            scheduleIncompleteMosaicResume()
        }
    }

    private suspend fun maybeWriteAggregateGeometry(
        snapshot: PhotoGridDetailLayoutSnapshot,
        lookup: DetailMosaicCacheLookup,
        ownerFingerprint: String,
        keyedGroups: List<KeyedAssetGroup>,
        onFailure: (Throwable) -> Unit
    ) {
        val orderedItems = mosaicRuntimeStateMutex.withLock {
            keyedGroups.map { keyed ->
                groupDisplayCache[keyed.cacheKey] ?: return@withLock null
            }.flatten()
        } ?: return
        writeArtifacts(
            artifacts = DetailMosaicArtifactsUpsert(
                aggregateGeometry = aggregateGeometryEntry(
                    snapshot = snapshot,
                    lookup = lookup,
                    ownerFingerprint = ownerFingerprint,
                    items = orderedItems
                )
            ),
            onFailure = onFailure
        )
    }

    private fun groupArtifactsUpsert(
        group: IndexedAssetGroup,
        groupItems: List<PhotoGridDisplayItem>,
        assetFingerprint: String,
        lookup: DetailMosaicCacheLookup,
        ready: SectionReady
    ): DetailMosaicArtifactsUpsert =
        DetailMosaicArtifactsUpsert(
            assignments = listOf(assignmentEntry(group, assetFingerprint, lookup, ready)),
            displayCache = listOfNotNull(
                runtimeRenderer.groupCacheEntry(
                    group,
                    groupItems,
                    assetFingerprint,
                    lookup
                )
            ),
            sectionGeometry = listOf(
                sectionGeometryEntry(
                    group,
                    ready.geometry,
                    assetFingerprint,
                    lookup
                )
            )
        )

    private fun assignmentEntry(
        group: IndexedAssetGroup,
        assetFingerprint: String,
        lookup: DetailMosaicCacheLookup,
        ready: SectionReady
    ): DetailMosaicAssignmentEntry =
        DetailMosaicAssignmentEntry(
            ownerType = lookup.ownerType,
            ownerId = lookup.ownerId,
            groupSize = lookup.groupSize,
            columnCount = lookup.columnCount,
            sectionIndex = group.index,
            sectionKey = group.label,
            familiesKey = lookup.familiesKey,
            assetFingerprint = assetFingerprint,
            assignments = ready.assignments,
            updatedAt = kotlin.time.Clock.System.now().toEpochMilliseconds()
        )

    private fun sectionGeometryEntry(
        group: IndexedAssetGroup,
        geometry: SectionGeometry,
        assetFingerprint: String,
        lookup: DetailMosaicCacheLookup
    ): DetailMosaicSectionGeometryEntry =
        DetailMosaicSectionGeometryEntry(
            ownerType = lookup.ownerType,
            ownerId = lookup.ownerId,
            groupSize = lookup.groupSize,
            columnCount = lookup.columnCount,
            sectionIndex = group.index,
            sectionKey = group.label,
            familiesKey = lookup.familiesKey,
            assetFingerprint = assetFingerprint,
            availableWidthKey = lookup.availableWidthKey,
            cellHeightKey = lookup.cellHeightKey,
            maxRowHeightKey = lookup.maxRowHeightKey,
            spacingKey = lookup.spacingKey,
            geometryVersion = DETAIL_MOSAIC_GEOMETRY_VERSION,
            placeholderHeight = geometry.placeholderHeight,
            displayItemCount = geometry.displayItemCount,
            ranges = geometry.ranges,
            updatedAt = kotlin.time.Clock.System.now().toEpochMilliseconds()
        )

    private fun aggregateGeometryEntry(
        snapshot: PhotoGridDetailLayoutSnapshot,
        lookup: DetailMosaicCacheLookup,
        ownerFingerprint: String,
        items: List<PhotoGridDisplayItem>
    ): DetailMosaicAggregateGeometryEntry =
        DetailMosaicAggregateGeometryEntry(
            ownerType = lookup.ownerType,
            ownerId = lookup.ownerId,
            groupSize = snapshot.groupSize,
            columnCount = lookup.columnCount,
            familiesKey = lookup.familiesKey,
            assetFingerprint = ownerFingerprint,
            availableWidthKey = lookup.availableWidthKey,
            cellHeightKey = lookup.cellHeightKey,
            maxRowHeightKey = lookup.maxRowHeightKey,
            spacingKey = lookup.spacingKey,
            geometryVersion = DETAIL_MOSAIC_GEOMETRY_VERSION,
            placeholderHeight = estimatePhotoGridDisplayItemsHeight(items, GRID_SPACING_DP),
            displayItemCount = items.size,
            updatedAt = kotlin.time.Clock.System.now().toEpochMilliseconds()
        )

    private fun buildDisplayItems(snapshot: PhotoGridDetailLayoutSnapshot): List<PhotoGridDisplayItem> {
        if (snapshot.assets.isEmpty() || snapshot.availableWidth <= 0f) return emptyList()
        val groups = groupAssets(snapshot.assets, snapshot.groupSize, usesAlbumSourceOrder(snapshot))
        val items = mutableListOf<PhotoGridDisplayItem>()
        for ((index, group) in groups.withIndex()) {
            items += groupHeaderItems(IndexedAssetGroup(index, group.label, group.assets, group.displayLabel))
            items += packIntoRows(
                group.assets,
                bucketIndex = index,
                sectionLabel = group.label,
                availableWidth = snapshot.availableWidth,
                targetRowHeight = snapshot.targetRowHeight,
                spacing = GRID_SPACING_DP,
                maxRowHeight = snapshot.rowHeightBounds.max
            )
        }
        return items
    }

    private fun usesAlbumSourceOrder(snapshot: PhotoGridDetailLayoutSnapshot): Boolean =
        cacheOwnerType == DetailMosaicCacheOwnerType.ALBUM && !snapshot.viewConfig.mosaicEnabled

    private fun updateViewConfigLocked(config: ViewConfig) {
        val previous = snapshotOf(getState())
        clearLayoutCachesLocked()
        updateState { state -> withViewConfig(state, config) }
        val current = snapshotOf(getState())
        if (renderedGroupFingerprints != null && usesAlbumSourceOrder(previous) != usesAlbumSourceOrder(current)) {
            renderedGroupFingerprints = current.assets.detailGroupFingerprints(
                current.groupSize, usesAlbumSourceOrder(current)
            )
        }
    }

    private fun logMosaicAssignmentStats(
        sectionLabel: String,
        assetCount: Int,
        assignedAssetCount: Int,
        assignmentCount: Int
    ) {
        log.d {
            "Mosaic assignments section=<redacted> assets=<redacted> " +
                    "bands=<redacted> assignedAssets=<redacted> " +
                    "fallbackOrSkippedAssets=<redacted>"
        }
    }

    private fun placeholderItemsForGroup(
        group: IndexedAssetGroup,
        availableWidth: Float,
        targetRowHeight: Float,
        sectionGeometry: DetailResolvedSectionGeometry? = null
    ): List<PhotoGridDisplayItem> {
        val header = groupHeaderItems(group)
        val ranges = sectionGeometry?.ranges.orEmpty()
        val placeholders = if (ranges.isNotEmpty()) {
            buildPhotoGridPlaceholderItemsForGeometryRanges(
                bucketIndex = group.index,
                sectionLabel = group.label,
                ranges = ranges,
                externalSpacing = GRID_SPACING_DP,
                keyPrefix = "detail_geom"
            )
        } else if (sectionGeometry?.placeholderHeight != null && sectionGeometry.placeholderHeight > 0f) {
            buildPhotoGridPlaceholderItemsForHeight(
                bucketIndex = group.index,
                sectionLabel = group.label,
                estimatedHeight = sectionGeometry.placeholderHeight
            )
        } else {
            buildPhotoGridPlaceholderItems(
                bucketIndex = group.index,
                sectionLabel = group.label,
                assetCount = group.assets.size,
                availableWidth = availableWidth,
                targetRowHeight = targetRowHeight
            )
        }
        return header + placeholders
    }

    private fun shouldPublishMosaicGroupImmediately(bucketIndex: Int): Boolean =
        !isScrollInProgress || bucketIndex in visibleBucketWindow()

    private fun visibleBucketWindow(): Set<Int> =
        visibleBucketIndexes.flatMap { index -> (index - VISIBLE_GROUP_PREFETCH_RADIUS)..(index + VISIBLE_GROUP_PREFETCH_RADIUS) }
            .filter { it >= 0 }
            .toSet()

    private fun scheduleDeferredMosaicFlushLocked() {
        if (!foregroundActive.value || isScrollInProgress) return
        if (deferredMosaicFlushJob?.isActive == true) return
        deferredMosaicFlushJob = scope.launch(backgroundDispatcher) {
            sessionOperationRunner.runForOwner(ownerSessionEpoch) {
                delay(DEFERRED_MOSAIC_FLUSH_DELAY_MS)
                flushDeferredMosaicGroups(visibleWindowOnly = false)
            }
        }
    }

    private suspend fun flushDeferredMosaicGroups(visibleWindowOnly: Boolean) {
        currentCoroutineContext().ensureActive()
        mosaicRuntimeStateMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (!visibleWindowOnly && isScrollInProgress) return
            val eligibleIndexes = if (visibleWindowOnly) visibleBucketWindow() else null
            val updates = deferredMosaicGroupItems.filter { (index, update) ->
                (eligibleIndexes == null || index in eligibleIndexes) && isCurrentPublication(update.identity)
            }
            deferredMosaicGroupItems.entries.removeAll { (index, update) ->
                index in updates || !isCurrentPublication(update.identity)
            }
            // Keep validation and publication in the invalidation transaction;
            // an extracted batch must not outlive an asset/config revision.
            publishMosaicGroupItemsLocked(updates)
            if (updates.isNotEmpty()) cacheCurrentDisplayIfCompleteForCurrentSnapshot()
        }
    }

    private fun publishMosaicGroupItemsLocked(updates: Map<Int, DetailMosaicGroupUpdate>) {
        if (updates.isEmpty()) return
        updateState { state ->
            val current = snapshotOf(state)
            val validUpdates = updates.filterValues { update ->
                isCurrentPublication(update.identity) && current.assets == update.identity.assets
            }.mapValues { it.value.items }
            val nextItems = replaceDetailGroupItems(current.displayItems, validUpdates)
            if (nextItems === current.displayItems) state else withDisplayItems(state, nextItems)
        }
    }

    private fun mosaicLayoutSpecForSnapshot(snapshot: PhotoGridDetailLayoutSnapshot) =
        mosaicLayoutSpecForColumnCount(
            snapshot.availableWidth,
            snapshot.viewConfig.mosaicColumnCount
        )

    private fun cacheCurrentDisplayIfCompleteForCurrentSnapshot() {
        val snapshot = snapshotOf(getState())
        val layoutSpec = mosaicLayoutSpecForSnapshot(snapshot) ?: return
        cacheCurrentDisplayIfCompleteLocked(
            cacheKey = snapshot.displayCacheKey(assetRevision),
            keyedGroups = keyedGroupsForSnapshot(snapshot, layoutSpec)
        )
    }

    private fun enqueueLayoutInvalidation(
        debounce: Boolean = false,
        block: suspend () -> Boolean
    ) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            applyLayoutInvalidation(debounce, block)
        }
    }

    private suspend fun applyLayoutInvalidation(
        debounce: Boolean = false,
        block: suspend () -> Boolean
    ) {
        sessionOperationRunner.runForOwner(ownerSessionEpoch) {
            mosaicRuntimeStateMutex.withLock {
                // Acquire the serialization boundary in call order, then
                // dispatch grouping/fingerprinting off the caller.
                withContext(backgroundDispatcher) {
                    if (block()) scheduleDisplayItems(debounce = debounce)
                }
            }
        }
    }

    private fun bumpAssetRevisionLocked(fingerprint: List<DetailGroupFingerprint>) {
        val previous = renderedGroupFingerprints
        assetRevision += 1
        renderedGroupFingerprints = fingerprint
        pendingSyncedContentRevision = false
        displayCache = null
        deferredMosaicGroupItems.clear()
        invalidateChangedGroupCachesLocked(previous, fingerprint)
    }

    private fun invalidateChangedGroupCachesLocked(
        previous: List<DetailGroupFingerprint>?,
        next: List<DetailGroupFingerprint>
    ) {
        val previousOrder = previous?.map { it.label }
        val nextOrder = next.map { it.label }
        // Display items include bucketIndex. If group order changes, cached
        // rows/Mosaic bands from unchanged labels may point at stale indexes.
        if (previous == null || previousOrder != nextOrder) {
            groupDisplayCache.clear()
            groupDisplayBandCache.clear()
            groupSectionGeometryCache.clear()
            runtimeGroupStates.clear()
            return
        }
        val changedIndexes = (0 until maxOf(previous.size, next.size))
            .filter { index -> previous.getOrNull(index) != next.getOrNull(index) }
            .toSet()
        if (changedIndexes.isEmpty()) return
        val staleKeys =
            (groupDisplayCache.keys + groupDisplayBandCache.keys + groupSectionGeometryCache.keys)
                .filter { it.bucketIndex in changedIndexes }
        staleKeys.forEach(groupDisplayCache::remove)
        staleKeys.forEach(groupDisplayBandCache::remove)
        staleKeys.forEach(groupSectionGeometryCache::remove)
        removeRuntimeGroupStatesLocked { it.bucketIndex in changedIndexes }
    }

    private fun removeRuntimeGroupStatesLocked(predicate: (DetailGroupDisplayCacheKey) -> Boolean) {
        runtimeGroupStates.keys.toList()
            .filter(predicate)
            .forEach(runtimeGroupStates::remove)
    }

    private fun clearLayoutCachesLocked() {
        displayCache = null
        resumeMosaicJob?.cancel()
        resumeMosaicJob = null
        deferredMosaicFlushJob?.cancel()
        deferredMosaicFlushJob = null
        groupDisplayCache.clear()
        groupDisplayBandCache.clear()
        groupSectionGeometryCache.clear()
        runtimeGroupStates.clear()
        deferredMosaicGroupItems.clear()
    }

    private suspend fun cancelObsoleteMosaicWorkForConfigPrepare() {
        mosaicRuntimeStateMutex.withLock {
            mosaicLayoutGeneration++
            layoutRunner.cancel()
            resumeMosaicJob?.cancel()
            resumeMosaicJob = null
            resumeRequestedAgain = false
            sleepingUntil = null
            deferredMosaicFlushJob?.cancel()
            deferredMosaicFlushJob = null
            mosaicWorkScheduler.cancelOwner(ownerKey)
            runtimeGroupStates.clear()
            deferredMosaicGroupItems.clear()
        }
    }

    private fun nextMosaicGroup(groups: List<KeyedAssetGroup>): KeyedAssetGroup {
        val visible = visibleBucketIndexes.toSet()
        return groups.minWith(compareBy<KeyedAssetGroup> {
            if (it.group.index in visible) 0 else 1
        }.thenBy { it.group.index })
    }

    private fun mosaicGroupRequestKey(groupIndex: Int): String = "group_$groupIndex"

    private fun persistentCacheLookup(
        snapshot: PhotoGridDetailLayoutSnapshot,
        cellHeight: Float,
        complete: Boolean = isPersistentCacheComplete()
    ): DetailMosaicCacheLookup? {
        val ownerType = cacheOwnerType ?: return null
        if (!snapshot.viewConfig.cacheMosaicResults || !complete) return null
        return DetailMosaicCacheLookup(
            ownerType = ownerType,
            ownerId = cacheOwnerId,
            groupSize = snapshot.groupSize,
            columnCount = snapshot.viewConfig.mosaicColumnCount,
            familiesKey = mosaicDisplayCacheFamiliesKey(snapshot.viewConfig.mosaicFamilies),
            availableWidthKey = mosaicDisplayCacheWidthKey(snapshot.availableWidth),
            cellHeightKey = mosaicDisplayCacheDimensionKey(cellHeight),
            maxRowHeightKey = mosaicDisplayCacheDimensionKey(snapshot.rowHeightBounds.max),
            spacingKey = mosaicDisplayCacheDimensionKey(GRID_SPACING_DP),
            displayVersion = DETAIL_MOSAIC_DISPLAY_CACHE_VERSION
        )
    }

    private fun mosaicSectionRequest(
        snapshot: PhotoGridDetailLayoutSnapshot,
        group: IndexedAssetGroup,
        assetFingerprint: String,
        layoutSpec: com.udnahc.immichgallery.domain.model.MosaicLayoutSpec,
        generation: Long
    ): MosaicSectionRequest {
        val ownerScope = when (cacheOwnerType) {
            DetailMosaicCacheOwnerType.PERSON -> MosaicOwnerScope.PERSON
            DetailMosaicCacheOwnerType.ALBUM,
            null -> MosaicOwnerScope.ALBUM
        }
        return MosaicSectionRequest(
            keyScope = MosaicKeyScope(
                owner = MosaicOwnerKey(ownerScope, cacheOwnerId.ifEmpty { ownerKey }),
                sectionKey = group.label.ifEmpty { "section_${group.index}" },
                columnCount = snapshot.viewConfig.mosaicColumnCount,
                familiesKey = mosaicDisplayCacheFamiliesKey(snapshot.viewConfig.mosaicFamilies),
                contentFingerprint = assetFingerprint,
                generation = generation
            ),
            assets = group.assets,
            bucketIndex = group.index,
            sectionLabel = group.label,
            assignmentLayoutSpec = layoutSpec,
            displayLayoutSpec = layoutSpec,
            spacing = GRID_SPACING_DP,
            maxRowHeight = snapshot.rowHeightBounds.max,
            enabledFamilies = snapshot.viewConfig.mosaicFamilies
        )
    }
}
