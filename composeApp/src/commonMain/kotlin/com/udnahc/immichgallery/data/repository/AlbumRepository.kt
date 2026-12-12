package com.udnahc.immichgallery.data.repository

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.dao.AlbumDao
import com.udnahc.immichgallery.data.local.dao.AlbumAssetRefOrder
import com.udnahc.immichgallery.data.local.dao.SQLITE_IN_QUERY_CHUNK_SIZE
import com.udnahc.immichgallery.data.local.dao.AssetDao
import com.udnahc.immichgallery.data.local.dao.DetailMosaicCacheDao
import com.udnahc.immichgallery.data.local.dao.SyncMetadataDao
import com.udnahc.immichgallery.data.local.entity.AlbumAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.AlbumEntity
import com.udnahc.immichgallery.data.local.entity.SyncMetadataEntity
import com.udnahc.immichgallery.data.model.AlbumDetailResponse
import com.udnahc.immichgallery.data.model.nextPageNumberAfter
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.domain.model.Album
import com.udnahc.immichgallery.domain.model.AlbumDetailSyncResult
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.DetailMosaicCacheOwnerType
import com.udnahc.immichgallery.domain.model.toAlbumEntity
import com.udnahc.immichgallery.domain.model.toDomain
import com.udnahc.immichgallery.domain.model.toDomainOrNull
import com.udnahc.immichgallery.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

