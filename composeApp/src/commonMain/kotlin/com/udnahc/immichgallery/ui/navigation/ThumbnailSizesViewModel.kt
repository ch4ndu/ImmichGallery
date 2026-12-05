package com.udnahc.immichgallery.ui.navigation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.udnahc.immichgallery.domain.model.ThumbnailSizes
import com.udnahc.immichgallery.domain.usecase.auth.GetThumbnailSizesUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ThumbnailSession(
    val ownerEpoch: Long,
    val admission: Long,
    val sizes: ThumbnailSizes = ThumbnailSizes()
)

internal class ThumbnailSizesViewModel(
    private val getSizes: GetThumbnailSizesUseCase
) : ViewModel() {
    private val activeSession = MutableStateFlow<ThumbnailSession?>(null)
    val session = activeSession.asStateFlow()
    var loginConfirmed by mutableStateOf(false)
        private set

    private var completed: ThumbnailSession? = null
    private var nextAdmission = 0L
    private var lookup: Job? = null

    fun confirmLogin() {
        loginConfirmed = true
    }

    fun admit() {
        val owner = getSizes.ownerEpoch()
        val active = activeSession.value
        if (active?.ownerEpoch == owner && (lookup?.isActive == true || completed != null)) return

        lookup?.cancel()
        val admission = ++nextAdmission
        val previous = completed?.takeIf { it.ownerEpoch == owner }
        completed = previous
        activeSession.value = ThumbnailSession(owner, admission, previous?.sizes ?: ThumbnailSizes())
        if (previous != null) return

        lookup = viewModelScope.launch {
            val sizes = withContext(Dispatchers.IO) { getSizes(owner) }
            ensureActive()
            if (activeSession.value?.admission == admission && getSizes.ownerEpoch() == owner) {
                val result = ThumbnailSession(owner, admission, sizes)
                completed = result
                activeSession.value = result
            }
        }
    }

    fun suspendAdmission() {
        activeSession.value = null
        lookup?.cancel()
        lookup = null
    }

    fun endSession() {
        suspendAdmission()
        completed = null
        loginConfirmed = false
    }
}
