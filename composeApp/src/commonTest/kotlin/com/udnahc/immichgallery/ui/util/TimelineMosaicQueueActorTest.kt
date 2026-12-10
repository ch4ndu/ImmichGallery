package com.udnahc.immichgallery.ui.util

import androidx.lifecycle.ViewModelStore
import com.udnahc.immichgallery.data.repository.SessionOperationStamp
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.ui.screen.timeline.TimelineSkeletonStateTest
import com.udnahc.immichgallery.ui.screen.timeline.TimelineMosaicWorkSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

@OptIn(ExperimentalCoroutinesApi::class)
class TimelineMosaicQueueActorTest {
    @Test
    fun clearingTimelineOwnerCompletesAnOutstandingResetWaiter() = runTest {
        lateinit var owner: ViewModelStore
        lateinit var coordinator: MosaicConfigPreparationCoordinator
        val enteredReset = CompletableDeferred<Unit>()
        with(TimelineSkeletonStateTest()) {
            withColdSyncViewModel(
                beforeOwnerCreation = { store, preparation ->
                    owner = store
                    coordinator = preparation
                },
                wrapSessionRunner = { runner ->
                    object : SessionOperationRunner by runner {
                        override suspend fun <T> runForOwner(ownerEpoch: Long, block: suspend () -> T): T {
                            enteredReset.complete(Unit)
                            awaitCancellation()
                        }
                    }
                }
            ) { _, _, _, _, _ ->
                val waiting = async(start = CoroutineStart.UNDISPATCHED) { coordinator.cancelObsoleteWork() }
                enteredReset.await()
                assertFalse(waiting.isCompleted)
                owner.clear()
                waiting.await()
            }
        }
    }

    @Test
    fun coordinatorCallbackCapturedBeforeClearingTimelineOwnerCanReturnAfterClear() = runTest {
        lateinit var owner: ViewModelStore
        lateinit var coordinator: MosaicConfigPreparationCoordinator
        val snapshotCaptured = CompletableDeferred<Unit>()
        val releaseCallback = CompletableDeferred<Unit>()
        with(TimelineSkeletonStateTest()) {
            withColdSyncViewModel(
                beforeOwnerCreation = { store, preparation ->
                    owner = store
                    coordinator = preparation
                    preparation.register("block-before-timeline") {
                        snapshotCaptured.complete(Unit)
                        releaseCallback.await()
                    }
                }
            ) { _, _, _, _, _ ->
                val preparing = async(start = CoroutineStart.UNDISPATCHED) { coordinator.cancelObsoleteWork() }
                snapshotCaptured.await()
                owner.clear()
                releaseCallback.complete(Unit)
                preparing.await()
            }
        }
    }

    @Test
    fun renderDemandSupersedesSyncPrecomputeForSameBucket() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(enqueue(listOf(sync("bucket"))))
        runCurrent()
        val syncStart = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        actor.send(enqueue(listOf(render("bucket")), visiblePriority = true, visible = setOf("bucket")))
        runCurrent()

