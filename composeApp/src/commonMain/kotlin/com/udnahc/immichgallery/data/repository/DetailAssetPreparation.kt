package com.udnahc.immichgallery.data.repository

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.dao.AssetDao
import com.udnahc.immichgallery.data.local.dao.SQLITE_IN_QUERY_CHUNK_SIZE
import com.udnahc.immichgallery.data.local.entity.AssetEntity
import com.udnahc.immichgallery.data.local.entity.SyncMetadataEntity
import com.udnahc.immichgallery.data.model.AssetResponse
import com.udnahc.immichgallery.data.model.ImmichPaginationCompatibilityException
import com.udnahc.immichgallery.domain.model.toAssetEntityOrNull
import com.udnahc.immichgallery.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class DetailSyncRequests(private val session: SessionStateRepository) {
    private val listMutex = Mutex()
    private val activeDetails = MutableStateFlow(emptySet<DetailRequest>())

    // Register before queuing so a session change also cancels waiting picker refreshes.
    suspend fun syncList(block: suspend (SessionOperationToken) -> Unit): Result<Unit> =
        session.withOperation { token ->
            listMutex.withLock { runSuspendCatching { block(token) } }
        }

    suspend fun <T> syncDetail(
        ownerId: String,
        block: suspend (DetailRequest) -> T
    ): Result<T> = session.withOperation { token ->
        val request = DetailRequest(ownerId, token)
        try {
            session.withCommit(token) { activeDetails.update { it + request } }
            runSuspendCatching { block(request).also { request.ensureCurrent() } }
        } finally {
            activeDetails.update { it - request }
        }
    }

    // Called inside the list commit after Room succeeds. Re-adding an ID cannot revive old work.
    fun invalidateDetails(removed: (String) -> Boolean) {
        activeDetails.update { requests -> requests.filterNotTo(mutableSetOf()) { removed(it.ownerId) } }
    }

    inner class DetailRequest(val ownerId: String, private val token: SessionOperationToken) {
        suspend fun commit(block: suspend () -> Unit) = session.withCommit(token) {
            ensureCurrent()
            block()
        }

        fun ensureCurrent() {
            if (this !in activeDetails.value) {
                throw CancellationException("Detail was superseded by the owner list")
            }
        }
    }
}

// Capture before requesting membership, when the affected IDs are still unknown.
// A late page or month must not replace a newer local crop, even if the asset
// was live-only or the new crop has the same aspect as the previous one.
internal suspend fun AssetDao.editRevisionSnapshot(): Map<String, String> =
    getEditRevisions().associate { it.assetId to it.revision }

internal suspend fun AssetDao.checkEditRevisions(
    snapshot: Map<String, String>,
    candidates: List<AssetEntity>
) {
    for (ids in candidates.asSequence().map { it.id }.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)) {
        val current = getEditRevisionsForAssets(ids).associate { it.assetId to it.revision }
        check(ids.all { snapshot[it] == current[it] }) {
            "Local edits changed during asset preparation"
        }
    }
}

internal data class DetailRawAssetResponse(
    val response: AssetResponse,
    val sortOrder: Int
)

internal data class DetailRawAssetRef(
    val assetId: String,
    val sortOrder: Int
)

internal data class DetailRawSortRange(
    val startSortOrder: Int,
    val endSortOrder: Int
)

internal const val EDITS_RESOLUTION_VERSION_SCOPE = "edits_resolution_version"
internal const val CURRENT_EDITS_RESOLUTION_VERSION = 2L

internal suspend fun AppDatabase.ensureEditsResolutionVersion() {
    withContext(Dispatchers.IO) {
        useWriterConnection { writer ->
            writer.immediateTransaction {
                val metadata = syncMetadataDao()
                if (metadata.getLastSyncedAt(EDITS_RESOLUTION_VERSION_SCOPE) == CURRENT_EDITS_RESOLUTION_VERSION) {
                    return@immediateTransaction
                }
                // Older resolved rows may have applied rotation to already-edited dimensions.
                assetDao().clearLegacyEditsResolved()
                metadata.upsert(SyncMetadataEntity(EDITS_RESOLUTION_VERSION_SCOPE, CURRENT_EDITS_RESOLUTION_VERSION))
            }
        }
    }
}

