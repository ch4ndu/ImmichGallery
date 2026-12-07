package com.udnahc.immichgallery

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

actual object AppLifecycle {
    private var startedActivities = 0
    private val foregroundState = MutableStateFlow(false)
    actual val isForeground: StateFlow<Boolean> = foregroundState

    @Synchronized
    internal fun activityStarted() {
        startedActivities++
        foregroundState.value = true
    }

    @Synchronized
    internal fun activityStopped() {
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        foregroundState.value = startedActivities > 0
    }
}
