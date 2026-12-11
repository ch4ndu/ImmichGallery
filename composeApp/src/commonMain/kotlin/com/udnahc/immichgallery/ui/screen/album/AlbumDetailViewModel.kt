package com.udnahc.immichgallery.ui.screen.album

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.udnahc.immichgallery.domain.action.auth.DirectSessionOperationRunner
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner
import com.udnahc.immichgallery.domain.action.detail.UpsertDetailMosaicArtifactsAction
import com.udnahc.immichgallery.domain.action.settings.SetTargetRowHeightAction
import com.udnahc.immichgallery.domain.action.settings.SetViewConfigAction
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.AssetDetail
import com.udnahc.immichgallery.domain.model.AssetStackLookup
import com.udnahc.immichgallery.domain.model.DEFAULT_TARGET_ROW_HEIGHT
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheOwnerType
import com.udnahc.immichgallery.domain.model.GroupSize
import com.udnahc.immichgallery.domain.model.PhotoGridDisplayItem
import com.udnahc.immichgallery.domain.model.RowHeightBounds
import com.udnahc.immichgallery.domain.model.RowHeightScope
import com.udnahc.immichgallery.domain.model.RowItem
import com.udnahc.immichgallery.domain.model.RowItemKind
import com.udnahc.immichgallery.domain.model.TimelineDisplayIndex
import com.udnahc.immichgallery.domain.model.ViewConfig
import com.udnahc.immichgallery.domain.model.buildPhotoGridDisplayIndex
import com.udnahc.immichgallery.domain.model.rowHeightBoundsForViewport
import com.udnahc.immichgallery.domain.usecase.album.GetAlbumDetailUseCase
import com.udnahc.immichgallery.domain.usecase.asset.GetAssetDetailUseCase
import com.udnahc.immichgallery.domain.usecase.asset.GetAssetStackUseCase
import com.udnahc.immichgallery.domain.usecase.auth.GetApiKeyUseCase
import com.udnahc.immichgallery.domain.usecase.detail.GetDetailMosaicArtifactsUseCase
import com.udnahc.immichgallery.domain.usecase.settings.GetTargetRowHeightUseCase
import com.udnahc.immichgallery.domain.usecase.settings.GetViewConfigUseCase
import com.udnahc.immichgallery.ui.model.ConnectionUiMessage
import com.udnahc.immichgallery.ui.component.detailPaginationCursorAfterFailure
import com.udnahc.immichgallery.ui.screen.detail.PhotoGridDetailLayoutCoordinator
import com.udnahc.immichgallery.ui.screen.detail.PhotoGridDetailLayoutSnapshot
import com.udnahc.immichgallery.ui.util.DetailSyncGate
import com.udnahc.immichgallery.ui.util.MosaicConfigPreparationCoordinator
import com.udnahc.immichgallery.ui.util.MosaicWorkScheduler
import com.udnahc.immichgallery.ui.util.SyncActivityKey
import com.udnahc.immichgallery.ui.util.SyncActivityTracker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lighthousegames.logging.logging

@Immutable
data class AlbumDetailState(
    val albumName: String = "",
    val assets: List<Asset> = emptyList(),
    val assetIds: List<String> = assets.map(Asset::id),
    val availableWidth: Float = 0f,
    val targetRowHeight: Float = DEFAULT_TARGET_ROW_HEIGHT,
    val rowHeightBounds: RowHeightBounds = rowHeightBoundsForViewport(0f),
    val groupSize: GroupSize = GroupSize.MONTH,
    val viewConfig: ViewConfig = ViewConfig(),
    val displayItems: List<PhotoGridDisplayItem> = emptyList(),
    val displayIndex: TimelineDisplayIndex = TimelineDisplayIndex(),
    val isSourceReady: Boolean = false,
    val isLoading: Boolean = false,
    val error: ConnectionUiMessage? = null,
    val bannerError: ConnectionUiMessage? = null,
    val lastSyncedAt: Long? = null,
    val isBuilding: Boolean = false,
    val isSyncing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = true,
    val nextPage: Int? = 1,
    internal val standardViewerAssets: List<Asset>? = null
)