/**
 * Produces the final asset rows for an Album or Person sync before Room writes.
 * Reusing a known exact aspect prevents an unchanged owner refresh from
 * resetting [AssetEntity.editsResolved] and fetching `/edits` again.
 */
internal suspend fun prepareDetailAssetEntities(
    responses: List<AssetResponse>,
    assetDao: AssetDao,
    editsEnricher: AssetEditsEnricher,
    locallyEdited: Set<String> = emptySet()
): List<AssetEntity> {
    val candidates = responses.mapNotNull { response ->
        response.toAssetEntityOrNull()?.let { response to it }
    }
    if (candidates.isEmpty()) return emptyList()

    val cachedById = withContext(Dispatchers.IO) {
        // Full-owner refreshes can exceed SQLite's bind limit even though network pages are bounded.
        candidates.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
            .flatMap { chunk -> assetDao.getAssetsByIds(chunk.map { (_, entity) -> entity.id }) }
            .associateBy { it.id }
    }
    val localEdits = editsEnricher.resolveLocalEdits(
        candidates.filter { (_, asset) -> asset.id in locallyEdited }.map { it.first }
    )
    val aspectsById = mutableMapOf<String, Float>()
    val unresolved = candidates.mapNotNull { (response, candidate) ->
        if (!candidate.isEdited || candidate.id in localEdits) return@mapNotNull null
        val local = candidate.id in locallyEdited
        val cached = cachedById[candidate.id]
        // A failed local lookup can retain saved geometry even while server derivatives lag.
        if (cached != null && matchesResolvedMetadata(candidate, cached) &&
            (local || editsEnricher.matchesDetailResolution(response, cached.aspectRatio))
        ) {
            aspectsById[candidate.id] = cached.aspectRatio
            null
        } else {
            response.takeUnless { local }
        }
    }
    aspectsById.putAll(editsEnricher.resolve(unresolved))
    return candidates.map { (_, candidate) ->
        localEdits[candidate.id]?.let { return@map it }
        val aspect = aspectsById[candidate.id] ?: return@map candidate
        candidate.copy(aspectRatio = aspect, editsResolved = true)
    }
}

private fun matchesResolvedMetadata(
    candidate: AssetEntity,
    cached: AssetEntity
): Boolean =
    cached.isEdited &&
        cached.editsResolved &&
        candidate.id == cached.id &&
        candidate.type == cached.type &&
        candidate.fileName == cached.fileName &&
        candidate.createdAt == cached.createdAt &&
        candidate.isFavorite == cached.isFavorite &&
        candidate.stackCount == cached.stackCount

internal fun supportedDetailRawAssetResponses(
    responses: List<AssetResponse>,
    baseRawOffset: Int
): List<DetailRawAssetResponse> =
    responses.mapIndexedNotNull { rawIndex, response ->
        if (response.toAssetEntityOrNull() == null) {
            null
        } else {
            DetailRawAssetResponse(response, checkedDetailRawOffset(baseRawOffset, rawIndex))
        }
    }

internal fun detailRawPageWindow(page: Int, size: Int): DetailRawSortRange {
    if (page <= 0 || size <= 0) {
        detailPaginationCompatibilityFailure()
    }
    val start = (page.toLong() - 1L) * size.toLong()
    val end = start + size.toLong()
    return DetailRawSortRange(
        startSortOrder = checkedDetailRawSortOrder(start),
        endSortOrder = checkedDetailRawSortOrder(end)
    )
}

internal fun detailRawBoundaryAfter(
    startSortOrder: Int,
    rawCount: Int
): Int {
    if (rawCount < 0) {
        detailPaginationCompatibilityFailure()
    }
    return checkedDetailRawSortOrder(startSortOrder.toLong() + rawCount.toLong())
}

