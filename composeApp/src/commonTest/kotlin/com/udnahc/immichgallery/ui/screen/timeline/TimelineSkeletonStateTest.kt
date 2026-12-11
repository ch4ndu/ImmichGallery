package com.udnahc.immichgallery.ui.screen.timeline

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.russhwolf.settings.Settings
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.AppDatabaseConstructor
import com.udnahc.immichgallery.data.local.dao.AssetDao
import com.udnahc.immichgallery.data.local.dao.SyncMetadataDao
import com.udnahc.immichgallery.data.local.dao.TimelineDao
import com.udnahc.immichgallery.data.local.dao.TimelineBucketVerificationRow
import com.udnahc.immichgallery.data.local.entity.SyncMetadataEntity
import com.udnahc.immichgallery.data.local.entity.TimelineBucketEntity
import com.udnahc.immichgallery.data.remote.TimelineApiCompatibilityException
import com.udnahc.immichgallery.data.remote.TimelineCompatibilityCategory
import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.data.repository.SessionOperationRejectedException
import com.udnahc.immichgallery.data.repository.SessionOperationStamp
import com.udnahc.immichgallery.data.repository.SessionStateRepository
import com.udnahc.immichgallery.data.repository.TimelineRepository
import com.udnahc.immichgallery.di.sharedModule
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncRequest
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetType
import com.udnahc.immichgallery.domain.model.GRID_SPACING_DP
import com.udnahc.immichgallery.domain.model.GeometryAlignedRange
import com.udnahc.immichgallery.domain.model.GeometryAlignedSection
import com.udnahc.immichgallery.domain.model.HeaderItem
import com.udnahc.immichgallery.domain.model.MosaicBandItem
import com.udnahc.immichgallery.domain.model.MosaicLayoutSpec
import com.udnahc.immichgallery.domain.model.MosaicRenderEngine
import com.udnahc.immichgallery.domain.model.MosaicSectionGeometryRange
import com.udnahc.immichgallery.domain.model.MosaicSectionState
import com.udnahc.immichgallery.domain.model.MosaicTemplateFamily
import com.udnahc.immichgallery.domain.model.PlaceholderItem
import com.udnahc.immichgallery.domain.model.RowItem
import com.udnahc.immichgallery.domain.model.RowItemKind
import com.udnahc.immichgallery.domain.model.TimelineBucketGeometrySummary
import com.udnahc.immichgallery.domain.model.TimelineBucketSyncResult
import com.udnahc.immichgallery.domain.model.TimelineCacheException
import com.udnahc.immichgallery.domain.model.TimelineGroupSize
import com.udnahc.immichgallery.domain.model.TimelineMosaicBucketSkeleton
import com.udnahc.immichgallery.domain.model.TimelineMosaicGeometryRequest
import com.udnahc.immichgallery.domain.model.TimelineMosaicGeometrySummary
import com.udnahc.immichgallery.domain.model.TimelineMosaicPrecomputeResult
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.model.buildMosaicAssignments
import com.udnahc.immichgallery.test.TestSettings
import com.udnahc.immichgallery.ui.model.ConnectionUiMessage
import com.udnahc.immichgallery.ui.model.TimelineUiMessage
import com.udnahc.immichgallery.ui.util.MosaicConfigPreparationCoordinator
import com.udnahc.immichgallery.ui.util.PlatformSyncActivityNotifier
import com.udnahc.immichgallery.ui.util.TimelineManualSyncStarter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TimelineSkeletonStateTest {
    @Test
    fun assignmentOnlyReadyChangeReplacesMemoizedFallbackRows() {
        val key = MosaicCacheKey("b", "s", 4, 0, "four")
        val assets = List(4) { index -> Asset("p$index", AssetType.IMAGE, "p.jpg", "", "", "") }
        val layout = MosaicLayoutSpec(4, 400f, 100f)
        val engine = MosaicRenderEngine()
        val cache = mutableMapOf<MosaicCacheKey, TimelineMosaicReadyMemo>()
        fun items(state: MosaicSectionState.Ready) = cache.readyItems(key, state, assets) {
            engine.projectReadySection(assets, state.assignments, 0, "s", layout, 0f, 500f)
        }

        val fallback = MosaicSectionState.Ready(emptyList())
        assertTrue(items(fallback).first() is RowItem)
        val packed = MosaicSectionState.Ready(buildMosaicAssignments(assets, layout, 0f))
        assertSame(fallback.displayRecords, packed.displayRecords)
        val projected = items(packed)
        assertTrue(projected.single() is MosaicBandItem)
        assertSame(projected, items(packed))
    }

    @Test
    fun revisionChangePrunesEveryObsoleteSectionOnlyInItsBucket() {
        val key = MosaicCacheKey("a", "month", 4, 0, "four")
        val otherSection = key.copy(sectionKey = "day")
        val otherBucket = key.copy(timeBucket = "b")
        val current = key.copy(assetRevision = 1)
        val state = MosaicSectionState.Ready(emptyList())
        val cache = mutableMapOf<MosaicCacheKey, TimelineMosaicReadyMemo>()
        for (entry in listOf(key, otherSection, otherBucket, current)) {
            cache.readyItems(entry, state, emptyList()) { emptyList() }
        }

        cache.pruneObsoleteRevisions(mapOf("a" to 1))
        assertEquals(setOf(current, otherBucket), cache.keys)
    }

    @Test
    fun retryAfterColdFailureBlocksUntilCompletionMarkerButWarmSkeletonRetryDoesNotWriteIt() = runTest {
        var markerWrites = 0
        val cold = TimelineColdSyncRecovery { markerWrites++ }
        cold.runAttempt { token ->
            cold.begin(token)
            assertFalse(cold.complete(token, publish = { error("failed to publish initial cache") }, afterMarker = {}))
        }
        assertEquals(TimelineUiMessage.CacheLoadFailed, cold.failure.value)
        assertFalse(cold.isBuilding.value)
        assertEquals(0, markerWrites)

        val prepared = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        cold.retry(
            syncJobActive = false,
            startColdSync = {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    cold.runAttempt { token ->
                        assertTrue(cold.complete(token, publish = { prepared.await() }, afterMarker = {}))
                    }
                    finished.complete(Unit)
                }
            },
            startManualSync = { error("A failed cold sync needs the blocking path") }
        )
        assertTrue(cold.isBuilding.value)
        assertEquals(0, markerWrites)
        prepared.complete(Unit)
        finished.await()
        assertEquals(1, markerWrites)
        assertFalse(cold.isBuilding.value)
        assertNull(cold.failure.value)

        val harness = coordinatorHarness()
        harness.skeletonState.value = harness.skeletonState.value.startingLoad(identity)
        assertTrue(harness.coordinator.failFullLoad(identity))
        cold.retry(
            syncJobActive = false,
            startColdSync = { error("A warm skeleton error cannot restart cold sync") },
            startManualSync = {
                assertNotNull(harness.coordinator.beginFullLoad(
                    identity, setOf("b"), true, emptyMap(), TimelineRuntimeGenerationSnapshot(0L, emptyMap())
                ))
            }
        )
        assertEquals(TimelineSkeletonLoadStatus.Loading, harness.skeletonState.value.status)
        assertFalse(cold.isBuilding.value)
        assertEquals(1, markerWrites)
    }

    @Test
    fun failedColdMarkerWriteIsLocalAndDismissalKeepsColdRetry() = runTest {
        val cold = TimelineColdSyncRecovery { error("test marker write failure") }
        cold.runAttempt { token ->
            cold.begin(token)
            assertFalse(cold.complete(token, publish = {}, afterMarker = { error("marker did not commit") }))
        }
        assertEquals(TimelineUiMessage.CacheLoadFailed, cold.failure.value)
        assertTrue(cold.dismissFailure(TimelineUiMessage.CacheLoadFailed))
        assertNull(cold.failure.value)

        var retried = false
        cold.retry(
            syncJobActive = false,
            startColdSync = { retried = true },
            startManualSync = { error("An incomplete cache needs a cold retry") }
        )
        assertTrue(retried)
    }

    @Test
    fun cancellingOlderColdBuildKeepsTheNewerBuildBlockingUntilItWritesTheMarker() = runTest {
        var markerWrites = 0
        val cold = TimelineColdSyncRecovery { markerWrites++ }
        val older = launch(start = CoroutineStart.UNDISPATCHED) {
            cold.runAttempt { token ->
                cold.begin(token)
                awaitCancellation()
            }
        }
        val releaseNewer = CompletableDeferred<Unit>()
        val newer = launch(start = CoroutineStart.UNDISPATCHED) {
            cold.runAttempt { token ->
                cold.begin(token)
                assertTrue(cold.complete(token, publish = { releaseNewer.await() }, afterMarker = {}))
            }
        }

        older.cancelAndJoin()

        assertTrue(newer.isActive)
        assertTrue(cold.isBuilding.value)
        assertNull(cold.failure.value)
        assertEquals(0, markerWrites)
        releaseNewer.complete(Unit)
        newer.join()
        assertFalse(cold.isBuilding.value)
        assertNull(cold.failure.value)
        assertEquals(1, markerWrites)
    }

    @Test
    fun rejectedColdRetryRestoresThePreviousErrorAndToolbarRefreshCompletesAfterReadmission() = runTest {
        val rejected = CompletableDeferred<Unit>()
        val deliverRejection = CompletableDeferred<Unit>()
        withColdSyncViewModel(wrapSessionRunner = { runner ->
            object : SessionOperationRunner by runner {
                override suspend fun <T> runStampedForOwner(
                    ownerEpoch: Long,
                    block: suspend (stamp: SessionOperationStamp) -> T
                ): T = try {
                    runner.runStampedForOwner(ownerEpoch, block)
                } catch (error: SessionOperationRejectedException) {
                    rejected.complete(Unit)
                    deliverRejection.await()
                    throw error
                }
            }
        }) { viewModel, metadataResults, marker, manualStart, session ->
            val incompatible = TimelineApiCompatibilityException(
                serverVersion = "1.142.0",
                endpoint = "/api/timeline/bucket",
                category = TimelineCompatibilityCategory.SHAPE
            )
            metadataResults.send(Result.failure(incompatible))
            val previousError = viewModel.buildError.first { it != null }
            assertEquals(ConnectionUiMessage.IncompatibleTimelineApi, previousError)
            viewModel.isBuilding.first { !it }
            assertNull(marker.value)

            val originalOwner = session.awaitAdmittedStamp().ownerEpoch
            assertFailsWith<IllegalStateException> {
                session.mutate {
                    viewModel.retryBuild()
                    rejected.await()
                    assertTrue(viewModel.isBuilding.value)
                    viewModel.buildError.first { it == null }
                    deliverRejection.complete(Unit)
                    viewModel.isBuilding.first { !it }
                    assertEquals(previousError, viewModel.buildError.first { it != null })
                    assertNull(marker.value)
                    assertFalse(manualStart.isCompleted)
                    error("logout failed")
                }
            }
            assertEquals(originalOwner, session.awaitAdmittedStamp().ownerEpoch)
            viewModel.refreshAll()

            assertTrue(viewModel.isBuilding.value)
            viewModel.buildError.first { it == null }
            assertNull(marker.value)
            metadataResults.send(Result.success(TimelineBucketSyncResult(emptyList())))
            viewModel.isBuilding.first { !it }
            assertEquals(TimelineRepository.SYNC_SCOPE_TIMELINE_COLD_COMPLETE, marker.value?.scope)
            assertFalse(manualStart.isCompleted)
            viewModel.refreshAll()
            manualStart.await()
        }
    }

    @Test
    fun retainedOwnerCanRestartACancelledMarkerReadAndRetryAnInterruptedColdBuild() = runTest {
        val markerReads = Channel<Job>()
        val releaseMarkerRead = CompletableDeferred<Unit>()
        withColdSyncViewModel(beforeColdMarkerRead = {
            markerReads.send(currentCoroutineContext().job)
            releaseMarkerRead.await()
        }) { viewModel, metadataResults, marker, manualStart, session ->
            val originalRead = markerReads.receive()
            val initialStamp = session.awaitAdmittedStamp()
            assertFalse(viewModel.isBuilding.value)
            assertNull(viewModel.buildError.value)

            viewModel.refreshAll()

            assertTrue(originalRead.isActive)
            assertFalse(manualStart.isCompleted)

            assertFailsWith<IllegalStateException> { session.mutate { error("logout failed") } }
            assertTrue(originalRead.isCancelled)
            val readmitted = session.awaitAdmittedStamp()
            assertEquals(initialStamp.ownerEpoch, readmitted.ownerEpoch)
            assertTrue(readmitted.generation > initialStamp.generation)
            assertNull(marker.value)

            releaseMarkerRead.complete(Unit)
            viewModel.refreshAll()
            markerReads.receive()
            viewModel.isBuilding.first { it }
            assertNull(marker.value)

            assertFailsWith<IllegalStateException> {
                session.mutate {
                    assertFalse(viewModel.isBuilding.value)
                    assertEquals(ConnectionUiMessage.NoConnectionToServer, viewModel.buildError.first { it != null })
                    assertNull(marker.value)
                    assertFalse(manualStart.isCompleted)
                    error("logout failed during the cold build")
                }
            }
            assertEquals(initialStamp.ownerEpoch, session.awaitAdmittedStamp().ownerEpoch)
            viewModel.retryBuild()
            markerReads.receive()
            viewModel.isBuilding.first { it }
            viewModel.buildError.first { it == null }
            metadataResults.send(Result.success(TimelineBucketSyncResult(emptyList())))
            viewModel.isBuilding.first { !it }
            assertEquals(TimelineRepository.SYNC_SCOPE_TIMELINE_COLD_COMPLETE, marker.value?.scope)
            assertNull(viewModel.buildError.value)
            assertFalse(manualStart.isCompleted)
        }
    }

    @Test
    fun startupMarkerReadFailureShowsLocalErrorBeforeRequestAndRetriesOnTheSameOwner() = runTest {
        val allowMarkerRead = CompletableDeferred<Unit>()
        withColdSyncViewModel(beforeColdMarkerRead = {
            if (!allowMarkerRead.isCompleted) {
                throw TimelineCacheException(IllegalStateException("test cold marker read failure"))
            }
        }) { viewModel, metadataResults, marker, manualStart, _ ->
            assertEquals(TimelineUiMessage.CacheLoadFailed, viewModel.buildError.first { it != null })
            assertFalse(viewModel.isBuilding.value)
            assertNull(marker.value)
            val catalog = Result.success(TimelineBucketSyncResult(emptyList()))
            assertTrue(metadataResults.trySend(catalog).isFailure)

            allowMarkerRead.complete(Unit)
            viewModel.refreshAll()
            viewModel.isBuilding.first { it }
            metadataResults.send(catalog)
            viewModel.isBuilding.first { !it }
            assertEquals(TimelineRepository.SYNC_SCOPE_TIMELINE_COLD_COMPLETE, marker.value?.scope)
            assertNull(viewModel.buildError.first { it == null })
            assertFalse(manualStart.isCompleted)
        }
    }

    @Test
    fun successfulColdEmptyBuildOpensBothSkeletonGroups() = runTest {
        withColdSyncViewModel(viewConfig = ViewConfig()) { viewModel, metadataResults, marker, _, _ ->
            viewModel.requestPersistedBucketGeometryForCachedBuckets().join()
            viewModel.refreshAll()
            viewModel.isBuilding.first { it }
            metadataResults.send(Result.success(TimelineBucketSyncResult(emptyList())))
            viewModel.isBuilding.first { !it }
            assertNotNull(marker.value)
            val built = viewModel.timelineSkeleton.value
            assertEquals(TimelineSkeletonLoadStatus.Loaded, built.status)
            assertTrue(built.buckets.isEmpty())

            viewModel.setGroupSize(TimelineGroupSize.DAY)
            val day = viewModel.timelineSkeleton.first {
                it.identity?.groupSize == TimelineGroupSize.DAY && it.status == TimelineSkeletonLoadStatus.Loaded
            }
            assertTrue(day.buckets.isEmpty())
        }
    }

    @Test
    fun siblingPrecomputeUsesLiveAssetRevisionsWhenCallerSnapshotCompetes() = runTest {
        val families = setOf(MosaicTemplateFamily.FOUR_TILE)
        val holdReloads = MutableStateFlow(false)
        withColdSyncViewModel(
            viewConfig = ViewConfig(mosaicFamilies = families),
            bucketObservations = flowOf(emptyList()),
            catalogVerification = flowOf(true),
            wrapSessionRunner = { runner ->
                object : SessionOperationRunner by runner {
                    override suspend fun <T> runForStamp(stamp: SessionOperationStamp, block: suspend () -> T): T {
                        if (holdReloads.value) awaitCancellation()
                        return runner.runForStamp(stamp, block)
                    }
                }
            }
        ) { viewModel, _, _, _, _ ->
            viewModel.state.first { it.isSourceReady && it.hasVerifiedCatalog }
            val active = assertNotNull(viewModel.timelineSkeleton.first {
                it.identity?.groupSize == TimelineGroupSize.MONTH
            }.identity)
            holdReloads.value = true
            // Supersede any startup read that entered before the reload hold.
            viewModel.requestPersistedBucketGeometryForCachedBuckets().cancelAndJoin()
            val bucket = "2026-01"
            val month = skeleton(bucket, 120f)
            val day = daySkeleton(bucket, 120f, 120f)
            viewModel.publishPrecomputedMosaicResult(
                result = TimelineMosaicPrecomputeResult(
                    successfulBucketIds = setOf(bucket),
                    failedBucketIds = emptySet(),
                    bucketSkeletonsByGroup = mapOf(TimelineGroupSize.MONTH to mapOf(bucket to month))
                ),
                primaryGroupSize = TimelineGroupSize.MONTH,
                columnCount = active.columnCount,
                families = families,
                geometryRequest = active.geometryRequest
            )
            viewModel.publishPrecomputedMosaicResult(
                result = TimelineMosaicPrecomputeResult(
                    successfulBucketIds = setOf(bucket),
                    failedBucketIds = emptySet(),
                    bucketSkeletonsByGroup = mapOf(TimelineGroupSize.DAY to mapOf(bucket to day))
                ),
                primaryGroupSize = TimelineGroupSize.DAY,
                columnCount = active.columnCount,
                families = families,
                geometryRequest = active.geometryRequest,
                assetRevisions = mapOf(bucket to 1)
            )
            assertEquals(TimelineSkeletonLoadStatus.Loaded, viewModel.timelineSkeleton.value.status)
            assertEquals(mapOf(bucket to month), viewModel.timelineSkeleton.value.buckets)

            viewModel.setGroupSize(TimelineGroupSize.DAY)
            val sibling = viewModel.timelineSkeleton.first { it.identity?.groupSize == TimelineGroupSize.DAY }
            assertEquals(TimelineSkeletonLoadStatus.Loaded, sibling.status)
            assertEquals(mapOf(bucket to day), sibling.buckets)
        }
    }

    @Test
    fun preparedSkeletonsRetainTheActiveAndLatestAlternatePairsAcrossWidthChurn() {
        val harness = coordinatorHarness()
        val coordinator = harness.coordinator
        val families = setOf(MosaicTemplateFamily.FOUR_TILE)
        val bucket = "2026-01"
        val groups = mapOf(
            TimelineGroupSize.MONTH to mapOf(bucket to skeleton(bucket, 120f)),
            TimelineGroupSize.DAY to mapOf(bucket to daySkeleton(bucket, 120f, 120f))
        )
        val identities = listOf(identity) + (1..8).map { index ->
            identity.copy(geometryRequest = identity.geometryRequest.copy(availableWidth = 400f + 32 * index))
        }
        for (prepared in identities) {
            coordinator.publishPrecomputedResult(
                summariesByGroup = emptyMap(),
                sectionSummariesByGroup = emptyMap(),
                skeletonsByGroup = groups,
                columnCount = prepared.columnCount,
                families = families,
                geometryRequest = prepared.geometryRequest,
                assetRevisions = emptyMap(),
                activeIdentity = identity,
                requiredBuckets = setOf(bucket),
                isSourceReady = true
            )
        }
        fun sibling(prepared: TimelineSkeletonIdentity) = dayIdentity.copy(geometryRequest = prepared.geometryRequest)
        for (prepared in listOf(identity, identities.last())) {
            assertTrue(coordinator.hasDualGroupPreparedCoverage(prepared, setOf(bucket), true, emptyMap()))
        }
        for (evicted in identities.drop(1).dropLast(1)) {
            assertNull(coordinator.currentPreparedSkeletonsForIdentity(evicted, emptyMap()))
            assertNull(coordinator.currentPreparedSkeletonsForIdentity(sibling(evicted), emptyMap()))
        }
        assertTrue(coordinator.restorePreparedForIdentity(dayIdentity, setOf(bucket), true, emptyMap()))
        assertEquals(dayIdentity, harness.skeletonState.value.identity)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal suspend fun TestScope.withColdSyncViewModel(
        beforeColdMarkerRead: suspend () -> Unit = {},
        wrapSessionRunner: (SessionOperationRunner) -> SessionOperationRunner = { it },
        viewConfig: ViewConfig = ViewConfig(mosaicEnabled = false),
        bucketObservations: Flow<List<TimelineBucketEntity>> = emptyFlow(),
        catalogVerification: Flow<Boolean> = flowOf(false),
        beforeOwnerCreation: (ViewModelStore, MosaicConfigPreparationCoordinator) -> Unit = { _, _ -> },
        database: AppDatabase = AppDatabaseConstructor.initialize(),
        verify: suspend (
            viewModel: TimelineViewModel,
            metadataResults: Channel<Result<TimelineBucketSyncResult>>,
            marker: StateFlow<SyncMetadataEntity?>,
            manualStart: Deferred<Unit>,
            session: SessionStateRepository
        ) -> Unit
    ) {
        val metadataResults = Channel<Result<TimelineBucketSyncResult>>()
        val marker = MutableStateFlow<SyncMetadataEntity?>(null)
        val manualStart = CompletableDeferred<Unit>()
        val client = HttpClient(MockEngine) { engine { addHandler { error("Unexpected HTTP request") } } }
        val graph = koinApplication {
            modules(sharedModule, module {
                single { database }
                single { client }
                single<Settings> { TestSettings() }
                single<TimelineDao> {
                    object : TimelineDao by database.timelineDao() {
                        override fun observeVerification(scopePrefix: String) =
                            combine(bucketObservations, catalogVerification) { buckets, verified ->
                                buckets.map { bucket ->
                                    TimelineBucketVerificationRow(bucket, null, null, verified)
                                }.ifEmpty { listOf(TimelineBucketVerificationRow(null, null, null, verified)) }
                            }
                    }
                }
                single<AssetDao> {
                    object : AssetDao by database.assetDao() {
                        override suspend fun getLoadedTimelineBuckets() = emptyList<String>()
                    }
                }
                single<SyncMetadataDao> {
                    object : SyncMetadataDao by database.syncMetadataDao() {
                        override suspend fun getLastSyncedAt(scope: String): Long? {
                            if (scope == TimelineRepository.SYNC_SCOPE_TIMELINE_COLD_COMPLETE) beforeColdMarkerRead()
                            return marker.value?.takeIf { it.scope == scope }?.lastSyncedAt
                        }

                        override suspend fun upsert(metadata: SyncMetadataEntity) {
                            marker.value = metadata
                        }
                    }
                }
                single<PlatformSyncActivityNotifier> {
                    object : PlatformSyncActivityNotifier {
                        override fun onActiveSyncCountChanged(activeCount: Int) = Unit
                    }
                }
                single<TimelineManualSyncStarter> {
                    object : TimelineManualSyncStarter {
                        override fun start(request: TimelineManualSyncRequest): Boolean {
                            manualStart.complete(Unit)
                            return true
                        }
                    }
                }
            })
        }
        val store = ViewModelStore()
        var ownerJob: Job? = null
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            graph.koin.get<ServerConfigRepository>().setViewConfig(viewConfig)
            beforeOwnerCreation(store, graph.koin.get<MosaicConfigPreparationCoordinator>())
            val factory = viewModelFactory {
                initializer<TimelineViewModel> {
                    with(graph.koin) {
                        TimelineViewModel(
                            getTimelineBucketsUseCase = get(),
                            getBucketAssetsUseCase = get(),
                            loadBucketAssetsAction = get(),
                            syncAllTimelineAssetsAction = get(),
                            prepareTimelineMosaicCacheAction = get(),
                            repairTimelineMosaicCacheAction = get(),
                            getTimelineMosaicCacheStatusUseCase = get(),
                            getTimelineMosaicSkeletonUseCase = get(),
                            overlayCoordinator = get(),
                            getTimelineGroupSizeUseCase = get(),
                            getTargetRowHeightUseCase = get(),
                            getViewConfigUseCase = get(),
                            setTimelineGroupSizeAction = get(),
                            setTargetRowHeightAction = get(),
                            setViewConfigAction = get(),
                            timelineMosaicDispatcherProvider = get(),
                            timelineManualSyncCoordinator = get(),
                            timelineManualSyncStarter = get(),
                            mosaicConfigPreparationCoordinator = get(),
                            syncActivityTracker = get(),
                            sessionOperationRunner = wrapSessionRunner(get()),
                            syncBucketMetadata = metadataResults::receive
                        )
                    }
                }
            }
            val viewModel = ViewModelProvider.create(store, factory)[TimelineViewModel::class]
            ownerJob = viewModel.viewModelScope.coroutineContext.job
            viewModel.setTimelineLayoutMetrics(400f, 600f, 4)
            val errorCollector = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                viewModel.buildError.collect { }
            }
            try {
                verify(viewModel, metadataResults, marker, manualStart, graph.koin.get<SessionStateRepository>())
            } finally {
                errorCollector.cancelAndJoin()
            }
        } finally {
            try {
                store.clear()
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    ownerJob?.join()
                }
            } finally {
                graph.close()
                client.close()
                Dispatchers.resetMain()
            }
        }
    }

    @Test
    fun gateStaysClosedUntilSkeletonForCurrentIdentityLoads() {
        val loading = TimelineSkeletonState().startingLoad(identity)

        assertFalse(timelineSkeletonGateOpen(loading, identity))
        assertTrue(timelineSkeletonGateOpen(loading, required = null))
        val loaded = loading.withLoadedBuckets(identity, mapOf("b" to skeleton("b", 100f)), null, emptyMap())
        assertTrue(timelineSkeletonGateOpen(loaded, identity))
        assertFalse(timelineSkeletonGateOpen(loaded, identity.copy(columnCount = 6)))
        assertFalse(timelineSkeletonGateOpen(loading.copy(status = TimelineSkeletonLoadStatus.Failed), identity))
    }

    @Test
    fun olderFullReadCannotOverwriteNewerBucketReload() {
        val loaded = TimelineSkeletonState().startingLoad(identity)
            .withLoadedBuckets(identity, mapOf("a" to skeleton("a", 100f)), null, emptyMap())
        val fullReadOrigin = loaded.bucketEpochs
        val reloading = loaded.withBumpedEpochs(setOf("a"))
        val reloaded = reloading.withLoadedBuckets(
            identity,
            mapOf("a" to skeleton("a", 200f)),
            setOf("a"),
            reloading.bucketEpochs
        )

        val afterStaleFullRead = reloaded.withLoadedBuckets(
            identity,
            mapOf("a" to skeleton("a", 100f), "b" to skeleton("b", 50f)),
            null,
            fullReadOrigin
        )

        assertEquals(200f, afterStaleFullRead.buckets.getValue("a").placeholderHeight)
        assertEquals(50f, afterStaleFullRead.buckets.getValue("b").placeholderHeight)
    }

    @Test
    fun bucketReloadRemovesBucketThatNoLongerValidates() {
        val loaded = TimelineSkeletonState().startingLoad(identity)
            .withLoadedBuckets(identity, mapOf("a" to skeleton("a", 100f)), null, emptyMap())
            .withBumpedEpochs(setOf("a"))

        val reloaded = loaded.withLoadedBuckets(identity, emptyMap(), setOf("a"), loaded.bucketEpochs)

        assertNull(reloaded.buckets["a"])
    }

    @Test
    fun readForPreviousIdentityIsIgnored() {
        val loaded = TimelineSkeletonState().startingLoad(identity.copy(columnCount = 6))

        val result = loaded.withLoadedBuckets(identity, mapOf("a" to skeleton("a", 100f)), null, emptyMap())

        assertEquals(loaded, result)
    }

    @Test
    fun contentTokenChangesWhenRangeBoundariesChangeWithEqualTotals() {
        val first = TimelineMosaicSectionGeometry(202f, listOf(range(0, 2, 100f), range(2, 2, 100f)))
        val second = TimelineMosaicSectionGeometry(202f, listOf(range(0, 3, 100f), range(3, 1, 100f)))

        assertTrue(first.contentToken != second.contentToken)
    }

    @Test
    fun daySkeletonEmitsFinalHeaderAndRangeKeys() {
        val skeleton = TimelineMosaicBucketSkeleton(
            timeBucket = "2026-01",
            assetCount = 5,
            placeholderHeight = 0f,
            sections = listOf(
                section("2026-01|day|2026-01-31", range(0, 2, 120f), range(2, 1, 80f)),
                section("2026-01|day|unknown-date", range(0, 2, 90f))
            )
        )

        val items = timelineSkeletonBucketItems("2026-01", 3, TimelineGroupSize.DAY, skeleton)

        assertEquals(
            listOf(
                "dh_2026-01_2026-01|day|2026-01-31",
                "mr_2026-01_2026-01|day|2026-01-31_0_2",
                "mr_2026-01_2026-01|day|2026-01-31_2_1",
                "dh_2026-01_2026-01|day|unknown-date",
                "mr_2026-01_2026-01|day|unknown-date_0_2"
            ),
            items.map { it.gridKey }
        )
        assertEquals(listOf(120f, 80f, 90f), items.filterIsInstance<PlaceholderItem>().map { it.estimatedHeight })
        assertTrue(items.filterIsInstance<HeaderItem>().all { it.assetGroupDisplayLabel != null })
    }

    @Test
    fun alignedItemsKeepPlaceholderKeyAndHeightWhenBandArrives() {
        val ranges = listOf(range(0, 2, 120f), range(2, 3, 80f))
        val band = MosaicBandItem(
            gridKey = "engine-key",
            bucketIndex = 0,
            sectionLabel = "s",
            tiles = emptyList(),
            bandHeight = 120f,
            sourceStartIndex = 0,
            sourceCount = 2
        )

        val pending = timelineGeometryAlignedItems(
            "2026-01", "s", 0, "s",
            GeometryAlignedSection(ranges.map { GeometryAlignedRange(it, null) })
        )
        val partial = timelineGeometryAlignedItems(
            "2026-01", "s", 0, "s",
            GeometryAlignedSection(listOf(GeometryAlignedRange(ranges[0], band), GeometryAlignedRange(ranges[1], null)))
        )

        assertEquals(pending.map { it.gridKey }, partial.map { it.gridKey })
        assertEquals(120f, (partial[0] as MosaicBandItem).bandHeight)
        assertEquals(80f, (partial[1] as PlaceholderItem).estimatedHeight)
    }

    @Test
    fun gateRequiresAllExpectedBucketsAndDoesNotOpenOnFailed() {
        val partialLoaded = TimelineSkeletonState()
            .startingLoad(identity)
            .withLoadedBuckets(identity, mapOf("a" to skeleton("a", 100f)), null, emptyMap())

        assertFalse(timelineSkeletonGateOpen(partialLoaded, identity, requiredBuckets = setOf("a", "b")))
        assertTrue(timelineSkeletonGateOpen(partialLoaded, identity, requiredBuckets = setOf("a")))

        val completeLoaded = partialLoaded.withLoadedBuckets(
            identity,
            mapOf("a" to skeleton("a", 100f), "b" to skeleton("b", 140f)),
            null,
            emptyMap()
        )
        assertTrue(timelineSkeletonGateOpen(completeLoaded, identity, requiredBuckets = setOf("a", "b")))

        val failedPartial = partialLoaded.copy(status = TimelineSkeletonLoadStatus.Failed)
        assertFalse(timelineSkeletonGateOpen(failedPartial, identity, requiredBuckets = setOf("a", "b")))
        assertFalse(timelineSkeletonGateOpen(failedPartial, identity, requiredBuckets = emptySet()))
    }

    @Test
    fun olderSkeletonReadCannotOverwriteNewerPrecomputeOrInvalidatedGeometry() {
        val harness = coordinatorHarness()
        val initialRevisions = mapOf("a" to 0, "b" to 0)
        val initialSnapshot = TimelineRuntimeGenerationSnapshot(
            globalGeneration = 1L,
            bucketGenerations = mapOf("a" to 1L, "b" to 1L)
        )

        val oldReadOrigin = assertNotNull(
            harness.coordinator.beginFullLoad(
                identity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                assetRevisions = initialRevisions,
                generationSnapshot = initialSnapshot
            )
        )

        // Bucket "a" changes while the old read is in flight: invalidate and publish R=1 geometry.
        harness.coordinator.invalidateBuckets(setOf("a"))
        val updatedRevisions = mapOf("a" to 1, "b" to 0)
        val updatedSnapshot = TimelineRuntimeGenerationSnapshot(
            globalGeneration = 1L,
            bucketGenerations = mapOf("a" to 2L, "b" to 1L)
        )
        harness.coordinator.publishPrecomputedResult(
            summariesByGroup = mapOf(
                TimelineGroupSize.MONTH to listOf(TimelineBucketGeometrySummary("a", 200f, 1)),
                TimelineGroupSize.DAY to listOf(TimelineBucketGeometrySummary("a", 230f, 2))
            ),
            sectionSummariesByGroup = mapOf(
                TimelineGroupSize.MONTH to listOf(sectionFor("a", "a|month", range(0, 1, 200f))),
                TimelineGroupSize.DAY to listOf(sectionFor("a", "a|day|2026-01-01", range(0, 1, 200f)))
            ),
            skeletonsByGroup = mapOf(
                TimelineGroupSize.MONTH to mapOf("a" to skeleton("a", 200f)),
                TimelineGroupSize.DAY to mapOf("a" to daySkeleton("a", 230f, 200f))
            ),
            columnCount = identity.columnCount,
            families = setOf(MosaicTemplateFamily.FOUR_TILE),
            geometryRequest = identity.geometryRequest,
            assetRevisions = updatedRevisions,
            activeIdentity = identity,
            requiredBuckets = setOf("a", "b"),
            isSourceReady = true
        )

        // Now the old read completes with stale R=0 data for "a" (100f) and valid R=0 data for "b" (140f).
        val completed = harness.coordinator.completeFullLoad(
            readOrigin = oldReadOrigin,
            primaryReadSkeletons = mapOf("a" to skeleton("a", 100f), "b" to skeleton("b", 140f)),
            siblingReadSkeletons = mapOf("a" to daySkeleton("a", 130f, 100f), "b" to daySkeleton("b", 170f, 140f)),
            activeIdentity = identity,
            requiredBuckets = setOf("a", "b"),
            isSourceReady = true,
            currentGenerationSnapshot = updatedSnapshot,
            currentAssetRevisions = updatedRevisions
        )

        assertTrue(completed)
        assertTrue(harness.timelineGeometryReady.value)
        assertEquals(TimelineSkeletonLoadStatus.Loaded, harness.skeletonState.value.status)
        assertEquals(200f, harness.skeletonState.value.buckets.getValue("a").placeholderHeight)
        assertEquals(140f, harness.skeletonState.value.buckets.getValue("b").placeholderHeight)

        val preparedMonth = assertNotNull(
            harness.coordinator.currentPreparedSkeletonsForIdentity(identity, updatedRevisions)
        )
        val preparedDay = assertNotNull(
            harness.coordinator.currentPreparedSkeletonsForIdentity(dayIdentity, updatedRevisions)
        )
        assertEquals(200f, preparedMonth.getValue("a").placeholderHeight)
        assertEquals(140f, preparedMonth.getValue("b").placeholderHeight)
        assertEquals(230f, preparedDay.getValue("a").placeholderHeight)
        assertEquals(170f, preparedDay.getValue("b").placeholderHeight)

        val monthBucketKeyA = MosaicCacheKey(
            timeBucket = "a",
            sectionKey = timelineBucketGeometrySectionKey("a", TimelineGroupSize.MONTH, identity.geometryRequest),
            columnCount = identity.columnCount,
            assetRevision = 1,
            familiesKey = identity.familiesKey
        )
        val staleMonthBucketKeyA = monthBucketKeyA.copy(assetRevision = 0)
        assertEquals(200f, harness.bucketGeometryStates.value[monthBucketKeyA])
        assertNull(harness.bucketGeometryStates.value[staleMonthBucketKeyA])
        assertTrue(monthBucketKeyA in harness.geometryReadyBuckets)
        assertFalse(staleMonthBucketKeyA in harness.geometryReadyBuckets)

        val monthSectionKeyA = MosaicCacheKey(
            timeBucket = "a",
            sectionKey = "a|month",
            columnCount = identity.columnCount,
            assetRevision = 1,
            familiesKey = identity.familiesKey
        )
        assertEquals(200f, harness.mosaicGeometryStates.value[monthSectionKeyA]?.placeholderHeight)
        assertNull(harness.mosaicGeometryStates.value[monthSectionKeyA.copy(assetRevision = 0)])
    }

    @Test
    fun bucketReloadEvictsRejectedBucketAcrossPreparedAndRuntimeGeometry() {
        val harness = coordinatorHarness()
        val revisions = mapOf("a" to 0, "b" to 0)
        val snapshot = TimelineRuntimeGenerationSnapshot(
            globalGeneration = 1L,
            bucketGenerations = mapOf("a" to 1L, "b" to 1L)
        )

        val readOrigin = assertNotNull(
            harness.coordinator.beginFullLoad(
                identity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        assertTrue(
            harness.coordinator.completeFullLoad(
                readOrigin = readOrigin,
                primaryReadSkeletons = mapOf("a" to skeleton("a", 100f), "b" to skeleton("b", 140f)),
                siblingReadSkeletons = mapOf("a" to daySkeleton("a", 130f, 100f), "b" to daySkeleton("b", 170f, 140f)),
                activeIdentity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                currentGenerationSnapshot = snapshot,
                currentAssetRevisions = revisions
            )
        )
        assertTrue(harness.timelineGeometryReady.value)

        // Reload bucket "a", and the repository rejects "a" (returns emptyMap()).
        val reloadOrigin = assertNotNull(
            harness.coordinator.beginBucketReload(
                identity = identity,
                timeBuckets = setOf("a"),
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        harness.coordinator.completeBucketReload(
            reloadOrigin = reloadOrigin,
            primaryReloadSkeletons = emptyMap(),
            siblingReloadSkeletons = emptyMap(),
            activeIdentity = identity,
            requiredBuckets = setOf("a", "b"),
            isSourceReady = true,
            currentGenerationSnapshot = snapshot,
            currentAssetRevisions = revisions
        )

        assertNull(harness.skeletonState.value.buckets["a"])
        assertEquals(140f, harness.skeletonState.value.buckets.getValue("b").placeholderHeight)
        assertFalse(harness.timelineGeometryReady.value)
        assertFalse(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a", "b")))

        assertNull(harness.coordinator.currentPreparedSkeletonsForIdentity(identity, revisions)?.get("a"))
        assertNull(harness.coordinator.currentPreparedSkeletonsForIdentity(dayIdentity, revisions)?.get("a"))
        assertTrue(harness.bucketGeometryStates.value.keys.none { it.timeBucket == "a" })
        assertTrue(harness.mosaicGeometryStates.value.keys.none { it.timeBucket == "a" })
        assertTrue(harness.geometryReadyBuckets.none { it.timeBucket == "a" })

        // Switching away to DAY and back to MONTH cannot resurrect the rejected bucket "a".
        assertFalse(harness.coordinator.restorePreparedForIdentity(dayIdentity, setOf("a", "b"), true, revisions))
        assertFalse(harness.coordinator.restorePreparedForIdentity(identity, setOf("a", "b"), true, revisions))
    }

    @Test
    fun fullLoadRequiresDualGroupCompletenessBeforeOpeningReadiness() {
        val harness = coordinatorHarness()
        val revisions = mapOf("a" to 0, "b" to 0)
        val snapshot = TimelineRuntimeGenerationSnapshot(
            globalGeneration = 1L,
            bucketGenerations = mapOf("a" to 1L, "b" to 1L)
        )

        // Case 1: MONTH complete, DAY missing "b" and DAY repair fails -> not ready, gate closed.
        val origin1 = assertNotNull(
            harness.coordinator.beginFullLoad(
                identity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        val repairOrigin1 = assertNotNull(
            harness.coordinator.captureRepairOrigin(
                readOrigin = origin1,
                missingBuckets = setOf("b"),
                activeIdentity = identity,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        val complete1 = harness.coordinator.completeFullLoad(
            readOrigin = origin1,
            primaryReadSkeletons = mapOf("a" to skeleton("a", 100f), "b" to skeleton("b", 140f)),
            siblingReadSkeletons = mapOf("a" to daySkeleton("a", 130f, 100f)),
            repairOrigin = repairOrigin1,
            repairedPrimarySkeletons = mapOf("b" to skeleton("b", 140f)),
            repairedSiblingSkeletons = emptyMap(),
            activeIdentity = identity,
            requiredBuckets = setOf("a", "b"),
            isSourceReady = true,
            currentGenerationSnapshot = snapshot,
            currentAssetRevisions = revisions
        )
        assertFalse(complete1)
        assertFalse(harness.timelineGeometryReady.value)
        assertEquals(TimelineSkeletonLoadStatus.Failed, harness.skeletonState.value.status)
        assertFalse(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a", "b")))
        assertFalse(harness.coordinator.restorePreparedForIdentity(dayIdentity, setOf("a", "b"), true, revisions))

        // Case 2: Primary partial repair failure -> not ready, gate closed.
        val origin2 = assertNotNull(
            harness.coordinator.beginFullLoad(
                identity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        val repairOrigin2 = assertNotNull(
            harness.coordinator.captureRepairOrigin(
                readOrigin = origin2,
                missingBuckets = setOf("a", "b"),
                activeIdentity = identity,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        val complete2 = harness.coordinator.completeFullLoad(
            readOrigin = origin2,
            primaryReadSkeletons = emptyMap(),
            siblingReadSkeletons = emptyMap(),
            repairOrigin = repairOrigin2,
            repairedPrimarySkeletons = mapOf("a" to skeleton("a", 100f)),
            repairedSiblingSkeletons = mapOf("a" to daySkeleton("a", 130f, 100f), "b" to daySkeleton("b", 170f, 140f)),
            activeIdentity = identity,
            requiredBuckets = setOf("a", "b"),
            isSourceReady = true,
            currentGenerationSnapshot = snapshot,
            currentAssetRevisions = revisions
        )
        assertFalse(complete2)
        assertFalse(harness.timelineGeometryReady.value)
        assertEquals(TimelineSkeletonLoadStatus.Failed, harness.skeletonState.value.status)
        assertFalse(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a", "b")))

        // Case 3: Both MONTH and DAY complete after repair -> ready, gate open, and DAY switch restores immediately.
        val origin3 = assertNotNull(
            harness.coordinator.beginFullLoad(
                identity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        val repairOrigin3 = assertNotNull(
            harness.coordinator.captureRepairOrigin(
                readOrigin = origin3,
                missingBuckets = setOf("b"),
                activeIdentity = identity,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        val complete3 = harness.coordinator.completeFullLoad(
            readOrigin = origin3,
            primaryReadSkeletons = mapOf("a" to skeleton("a", 100f)),
            siblingReadSkeletons = mapOf("a" to daySkeleton("a", 130f, 100f)),
            repairOrigin = repairOrigin3,
            repairedPrimarySkeletons = mapOf("b" to skeleton("b", 140f)),
            repairedSiblingSkeletons = mapOf("b" to daySkeleton("b", 170f, 140f)),
            activeIdentity = identity,
            requiredBuckets = setOf("a", "b"),
            isSourceReady = true,
            currentGenerationSnapshot = snapshot,
            currentAssetRevisions = revisions
        )
        assertTrue(complete3)
        assertTrue(harness.timelineGeometryReady.value)
        assertEquals(TimelineSkeletonLoadStatus.Loaded, harness.skeletonState.value.status)
        assertTrue(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a", "b")))
        assertTrue(harness.coordinator.restorePreparedForIdentity(dayIdentity, setOf("a", "b"), true, revisions))
        assertEquals(dayIdentity, harness.skeletonState.value.identity)
        assertTrue(timelineSkeletonGateOpen(harness.skeletonState.value, dayIdentity, setOf("a", "b")))
    }

    @Test
    fun invalidateBucketsClosesBothGeometryReadyAndSkeletonGateForRequiredBucket() {
        val harness = coordinatorHarness()
        val revisions = mapOf("a" to 0, "b" to 0)
        val snapshot = TimelineRuntimeGenerationSnapshot(
            globalGeneration = 1L,
            bucketGenerations = mapOf("a" to 1L, "b" to 1L)
        )
        val readOrigin = assertNotNull(
            harness.coordinator.beginFullLoad(
                identity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        assertTrue(
            harness.coordinator.completeFullLoad(
                readOrigin = readOrigin,
                primaryReadSkeletons = mapOf("a" to skeleton("a", 100f), "b" to skeleton("b", 140f)),
                siblingReadSkeletons = mapOf("a" to daySkeleton("a", 130f, 100f), "b" to daySkeleton("b", 170f, 140f)),
                activeIdentity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                currentGenerationSnapshot = snapshot,
                currentAssetRevisions = revisions
            )
        )
        assertTrue(harness.timelineGeometryReady.value)
        assertTrue(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a", "b")))

        harness.coordinator.invalidateBuckets(
            timeBuckets = setOf("a"),
            requiredBuckets = setOf("a", "b"),
            isSourceReady = true,
            assetRevisions = revisions
        )

        assertFalse(harness.timelineGeometryReady.value)
        assertEquals(TimelineSkeletonLoadStatus.Loading, harness.skeletonState.value.status)
        assertNull(harness.skeletonState.value.buckets["a"])
        assertEquals(140f, harness.skeletonState.value.buckets.getValue("b").placeholderHeight)
        assertFalse(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a", "b")))
        assertTrue(
            shouldRepairTimelineSkeletonAfterSync(
                skeletonIdentity = identity,
                skeletonState = harness.skeletonState.value,
                timelineGeometryReady = harness.timelineGeometryReady.value,
                requiredBuckets = setOf("a", "b")
            )
        )
    }

    @Test
    fun bucketReloadWithRejectedDaySiblingClosesBothGeometryReadyAndSkeletonGate() {
        val harness = coordinatorHarness()
        val revisions = mapOf("a" to 0, "b" to 0)
        val snapshot = TimelineRuntimeGenerationSnapshot(
            globalGeneration = 1L,
            bucketGenerations = mapOf("a" to 1L, "b" to 1L)
        )
        val readOrigin = assertNotNull(
            harness.coordinator.beginFullLoad(
                identity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        assertTrue(
            harness.coordinator.completeFullLoad(
                readOrigin = readOrigin,
                primaryReadSkeletons = mapOf("a" to skeleton("a", 100f), "b" to skeleton("b", 140f)),
                siblingReadSkeletons = mapOf("a" to daySkeleton("a", 130f, 100f), "b" to daySkeleton("b", 170f, 140f)),
                activeIdentity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                currentGenerationSnapshot = snapshot,
                currentAssetRevisions = revisions
            )
        )
        assertTrue(harness.timelineGeometryReady.value)
        assertTrue(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a", "b")))

        val reloadOrigin = assertNotNull(
            harness.coordinator.beginBucketReload(
                identity = identity,
                timeBuckets = setOf("a"),
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        val reloadCompleted = harness.coordinator.completeBucketReload(
            reloadOrigin = reloadOrigin,
            primaryReloadSkeletons = mapOf("a" to skeleton("a", 110f)),
            siblingReloadSkeletons = emptyMap(),
            activeIdentity = identity,
            requiredBuckets = setOf("a", "b"),
            isSourceReady = true,
            currentGenerationSnapshot = snapshot,
            currentAssetRevisions = revisions
        )

        assertFalse(reloadCompleted)
        assertFalse(harness.timelineGeometryReady.value)
        assertEquals(TimelineSkeletonLoadStatus.Loading, harness.skeletonState.value.status)
        assertFalse(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a", "b")))
        assertTrue(
            shouldRepairTimelineSkeletonAfterSync(
                skeletonIdentity = identity,
                skeletonState = harness.skeletonState.value,
                timelineGeometryReady = harness.timelineGeometryReady.value,
                requiredBuckets = setOf("a", "b")
            )
        )
    }

    @Test
    fun failedDualGroupPrepareRequestsSyncRepairAndRecoversWithUnchangedAssetRevisions() {
        val harness = coordinatorHarness()
        val revisions = mapOf("a" to 0, "b" to 0)
        val snapshot = TimelineRuntimeGenerationSnapshot(
            globalGeneration = 1L,
            bucketGenerations = mapOf("a" to 1L, "b" to 1L)
        )

        // Initial load: MONTH succeeds, DAY fails for "b".
        val origin1 = assertNotNull(
            harness.coordinator.beginFullLoad(
                identity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        val repair1 = assertNotNull(
            harness.coordinator.captureRepairOrigin(
                readOrigin = origin1,
                missingBuckets = setOf("b"),
                activeIdentity = identity,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        assertFalse(
            harness.coordinator.completeFullLoad(
                readOrigin = origin1,
                primaryReadSkeletons = mapOf("a" to skeleton("a", 100f), "b" to skeleton("b", 140f)),
                siblingReadSkeletons = mapOf("a" to daySkeleton("a", 130f, 100f)),
                repairOrigin = repair1,
                repairedPrimarySkeletons = mapOf("b" to skeleton("b", 140f)),
                repairedSiblingSkeletons = emptyMap(),
                activeIdentity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                currentGenerationSnapshot = snapshot,
                currentAssetRevisions = revisions
            )
        )
        assertTrue(harness.coordinator.failFullLoad(identity))
        assertEquals(TimelineSkeletonLoadStatus.Failed, harness.skeletonState.value.status)
        assertFalse(harness.timelineGeometryReady.value)
        assertFalse(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a", "b")))

        // No-op manual refresh (unchanged assetRevisions) still detects that skeleton repair is required.
        assertTrue(
            shouldRepairTimelineSkeletonAfterSync(
                skeletonIdentity = identity,
                skeletonState = harness.skeletonState.value,
                timelineGeometryReady = harness.timelineGeometryReady.value,
                requiredBuckets = setOf("a", "b")
            )
        )

        // Retry with unchanged revisions repairs "b" for DAY and reopens the gate.
        val origin2 = assertNotNull(
            harness.coordinator.beginFullLoad(
                identity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        val repair2 = assertNotNull(
            harness.coordinator.captureRepairOrigin(
                readOrigin = origin2,
                missingBuckets = setOf("b"),
                activeIdentity = identity,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        assertTrue(
            harness.coordinator.completeFullLoad(
                readOrigin = origin2,
                primaryReadSkeletons = mapOf("a" to skeleton("a", 100f), "b" to skeleton("b", 140f)),
                siblingReadSkeletons = mapOf("a" to daySkeleton("a", 130f, 100f)),
                repairOrigin = repair2,
                repairedPrimarySkeletons = mapOf("b" to skeleton("b", 140f)),
                repairedSiblingSkeletons = mapOf("b" to daySkeleton("b", 170f, 140f)),
                activeIdentity = identity,
                requiredBuckets = setOf("a", "b"),
                isSourceReady = true,
                currentGenerationSnapshot = snapshot,
                currentAssetRevisions = revisions
            )
        )
        assertEquals(TimelineSkeletonLoadStatus.Loaded, harness.skeletonState.value.status)
        assertTrue(harness.timelineGeometryReady.value)
        assertTrue(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a", "b")))
        assertFalse(
            shouldRepairTimelineSkeletonAfterSync(
                skeletonIdentity = identity,
                skeletonState = harness.skeletonState.value,
                timelineGeometryReady = harness.timelineGeometryReady.value,
                requiredBuckets = setOf("a", "b")
            )
        )
    }

    @Test
    fun delayedFailureCleanupAfterConcurrentPrecomputeSuccessDoesNotClobberLoadedState() {
        val harness = coordinatorHarness()
        val revisions = mapOf("a" to 0)
        val snapshot = TimelineRuntimeGenerationSnapshot(
            globalGeneration = 1L,
            bucketGenerations = mapOf("a" to 1L)
        )

        // Start a full load that later fails/aborts before completeFullLoad.
        val readOrigin = assertNotNull(
            harness.coordinator.beginFullLoad(
                identity = identity,
                requiredBuckets = setOf("a"),
                isSourceReady = true,
                assetRevisions = revisions,
                generationSnapshot = snapshot
            )
        )
        assertFalse(harness.timelineGeometryReady.value)
        assertEquals(TimelineSkeletonLoadStatus.Loading, harness.skeletonState.value.status)

        // While failure cleanup is delayed, a concurrent precompute publishes complete dual-group geometry.
        val missing = harness.coordinator.publishPrecomputedResult(
            summariesByGroup = mapOf(
                TimelineGroupSize.MONTH to listOf(TimelineBucketGeometrySummary("a", 120f, 1)),
                TimelineGroupSize.DAY to listOf(TimelineBucketGeometrySummary("a", 150f, 2))
            ),
            sectionSummariesByGroup = mapOf(
                TimelineGroupSize.MONTH to listOf(sectionFor("a", "a|month", range(0, 1, 120f))),
                TimelineGroupSize.DAY to listOf(sectionFor("a", "a|day|2026-01-01", range(0, 1, 120f)))
            ),
            skeletonsByGroup = mapOf(
                TimelineGroupSize.MONTH to mapOf("a" to skeleton("a", 120f)),
                TimelineGroupSize.DAY to mapOf("a" to daySkeleton("a", 150f, 120f))
            ),
            columnCount = identity.columnCount,
            families = setOf(MosaicTemplateFamily.FOUR_TILE),
            geometryRequest = identity.geometryRequest,
            assetRevisions = revisions,
            activeIdentity = identity,
            requiredBuckets = setOf("a"),
            isSourceReady = true
        )
        assertTrue(missing.isEmpty())
        assertTrue(harness.timelineGeometryReady.value)
        assertEquals(TimelineSkeletonLoadStatus.Loaded, harness.skeletonState.value.status)
        assertTrue(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a")))

        // Delayed failure cleanup now runs under the mutex: it must be a no-op and preserve Loaded + ready.
        val markedFailed = harness.coordinator.failFullLoad(
            identity = readOrigin.identity,
            expectedGlobalGeneration = readOrigin.globalGeneration,
            currentGlobalGeneration = snapshot.globalGeneration
        )
        assertFalse(markedFailed)
        assertTrue(harness.timelineGeometryReady.value)
        assertEquals(TimelineSkeletonLoadStatus.Loaded, harness.skeletonState.value.status)
        assertTrue(timelineSkeletonGateOpen(harness.skeletonState.value, identity, setOf("a")))
    }

    @Test
    fun alignedItemsForceExactRangeHeightOnBandAndFallbackRow() {
        val ranges = listOf(range(0, 2, 120.5f), range(2, 3, 80.25f))
        val bandWithDriftedHeight = MosaicBandItem(
            gridKey = "engine-key",
            bucketIndex = 0,
            sectionLabel = "s",
            tiles = emptyList(),
            bandHeight = 120.1f,
            sourceStartIndex = 0,
            sourceCount = 2
        )
        val fallbackRowWithDriftedHeight = RowItem(
            gridKey = "fallback-key",
            bucketIndex = 0,
            sectionLabel = "s",
            photos = emptyList(),
            rowHeight = 80.0f,
            isComplete = false,
            kind = RowItemKind.MOSAIC_FALLBACK,
            sourceStartIndex = 2,
            sourceCount = 3
        )

        val aligned = timelineGeometryAlignedItems(
            "2026-01",
            "s",
            0,
            "s",
            GeometryAlignedSection(
                listOf(
                    GeometryAlignedRange(ranges[0], bandWithDriftedHeight),
                    GeometryAlignedRange(ranges[1], fallbackRowWithDriftedHeight)
                )
            )
        )

        assertEquals(120.5f, (aligned[0] as MosaicBandItem).bandHeight)
        assertEquals(80.25f, (aligned[1] as RowItem).rowHeight)
    }

    private val identity = TimelineSkeletonIdentity(
        groupSize = TimelineGroupSize.MONTH,
        columnCount = 4,
        familiesKey = mosaicFamiliesKey(setOf(MosaicTemplateFamily.FOUR_TILE)),
        geometryRequest = TimelineMosaicGeometryRequest(400f, 1000f, GRID_SPACING_DP),
        groupingZoneId = ""
    )

    private val dayIdentity = TimelineSkeletonIdentity(
        groupSize = TimelineGroupSize.DAY,
        columnCount = 4,
        familiesKey = mosaicFamiliesKey(setOf(MosaicTemplateFamily.FOUR_TILE)),
        geometryRequest = TimelineMosaicGeometryRequest(400f, 1000f, GRID_SPACING_DP),
        groupingZoneId = "UTC"
    )

    private class CoordinatorHarness {
        val skeletonState = MutableStateFlow(TimelineSkeletonState())
        val bucketGeometryStates = MutableStateFlow<Map<MosaicCacheKey, Float>>(emptyMap())
        val mosaicGeometryStates = MutableStateFlow<Map<MosaicCacheKey, TimelineMosaicSectionGeometry>>(emptyMap())
        val timelineGeometryReady = MutableStateFlow(false)
        var geometryReadyBuckets: Set<MosaicCacheKey> = emptySet()
        val coordinator = TimelinePreparedGeometryCoordinator(
            skeletonState = skeletonState,
            bucketGeometryStates = bucketGeometryStates,
            mosaicGeometryStates = mosaicGeometryStates,
            timelineGeometryReady = timelineGeometryReady,
            updateGeometryReadyBuckets = { transform ->
                geometryReadyBuckets = transform(geometryReadyBuckets)
            },
            groupingZoneIdResolver = { group -> if (group == TimelineGroupSize.DAY) "UTC" else "" }
        )
    }

    private fun coordinatorHarness() = CoordinatorHarness()

    private fun range(start: Int, count: Int, height: Float) =
        MosaicSectionGeometryRange(sourceStartIndex = start, sourceCount = count, height = height)

    private fun section(sectionKey: String, vararg ranges: MosaicSectionGeometryRange) =
        sectionFor("2026-01", sectionKey, *ranges)

    private fun sectionFor(timeBucket: String, sectionKey: String, vararg ranges: MosaicSectionGeometryRange) =
        TimelineMosaicGeometrySummary(
            timeBucket = timeBucket,
            sectionKey = sectionKey,
            placeholderHeight = ranges.sumOf { it.height.toDouble() }.toFloat(),
            displayItemCount = ranges.size,
            ranges = ranges.toList()
        )

    private fun skeleton(timeBucket: String, height: Float) =
        TimelineMosaicBucketSkeleton(
            timeBucket = timeBucket,
            assetCount = 1,
            placeholderHeight = height,
            sections = listOf(sectionFor(timeBucket, "$timeBucket|month", range(0, 1, height)))
        )

    private fun daySkeleton(timeBucket: String, bucketHeight: Float, sectionHeight: Float) =
        TimelineMosaicBucketSkeleton(
            timeBucket = timeBucket,
            assetCount = 1,
            placeholderHeight = bucketHeight,
            sections = listOf(sectionFor(timeBucket, "$timeBucket|day|2026-01-01", range(0, 1, sectionHeight)))
        )
}