class AlbumDetailViewModel(
    private val getAlbumDetailUseCase: GetAlbumDetailUseCase,
    getApiKeyUseCase: GetApiKeyUseCase,
    private val getAssetDetailUseCase: GetAssetDetailUseCase,
    private val getAssetStackUseCase: GetAssetStackUseCase,
    private val getTargetRowHeightUseCase: GetTargetRowHeightUseCase,
    private val getViewConfigUseCase: GetViewConfigUseCase,
    private val setTargetRowHeightAction: SetTargetRowHeightAction,
    private val setViewConfigAction: SetViewConfigAction,
    private val mosaicConfigPreparationCoordinator: MosaicConfigPreparationCoordinator,
    private val mosaicWorkScheduler: MosaicWorkScheduler,
    private val getDetailMosaicArtifactsUseCase: GetDetailMosaicArtifactsUseCase,
    private val upsertDetailMosaicArtifactsAction: UpsertDetailMosaicArtifactsAction,
    private val syncActivityTracker: SyncActivityTracker,
    private val albumId: String,
    private val sessionOperationRunner: SessionOperationRunner = DirectSessionOperationRunner,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    val apiKey: String = getApiKeyUseCase()

    private val log = logging("AlbumDetailViewModel")
    private var hasSavedTargetRowHeight =
        getTargetRowHeightUseCase.hasSavedValue(RowHeightScope.ALBUM_DETAIL)
    private var savedTargetRowHeight = getTargetRowHeightUseCase(RowHeightScope.ALBUM_DETAIL)
    private val mosaicOwnerKey = "album:$albumId"
    private var syncJob: Job? = null
    private var loadMoreJob: Job? = null
    private var albumOrder: String = "desc"
    private val detailSyncGate = DetailSyncGate()
    private val _state = MutableStateFlow(
        AlbumDetailState(
            targetRowHeight = savedTargetRowHeight,
            viewConfig = getViewConfigUseCase().normalized
        )
    )
    val state: StateFlow<AlbumDetailState> = _state.asStateFlow()
    private val layoutCoordinator = PhotoGridDetailLayoutCoordinator(
        scope = viewModelScope,
        hasSavedTargetRowHeight = hasSavedTargetRowHeight,
        savedTargetRowHeight = savedTargetRowHeight,
        targetRowHeightScope = RowHeightScope.ALBUM_DETAIL,
        ownerKey = mosaicOwnerKey,
        logTag = "AlbumDetailViewModel",
        mosaicConfigPreparationCoordinator = mosaicConfigPreparationCoordinator,
        mosaicWorkScheduler = mosaicWorkScheduler,
        getState = { _state.value },
        updateState = { transform -> _state.update(transform) },
        snapshotOf = AlbumDetailState::layoutSnapshot,
        withAvailableWidth = { state, width, target ->
            state.copy(
                availableWidth = width,
                targetRowHeight = target
            )
        },
        withViewportHeight = { state, target, bounds ->
            state.copy(
                targetRowHeight = target,
                rowHeightBounds = bounds
            )
        },
        withTargetRowHeight = { state, target -> state.copy(targetRowHeight = target) },
        withGroupSize = { state, groupSize -> state.copy(groupSize = groupSize) },
        withViewConfig = { state, viewConfig -> state.copy(viewConfig = viewConfig) },
        withDisplayItems = { state, items -> state.withDisplayItems(items) },
        persistTargetRowHeight = { scope, height -> setTargetRowHeightAction(scope, height) },
        persistViewConfig = { setViewConfigAction(it) },
        cacheOwnerType = DetailMosaicCacheOwnerType.ALBUM,
        cacheOwnerId = albumId,
        isPersistentCacheComplete = { _state.value.hasMore == false },
        readPersistentArtifacts = { lookup, version, ownerFingerprint ->
            getDetailMosaicArtifactsUseCase(lookup, version, expectedOwnerFingerprint = ownerFingerprint)
        },
        upsertPersistentArtifacts = upsertDetailMosaicArtifactsAction::invoke,
        sessionOperationRunner = sessionOperationRunner
    )

    suspend fun getAssetDetail(assetId: String): Result<AssetDetail> =
        getAssetDetailUseCase(assetId)

    suspend fun getAssetStack(assetId: String): Result<AssetStackLookup> =
        getAssetStackUseCase(assetId)

    fun activateForegroundMosaic() {
        layoutCoordinator.activateForegroundMosaic()
    }

    fun deactivateForegroundMosaic() {
        layoutCoordinator.deactivateForegroundMosaic()
    }

    init {
        viewModelScope.launch(ioDispatcher) {
            val cachedName = getAlbumDetailUseCase.getCachedAlbumName(albumId)
            if (cachedName != null) {
                _state.update { it.copy(albumName = cachedName) }
            }

            getAlbumDetailUseCase.observeAssets(albumId).collect { assets ->
                log.d { "Room emitted <redacted> assets for album <redacted>" }
                _state.update {
                    it.withAssets(assets)
                }
                handleAssetEmission(assets)
            }
        }

        viewModelScope.launch(Dispatchers.Default) {
            getViewConfigUseCase.observe().collect { saved ->
                val config = saved.normalized
                if (config != _state.value.viewConfig) {
                    layoutCoordinator.onViewConfigObserved(config)
                }
            }
        }

        syncFromServer()
    }

    fun setAvailableWidth(widthDp: Float) {
        layoutCoordinator.setAvailableWidth(widthDp)
    }

    fun setAvailableViewportHeight(heightDp: Float) {
        layoutCoordinator.setAvailableViewportHeight(heightDp)
    }

    fun setTargetRowHeight(height: Float) {
        layoutCoordinator.setTargetRowHeight(height)
    }

    fun setGroupSize(size: GroupSize) {
        layoutCoordinator.setGroupSize(size)
    }

    suspend fun setViewConfig(config: ViewConfig) {
        layoutCoordinator.setViewConfig(config)
    }

    suspend fun prepareMosaicViewConfig(config: ViewConfig): Result<Unit> =
        withContext(Dispatchers.Default) {
            val normalized = config.normalized
            if (!normalized.cacheMosaicResults || !normalized.mosaicEnabled) return@withContext Result.success(Unit)
            syncActivityTracker.track(SyncActivityKey.MosaicPreparation) {
                mosaicConfigPreparationCoordinator.cancelObsoleteWork()
                syncJob?.takeIf { it.isActive }?.join()
                loadMoreJob?.takeIf { it.isActive }?.join()
                val fullSync = detailSyncGate.run {
                    if (!_state.value.hasMore) return@run null
                    val hasCachedAssets = getAlbumDetailUseCase.hasCachedAssets(albumId)
                    _state.update {
                        if (hasCachedAssets) it.copy(isSyncing = true, bannerError = null)
                        else it.copy(isBuilding = true, error = null)
                    }
                    try {
                        val result = getAlbumDetailUseCase.syncAll(albumId)
                        val syncResult = result.getOrElse { return@run result }
                        val assets = checkNotNull(syncResult.completeAssets)
                        val lastSync = getAlbumDetailUseCase.getLastSyncedAt(albumId)
                        albumOrder = syncResult.order
                        _state.update {
                            it.withAssets(assets).copy(
                                albumName = syncResult.albumName.ifBlank { it.albumName },
                                hasMore = false,
                                nextPage = null,
                                lastSyncedAt = lastSync
                            )
                        }
                        handleSyncedContentChange(syncResult.changed)
                        result
                    } finally {
                        _state.update { it.copy(isBuilding = false, isSyncing = false) }
                    }
                }
                val syncResult = fullSync?.getOrElse { return@track Result.failure(it) }
                layoutCoordinator.prepareMosaicViewConfig(normalized, syncResult?.completeAssets)
            }
        }

    fun setVisibleBucketIndexes(indexes: List<Int>) {
        layoutCoordinator.setVisibleBucketIndexes(indexes)
    }

    fun setScrollInProgress(inProgress: Boolean) {
        layoutCoordinator.setScrollInProgress(inProgress)
    }

    fun refreshAll() {
        syncFromServer()
    }

    fun loadMore() {
        val requestedPage = _state.value.nextPage
        while (true) {
            val current = _state.value
            if (syncJob?.isActive == true || current.isSyncing || current.isBuilding) return
            if (current.isLoadingMore || !current.hasMore) return
            if (requestedPage == null || current.nextPage != requestedPage) return
            if (_state.compareAndSet(current, current.copy(isLoadingMore = true))) break
        }

        loadMoreJob = viewModelScope.launch(ioDispatcher) {
            detailSyncGate.run {
                val current = _state.value
                val page = current.nextPage ?: return@run
                if (current.isSyncing || current.isBuilding || !current.hasMore || page != requestedPage) return@run
                getAlbumDetailUseCase.syncPage(albumId, page, albumOrder).fold(
                    onSuccess = { result ->
                        val assets = getAlbumDetailUseCase.getAlbumAssets(albumId)
                        val lastSync = if (!result.hasMore) {
                            getAlbumDetailUseCase.getLastSyncedAt(albumId)
                        } else {
                            null
                        }
                        albumOrder = result.order
                        _state.update {
                            it.withAssets(assets).copy(
                                albumName = result.albumName.ifBlank { it.albumName },
                                hasMore = result.hasMore,
                                nextPage = result.nextPage,
                                lastSyncedAt = lastSync ?: it.lastSyncedAt
                            )
                        }
                        handleSyncedContentChange(result.changed)
                    },
                    onFailure = { failure ->
                        _state.update {
                            val cursor = detailPaginationCursorAfterFailure(
                                hasMore = it.hasMore,
                                nextPage = it.nextPage,
                                failure = failure
                            )
                            it.copy(
                                hasMore = cursor.hasMore,
                                nextPage = cursor.nextPage
                            )
                        }
                    }
                )
            }
        }.also { job ->
            job.invokeOnCompletion { _state.update { it.copy(isLoadingMore = false) } }
        }
    }

    fun dismissBannerError() {
        _state.update { it.copy(bannerError = null) }
    }

    override fun onCleared() {
        layoutCoordinator.onCleared()
        super.onCleared()
    }

    private fun syncFromServer() {
        if (syncJob?.isActive == true || _state.value.isLoadingMore || loadMoreJob?.isActive == true) return
        syncJob = viewModelScope.launch(ioDispatcher) {
            syncActivityTracker.track(SyncActivityKey.AlbumDetail(albumId)) {
                detailSyncGate.run {
                    val hasCachedAssets = getAlbumDetailUseCase.hasCachedAssets(albumId)

                    if (!hasCachedAssets) {
                        _state.update { it.copy(isBuilding = true, error = null) }
                    } else {
                        _state.update { it.copy(isSyncing = true, bannerError = null) }
                    }

                    try {
                        val lastSync = getAlbumDetailUseCase.getLastSyncedAt(albumId)
                        _state.update { it.copy(lastSyncedAt = lastSync) }

                        getAlbumDetailUseCase.syncPage(albumId, page = 1).fold(
                            onSuccess = { result ->
                                val assets = getAlbumDetailUseCase.getAlbumAssets(albumId)
                                val completedAt = if (!result.hasMore) {
                                    getAlbumDetailUseCase.getLastSyncedAt(albumId)
                                } else {
                                    null
                                }
                                log.d { "Synced album detail for <redacted>" }
                                albumOrder = result.order
                                // Network success and grid-visible content changes are
                                // separate signals. Album-name-only refreshes update the
                                // title while keeping the current packed rows/Mosaic work.
                                _state.update {
                                    it.withAssets(assets).copy(
                                        albumName = result.albumName,
                                        hasMore = result.hasMore,
                                        nextPage = result.nextPage,
                                        isBuilding = false,
                                        isSyncing = false,
                                        error = null,
                                        lastSyncedAt = completedAt ?: it.lastSyncedAt
                                    )
                                }
                                handleSyncedContentChange(result.changed)
                            },
                            onFailure = { e ->
                                log.e { "Failed to sync album detail for <redacted>" }
                                if (!hasCachedAssets) {
                                    _state.update {
                                        val cursor = detailPaginationCursorAfterFailure(
                                            hasMore = it.hasMore,
                                            nextPage = it.nextPage,
                                            failure = e
                                        )
                                        it.copy(
                                            isBuilding = false,
                                            isSyncing = false,
                                            error = ConnectionUiMessage.NoConnectionToServer,
                                            hasMore = cursor.hasMore,
                                            nextPage = cursor.nextPage
                                        )
                                    }
                                } else {
                                    _state.update {
                                        val cursor = detailPaginationCursorAfterFailure(
                                            hasMore = it.hasMore,
                                            nextPage = it.nextPage,
                                            failure = e
                                        )
                                        it.copy(
                                            isSyncing = false,
                                            bannerError = ConnectionUiMessage.CannotConnectToServer,
                                            hasMore = cursor.hasMore,
                                            nextPage = cursor.nextPage
                                        )
                                    }
                                }
                            }
                        )
                    } finally {
                        // Clear this operation's flags before another sync acquires the gate.
                        _state.update { it.copy(isBuilding = false, isSyncing = false) }
                    }
                }
            }
        }
    }

    private fun handleAssetEmission(assets: List<Asset>) {
        layoutCoordinator.handleAssetEmission(assets)
    }

    private fun handleSyncedContentChange(changed: Boolean) {
        layoutCoordinator.handleSyncedContentChange(changed)
    }

}