internal fun detailSkippedForwardRawRange(
    page: Int,
    nextPage: Int?,
    size: Int
): DetailRawSortRange? {
    if (nextPage == null || nextPage.toLong() <= page.toLong() + 1L) return null
    val currentWindow = detailRawPageWindow(page, size)
    val nextWindow = detailRawPageWindow(nextPage, size)
    return DetailRawSortRange(
        startSortOrder = currentWindow.endSortOrder,
        endSortOrder = nextWindow.startSortOrder
    ).takeIf { it.startSortOrder < it.endSortOrder }
}

internal fun detailRawAssetRefs(items: List<DetailRawAssetResponse>): List<DetailRawAssetRef> =
    items.map { item -> DetailRawAssetRef(item.response.id, item.sortOrder) }

internal fun detailRawWindowChanged(
    existingWindowRefs: List<DetailRawAssetRef>,
    fetchedRefs: List<DetailRawAssetRef>,
    tailRefsAfterWindow: List<DetailRawAssetRef>,
    hasMore: Boolean
): Boolean {
    if (existingWindowRefs != fetchedRefs) return true
    return !hasMore && tailRefsAfterWindow.isNotEmpty()
}

internal fun detailRawPageWriteUnchanged(
    existingWindowRefs: List<DetailRawAssetRef>,
    fetchedRefs: List<DetailRawAssetRef>,
    tailRefsAfterWindow: List<DetailRawAssetRef>,
    existingAssetsById: Map<String, AssetEntity>,
    candidates: List<AssetEntity>,
    hasMore: Boolean
): Boolean {
    if (detailRawWindowChanged(existingWindowRefs, fetchedRefs, tailRefsAfterWindow, hasMore)) {
        return false
    }
    return detailAssetContentUnchanged(existingAssetsById, candidates)
}

private fun checkedDetailRawOffset(
    baseRawOffset: Int,
    rawIndex: Int
): Int {
    if (baseRawOffset < 0 || rawIndex < 0) {
        detailPaginationCompatibilityFailure()
    }
    return checkedDetailRawSortOrder(baseRawOffset.toLong() + rawIndex.toLong())
}

private fun checkedDetailRawSortOrder(value: Long): Int {
    if (value < 0L || value > Int.MAX_VALUE.toLong()) {
        detailPaginationCompatibilityFailure()
    }
    return value.toInt()
}

private fun detailPaginationCompatibilityFailure(): Nothing =
    throw ImmichPaginationCompatibilityException("Invalid Immich detail pagination response")

internal fun detailRawFullWriteUnchanged(
    existingRefs: List<DetailRawAssetRef>,
    fetchedRefs: List<DetailRawAssetRef>,
    existingAssetsById: Map<String, AssetEntity>,
    candidates: List<AssetEntity>
): Boolean {
    if (existingRefs != fetchedRefs) return false
    return detailAssetContentUnchanged(existingAssetsById, candidates)
}

private fun detailAssetContentUnchanged(
    existingAssetsById: Map<String, AssetEntity>,
    candidates: List<AssetEntity>
): Boolean = candidates.none { candidate ->
    orderedAssetFingerprintChanged(existingAssetsById[candidate.id], candidate)
}

// Called in the owner transaction after confirming the fetched refs and visible asset fields match.
internal suspend fun AssetDao.updateDetailEditResolution(
    existingAssetsById: Map<String, AssetEntity>,
    candidates: List<AssetEntity>
) {
    val newlyResolvedIds = candidates.asSequence()
        .filter { it.editsResolved && existingAssetsById[it.id]?.editsResolved == false }
        .map { it.id }
    for (ids in newlyResolvedIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)) {
        markEditsResolved(ids)
    }
    // A failed recheck can leave the same approximate aspect. Retry it on the next refresh.
    val unresolved = candidates.filter { !it.editsResolved && existingAssetsById[it.id]?.editsResolved == true }
    if (unresolved.isNotEmpty()) upsertAssetsRefreshingTimelineSnapshots(unresolved)
}