        assertEquals(
            TimelineMosaicQueueEffect.CancelWork(sync("bucket"), syncStart.token),
            actor.effects.receive()
        )
        assertEquals(render("bucket"), (actor.effects.receive() as TimelineMosaicQueueEffect.StartWork).request)
        closeActor(actor)
    }

    @Test
    fun syncPrecomputeDoesNotReplaceExistingRenderDemand() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(enqueue(listOf(render("bucket"))))
        runCurrent()
        val start = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        actor.send(enqueue(listOf(sync("bucket"))))
        actor.send(TimelineMosaicQueueCommand.WorkerFinished(start.request, start.token))
        runCurrent()

        assertEquals(null, actor.effects.tryReceive().getOrNull())
        closeActor(actor)
    }

    @Test
    fun visibleRenderDemandPreemptsThenResumesOffscreenWorkWithoutScrolling() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(enqueue(listOf(render("offscreen"), render("pending"))))
        runCurrent()
        val offscreenStart = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        actor.send(enqueue(listOf(render("visible")), visiblePriority = true, visible = setOf("visible")))
        runCurrent()

        assertEquals(
            TimelineMosaicQueueEffect.CancelWork(render("offscreen"), offscreenStart.token),
            actor.effects.receive()
        )
        val visible = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork
        assertEquals(render("visible"), visible.request)
        actor.send(TimelineMosaicQueueCommand.WorkerFinished(visible.request, visible.token))
        val pending = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork
        assertEquals(render("pending"), pending.request)
        actor.send(TimelineMosaicQueueCommand.WorkerFinished(pending.request, pending.token))
        val resumed = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork
        assertEquals(offscreenStart.request, resumed.request)
        assertNotEquals(offscreenStart.token, resumed.token)
        closeActor(actor)
    }

    @Test
    fun visibleRenderDemandDoesNotPreemptVisibleRunningWork() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(enqueue(listOf(render("visible_a")), visiblePriority = true, visible = setOf("visible_a")))
        runCurrent()
        val firstStart = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        actor.send(
            enqueue(
                listOf(render("visible_b")),
                visiblePriority = true,
                visible = setOf("visible_a", "visible_b")
            )
        )
        runCurrent()

        assertEquals(null, actor.effects.tryReceive().getOrNull())
        actor.send(TimelineMosaicQueueCommand.WorkerFinished(firstStart.request, firstStart.token))
        runCurrent()
        assertEquals(render("visible_b"), (actor.effects.receive() as TimelineMosaicQueueEffect.StartWork).request)
        closeActor(actor)
    }

    @Test
    fun pauseLetsRunningWorkFinishWithoutStartingAnother() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(enqueue(listOf(render("running"), render("queued"))))
        runCurrent()
        val start = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        actor.send(TimelineMosaicQueueCommand.PauseForScroll)
        runCurrent()

        assertEquals(null, actor.effects.tryReceive().getOrNull())
        actor.send(TimelineMosaicQueueCommand.WorkerFinished(start.request, start.token))
        runCurrent()
        assertEquals(null, actor.effects.tryReceive().getOrNull())
        actor.send(TimelineMosaicQueueCommand.ResumeAfterScroll(listOf("visible"), stamp()))
        runCurrent()
        assertEquals(render("visible"), (actor.effects.receive() as TimelineMosaicQueueEffect.StartWork).request)
        closeActor(actor)
    }

    @Test
    fun renderDemandReceivedWhilePausedIsSupersededByResumePriority() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(TimelineMosaicQueueCommand.PauseForScroll)
        actor.send(enqueue(listOf(render("obsolete"))))
        actor.send(TimelineMosaicQueueCommand.Defer(listOf(render("also_obsolete"))))
        actor.send(TimelineMosaicQueueCommand.ResumeAfterScroll(listOf("visible"), stamp()))
        runCurrent()

        assertEquals(render("visible"), (actor.effects.receive() as TimelineMosaicQueueEffect.StartWork).request)
        assertEquals(null, actor.effects.tryReceive().getOrNull())
        closeActor(actor)
    }

    @Test
    fun resumeStartsPriorityBucketsWithoutObsoleteRenderWork() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(TimelineMosaicQueueCommand.PauseForScroll)
        actor.send(TimelineMosaicQueueCommand.Defer(listOf(render("offscreen"))))
        actor.send(TimelineMosaicQueueCommand.ResumeAfterScroll(listOf("visible"), stamp()))
        runCurrent()
        val visibleStart = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        assertEquals(render("visible"), visibleStart.request)
        actor.send(TimelineMosaicQueueCommand.WorkerFinished(visibleStart.request, visibleStart.token))
        runCurrent()
        assertEquals(null, actor.effects.tryReceive().getOrNull())
        closeActor(actor)
    }

    @Test
    fun resumePriorityRequestKeepsOriginatingSessionGeneration() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(TimelineMosaicQueueCommand.PauseForScroll)
        actor.send(
            TimelineMosaicQueueCommand.ResumeAfterScroll(
                listOf("visible"),
                SessionOperationStamp(7L, 3L)
            )
        )
        runCurrent()

        val start = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        assertEquals(SessionOperationStamp(7L, 3L), start.request.sessionStamp)
        closeActor(actor)
    }

    @Test
    fun invalidatingRunningWorkEmitsCancelAndRemovesQueuedState() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(enqueue(listOf(render("running"), render("queued"))))
        runCurrent()
        val start = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        actor.send(TimelineMosaicQueueCommand.InvalidateBucket("running"))
        runCurrent()

        assertEquals(
            TimelineMosaicQueueEffect.CancelWork(render("running"), start.token),
            actor.effects.receive()
        )
        val queued = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork
        assertEquals(render("queued"), queued.request)
        actor.send(TimelineMosaicQueueCommand.Defer(listOf(start.request), workerToken = start.token))
        actor.send(TimelineMosaicQueueCommand.WorkerFinished(queued.request, queued.token))
        actor.send(TimelineMosaicQueueCommand.BeginReset(1L))
        assertEquals(TimelineMosaicQueueEffect.ResetBoundary(1L), actor.effects.receive())
        closeActor(actor)
    }

    @Test
    fun staleWorkerFinishedDoesNotClearNewerRunningWork() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(enqueue(listOf(render("old"))))
        runCurrent()
        val oldStart = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork
        actor.send(enqueue(listOf(render("new")), visiblePriority = true, visible = setOf("new")))
        runCurrent()
        actor.effects.receive()
        val newStart = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        actor.send(TimelineMosaicQueueCommand.WorkerFinished(oldStart.request, oldStart.token))
        actor.send(enqueue(listOf(render("queued"))))
        actor.send(TimelineMosaicQueueCommand.WorkerFinished(newStart.request, newStart.token))
        val queued = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork
        assertEquals(render("queued"), queued.request)
        actor.send(TimelineMosaicQueueCommand.WorkerFinished(queued.request, queued.token))
        val resumed = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork
        assertEquals(oldStart.request, resumed.request)
        assertNotEquals(oldStart.token, resumed.token)
        closeActor(actor)
    }

    @Test
    fun resetEmitsCancelWorkBeforeBoundary() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(enqueue(listOf(render("running"))))
        runCurrent()
        val start = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        actor.send(TimelineMosaicQueueCommand.BeginReset(1L))
        runCurrent()

        assertEquals(
            TimelineMosaicQueueEffect.CancelWork(render("running"), start.token),
            actor.effects.receive()
        )
        assertEquals(TimelineMosaicQueueEffect.ResetBoundary(1L), actor.effects.receive())
        closeActor(actor)
    }

    @Test
    fun enqueueDuringResetDoesNotStartBeforeEndReset() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(TimelineMosaicQueueCommand.BeginReset(1L))
        runCurrent()
        assertEquals(TimelineMosaicQueueEffect.ResetBoundary(1L), actor.effects.receive())

        actor.send(enqueue(listOf(render("queued"))))
        runCurrent()

        assertEquals(null, actor.effects.tryReceive().getOrNull())
        actor.send(TimelineMosaicQueueCommand.EndReset(1L))
        runCurrent()
        assertEquals(render("queued"), (actor.effects.receive() as TimelineMosaicQueueEffect.StartWork).request)
        closeActor(actor)
    }

    @Test
    fun enqueuesDuringResetCoalesceAndStartAfterMatchingEndReset() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(TimelineMosaicQueueCommand.BeginReset(1L))
        runCurrent()
        assertEquals(TimelineMosaicQueueEffect.ResetBoundary(1L), actor.effects.receive())

        actor.send(enqueue(listOf(render("queued"), render("queued"))))
        actor.send(enqueue(listOf(render("queued"))))
        actor.send(enqueue(listOf(sync("queued"))))
        actor.send(TimelineMosaicQueueCommand.EndReset(1L))
        runCurrent()
        val start = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        assertEquals(render("queued"), start.request)
        actor.send(TimelineMosaicQueueCommand.WorkerFinished(start.request, start.token))
        runCurrent()
        assertEquals(null, actor.effects.tryReceive().getOrNull())
        closeActor(actor)
    }

    @Test
    fun staleEndResetDoesNotReopenNewerReset() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(TimelineMosaicQueueCommand.BeginReset(1L))
        runCurrent()
        assertEquals(TimelineMosaicQueueEffect.ResetBoundary(1L), actor.effects.receive())

        actor.send(TimelineMosaicQueueCommand.BeginReset(2L))
        runCurrent()
        assertEquals(TimelineMosaicQueueEffect.ResetBoundary(2L), actor.effects.receive())

        actor.send(enqueue(listOf(render("queued"))))
        actor.send(TimelineMosaicQueueCommand.EndReset(1L))
        runCurrent()

        assertEquals(null, actor.effects.tryReceive().getOrNull())
        actor.send(TimelineMosaicQueueCommand.EndReset(2L))
        runCurrent()
        assertEquals(render("queued"), (actor.effects.receive() as TimelineMosaicQueueEffect.StartWork).request)
        closeActor(actor)
    }

    @Test
    fun rapidResetLatestBoundaryWinsAndClearsEarlierResetEnqueues() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(enqueue(listOf(render("running"))))
        runCurrent()
        val runningStart = actor.effects.receive() as TimelineMosaicQueueEffect.StartWork

        actor.send(TimelineMosaicQueueCommand.BeginReset(1L))
        actor.send(enqueue(listOf(render("first_reset"))))
        actor.send(TimelineMosaicQueueCommand.BeginReset(2L))
        actor.send(enqueue(listOf(render("second_reset"))))
        actor.send(TimelineMosaicQueueCommand.EndReset(1L))
        actor.send(TimelineMosaicQueueCommand.EndReset(2L))
        runCurrent()

        assertEquals(
            TimelineMosaicQueueEffect.CancelWork(render("running"), runningStart.token),
            actor.effects.receive()
        )
        assertEquals(TimelineMosaicQueueEffect.ResetBoundary(1L), actor.effects.receive())
        assertEquals(TimelineMosaicQueueEffect.ResetBoundary(2L), actor.effects.receive())
        assertEquals(
            render("second_reset"),
            (actor.effects.receive() as TimelineMosaicQueueEffect.StartWork).request
        )
        assertEquals(null, actor.effects.tryReceive().getOrNull())
        closeActor(actor)
    }

    @Test
    fun endResetWhilePausedDoesNotStartUntilScrollResumes() = runTest {
        val actor = TimelineMosaicQueueActor(this)
        actor.send(TimelineMosaicQueueCommand.PauseForScroll)
        actor.send(TimelineMosaicQueueCommand.BeginReset(1L))
        runCurrent()
        assertEquals(TimelineMosaicQueueEffect.ResetBoundary(1L), actor.effects.receive())

        actor.send(enqueue(listOf(sync("queued"))))
        actor.send(TimelineMosaicQueueCommand.EndReset(1L))
        runCurrent()

        assertEquals(null, actor.effects.tryReceive().getOrNull())
        actor.send(TimelineMosaicQueueCommand.ResumeAfterScroll(emptyList(), stamp()))
        runCurrent()
        assertEquals(sync("queued"), (actor.effects.receive() as TimelineMosaicQueueEffect.StartWork).request)
        closeActor(actor)
    }

    private fun enqueue(
        requests: List<TimelineMosaicQueueRequest>,
        visiblePriority: Boolean = false,
        visible: Set<String> = emptySet()
    ): TimelineMosaicQueueCommand.Enqueue =
        TimelineMosaicQueueCommand.Enqueue(
            requests = requests,
            visiblePriority = visiblePriority,
            visibleOrTargetBuckets = visible
        )

    private fun render(timeBucket: String): TimelineMosaicQueueRequest =
        TimelineMosaicQueueRequest(timeBucket, TimelineMosaicWorkSource.RenderDemand, stamp())

    private fun sync(timeBucket: String): TimelineMosaicQueueRequest =
        TimelineMosaicQueueRequest(timeBucket, TimelineMosaicWorkSource.SyncPrecompute, stamp())

    private fun stamp(): SessionOperationStamp = SessionOperationStamp(0L, 0L)

    private fun TestScope.closeActor(actor: TimelineMosaicQueueActor) {
        actor.close()
        runCurrent()
    }
}
