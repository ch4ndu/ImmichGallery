package com.udnahc.immichgallery.domain.action.auth

import com.udnahc.immichgallery.data.repository.ServerConfigRepository
import com.udnahc.immichgallery.data.repository.SessionStateRepository
import com.udnahc.immichgallery.runSuspendCatching

class ReplaceServerSessionAction(
    private val serverConfigRepository: ServerConfigRepository,
    private val sessionStateRepository: SessionStateRepository,
    private val serverScopedImageCache: ServerScopedImageCache,
    private val serverScopedStateClearer: ServerScopedStateClearer
) {
    suspend operator fun invoke(
        serverUrl: String,
        apiKey: String
    ): Result<Unit> = runSuspendCatching {
        val normalizedUrl = serverUrl.trimEnd('/')
        sessionStateRepository.mutateIf(shouldMutate = {
            val current = serverConfigRepository.currentSession()
            current.serverUrl.trimEnd('/') != normalizedUrl || current.apiKey != apiKey
        }) {
            var restoreConfiguration: ((Throwable) -> Unit)? = null
            try {
                serverScopedImageCache.rotateAndClearAround {
                    serverScopedStateClearer.clear()
                    restoreConfiguration = serverConfigRepository.replaceSession(normalizedUrl, apiKey)
                }
            } catch (failure: Throwable) {
                // Loader installation can fail after the configuration was saved.
                restoreConfiguration?.invoke(failure)
                throw failure
            }
        }
    }
}
