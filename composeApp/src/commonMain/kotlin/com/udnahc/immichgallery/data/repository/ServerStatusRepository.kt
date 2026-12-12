package com.udnahc.immichgallery.data.repository

import com.udnahc.immichgallery.data.remote.ImmichApiService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatformTools
import org.koin.mp.Lockable

class ServerStatusRepository(
    private val apiService: ImmichApiService
) {
    private val _isOnline = MutableStateFlow(false)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val monitorLock = Lockable()
    private var monitoringJob: Job? = null

    fun startMonitoring(scope: CoroutineScope) {
        KoinPlatformTools.synchronized(monitorLock) {
            if (monitoringJob?.isActive != true) {
                monitoringJob = scope.launch(Dispatchers.IO) {
                    val job = coroutineContext.job
                    while (true) {
                        val online = try {
                            apiService.ping()
                            true
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            false
                        }
                        KoinPlatformTools.synchronized(monitorLock) {
                            if (monitoringJob === job && job.isActive) _isOnline.value = online
                        }
                        delay(PING_INTERVAL_MS)
                    }
                }
            }
        }
    }

    fun pauseMonitoring() = cancelMonitoring(resetStatus = false)

    fun stopMonitoring() = cancelMonitoring(resetStatus = true)

    private fun cancelMonitoring(resetStatus: Boolean) {
        KoinPlatformTools.synchronized(monitorLock) {
            val previous = monitoringJob
            monitoringJob = null
            previous?.cancel()
            if (resetStatus) _isOnline.value = false
        }
    }

    companion object {
        private const val PING_INTERVAL_MS = 30_000L
    }
}
