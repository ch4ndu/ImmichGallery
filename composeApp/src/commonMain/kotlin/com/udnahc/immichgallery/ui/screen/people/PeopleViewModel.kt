package com.udnahc.immichgallery.ui.screen.people

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.udnahc.immichgallery.domain.model.Person
import com.udnahc.immichgallery.domain.usecase.people.GetPeopleUseCase
import com.udnahc.immichgallery.ui.model.ConnectionUiMessage
import com.udnahc.immichgallery.ui.util.SyncActivityKey
import com.udnahc.immichgallery.ui.util.SyncActivityTracker
import com.udnahc.immichgallery.ui.util.OwnerSingleFlightGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.lighthousegames.logging.logging

@Immutable
data class PeopleState(
    val people: List<Person> = emptyList(),
    val filteredPeople: List<Person> = emptyList(),
    val query: String = "",
    val appliedQuery: String? = null,
    val isLoading: Boolean = false,
    val error: ConnectionUiMessage? = null,
    val bannerError: ConnectionUiMessage? = null,
    val lastSyncedAt: Long? = null,
    val isBuilding: Boolean = false,
    val isSyncing: Boolean = false
)

class PeopleViewModel(
    private val getPeopleUseCase: GetPeopleUseCase,
    private val syncActivityTracker: SyncActivityTracker
) : ViewModel() {

    private val log = logging("PeopleViewModel")
    private val query = MutableStateFlow("")
    private val _state = MutableStateFlow(PeopleState())
    private val syncGate = OwnerSingleFlightGate()
    val state: StateFlow<PeopleState> = _state.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.Default) {
            combine(getPeopleUseCase.observe(), query) { people, query ->
                Triple(people, people.filterByQuery(query), query)
            }
                .flowOn(Dispatchers.Default)
                .collect { (people, filteredPeople, appliedQuery) ->
                    log.d { "Room emitted <redacted> people" }
                    _state.update {
                        if (it.query != appliedQuery) return@update it
                        it.copy(
                            people = people,
                            filteredPeople = filteredPeople,
                            appliedQuery = appliedQuery
                        )
                    }
                }
        }

        // Initial sync from network
        syncFromServer()
    }

    fun updateQuery(query: String) {
        _state.update { it.copy(query = query) }
        this.query.value = query
    }

    fun refreshAll() {
        syncFromServer()
    }

    fun dismissBannerError() {
        _state.update { it.copy(bannerError = null) }
    }

    private fun syncFromServer() {
        syncGate.launch(viewModelScope, Dispatchers.IO) {
            try {
                syncActivityTracker.track(SyncActivityKey.People) {
                    val hasCachedPeople = getPeopleUseCase.hasCachedPeople()

                    if (!hasCachedPeople) {
                        _state.update { it.copy(isBuilding = true, error = null) }
                    } else {
                        _state.update { it.copy(isSyncing = true, bannerError = null) }
                    }

                    val lastSync = getPeopleUseCase.getLastSyncedAt()
                    _state.update { it.copy(lastSyncedAt = lastSync) }

                    getPeopleUseCase.sync().fold(
                        onSuccess = {
                            log.d { "Synced people from server" }
                            _state.update {
                                it.copy(
                                    isBuilding = false,
                                    isSyncing = false,
                                    error = null
                                )
                            }
                        },
                        onFailure = {
                            log.e { "Failed to sync people from server" }
                            if (!hasCachedPeople) {
                                _state.update {
                                    it.copy(
                                        isBuilding = false,
                                        isSyncing = false,
                                        error = ConnectionUiMessage.NoConnectionToServer
                                    )
                                }
                            } else {
                                _state.update {
                                    it.copy(
                                        isSyncing = false,
                                        bannerError = ConnectionUiMessage.CannotConnectToServer
                                    )
                                }
                            }
                        }
                    )
                }
            } finally {
                _state.update { it.copy(isBuilding = false, isSyncing = false) }
            }
        }
    }

    private fun List<Person>.filterByQuery(query: String): List<Person> =
        if (query.isBlank()) this else filter { it.name.contains(query, ignoreCase = true) }
}
