package com.udnahc.immichgallery.data.repository

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.udnahc.immichgallery.data.local.dao.TIMELINE_MONTH_SCOPE_PREFIX
import com.udnahc.immichgallery.data.local.entity.AssetEditRevisionEntity
import com.udnahc.immichgallery.data.local.entity.SyncMetadataEntity
import com.udnahc.immichgallery.data.local.entity.TimelineAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.TimelineBucketSnapshotEntity
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.domain.model.TimelinePageIndex
import com.udnahc.immichgallery.domain.usecase.timeline.GetBucketAssetsUseCase
import com.udnahc.immichgallery.ui.screen.timeline.TimelineViewModel
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimelineRepositoryJvmTest {
    @Test
    fun acceptedDestinationWinsInEitherDirectionEvenWhenItsVisibleRowsAlreadyMatch() = runTest {
        val source = "2026-03"
        for (destination in listOf("2026-01", "2026-04")) {
            TimelineUpgradeFixture(verifiedMonthKey = destination).use { fixture ->
                val initial = fixture.graph.koin.get<TimelineRepository>()
                initial.syncBuckets().getOrThrow()
                initial.syncBucketAssets("2026-02").getOrThrow()
                initial.syncBucketAssets(destination).getOrThrow()
                fixture.seedCompetingMonth(source)
                fixture.online = false
                fixture.reopen()
                val timeline = fixture.graph.koin.get<TimelineRepository>()
                val assets = fixture.database.assetDao()
                val dao = fixture.database.timelineDao()
                val first = timeline.observeVerification().first()
                val sourceWins = source < destination
                val sourceIds = if (sourceWins) listOf("after", "sibling") else listOf("sibling")
                val destinationIds = if (sourceWins) listOf("before") else listOf("after", "before")
                assertEquals(listOf(sourceIds.size, 0, destinationIds.size), first.buckets.map { it.count })
                assertEquals(sourceIds, timeline.getAssetsForBucket(source).map { it.id })
                assertEquals(destinationIds, timeline.getAssetsForBucket(destination).map { it.id })
                assertEquals(sourceIds.size, assets.getTimelineAssetCount(source))
                val bulk = assets.getTimelineAssetsForBuckets(listOf(source, destination))
                assertEquals(sourceIds, bulk.getValue(source).map { it.id })
                assertEquals(destinationIds, bulk.getValue(destination).map { it.id })
                assertEquals(orderedAssetsFingerprint(bulk.getValue(source)), first.fingerprints[source])
                assertEquals(orderedAssetsFingerprint(bulk.getValue(destination)), first.fingerprints[destination])
                assertEquals(setOf(source, destination), assets.getTimelineBucketsForAssetIds(listOf("after")).toSet())

                fixture.online = true
                assertEquals(sourceWins, timeline.syncBucketAssets(destination).getOrThrow().changed)
                assertTrue(timeline.syncBucketAssets(source).isFailure)
                assertEquals(listOf(destination), assets.getTimelineBucketsForAssetIds(listOf("after")))
                assertEquals(listOf("sibling"), timeline.getAssetsForBucket(source).map { it.id })
                assertEquals(1, timeline.getBucketSnapshot(source).expectedCount)
                assertEquals(listOf("after", "before"), timeline.getAssetsForBucket(destination).map { it.id })
                assertEquals(80, dao.getBucketAssetCount(source))
                assertEquals(7L, fixture.database.syncMetadataDao().getLastSyncedAt(TIMELINE_MONTH_SCOPE_PREFIX + source))

                val buckets = timeline.getVerifiedBuckets()
                val pages = TimelinePageIndex(listOf(0, 1, 1), listOf(1, 0, 2), totalPages = 3)
                val lookup = fixture.graph.koin.get<GetBucketAssetsUseCase>()
                assertEquals(0, lookup.verifiedPage("sibling", buckets, pages))
                assertEquals(1, lookup.verifiedPage("after", buckets, pages))
                assertEquals(2, lookup.verifiedPage("before", buckets, pages))
                assertNull(lookup.verifiedPage("absent", buckets, pages))
                assertFailsWith<IllegalStateException> {
                    lookup.verifiedPage("after", buckets, pages.copy(bucketPageCounts = listOf(1, 0, 1)))
                }
            }
        }
    }

    @Test
    fun emptyOwnerRefreshRevealsOldFallbackEvenIfSiblingFailsAndReopensOffline() = runTest {
        TimelineUpgradeFixture().use { fixture ->
            fixture.verifyPartialTimeline()
            val owner = "2026-02"
            val sibling = "2026-03"
            val dao = fixture.database.timelineDao()
            dao.replaceBucketRefs("2026-01", listOf(TimelineAssetCrossRef("2026-01", "before", 1)))
            dao.replaceBucketRefs(owner, listOf(TimelineAssetCrossRef(owner, "after", 0)))
            fixture.database.assetDao().refreshTimelineBucketSnapshots(listOf("2026-01", owner))
            fixture.seedCompetingMonth(sibling)
            fixture.reopen()
            val timeline = fixture.graph.koin.get<TimelineRepository>()
            assertEquals(listOf(1, 1, 1), timeline.observeBuckets().first().map { it.count })
            assertTrue(timeline.syncBucketAssets(sibling).isFailure)
            assertTrue(timeline.syncBucketAssets(owner).getOrThrow().changed)
            fixture.online = false
            fixture.reopen()
            val offline = fixture.graph.koin.get<TimelineRepository>()
            assertEquals(listOf(2, 0, 1), offline.observeBuckets().first().map { it.count })
            assertEquals(0, offline.getBucketSnapshot(owner).expectedCount)
            assertEquals(listOf("after", "sibling"), offline.getAssetsForBucket(sibling).map { it.id })
            assertEquals(listOf("before"), offline.getAssetsForBucket("2026-01").map { it.id })
        }
    }

    @Test
    fun missingSiblingStaysUnreadableDuringSuppressionAndDestinationRefresh() = runTest {
        TimelineUpgradeFixture().use { fixture ->
            val month = "2026-03"
            fixture.verifyPartialTimeline()
            fixture.seedCompetingMonth(month)
            val dao = fixture.database.timelineDao()
            val snapshot = dao.getVerifiedBucketSnapshots(listOf(month)).single()
            dao.replaceBucketRefs(month, listOf(TimelineAssetCrossRef(month, "after", 0)))
            fixture.online = false
            fixture.reopen()
            val timeline = fixture.graph.koin.get<TimelineRepository>()
            assertNull(timeline.getVerifiedBucketSnapshot(month))
            val reopened = fixture.database.timelineDao()
            assertEquals(snapshot, reopened.getVerifiedBucketSnapshots(listOf(month)).single())

            reopened.upsertTimelineRefs(listOf(TimelineAssetCrossRef(month, "sibling", 1)))
            assertEquals(listOf("sibling"), timeline.getAssetsForBucket(month).map { it.id })
            val corrected = reopened.getVerifiedBucketSnapshots(listOf(month)).single()
            reopened.replaceBucketRefs(month, listOf(TimelineAssetCrossRef(month, "after", 0)))
            val shared = fixture.database.assetDao()
            val after = shared.getAssetsByIds(listOf("after")).single()
            shared.upsertAssetsRefreshingTimelineSnapshots(listOf(after.copy(fileName = "updated.jpg")))
            assertEquals(corrected, reopened.getVerifiedBucketSnapshots(listOf(month)).single())
            fixture.online = true
            timeline.syncBucketAssets("2026-01").getOrThrow()
            assertTrue(reopened.getTimelineAssetIds(month).isEmpty())
            assertEquals(corrected, reopened.getVerifiedBucketSnapshots(listOf(month)).single())
            assertNull(timeline.getVerifiedBucketSnapshot(month))
        }
    }

    @Test
    fun matchingAuthoritativeRowsRepairStaleVerificationForEmptyAndPopulatedMonths() = runTest {
        TimelineUpgradeFixture().use { fixture ->
            fixture.verifyPartialTimeline()
            val timeline = fixture.graph.koin.get<TimelineRepository>()
            val dao = fixture.database.timelineDao()
            val months = listOf("2026-02", "2026-01")
            val valid = dao.getVerifiedBucketSnapshots(months)
            dao.upsertBucketSnapshots(valid.map { it.copy(assetCount = it.assetCount + 2) })
            for (month in months) {
                assertNull(timeline.getVerifiedBucketSnapshot(month))
                timeline.syncBucketAssets(month).getOrThrow()
                val expected = valid.single { it.timeBucket == month }
                assertEquals(expected.assetCount, timeline.getBucketSnapshot(month).expectedCount)
            }
            val populated = valid.single { it.assetCount > 0 }
            dao.upsertBucketSnapshots(listOf(populated.copy(fingerprintHash = "stale")))
            assertNull(timeline.getVerifiedBucketSnapshot(populated.timeBucket))
            timeline.syncBucketAssets(populated.timeBucket).getOrThrow()
            fixture.online = false
            fixture.reopen()
            val offline = fixture.graph.koin.get<TimelineRepository>()
            assertEquals(0, offline.getBucketSnapshot("2026-02").expectedCount)
            assertEquals(listOf("after", "before"), offline.getAssetsForBucket("2026-01").map { it.id })
            assertEquals(
                valid.associate { it.timeBucket to it.fingerprintHash },
                offline.observeVerification().first().fingerprints
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun interruptedRoomReloadResumesAfterFailedLogoutAndStopsAfterOwnerChange() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        try {
            TimelineUpgradeFixture().use { fixture ->
                val month = "2026-01"
                val assets = fixture.database.assetDao()
                val original = withTimeout(10_000) {
                    fixture.verifyPartialTimeline()
                    fixture.graph.koin.get<TimelineRepository>().markColdTimelineSyncComplete()
                    assets.getAssetsByIds(listOf("before")).single()
                }
                fixture.online = false
                val session = fixture.graph.koin.get<SessionStateRepository>()
                val runner = fixture.graph.koin.get<SessionOperationRunner>()
                val pauseNextRead = AtomicReference<CompletableDeferred<Job>?>()
                val release = CompletableDeferred<Unit>()
                fixture.graph.modules(module {
                    single<SessionOperationRunner> {
                        object : SessionOperationRunner by runner {
                            override suspend fun <T> runStampedForOwner(
                                ownerEpoch: Long,
                                block: suspend (SessionOperationStamp) -> T
                            ): T = runner.runStampedForOwner(ownerEpoch) { stamp ->
                                // Pause after session registration, before acquiring a Room connection.
                                pauseNextRead.getAndSet(null)?.let { entered ->
                                    entered.complete(currentCoroutineContext().job)
                                    withTimeout(5_000) { release.await() }
                                }
                                block(stamp)
                            }
                        }
                    }
                })
                val store = ViewModelStore()
                val model = ViewModelProvider.create(store, viewModelFactory {
                    initializer<TimelineViewModel> { fixture.graph.koin.get() }
                })[TimelineViewModel::class]
                val modelJob = model.viewModelScope.coroutineContext.job
                suspend fun update(ratio: Float) {
                    assets.upsertAssetsRefreshingTimelineSnapshots(listOf(original.copy(aspectRatio = ratio)))
                }
                suspend fun pauseReload(ratio: Float): Job {
                    val entered = CompletableDeferred<Job>()
                    pauseNextRead.set(entered)
                    update(ratio)
                    val read = entered.await()
                    assertNull(model.assetsForRender(month))
                    return read
                }
                var revision = 0
                suspend fun awaitRatio(ratio: Float) {
                    val loaded = model.overlayState.first {
                        (it.materializationRevisions[month] ?: 0) > revision
                    }
                    revision = loaded.materializationRevisions.getValue(month)
                    assertEquals(ratio, model.assetsForRender(month)?.single { it.id == original.id }?.aspectRatio)
                }
                try {
                    withTimeout(15_000) {
                        model.setTimelineLayoutMetrics(400f, 600f, 4)
                        model.state.first { it.isSourceReady && it.lastSyncedAt != null && !it.isSyncing }
                        model.loadBucketAssets(month)
                        awaitRatio(original.aspectRatio)

                        val interrupted = pauseReload(2f)
                        assertFailsWith<IllegalStateException> { session.mutate { error("Logout failed") } }
                        assertTrue(interrupted.isCancelled)
                        awaitRatio(2f)
                        update(3f)
                        awaitRatio(3f)
                        assertFalse(model.verificationFailed.value)

                        val retired = pauseReload(4f)
                        session.mutate { }
                        assertTrue(retired.isCancelled)
                        assertFailsWith<StaleSessionOperationException> {
                            model.resolveDateTarget(LocalDate(2026, 1, 15))
                        }
                        assertNull(model.assetsForRender(month))
                        assertFalse(model.verificationFailed.value)
                    }
                } finally {
                    store.clear()
                    release.complete(Unit)
                    withTimeout(5_000) { modelJob.join() }
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private suspend fun TimelineUpgradeFixture.seedCompetingMonth(month: String) {
        val assets = database.assetDao()
        val after = assets.getAssetsByIds(listOf("after")).single()
        val sibling = after.copy(id = "sibling")
        assets.upsertAssets(listOf(sibling))
        database.timelineDao().replaceBucketRefs(month, listOf(
            TimelineAssetCrossRef(month, "after", 0),
            TimelineAssetCrossRef(month, "sibling", 1)
        ))
        val fingerprint = orderedAssetsFingerprint(listOf(after, sibling))
        database.timelineDao().upsertBucketSnapshots(listOf(TimelineBucketSnapshotEntity(month, 2, fingerprint, 1)))
        database.syncMetadataDao().upsert(SyncMetadataEntity(TIMELINE_MONTH_SCOPE_PREFIX + month, 7))
    }

    @Test
    fun editRevisionsIncludeOnlyRequestedAssets() = runTest {
        TimelineUpgradeFixture(version = 4).use { fixture ->
            val dao = fixture.database.assetDao()
            val saved = AssetEditRevisionEntity("legacy", "saved", needsRefresh = false)
            val pending = AssetEditRevisionEntity("uncached", "pending", needsRefresh = true)
            dao.upsertEditRevision(saved)
            dao.upsertEditRevision(pending)
            dao.upsertEditRevision(AssetEditRevisionEntity("unrelated", "other", needsRefresh = false))

            val revisions = dao.getEditRevisionsForAssets(listOf("uncached", "missing", "legacy"))

            assertEquals(setOf(saved, pending), revisions.toSet())
            assertTrue(dao.getEditRevisionsForAssets(emptyList()).isEmpty())
        }
    }
}