private fun AlbumDetailState.withAssets(assets: List<Asset>): AlbumDetailState {
    if (isSourceReady && this.assets == assets) return this
    val viewerAssets = standardViewerAssets?.let { ordered ->
        // Room can replace or clear membership before the next layout publishes.
        val currentById = assets.associateBy(Asset::id)
        ordered.mapNotNull { currentById[it.id] }
    }
    return copy(
        assets = assets,
        assetIds = assets.map(Asset::id),
        isSourceReady = true,
        standardViewerAssets = viewerAssets
    )
}

private fun AlbumDetailState.withDisplayItems(items: List<PhotoGridDisplayItem>): AlbumDetailState {
    // Publish traversal with the rows the user can tap. Date grouping can
    // move old cached entries (for example unknown dates) out of ref order.
    val standardRows = items.filterIsInstance<RowItem>().filter { it.kind == RowItemKind.STANDARD }
    val viewerAssets = standardRows.takeIf { it.isNotEmpty() }?.let { rows ->
        val currentById = assets.associateBy(Asset::id)
        rows.flatMap { row -> row.photos.mapNotNull { currentById[it.asset.id] } }
    }
    return copy(
        displayItems = items,
        displayIndex = buildPhotoGridDisplayIndex(items),
        standardViewerAssets = viewerAssets
    )
}

private fun AlbumDetailState.layoutSnapshot(): PhotoGridDetailLayoutSnapshot =
    PhotoGridDetailLayoutSnapshot(
        assets = assets,
        availableWidth = availableWidth,
        targetRowHeight = targetRowHeight,
        rowHeightBounds = rowHeightBounds,
        groupSize = groupSize,
        viewConfig = viewConfig,
        displayItems = displayItems
    )
