package com.udnahc.immichgallery.ui.screen.timeline

import com.udnahc.immichgallery.data.repository.SessionOperationStamp
import com.udnahc.immichgallery.domain.model.MosaicSectionState
import com.udnahc.immichgallery.domain.model.TimelineGroupSize
import com.udnahc.immichgallery.domain.model.TimelineMosaicGeometryRequest
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TimelineMosaicRepairRequestTest {
    @Test
    fun midBatchScrollRequeuesOnlyStillCurrentRequests() {
        val stale = request("stale", assetRevision = 1)
        val current = request("current", assetRevision = 2)
        val buffer = TimelineMosaicRepairSignalBuffer()
        try {
            buffer.requeueCurrent(listOf(stale, current)) { it.assetRevision == 2 }
            assertEquals(listOf(current), buffer.drainAvailable())
        } finally {
            buffer.close()
        }
    }

    @Test
    fun commitChecksFreshnessBeforeScrollAndKeepsCurrentPausedRequest() = runTest {
        var current = false
        var scrolling = true
        var writes = 0
        suspend fun commit() = commitCurrentTimelineMosaicRepair({ current }, { scrolling }) {
            writes++
            true
        }
        assertEquals(TimelineMosaicRepairCommitOutcome.Stale, commit())
        current = true
        assertEquals(TimelineMosaicRepairCommitOutcome.PausedForScroll, commit())
        val paused = request("paused", assetRevision = 2)
        val buffer = TimelineMosaicRepairSignalBuffer()
        try {
            buffer.requeueCurrent(listOf(paused)) { current }
            assertEquals(listOf(paused), buffer.drainAvailable())
            current = false
            buffer.requeueCurrent(listOf(paused)) { current }
            assertTrue(buffer.drainAvailable().isEmpty())
        } finally {
            buffer.close()
        }
        assertEquals(0, writes)
        current = true
        scrolling = false
        assertEquals(TimelineMosaicRepairCommitOutcome.Committed(true), commit())
        assertEquals(1, writes)
    }

    @Test
    fun recomputedRepairRemainsRequiredUntilCurrentReadyPublishIsApplied() {
        val publication = TimelineMosaicPublication()
        val key = MosaicCacheKey("bucket", "section", 4, 0, "four")
        val stamp = SessionOperationStamp(0L, 0L)
        val generation = TimelineRuntimeGenerationSnapshot(1L, mapOf(key.timeBucket to 0L))
        val ready = MosaicSectionState.Ready(emptyList())
        assertEquals(setOf(key), publication.markRepairRequired(setOf(key), emptyMap()))

        fun recomputedPublish(globalGeneration: Long): PendingMosaicPublish {
            val recomputedRepairKeys = mutableSetOf<MosaicCacheKey>()
            publication.trackRecomputedReady(key, recomputedRepairKeys)
            assertEquals(setOf(key), recomputedRepairKeys)
            assertEquals(setOf(key), publication.repairRequired.value)
            assertTrue(publication.recomputedRepair.value.isEmpty())
            return PendingMosaicPublish(
                sessionStamp = stamp,
                stateUpdates = mapOf(key to ready),
                geometryUpdates = emptyMap(),
                stamp = TimelineMosaicPublishStamp(globalGeneration, generation.bucketGenerations),
                recomputedRepairKeys = recomputedRepairKeys
            )
        }

        val stale = publication.applyMosaicPublishBatch(listOf(recomputedPublish(0L)), generation) {
            error("Stale state must not be applied")
        }
        assertNull(stale)
        assertEquals(setOf(key), publication.repairRequired.value)
        assertTrue(publication.recomputedRepair.value.isEmpty())

        val current = recomputedPublish(generation.globalGeneration)
        assertNull(publication.applyMosaicPublishBatch(listOf(current), generation) { false })
        assertEquals(setOf(key), publication.repairRequired.value)
        assertTrue(publication.recomputedRepair.value.isEmpty())

        var appliedStates = emptyMap<MosaicCacheKey, MosaicSectionState>()
        val committed = publication.applyMosaicPublishBatch(listOf(current), generation) { publish ->
            assertEquals(setOf(key), publication.repairRequired.value)
            assertTrue(publication.recomputedRepair.value.isEmpty())
            appliedStates = publish.stateUpdates
            true
        }
        assertNotNull(committed)
        assertEquals(mapOf<MosaicCacheKey, MosaicSectionState>(key to ready), appliedStates)
        assertTrue(publication.repairRequired.value.isEmpty())
        assertEquals(setOf(key), publication.recomputedRepair.value)
    }

    @Test
    fun failureRevisionCheckTreatsMissingAndExplicitZeroAsEquivalent() {
        val bucket = "bucket"
        assertTrue(BucketData().matchesAssetRevisions(setOf(bucket), mapOf(bucket to 0)))
        assertTrue(BucketData(assetRevisions = mapOf(bucket to 0)).matchesAssetRevisions(setOf(bucket), emptyMap()))
        assertFalse(BucketData(assetRevisions = mapOf(bucket to 1)).matchesAssetRevisions(setOf(bucket), emptyMap()))
    }

    @Test
    fun queuedRepairIsRejectedAfterSessionGenerationChanges() {
        val request = request(timeBucket = "bucket", assetRevision = 1)

        assertTrue(request.belongsToSession(SessionOperationStamp(0L, 0L)))
        assertFalse(request.belongsToSession(SessionOperationStamp(1L, 0L)))
        assertFalse(request.belongsToSession(SessionOperationStamp(0L, 1L)))
    }

    @Test
    fun newestRepairRequestReplacesOlderRequestForSameBucket() {
        val requests = coalesceTimelineMosaicRepairRequests(
            listOf(
                request("bucket", assetRevision = 1),
                request("other", assetRevision = 3),
                request("bucket", assetRevision = 2)
            )
        )

        assertEquals(listOf("bucket", "other"), requests.map { it.timeBucket })
        assertEquals(2, requests.first().assetRevision)
    }

    @Test
    fun lateObsoleteRepairRequestDoesNotEvictCurrentRequestForSameBucket() {
        val requests = coalesceTimelineMosaicRepairRequests(
            listOf(
                request("bucket", assetRevision = 3, globalGeneration = 3L),
                request("bucket", assetRevision = 4, globalGeneration = 2L)
            )
        )

        assertEquals(listOf("bucket"), requests.map { it.timeBucket })
        assertEquals(3, requests.single().assetRevision)
        assertEquals(3L, requests.single().globalGeneration)
    }

    @Test
    fun currentRepairRequestSurvivesPublishCoalescing() {
        val repair = request("bucket", assetRevision = 2)

        val publish = TimelineMosaicPublishBuffer().coalesceCurrent(
            pending = listOf(
                PendingMosaicPublish(
                    sessionStamp = repair.sessionStamp,
                    stateUpdates = emptyMap(),
                    geometryUpdates = emptyMap(),
                    stamp = TimelineMosaicPublishStamp(
                        globalGeneration = 1L,
                        bucketGenerations = mapOf("bucket" to 1L)
                    ),
                    repairRequests = listOf(repair)
                )
            ),
            currentGlobalGeneration = 1L,
            currentBucketGenerations = mapOf("bucket" to 1L)
        )

        assertEquals(listOf(repair), assertNotNull(publish).repairRequests)
    }

    private fun request(
        timeBucket: String,
        assetRevision: Int,
        globalGeneration: Long = 1L
    ): TimelineMosaicRepairRequest = TimelineMosaicRepairRequest(
        sessionStamp = SessionOperationStamp(0L, 0L),
        timeBucket = timeBucket,
        groupSize = TimelineGroupSize.MONTH,
        columnCount = 2,
        families = emptySet(),
        geometryRequest = TimelineMosaicGeometryRequest(
            availableWidth = 400f,
            maxRowHeight = 300f,
            spacing = 2f
        ),
        assetRevision = assetRevision,
        globalGeneration = globalGeneration,
        bucketGeneration = 1L,
        sectionsByKey = emptyMap()
    )
}
