package com.udnahc.immichgallery.ui.util

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Intent
import android.os.Build
import com.udnahc.immichgallery.data.repository.SessionOperationStamp
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncAction
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncCoordinator
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncEvent
import com.udnahc.immichgallery.domain.action.timeline.TimelineManualSyncRequest
import com.udnahc.immichgallery.domain.model.TimelineAssetSyncResult
import com.udnahc.immichgallery.domain.model.TimelineBucketSyncResult
import com.udnahc.immichgallery.domain.model.TimelineGroupSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncForegroundServiceOwnershipTest {
    // The host Android stub does not retain intent extras. Exercise the service's actual encoder and decoder.
    private class HostIntent : Intent() {
        private val strings = mutableMapOf<String, String?>()
        private val longs = mutableMapOf<String, Long>()
        override fun putExtra(name: String, value: String?): Intent = apply { strings[name] = value }
        override fun putExtra(name: String, value: Long): Intent = apply { longs[name] = value }
        override fun getStringExtra(name: String): String? = strings[name]
        override fun getLongExtra(name: String, defaultValue: Long): Long = longs[name] ?: defaultValue
    }

    @Test
    fun staleServiceCommandCannotClaimOrFailTheNewCoordinatorsFirstRequest() = runTest {
        val oldCoordinator = coordinator()
        val oldRequest = request(oldCoordinator)
        val delayedIntent = SyncForegroundService.manualSyncCommand(HostIntent(), oldRequest)
        var actions = 0
        val newCoordinator = coordinator { actions++ }
        val newRequest = request(newCoordinator)
        assertEquals(1L, oldRequest.requestId)
        assertEquals(oldRequest.requestId, newRequest.requestId)
        val oldCommand = assertNotNull(delayedIntent.toManualSyncRequest())
        assertEquals(oldRequest.coordinatorInstanceId, oldCommand.coordinatorInstanceId)
        assertEquals(newRequest.requestId, oldCommand.requestId)

        assertTrue(newCoordinator.run(oldCommand).isFailure)
        var stopped = false
        SyncForegroundService.withForegroundPromotion(
            Build.VERSION_CODES.S, oldCommand, { newCoordinator },
            promote = { throw SecurityException("delayed command denied") },
            stop = { stopped = true },
            onPromoted = { error("Denied promotion must not start work") }
        )
        assertTrue(stopped)
        assertEquals(0, actions)
        assertTrue(newCoordinator.terminalEvents.value.isEmpty())
        val result = newCoordinator.run(newRequest).getOrThrow()
        assertEquals(newRequest, result.request)
        assertEquals(1, actions)
        assertEquals(mapOf(1L to TimelineManualSyncEvent.Completed(result)), newCoordinator.terminalEvents.value)
    }

    @Test
    fun unstampedManualRequestsCannotBeDecodedOrClaimTheIssuedRequest() = runTest {
        val legacy = HostIntent().apply { putExtra("group_size", TimelineGroupSize.MONTH.apiValue) }
        assertNull(legacy.toManualSyncRequest())
        var actions = 0
        val coordinator = coordinator { actions++ }
        val issued = request(coordinator)
        assertNotNull(SyncForegroundService.manualSyncCommand(HostIntent(), issued).toManualSyncRequest())
        for (invalid in listOf("", "  ")) {
            val unstamped = issued.copy(coordinatorInstanceId = invalid)
            val intent = SyncForegroundService.manualSyncCommand(HostIntent(), unstamped)
            assertNull(intent.toManualSyncRequest())
            assertTrue(coordinator.run(unstamped).isFailure)
        }
        assertEquals(0, actions)
        assertTrue(coordinator.terminalEvents.value.isEmpty())
        assertEquals(issued, coordinator.run(issued).getOrThrow().request)
        assertEquals(1, actions)
    }

    @Test
    fun promotionDenialsResetStartedAndPublishFailureBeforeStoppingWithoutStartingWork() {
        for (denial in listOf(ForegroundServiceStartNotAllowedException("denied"), SecurityException("denied"))) {
            val coordinator = coordinator()
            val request = request(coordinator)
            val expected = TimelineManualSyncEvent.Failed(request, denial)
            SyncForegroundService.withForegroundPromotion(Build.VERSION_CODES.S, null, { coordinator }, {}, {}, {})
            assertTrue(SyncForegroundService.serviceStarted)
            var stops = 0

            SyncForegroundService.withForegroundPromotion(
                sdkInt = Build.VERSION_CODES.S,
                request = request,
                coordinator = { coordinator },
                promote = { throw denial },
                stop = {
                    assertFalse(SyncForegroundService.serviceStarted)
                    assertEquals(mapOf(request.requestId to expected), coordinator.terminalEvents.value)
                    stops++
                },
                onPromoted = { error("Denied promotion must not launch jobs or reconcile") }
            )
            assertEquals(1, stops)
        }
    }

    @Test
    fun activeUpdateWithStableCountPromotesOnlyOnce() {
        assertForegroundUpdate(countAfterPromotion = 1, expectedRefreshes = emptyList(), expectedStops = 0)
    }

    @Test
    fun activeUpdateWithChangedPositiveCountPromotesOnceAndRefreshesNotification() {
        assertForegroundUpdate(countAfterPromotion = 2, expectedRefreshes = listOf(2), expectedStops = 0)
    }

    @Test
    fun activeUpdateWithCountDroppingToZeroPromotesOnceAndStops() {
        assertForegroundUpdate(countAfterPromotion = 0, expectedRefreshes = emptyList(), expectedStops = 1)
    }

    private fun assertForegroundUpdate(
        countAfterPromotion: Int,
        expectedRefreshes: List<Int>,
        expectedStops: Int
    ) {
        var trackedCount = 1
        val promotedCounts = mutableListOf<Int>()
        val refreshedCounts = mutableListOf<Int>()
        var stops = 0

        SyncForegroundService.handleForegroundUpdate(
            promoteForeground = { count, onPromoted ->
                promotedCounts += count
                trackedCount = countAfterPromotion
                onPromoted()
            },
            refreshNotification = { refreshedCounts += it },
            stopService = { stops++ },
            currentTrackedCount = { trackedCount }
        )

        assertEquals(listOf(1), promotedCounts)
        assertEquals(expectedRefreshes, refreshedCounts)
        assertEquals(expectedStops, stops)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellationBeforeDispatchedBodyRunsRetainsExactlyOneFailureForALateCollector() = runTest {
        val coordinator = coordinator()
        val request = request(coordinator)
        val events = mutableListOf<TimelineManualSyncEvent>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { coordinator.events.toList(events) }
        var entered = false
        val job = launch(StandardTestDispatcher(testScheduler), start = CoroutineStart.LAZY) {
            entered = true
            coordinator.run(request)
        }
        var finishes = 0
        job.startManualSync(request, coordinator) { finishes++ }
        val cancellation = CancellationException("service destroyed")
        job.cancel(cancellation)
        runCurrent()
        job.join()

        val late = coordinator.terminalEvents.first()
        val failed = assertIs<TimelineManualSyncEvent.Failed>(late[request.requestId])
        assertFalse(entered)
        assertEquals(1, finishes)
        assertEquals(request, failed.request)
        assertEquals(cancellation.message, assertIs<CancellationException>(failed.cause).message)
        assertEquals(setOf(request.requestId), late.keys)
        assertEquals(listOf<TimelineManualSyncEvent>(failed), events)
    }

    private fun coordinator(onSync: () -> Unit = { error("Unexpected sync") }) = TimelineManualSyncCoordinator(
        TimelineManualSyncAction(
            syncBuckets = {
                onSync()
                Result.success(TimelineBucketSyncResult(emptyList()))
            },
            syncAssets = { Result.success(TimelineAssetSyncResult(emptySet(), emptySet())) },
            prepareMosaic = { _, _, _, _, _, _ -> error("Unexpected sync") }
        ),
        SyncActivityTracker(object : PlatformSyncActivityNotifier {
            override fun onActiveSyncCountChanged(activeCount: Int) = Unit
        })
    )

    private fun request(coordinator: TimelineManualSyncCoordinator) = TimelineManualSyncRequest(
        requestId = coordinator.nextRequestId(),
        coordinatorInstanceId = coordinator.instanceId,
        sessionStamp = SessionOperationStamp(generation = 0, ownerEpoch = 0),
        groupSize = TimelineGroupSize.MONTH,
        columnCount = 4,
        families = emptySet(),
        mosaicEnabled = false,
        cacheMosaicResults = false,
        geometryRequest = null,
        hadBannerError = false
    )

    @Test
    fun overlappingManualAndBackgroundWorkStopsOnlyAtTrackerZero() {
        val ownership = SyncForegroundServiceOwnership()
        ownership.onServiceStart(startId = 1)
        ownership.onManualJobStarted(startId = 1)

        ownership.onManualJobFinished(startId = 1)

        assertNull(ownership.stopStartId(trackedActiveCount = 1))
        assertEquals(1, ownership.stopStartId(trackedActiveCount = 0))
    }

    @Test
    fun olderCompletionCannotStopNewerManualStart() {
        val ownership = SyncForegroundServiceOwnership()
        ownership.onServiceStart(startId = 1)
        ownership.onManualJobStarted(startId = 1)
        ownership.onServiceStart(startId = 2)
        ownership.onManualJobStarted(startId = 2)

        ownership.onManualJobFinished(startId = 1)

        assertNull(ownership.stopStartId(trackedActiveCount = 0))
        assertEquals(setOf(2), ownership.activeManualStartIds())

        ownership.onManualJobFinished(startId = 2)

        assertEquals(2, ownership.stopStartId(trackedActiveCount = 0))
    }

    @Test
    fun trackerZeroUsesLatestDeliveredStartId() {
        val ownership = SyncForegroundServiceOwnership()
        ownership.onServiceStart(startId = 7)
        ownership.onServiceStart(startId = 8)

        assertNull(ownership.stopStartId(trackedActiveCount = 2))
        assertEquals(8, ownership.stopStartId(trackedActiveCount = 0))
    }

    @Test
    fun timeoutIsTerminalForAllServiceOwnedJobs() {
        val ownership = SyncForegroundServiceOwnership()
        ownership.onServiceStart(startId = 3)
        ownership.onManualJobStarted(startId = 3)
        ownership.onServiceStart(startId = 4)
        ownership.onManualJobStarted(startId = 4)

        assertEquals(setOf(3, 4), ownership.onTimeout())
        assertEquals(emptySet(), ownership.activeManualStartIds())
        assertNull(ownership.latestStartId())
        assertNull(ownership.stopStartId(trackedActiveCount = 0))
        assertEquals(emptySet(), ownership.onDestroy())
    }

    @Test
    fun completionAfterTerminalTimeoutCannotRestoreOwnership() {
        val ownership = SyncForegroundServiceOwnership()
        ownership.onServiceStart(startId = 4)
        ownership.onManualJobStarted(startId = 4)

        ownership.onTimeout()
        ownership.onManualJobFinished(startId = 4)

        assertEquals(emptySet(), ownership.activeManualStartIds())
        assertNull(ownership.latestStartId())
        assertNull(ownership.stopStartId(trackedActiveCount = 0))
    }

    @Test
    fun startQueuedAfterTerminalTimeoutIsRejectedWithoutRestoringOwnership() {
        val ownership = SyncForegroundServiceOwnership()
        ownership.onServiceStart(startId = 4)
        ownership.onManualJobStarted(startId = 4)
        ownership.onTimeout()

        assertFalse(ownership.onServiceStart(startId = 5))
        assertEquals(emptySet(), ownership.activeManualStartIds())
        assertNull(ownership.latestStartId())
        assertNull(ownership.stopStartId(trackedActiveCount = 1))
    }

    @Test
    fun destructionReturnsJobsToCancelAndResetsOwnership() {
        val ownership = SyncForegroundServiceOwnership()
        ownership.onServiceStart(startId = 10)
        ownership.onManualJobStarted(startId = 10)
        ownership.onServiceStart(startId = 11)
        ownership.onManualJobStarted(startId = 11)

        assertEquals(setOf(10, 11), ownership.onDestroy())
        assertEquals(emptySet(), ownership.activeManualStartIds())
        assertNull(ownership.latestStartId())
        assertNull(ownership.stopStartId(trackedActiveCount = 0))
    }

    @Test
    fun sessionCancelledJobReleasesOnlyItsOwnStart() {
        val ownership = SyncForegroundServiceOwnership()
        ownership.onServiceStart(startId = 20)
        ownership.onManualJobStarted(startId = 20)
        ownership.onServiceStart(startId = 21)
        ownership.onManualJobStarted(startId = 21)

        // Session mutation completes the cancelled coroutine through the same
        // job-finalization path as any other terminal outcome.
        ownership.onManualJobFinished(startId = 20)

        assertEquals(setOf(21), ownership.activeManualStartIds())
        assertNull(ownership.stopStartId(trackedActiveCount = 0))
    }
}