class AlbumRepository(
    private val database: AppDatabase,
    private val apiService: ImmichApiService,
    private val albumDao: AlbumDao,
    private val assetDao: AssetDao,
    private val syncMetadataDao: SyncMetadataDao,
    private val serverConfigRepository: ServerConfigRepository,
    private val editsEnricher: AssetEditsEnricher,
    private val detailMosaicCacheDao: DetailMosaicCacheDao,
    private val sessionStateRepository: SessionStateRepository
) {
    private val activeDetails = MutableStateFlow(emptySet<DetailRequest>())

    private fun baseUrl(): String = serverConfigRepository.getServerUrl().trimEnd('/')

    // --- Reactive Room reads ---

    fun observeAlbums(): Flow<List<Album>> =
        albumDao.observeAlbums()
            .map { entities ->
                val base = baseUrl()
                entities.map { it.toDomain(base) }
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    fun observeAlbumAssets(albumId: String): Flow<List<Asset>> =
        albumDao.observeAlbumAssets(albumId)
            .map { entities ->
                val base = baseUrl()
                entities.mapNotNull { it.toDomainOrNull(base) }
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    // --- Suspend reads ---

    suspend fun hasCachedAlbums(): Boolean =
        withContext(Dispatchers.IO) {
            albumDao.getAlbumCount() > 0
        }

    suspend fun hasCachedAlbumAssets(albumId: String): Boolean =
        withContext(Dispatchers.IO) {
            albumDao.getAlbumAssetCount(albumId) > 0
        }

    suspend fun getCachedAlbumName(albumId: String): String? {
        return withContext(Dispatchers.IO) {
            albumDao.getAlbum(albumId)?.name
        }
    }

    suspend fun getAlbumAssets(albumId: String): List<Asset> {
        val base = baseUrl()
        return withContext(Dispatchers.IO) {
            albumDao.getAlbumAssets(albumId).mapNotNull { it.toDomainOrNull(base) }
        }
    }

    suspend fun getLastSyncedAt(): Long? {
        return withContext(Dispatchers.IO) {
            syncMetadataDao.getLastSyncedAt(SYNC_SCOPE_ALBUMS)
        }
    }

    suspend fun getAlbumDetailLastSyncedAt(albumId: String): Long? {
        return withContext(Dispatchers.IO) {
            syncMetadataDao.getLastSyncedAt("$SYNC_SCOPE_ALBUM_PREFIX$albumId")
        }
    }

    // --- Network sync ---

    suspend fun syncAlbums(): Result<Unit> {
        return sessionStateRepository.withOperation { token -> runSuspendCatching {
            val responses = apiService.getAlbums()
            val entities = responses.map { it.toAlbumEntity() }
            val listedIds = entities.map { it.id }.toSet()
            sessionStateRepository.withCommit(token) {
                // Publish the listing and its invalidations together, even if the caller is cancelled.
                withContext(Dispatchers.IO + NonCancellable) {
                    database.useWriterConnection { transactor ->
                        transactor.immediateTransaction {
                            val removedAlbumIds = albumDao.getAlbumIds().toSet() - listedIds
                            removedAlbumIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { removedIds ->
                                val removedAssetIds = removedIds.flatMap { id ->
                                    albumDao.getAlbumAssetRefOrders(id).map { it.assetId }
                                }
                                albumDao.clearAlbumRefsForAlbums(removedIds)
                                assetDao.pruneRemovedAssetCandidates(removedAssetIds)
                                detailMosaicCacheDao.clearOwnerCaches(
                                    DetailMosaicCacheOwnerType.ALBUM.name,
                                    removedIds
                                )
                                syncMetadataDao.clearScopes(
                                    removedIds.map { "$SYNC_SCOPE_ALBUM_PREFIX$it" }
                                )
                            }
                            albumDao.replaceAlbums(entities)
                            syncMetadataDao.upsert(
                                SyncMetadataEntity(SYNC_SCOPE_ALBUMS, currentEpochMillis())
                            )
                        }
                    }
                    activeDetails.update { requests ->
                        requests.filterTo(mutableSetOf()) { it.albumId in listedIds }
                    }
                }
            }
        } }
    }

    suspend fun syncAlbumAssetsPage(
        albumId: String,
        page: Int,
        order: String? = null,
        size: Int = ALBUM_PAGE_SIZE
    ): Result<AlbumDetailSyncResult> {
        return withDetailRequest(albumId) { token, request -> runSuspendCatching {
            val revisions = assetDao.editRevisionSnapshot()
            val pageWindow = detailRawPageWindow(page, size)
            val baseRawOffset = pageWindow.startSortOrder
            val detail = if (page == 1) apiService.getAlbumDetail(albumId) else null
            val resolvedOrder = normalizeAlbumOrder(detail?.order ?: order)
            val response = apiService.getAlbumAssets(albumId, page, size, resolvedOrder)
            val nextPage = response.assets.nextPageNumberAfter(page)
            nextPage?.let { detailRawPageWindow(it, size) }
            val rawItems = response.assets.items
            val hasMore = nextPage != null
            val pageWindowEnd = if (hasMore) {
                pageWindow.endSortOrder
            } else {
                detailRawBoundaryAfter(baseRawOffset, rawItems.size)
            }
            val skippedRawRange = detailSkippedForwardRawRange(page, nextPage, size)
            val supportedAssets = supportedDetailRawAssetResponses(rawItems, baseRawOffset)
            sessionStateRepository.withCommit(token) {
                ensureDetailIsCurrent(request)
                database.ensureEditsResolutionVersion()
            }
            val assetEntities = prepareDetailAssetEntities(
                supportedAssets.map { it.response },
                assetDao,
                editsEnricher,
                revisions.keys
            )
            val fetchedRefs = detailRawAssetRefs(supportedAssets)
            val crossRefs = albumRawCrossRefs(albumId, supportedAssets)
            var albumName = ""
            var changed = false
            sessionStateRepository.withCommit(token) {
                ensureDetailIsCurrent(request)
                withContext(Dispatchers.IO) {
                    database.useWriterConnection { transactor ->
                        transactor.immediateTransaction {
                        assetDao.checkEditRevisions(revisions, assetEntities)
                        val before = albumDao.getAlbumAssets(albumId)
                        val cachedAlbum = albumDao.getAlbum(albumId)
                        albumName = detail?.albumName ?: cachedAlbum?.name.orEmpty()
                        if (detail != null) {
                            albumDao.upsertAlbums(listOf(detail.withCachedMetadata(cachedAlbum)))
                        }
                        val existingWindowRefs =
                            if (hasMore) {
                                albumDao.getAlbumAssetRefOrdersInSortRange(
                                    albumId = albumId,
                                    startSortOrder = baseRawOffset,
                                    endSortOrder = pageWindowEnd
                                )
                            } else {
                                albumDao.getAlbumAssetRefOrdersFromSortOrder(
                                    albumId = albumId,
                                    startSortOrder = baseRawOffset
                                )
                            }.toDetailRawAssetRefs()
                        val tailRefsAfterWindow = emptyList<DetailRawAssetRef>()
                        val rawWindowChanged = detailRawWindowChanged(
                            existingWindowRefs = existingWindowRefs,
                            fetchedRefs = fetchedRefs,
                            tailRefsAfterWindow = tailRefsAfterWindow,
                            hasMore = hasMore
                        )
                        val existingAssetsById = before.associateBy { it.id }
                        val skipReplacement = detailRawPageWriteUnchanged(
                            existingWindowRefs = existingWindowRefs,
                            fetchedRefs = fetchedRefs,
                            tailRefsAfterWindow = tailRefsAfterWindow,
                            existingAssetsById = existingAssetsById,
                            candidates = assetEntities,
                            hasMore = hasMore
                        )
                        val rangeToClear = skippedRawRange.takeUnless { rawWindowChanged }
                        val skippedAssetIds = rangeToClear?.let { range ->
                            albumDao.getAlbumAssetRefOrdersInSortRange(
                                albumId, range.startSortOrder, range.endSortOrder
                            ).map { it.assetId }
                        }.orEmpty()
                        val removedAssetCandidates = if (rawWindowChanged) {
                            albumDao.getAlbumAssetRefOrdersFromSortOrder(albumId, baseRawOffset)
                                .map { it.assetId }
                        } else skippedAssetIds
                        if (skipReplacement) {
                            assetDao.markNewlyResolvedDetailEdits(existingAssetsById, assetEntities)
                        } else {
                            assetDao.upsertAssetsRefreshingTimelineSnapshots(assetEntities)
                            if (rawWindowChanged) {
                                albumDao.replaceAlbumRefsFromSortOrder(
                                    albumId,
                                    baseRawOffset,
                                    crossRefs
                                )
                            } else {
                                albumDao.replaceAlbumRefsInSortRange(
                                    albumId = albumId,
                                    startSortOrder = baseRawOffset,
                                    endSortOrder = pageWindowEnd,
                                    refs = crossRefs
                                )
                            }
                        }
                        if (rangeToClear != null && skippedAssetIds.isNotEmpty()) {
                            albumDao.clearAlbumRefsInSortRange(
                                albumId = albumId,
                                startSortOrder = rangeToClear.startSortOrder,
                                endSortOrder = rangeToClear.endSortOrder
                            )
                        }
                        if (removedAssetCandidates.isNotEmpty()) {
                            assetDao.pruneRemovedAssetCandidates(removedAssetCandidates)
                        }
                        changed = (!skipReplacement || skippedAssetIds.isNotEmpty()) &&
                            orderedAssetsChanged(before, albumDao.getAlbumAssets(albumId))
                        if (changed) {
                            detailMosaicCacheDao.clearOwnerCache(
                                DetailMosaicCacheOwnerType.ALBUM.name,
                                albumId
                            )
                        }
                        if (!hasMore) {
                            syncMetadataDao.upsert(
                                SyncMetadataEntity(
                                    "$SYNC_SCOPE_ALBUM_PREFIX$albumId",
                                    currentEpochMillis()
                                )
                            )
                        }
                        }
                    }
                }
            }
            ensureDetailIsCurrent(request)
            AlbumDetailSyncResult(
                albumName = albumName,
                changed = changed,
                nextPage = nextPage,
                order = resolvedOrder
            )
        } }
    }

    suspend fun syncAllAlbumAssets(albumId: String): Result<AlbumDetailSyncResult> {
        return withDetailRequest(albumId) { token, request -> runSuspendCatching {
            val revisions = assetDao.editRevisionSnapshot()
            val detail = apiService.getAlbumDetail(albumId)
            val order = normalizeAlbumOrder(detail.order)
            val allItems = mutableListOf<DetailRawAssetResponse>()
            val consumedPages = mutableSetOf<Int>()
            var page = 1
            while (true) {
                val pageWindow = detailRawPageWindow(page, ALBUM_PAGE_SIZE)
                consumedPages += page
                val response = apiService.getAlbumAssets(albumId, page, ALBUM_PAGE_SIZE, order)
                allItems += supportedDetailRawAssetResponses(
                    response.assets.items,
                    pageWindow.startSortOrder
                )
                val nextPage = response.assets.nextPageNumberAfter(
                    currentPage = page,
                    consumedPages = consumedPages
                )
                nextPage?.let { detailRawPageWindow(it, ALBUM_PAGE_SIZE) }
                page = nextPage ?: break
            }
            sessionStateRepository.withCommit(token) {
                ensureDetailIsCurrent(request)
                database.ensureEditsResolutionVersion()
            }
            val assetEntities = prepareDetailAssetEntities(
                allItems.map { it.response },
                assetDao,
                editsEnricher,
                revisions.keys
            )
            val fetchedRefs = detailRawAssetRefs(allItems)
            val crossRefs = albumRawCrossRefs(albumId, allItems)
            var changed = false
            var completeAssets: List<Asset> = emptyList()
            sessionStateRepository.withCommit(token) {
                ensureDetailIsCurrent(request)
                withContext(Dispatchers.IO) {
                    database.useWriterConnection { transactor ->
                        transactor.immediateTransaction {
                        assetDao.checkEditRevisions(revisions, assetEntities)
                        val before = albumDao.getAlbumAssets(albumId)
                        val beforeRefs = albumDao.getAlbumAssetRefOrders(albumId).toDetailRawAssetRefs()
                        albumDao.upsertAlbums(listOf(detail.withCachedMetadata(albumDao.getAlbum(albumId))))
                        val existingAssetsById = before.associateBy { it.id }
                        val skipReplacement = detailRawFullWriteUnchanged(
                            existingRefs = beforeRefs,
                            fetchedRefs = fetchedRefs,
                            existingAssetsById = existingAssetsById,
                            candidates = assetEntities
                        )
                        if (skipReplacement) {
                            assetDao.markNewlyResolvedDetailEdits(existingAssetsById, assetEntities)
                        } else {
                            val removedAssetCandidates = beforeRefs.map { it.assetId }
                            assetDao.upsertAssetsRefreshingTimelineSnapshots(assetEntities)
                            albumDao.replaceAlbumRefs(albumId, crossRefs)
                            assetDao.pruneRemovedAssetCandidates(removedAssetCandidates)
                        }
                        changed = !skipReplacement && orderedAssetsChanged(before, albumDao.getAlbumAssets(albumId))
                        // Capture the complete prepared source under the same commit as its cache write.
                        // Never reread shared refs after publication: another page refresh may truncate them.
                        completeAssets = assetEntities.mapNotNull { it.toDomainOrNull(baseUrl()) }.toList()
                        if (changed) {
                            detailMosaicCacheDao.clearOwnerCache(
                                DetailMosaicCacheOwnerType.ALBUM.name,
                                albumId
                            )
                        }
                        syncMetadataDao.upsert(
                            SyncMetadataEntity(
                                "$SYNC_SCOPE_ALBUM_PREFIX$albumId",
                                currentEpochMillis()
                            )
                        )
                        }
                    }
                }
            }
            ensureDetailIsCurrent(request)
            AlbumDetailSyncResult(
                albumName = detail.albumName,
                changed = changed,
                nextPage = null,
                order = order,
                completeAssets = completeAssets
            )
        } }
    }

    private suspend fun <T> withDetailRequest(
        albumId: String,
        block: suspend (SessionOperationToken, DetailRequest) -> T
    ): T = sessionStateRepository.withOperation { token ->
        // Identity belongs to this operation, including across removal and re-add of the same ID.
        val request = DetailRequest(albumId)
        try {
            sessionStateRepository.withCommit(token) { activeDetails.update { it + request } }
            block(token, request)
        } finally {
            activeDetails.update { it - request }
        }
    }

    private fun ensureDetailIsCurrent(request: DetailRequest) {
        if (request !in activeDetails.value) {
            throw CancellationException("Album detail was superseded by the album list")
        }
    }

    private class DetailRequest(val albumId: String)

    internal suspend fun clearCacheForSessionMutation() {
        withContext(Dispatchers.IO) {
            database.useWriterConnection { transactor ->
                transactor.immediateTransaction {
                    albumDao.clearAlbums()
                    albumDao.clearAllAlbumRefs()
                }
            }
        }
    }

    private fun currentEpochMillis(): Long =
        kotlin.time.Clock.System.now().toEpochMilliseconds()

    private fun normalizeAlbumOrder(order: String?): String =
        if (order.equals("asc", ignoreCase = true)) "asc" else "desc"

    companion object {
        const val SYNC_SCOPE_ALBUMS = "albums"
        const val SYNC_SCOPE_ALBUM_PREFIX = "album:"
        private const val ALBUM_PAGE_SIZE = 250
    }
}

internal fun albumRawCrossRefs(
    albumId: String,
    items: List<DetailRawAssetResponse>
): List<AlbumAssetCrossRef> =
    items.map { item ->
        AlbumAssetCrossRef(albumId, item.response.id, item.sortOrder)
    }

internal fun albumSkippedForwardRawRange(
    page: Int,
    nextPage: Int?,
    size: Int
): DetailRawSortRange? = detailSkippedForwardRawRange(page, nextPage, size)

private fun List<AlbumAssetRefOrder>.toDetailRawAssetRefs(): List<DetailRawAssetRef> =
    map { ref -> DetailRawAssetRef(ref.assetId, ref.sortOrder) }

private fun AlbumDetailResponse.withCachedMetadata(cached: AlbumEntity?): AlbumEntity =
    AlbumEntity(
        id = id,
        name = albumName,
        assetCount = assetCount,
        thumbnailAssetId = cached?.thumbnailAssetId,
        updatedAt = cached?.updatedAt.orEmpty()
    )
