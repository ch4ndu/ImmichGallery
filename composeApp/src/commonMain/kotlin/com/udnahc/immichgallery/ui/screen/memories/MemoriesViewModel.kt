package com.udnahc.immichgallery.ui.screen.memories

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.udnahc.immichgallery.domain.model.AssetEditState
import com.udnahc.immichgallery.domain.model.withEditGeometry
import com.udnahc.immichgallery.domain.model.AssetDetail
import com.udnahc.immichgallery.domain.model.AssetStackLookup
import com.udnahc.immichgallery.domain.model.Memory
import com.udnahc.immichgallery.domain.model.MemoryAccessException
import com.udnahc.immichgallery.domain.usecase.asset.GetAssetDetailUseCase
import com.udnahc.immichgallery.domain.usecase.asset.GetAssetStackUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetApiKeyUseCase
import com.udnahc.immichgallery.domain.usecase.memory.GetMemoriesForDateUseCase
import com.udnahc.immichgallery.ui.model.MemoriesUiMessage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

@Immutable
data class MemoryOverlayOwnerSource(
    val memoryId: String,
    val assetIds: List<String>
)

@Immutable
data class MemoriesState(
    val memories: List<Memory> = emptyList(),
    val overlayOwners: List<MemoryOverlayOwnerSource> = memories.toOverlayOwnerSources(),
    val isLoading: Boolean = true,
    val error: MemoriesUiMessage? = null,
    val requestedDate: LocalDate? = null,
    val selectedMemoryId: String? = null,
    internal val activeRequestGeneration: Long = 0L
)

class MemoriesViewModel internal constructor(
    private val loadMemories: suspend (LocalDate) -> Result<List<Memory>>,
    val apiKey: String,
    private val loadAssetDetail: suspend (String) -> Result<AssetDetail>,
    private val loadAssetStack: suspend (String) -> Result<AssetStackLookup>,
    private val now: () -> Instant,
    private val systemTimeZone: () -> TimeZone,
    private val requestDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    constructor(
        getMemoriesForDateUseCase: GetMemoriesForDateUseCase,
        getApiKeyUseCase: GetApiKeyUseCase,
        getAssetDetailUseCase: GetAssetDetailUseCase,
        getAssetStackUseCase: GetAssetStackUseCase
    ) : this(
        loadMemories = getMemoriesForDateUseCase::invoke,
        apiKey = getApiKeyUseCase(),
        loadAssetDetail = getAssetDetailUseCase::invoke,
        loadAssetStack = getAssetStackUseCase::invoke,
        now = Clock.System::now,
        systemTimeZone = { TimeZone.currentSystemDefault() }
    )

    private val _state = MutableStateFlow(MemoriesState())
    val state: StateFlow<MemoriesState> = _state.asStateFlow()

    private var requestGeneration = 0L
    private var loadJob: Job? = null
    // A null selection follows the local clock on retry, including across midnight.
    private var selectedDate: LocalDate? = null

    internal fun observeEdits(revisions: Flow<Map<String, AssetEditState>>) {
        viewModelScope.launch(Dispatchers.Default) {
            // Also reapply edits when an older page request completes after the save.
            revisions.combine(_state.map { it.memories }.distinctUntilChanged()) { edits, _ -> edits }
                .collect { edits ->
                    if (edits.isEmpty()) return@collect
                    _state.update { current ->
                        val memories = current.memories.map { memory ->
                            val assets = memory.assets.withEditGeometry(edits)
                            if (assets === memory.assets) memory else memory.copy(assets = assets)
                        }
                        current.copy(memories = memories)
                    }
                }
        }
    }

    init {
        retry()
    }

    fun selectDate(date: LocalDate?) {
        selectedDate = date
        val requestedDate = requestDate()
        if (requestedDate != _state.value.requestedDate) load(requestedDate)
    }

    private fun requestDate(): LocalDate =
        selectedDate ?: now().toLocalDateTime(systemTimeZone()).date

    fun retry() = load(requestDate())

    private fun load(requestedDate: LocalDate) {
        loadJob?.cancel()
        requestGeneration++
        val generation = requestGeneration
        _state.update {
            it.copy(
                memories = emptyList(),
                overlayOwners = emptyList(),
                isLoading = true,
                error = null,
                requestedDate = requestedDate,
                selectedMemoryId = null,
                activeRequestGeneration = generation
            )
        }
        loadJob = viewModelScope.launch(requestDispatcher) {
            loadMemories(requestedDate).fold(
                onSuccess = { memories ->
                    val overlayOwners = memories.toOverlayOwnerSources()
                    updateForGeneration(generation) {
                        it.copy(
                            memories = memories,
                            overlayOwners = overlayOwners,
                            isLoading = false,
                            error = null
                        )
                    }
                },
                onFailure = { error ->
                    updateForGeneration(generation) {
                        it.copy(
                            isLoading = false,
                            error = error.toMemoriesUiMessage()
                        )
                    }
                }
            )
        }
    }

    fun selectMemory(memoryId: String) {
        _state.update { current ->
            if (current.memories.none { it.id == memoryId }) current
            else current.copy(selectedMemoryId = memoryId)
        }
    }

    suspend fun getAssetDetail(assetId: String): Result<AssetDetail> =
        loadAssetDetail(assetId)

    suspend fun getAssetStack(assetId: String): Result<AssetStackLookup> =
        loadAssetStack(assetId)

    private fun updateForGeneration(
        generation: Long,
        transform: (MemoriesState) -> MemoriesState
    ): Boolean {
        while (true) {
            val current = _state.value
            if (current.activeRequestGeneration != generation) return false
            if (_state.compareAndSet(current, transform(current))) return true
        }
    }
}

private fun List<Memory>.toOverlayOwnerSources(): List<MemoryOverlayOwnerSource> =
    map { memory ->
        MemoryOverlayOwnerSource(
            memoryId = memory.id,
            assetIds = memory.assets.map { it.id }
        )
    }

internal fun Throwable.toMemoriesUiMessage(): MemoriesUiMessage = when (this) {
    is MemoryAccessException.PermissionDenied -> MemoriesUiMessage.PermissionDenied
    is MemoryAccessException.Unavailable -> MemoriesUiMessage.Unavailable
    else -> MemoriesUiMessage.LoadFailed
}
