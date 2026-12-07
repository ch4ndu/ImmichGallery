package com.udnahc.immichgallery.ui.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.udnahc.immichgallery.domain.action.auth.MonitorServerStatusAction
import com.udnahc.immichgallery.domain.action.auth.StopServerStatusMonitoringAction
import com.udnahc.immichgallery.domain.action.auth.ClearServerConfigAction
import com.udnahc.immichgallery.domain.action.settings.SetTimelineGroupSizeAction
import com.udnahc.immichgallery.domain.action.settings.SetViewConfigAction
import com.udnahc.immichgallery.domain.model.TimelineGroupSize
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.usecase.auth.GetServerStatusUseCase
import com.udnahc.immichgallery.domain.usecase.settings.GetTimelineGroupSizeUseCase
import com.udnahc.immichgallery.domain.usecase.settings.GetViewConfigUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.udnahc.immichgallery.ui.model.MainUiMessage

@androidx.compose.runtime.Immutable
data class MainScreenState(
    val isLoggingOut: Boolean = false,
    val logoutCompleted: Boolean = false,
    val message: MainUiMessage? = null
) {
    val acceptsNavigation: Boolean get() = !isLoggingOut && !logoutCompleted
}

class MainScreenViewModel(
    getServerStatusUseCase: GetServerStatusUseCase,
    private val monitorServerStatusAction: MonitorServerStatusAction,
    private val stopServerStatusMonitoringAction: StopServerStatusMonitoringAction,
    getTimelineGroupSizeUseCase: GetTimelineGroupSizeUseCase,
    private val setTimelineGroupSizeAction: SetTimelineGroupSizeAction,
    getViewConfigUseCase: GetViewConfigUseCase,
    private val setViewConfigAction: SetViewConfigAction,
    private val clearServerConfigAction: ClearServerConfigAction,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    private val _screenState = MutableStateFlow(MainScreenState())
    val screenState: StateFlow<MainScreenState> = _screenState.asStateFlow()
    // A server-state clear can stop the poller while Main is still in the foreground.
    private var monitoringActive = false

    val isServerOnline: StateFlow<Boolean> = getServerStatusUseCase()
    val timelineGroupSize: StateFlow<TimelineGroupSize> =
        getTimelineGroupSizeUseCase.observe()
            .map { saved -> saved.toTimelineGroupSize() }
            .flowOn(Dispatchers.Default)
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                getTimelineGroupSizeUseCase().toTimelineGroupSize()
            )
    val viewConfig: StateFlow<ViewConfig> =
        getViewConfigUseCase.observe()
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                getViewConfigUseCase()
            )

    fun startServerStatusMonitoring() {
        monitoringActive = true
        monitorServerStatusAction(viewModelScope)
    }

    fun stopServerStatusMonitoring() {
        monitoringActive = false
        stopServerStatusMonitoringAction()
    }

    fun setTimelineGroupSize(size: TimelineGroupSize) {
        if (size == timelineGroupSize.value) return
        setTimelineGroupSizeAction(size.apiValue)
    }

    fun setViewConfig(config: ViewConfig) {
        if (config.normalized == viewConfig.value) return
        setViewConfigAction(config)
    }

    fun logout() {
        while (true) {
            val current = _screenState.value
            if (!current.acceptsNavigation) return
            if (_screenState.compareAndSet(current, current.copy(isLoggingOut = true, message = null))) break
        }
        viewModelScope.launch {
            withContext(workerDispatcher) { clearServerConfigAction() }.fold(
                onSuccess = {
                    // Keep completion until navigation removes this Main owner, including
                    // collector gaps during host recreation or an outgoing transition.
                    _screenState.update { it.copy(isLoggingOut = false, logoutCompleted = true) }
                },
                onFailure = {
                    if (monitoringActive) monitorServerStatusAction(viewModelScope)
                    _screenState.update {
                        it.copy(isLoggingOut = false, message = MainUiMessage.LogoutFailed)
                    }
                }
            )
        }
    }

    fun consumeMessage() {
        _screenState.update { it.copy(message = null) }
    }

    private fun String.toTimelineGroupSize(): TimelineGroupSize =
        TimelineGroupSize.entries.find { it.apiValue == this } ?: TimelineGroupSize.MONTH
}
