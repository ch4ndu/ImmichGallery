package com.udnahc.immichgallery.domain.action.timeline

import com.udnahc.immichgallery.data.repository.SessionOperationStamp
import com.udnahc.immichgallery.data.repository.SessionOperationRejectedException
import com.udnahc.immichgallery.data.repository.SessionStateRepository
import com.udnahc.immichgallery.data.repository.StaleSessionOperationException
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.ui.util.SyncActivityKey
import com.udnahc.immichgallery.ui.util.SyncActivityTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.koin.mp.KoinPlatformTools
import org.koin.mp.Lockable
import kotlin.random.Random

sealed interface TimelineManualSyncEvent {
    data class Started(val request: TimelineManualSyncRequest) : TimelineManualSyncEvent
    data class Completed(val result: TimelineManualSyncResult) : TimelineManualSyncEvent
    data class Failed(
        val request: TimelineManualSyncRequest,
        val cause: Throwable
    ) : TimelineManualSyncEvent
    data class SessionCancelled(val request: TimelineManualSyncRequest) : TimelineManualSyncEvent
}

class TimelineManualSyncCoordinator(
    private val action: TimelineManualSyncAction,
    private val syncActivityTracker: SyncActivityTracker,
    private val sessionStateRepository: SessionStateRepository = SessionStateRepository()
) {
    val instanceId: String = Random.nextBytes(16).toHexString()
    private val _events = MutableSharedFlow<TimelineManualSyncEvent>(
        extraBufferCapacity = TIMELINE_MANUAL_SYNC_EVENT_BUFFER
    )
    val events: SharedFlow<TimelineManualSyncEvent> = _events.asSharedFlow()

    private val terminalLock = Lockable()
    private var lastRequestId = 0L
    private val pendingIssuedRequestIds = mutableSetOf<Long>()
    private val runningRequests = mutableSetOf<Long>()
    private val _terminalEvents = MutableStateFlow<Map<Long, TimelineManualSyncEvent>>(emptyMap())
    val terminalEvents: StateFlow<Map<Long, TimelineManualSyncEvent>> = _terminalEvents.asStateFlow()

    fun nextRequestId(): Long = KoinPlatformTools.synchronized(terminalLock) {
        lastRequestId += 1L
        pendingIssuedRequestIds.add(lastRequestId)
        lastRequestId
    }

    suspend fun run(request: TimelineManualSyncRequest): Result<TimelineManualSyncResult> {
        val claimed = KoinPlatformTools.synchronized(terminalLock) {
            claimIssuedRequest(request) && runningRequests.add(request.requestId)
        }
        if (!claimed) {
            return Result.failure(IllegalStateException("Unrecognized or already-claimed manual sync request"))
        }
        return try {
            val result = sessionStateRepository.withOperationForStamp(request.sessionStamp) {
                currentCoroutineContext().ensureActive()
                _events.emit(TimelineManualSyncEvent.Started(request))
                syncActivityTracker.track(SyncActivityKey.TimelineManualSync) {
                    action(request)
                }.getOrThrow()
            }
            currentCoroutineContext().ensureActive()
            finishRun(TimelineManualSyncEvent.Completed(result))
            Result.success(result)
        } catch (error: Throwable) {
            val event = when (error) {
                is StaleSessionOperationException, is SessionOperationRejectedException ->
                    TimelineManualSyncEvent.SessionCancelled(request)
                else -> TimelineManualSyncEvent.Failed(request, error)
            }
            withContext(NonCancellable) { finishRun(event) }
            if (error is CancellationException || error !is Exception) throw error
            Result.failure(error)
        }
    }

    fun reportStartFailureIfUnclaimed(request: TimelineManualSyncRequest, error: Throwable) {
        KoinPlatformTools.synchronized(terminalLock) {
            if (claimIssuedRequest(request)) {
                publishTerminal(TimelineManualSyncEvent.Failed(request, error))
            }
        }
    }

    fun acknowledgeOrRetire(requestId: Long) = retireRequests(listOf(requestId))

    fun retireRequests(requestIds: Collection<Long>) {
        KoinPlatformTools.synchronized(terminalLock) {
            for (id in requestIds) {
                pendingIssuedRequestIds.remove(id)
                runningRequests.remove(id)
            }
            _terminalEvents.value -= requestIds.toSet()
        }
    }

    private fun finishRun(event: TimelineManualSyncEvent) {
        KoinPlatformTools.synchronized(terminalLock) {
            if (runningRequests.remove(event.requestId)) publishTerminal(event)
        }
    }

    // Publish under terminalLock. A full legacy event buffer must never stall cancellation.
    private fun publishTerminal(event: TimelineManualSyncEvent) {
        _terminalEvents.value += event.requestId to event
        _events.tryEmit(event)
    }

    // Check the instance before consuming a numeric ID that may also exist in another coordinator.
    private fun claimIssuedRequest(request: TimelineManualSyncRequest): Boolean =
        request.coordinatorInstanceId == instanceId &&
                pendingIssuedRequestIds.remove(request.requestId)
}

internal suspend fun TimelineManualSyncEvent.applyIfCurrentToTimelineOwner(
    sessionOperationRunner: SessionOperationRunner,
    ownerEpoch: Long,
    block: suspend () -> Unit
): Boolean {
    val eventStamp = sessionStamp
    if (eventStamp.ownerEpoch != ownerEpoch) return false
    if (this is TimelineManualSyncEvent.SessionCancelled) {
        val admittedStamp = sessionOperationRunner.awaitAdmittedStamp()
        if (admittedStamp.ownerEpoch != ownerEpoch) return false
        block()
        return true
    }
    return coroutineScope {
        val handling = async(start = CoroutineStart.UNDISPATCHED) {
            sessionOperationRunner.runForStamp(eventStamp) {
                block()
            }
        }
        try {
            handling.await()
            true
        } catch (_: StaleSessionOperationException) {
            false
        } catch (_: SessionOperationRejectedException) {
            false
        }
    }
}

internal val TimelineManualSyncEvent.sessionStamp: SessionOperationStamp
    get() = when (this) {
        is TimelineManualSyncEvent.Started -> request.sessionStamp
        is TimelineManualSyncEvent.Completed -> result.request.sessionStamp
        is TimelineManualSyncEvent.Failed -> request.sessionStamp
        is TimelineManualSyncEvent.SessionCancelled -> request.sessionStamp
    }

internal fun TimelineManualSyncEvent.matchesActiveRequest(
    activeRequestId: Long?
): Boolean = activeRequestId != null && requestId == activeRequestId

internal val TimelineManualSyncEvent.requestId: Long
    get() = when (this) {
        is TimelineManualSyncEvent.Started -> request.requestId
        is TimelineManualSyncEvent.Completed -> result.request.requestId
        is TimelineManualSyncEvent.Failed -> request.requestId
        is TimelineManualSyncEvent.SessionCancelled -> request.requestId
    }

private const val TIMELINE_MANUAL_SYNC_EVENT_BUFFER = 16
