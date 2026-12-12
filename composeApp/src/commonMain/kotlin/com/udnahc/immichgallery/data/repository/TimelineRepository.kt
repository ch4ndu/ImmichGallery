package com.udnahc.immichgallery.data.repository

import androidx.room.deferredTransaction
import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteException
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.dao.SQLITE_IN_QUERY_CHUNK_SIZE
import com.udnahc.immichgallery.data.local.dao.AssetDao
import com.udnahc.immichgallery.data.local.dao.SyncMetadataDao
import com.udnahc.immichgallery.data.local.dao.TimelineDao
import com.udnahc.immichgallery.data.local.dao.TimelineBucketVerificationRow
import com.udnahc.immichgallery.data.local.dao.TIMELINE_CATALOG_SCOPE
import com.udnahc.immichgallery.data.local.dao.TIMELINE_COLD_COMPLETE_SCOPE
import com.udnahc.immichgallery.data.local.dao.TIMELINE_MONTH_SCOPE_PREFIX
import com.udnahc.immichgallery.data.local.dao.changedTimelineSnapshots
import com.udnahc.immichgallery.data.local.dao.checkTimelineSnapshots
import com.udnahc.immichgallery.data.local.dao.matchesAssets
import com.udnahc.immichgallery.data.local.entity.AssetEntity
import com.udnahc.immichgallery.data.local.entity.SyncMetadataEntity
import com.udnahc.immichgallery.data.local.entity.TimelineAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.TimelineBucketEntity
import com.udnahc.immichgallery.data.local.entity.TimelineBucketSnapshotEntity
import com.udnahc.immichgallery.data.model.AssetResponse
import com.udnahc.immichgallery.data.model.orientedDimensions
import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.data.remote.TimelineApiCompatibilityException
import com.udnahc.immichgallery.domain.model.Asset
import com.udnahc.immichgallery.domain.model.TimelineAssetSyncCompatibilityException
import com.udnahc.immichgallery.domain.model.TimelineAssetSyncResult
import com.udnahc.immichgallery.domain.model.TimelineBucket
import com.udnahc.immichgallery.domain.model.TimelineBucketAssetSyncResult
import com.udnahc.immichgallery.domain.model.TimelineBucketSnapshot
import com.udnahc.immichgallery.domain.model.TimelineBucketSyncResult
import com.udnahc.immichgallery.domain.model.TimelineCacheException
import com.udnahc.immichgallery.domain.model.toAssetEntity
import com.udnahc.immichgallery.domain.model.toDomain
import com.udnahc.immichgallery.domain.model.toEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.lighthousegames.logging.logging

class TimelineRepository(
    private val database: AppDatabase,
    private val apiService: ImmichApiService,
    private val timelineDao: TimelineDao,
    private val assetDao: AssetDao,
    private val syncMetadataDao: SyncMetadataDao,
    private val serverConfigRepository: ServerConfigRepository,
    private val editsEnricher: AssetEditsEnricher,
    private val sessionStateRepository: SessionStateRepository
) {
    private val log = logging("TimelineRepository")
    private val ownership = TimelineOwnership(database, sessionStateRepository)
    // Shared by all bucket syncs on this repository, rather than multiplied per concurrent bucket.
    private val editedAssetRefreshPermits = Semaphore(EDITED_ASSET_REFRESH_PARALLELISM)
    // Access only inside the session commit/mutation boundary. Room rows take precedence;
    // these session-only copies bridge the gap between source and destination bucket writes.
    private val removedAssetMetadata = mutableMapOf<String, RemovedAssetMetadata>()
    private var removalRevision = 0L
    private var metadataRevision = 0L
    private var catalogRemovalRevision = 0L
    private var metadataRemovalWatermark = 0L

    private fun baseUrl(): String = serverConfigRepository.getServerUrl().trimEnd('/')

    // --- Reactive Room reads (UI observes these) ---

    fun observeBuckets(): Flow<List<TimelineBucket>> =
        observeVerification().map { it.buckets }.distinctUntilChanged()

    internal fun observeVerification(): Flow<TimelineVerification> = flow {
        var checkedOwnership = false
        timelineDao.observeVerification(TIMELINE_MONTH_SCOPE_PREFIX).collect { observed ->
            if (!checkedOwnership && observed.any { it.verifiedCount != null }) {
                val current = withContext(Dispatchers.IO) {
                    ownership.reconcile()
                    timelineDao.getVerification(TIMELINE_MONTH_SCOPE_PREFIX)
                }
                checkedOwnership = true
                emit(current)
            } else {
                emit(observed)
            }
        }
    }.map { rows ->
        TimelineVerification(
            buckets = rows.mapNotNull { it.toVerifiedBucket() },
            catalogVerified = rows.firstOrNull()?.catalogVerified == true,
            hasPendingMonths = rows.any { it.bucket != null && it.verifiedCount == null },
            fingerprints = rows.mapNotNull { row ->
                val bucket = row.bucket ?: return@mapNotNull null
                row.fingerprint?.let { bucket.timeBucket to it }
            }.toMap()
        )
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    suspend fun getAssetsForBucket(timeBucket: String): List<Asset> =
        getBucketSnapshot(timeBucket).assets

    suspend fun getBucketSnapshot(timeBucket: String): TimelineBucketSnapshot =
        checkNotNull(getVerifiedBucketSnapshot(timeBucket)) { "Timeline month is not verified" }

    internal suspend fun getVerifiedBucketSnapshot(
        timeBucket: String,
        expectedFingerprint: String? = null
    ): TimelineBucketSnapshot? {
        val base = baseUrl()
        return withContext(Dispatchers.IO) {
            ownership.reconcile(timeBucket)
            database.useReaderConnection { reader ->
                reader.deferredTransaction {
                    // A Room transfer may have committed before its verification reached the pager.
                    val count = if (expectedFingerprint == null) {
                        timelineDao.getVerifiedBucketCount(timeBucket, TIMELINE_MONTH_SCOPE_PREFIX)
                    } else {
                        timelineDao.getVerifiedBucketSnapshots(listOf(timeBucket)).singleOrNull()
                            ?.takeIf { it.fingerprintHash == expectedFingerprint }?.assetCount
                    } ?: return@deferredTransaction null
                    val assets = assetDao.getTimelineAssets(timeBucket)
                    if (assets.size != count) return@deferredTransaction null
                    val fingerprint = expectedFingerprint
                        ?: timelineDao.getBucketSnapshots(listOf(timeBucket)).singleOrNull()?.fingerprintHash
                    if (orderedAssetsFingerprint(assets) != fingerprint) return@deferredTransaction null
                    TimelineBucketSnapshot(timeBucket, assets.map { it.toDomain(base) }, count)
                }
            }
        }
    }

    internal suspend fun getVerifiedBuckets(): List<TimelineBucket> = withContext(Dispatchers.IO) {
        ownership.reconcile()
        timelineDao.getVerification(TIMELINE_MONTH_SCOPE_PREFIX).mapNotNull { it.toVerifiedBucket() }
    }

    internal suspend fun getVerifiedAssetLocation(assetId: String) = withContext(Dispatchers.IO) {
        timelineDao.getVerifiedAssetLocation(assetId)
    }

    suspend fun hasCachedBuckets(): Boolean =
        readTimelineSyncMetadata(TIMELINE_CATALOG_SCOPE) != null

    suspend fun hasCompletedColdTimelineSync(): Boolean =
        readTimelineSyncMetadata(SYNC_SCOPE_TIMELINE_COLD_COMPLETE) != null

    suspend fun markColdTimelineSyncComplete() {
        sessionStateRepository.withOperation { token ->
            sessionStateRepository.withCommit(token) {
                withContext(Dispatchers.IO) {
                    syncMetadataDao.upsert(
                        SyncMetadataEntity(
                            SYNC_SCOPE_TIMELINE_COLD_COMPLETE,
                            currentEpochMillis()
                        )
                    )
                }
            }
        }
    }

    suspend fun getLoadedBucketIds(): Set<String> =
        getVerifiedBuckets().mapTo(mutableSetOf()) { it.timeBucket }

    suspend fun getLastSyncedAt(): Long? =
        readTimelineSyncMetadata(SYNC_SCOPE_TIMELINE_BUCKETS)

    private suspend fun readTimelineSyncMetadata(scope: String): Long? = withContext(Dispatchers.IO) {
        try {
            syncMetadataDao.getLastSyncedAt(scope)
        } catch (error: SQLiteException) {
            throw TimelineCacheException(error)
        }
    }

    // --- Network sync (writes to Room, Flows auto-emit) ---

    suspend fun syncBuckets(): Result<TimelineBucketSyncResult> {
        return sessionStateRepository.withOperation { token -> try {
            log.d { "Timeline bucket metadata repository sync started" }
            // A late metadata response cannot certify removals that happened while it was in flight.
            val removalWatermark = sessionStateRepository.withCommit(token) { removalRevision }
            val responses = apiService.getTimelineBuckets()
            log.d { "Timeline bucket metadata fetched responseCount=<redacted>" }
            val entities = responses.mapIndexed { index, response ->
                response.toEntity(index)
            }
            val metadataChanges = sessionStateRepository.withCommit(token) {
                // Finish an admitted DB commit and its in-memory handoff together, even on cancellation.
                withContext(NonCancellable + Dispatchers.IO) {
                    database.useWriterConnection { transactor ->
                        val (changes, removedAssets) = transactor.immediateTransaction {
                            val changes = timelineBucketMetadataChanges(timelineDao.getBuckets(), entities)
                            val removedAssets = mutableListOf<AssetEntity>()
                            if (changes.metadataChanged) {
                                // Count-changed buckets keep their old refs so cached Timeline
                                // rows remain visible until that bucket's asset refresh
                                // succeeds. Removed buckets can clear relationship rows now;
                                // retained metadata below still lets assets move to other months.
                                val removedAssetIds = changes.removedBucketIds.flatMap {
                                    timelineDao.getTimelineAssetIds(it)
                                }.distinct()
                                removedAssets += readAssetRows(removedAssetIds)
                                val siblings = removedAssetIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
                                    .flatMap { assetDao.getTimelineBucketsForAssetIds(it) }
                                    .toSet() - changes.removedBucketIds
                                val unreadable = assetDao.checkTimelineSnapshots(siblings).unreadable
                                changes.removedBucketIds.forEach { timeBucket ->
                                    timelineDao.clearTimelineRefsForBucket(timeBucket)
                                    timelineDao.deleteBucketSnapshot(timeBucket)
                                    syncMetadataDao.clearScopes(listOf(TIMELINE_MONTH_SCOPE_PREFIX + timeBucket))
                                }
                                assetDao.pruneRemovedAssetCandidates(removedAssetIds)
                                changes.removedBucketIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
                                    .forEach { timelineDao.clearTimelineMosaicArtifactsForBuckets(it) }
                                timelineDao.replaceBuckets(entities)
                                database.refreshChangedTimelineSnapshots(siblings - unreadable)
                            }
                            syncMetadataDao.upsert(
                                SyncMetadataEntity(
                                    SYNC_SCOPE_TIMELINE_BUCKETS,
                                    currentEpochMillis()
                                )
                            )
                            changes to removedAssets
                        }
                        retainRemovedAssetMetadata(removedAssets)
                        if (changes.removedBucketIds.isNotEmpty()) catalogRemovalRevision++
                        metadataRevision++
                        metadataRemovalWatermark = removalWatermark
                        changes
                    }
                }
            }
            log.d {
                "Timeline bucket metadata sync metadata write completed " +
                        "buckets=<redacted> changed=<redacted>"
            }
            Result.success(
                TimelineBucketSyncResult(
                    buckets = entities.map { it.toDomain() },
                    staleBucketIds = metadataChanges.staleBucketIds,
                    removedBucketIds = metadataChanges.removedBucketIds,
                    metadataChanged = metadataChanges.metadataChanged
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(if (e is SQLiteException) TimelineCacheException(e) else e)
        } }
    }

    suspend fun syncBucketAssets(timeBucket: String): Result<TimelineBucketAssetSyncResult> {
        return sessionStateRepository.withOperation { token -> try {
            log.d { "Timeline bucket asset sync started bucket=<redacted>" }
            val removalAtRequest = sessionStateRepository.withCommit(token) { catalogRemovalRevision }
            val revisions = assetDao.editRevisionSnapshot()
            val members = apiService.getTimelineBucket(timeBucket)
            log.d { "Timeline bucket asset sync fetched bucket=<redacted> visible=<redacted>" }
            // A newly materialized bucket can contain rows already learned through Album/Person.
            val incomingIds = members.map { it.id }
            val preparation = sessionStateRepository.withCommit(token) {
                withContext(Dispatchers.IO) { readAssetPreparation(incomingIds) }
            }
            val knownAssets = if (preparation.retained.isEmpty()) {
                preparation.persisted
            } else {
                preparation.retained.mapValues { it.value.asset } + preparation.persisted
            }
            val assetEntities = prepareTimelineAssets(members, knownAssets, revisions.keys)
            val crossRefs = members.mapIndexed { index, response ->
                TimelineAssetCrossRef(timeBucket, response.id, index, response.fileCreatedAt)
            }
            val editedAssetIdsWithDimensions = assetEntities
                .filter { it.isEdited }
                .map { it.id }
                .toSet()
            val changed = sessionStateRepository.withCommit(token) {
                withContext(NonCancellable + Dispatchers.IO) {
                    database.useWriterConnection { transactor ->
                        val (bucketChanged, removedAssets) = transactor.immediateTransaction<Pair<Boolean, List<AssetEntity>>?> {
                            if (timelineDao.getBucketAssetCount(timeBucket) == null) {
                                return@immediateTransaction null
                            }
                            // Reject responses that may predate a removal/re-add. Count-only
                            // metadata refreshes do not affect authoritative payload admission.
                            check(catalogRemovalRevision == removalAtRequest) {
                                "Timeline catalog changed during month preparation"
                            }
                            val before = assetDao.getTimelineAssets(timeBucket)
                            assetDao.checkEditRevisions(revisions, assetEntities)
                            val current = readAssetPreparation(incomingIds)
                            // Another owner may have learned richer metadata while these requests
                            // were in flight. Retry from that state instead of overwriting it.
                            check(current == preparation) { "Shared asset metadata changed during Timeline preparation" }
                            val verified = timelineDao.getVerifiedBucketSnapshots(listOf(timeBucket)).singleOrNull()
                            val incomingIdSet = incomingIds.toSet()
                            val removedAssetCandidates = timelineDao.getTimelineAssetIds(timeBucket)
                                .filterNot { it in incomingIdSet }
                            // Positive membership wins even if the visible destination already matches.
                            // An omission can instead reveal a previously suppressed sibling ref.
                            val siblings = competingBuckets(timeBucket, incomingIds)
                            val fallbackBuckets = competingBuckets(timeBucket, removedAssetCandidates)
                            val affected = siblings + fallbackBuckets
                            val readableSiblings = affected - assetDao.checkTimelineSnapshots(affected).unreadable
                            if (siblings.isNotEmpty()) {
                                incomingIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { ids ->
                                    timelineDao.removeCompetingRefs(timeBucket, ids)
                                }
                            }
                            if (removedAssetCandidates.isEmpty() &&
                                (verified != null || assetEntities.isEmpty()) &&
                                preparation.retained.isEmpty() && shouldSkipTimelineBucketAssetWrite(
                                    before, assetEntities, editedAssetIdsWithDimensions
                                )
                            ) {
                                if (verified?.matchesAssets(before) != true) {
                                    verifyMonth(timeBucket)
                                    if (verified != null) {
                                        timelineDao.clearTimelineMosaicArtifactsForBuckets(listOf(timeBucket))
                                    }
                                }
                                database.refreshChangedTimelineSnapshots(readableSiblings)
                                return@immediateTransaction false to emptyList<AssetEntity>()
                            }
                            val changed = timelineBucketAssetsChanged(before, assetEntities)
                            val removedAssets = readAssetRows(removedAssetCandidates)
                            // Timeline owns captureTime on the ref. Keep a shared detail timestamp intact.
                            val sharedAssets = assetEntities.map { candidate ->
                                val previous = knownAssets[candidate.id]
                                candidate.copy(createdAt = previous?.createdAt ?: candidate.createdAt)
                            }
                            // Every incoming ID now belongs only to this month. Refresh after replacing refs.
                            assetDao.upsertAssets(sharedAssets)
                            timelineDao.replaceBucketRefs(timeBucket, crossRefs)
                            assetDao.pruneRemovedAssetCandidates(removedAssetCandidates)
                            verifyMonth(timeBucket)
                            database.refreshChangedTimelineSnapshots(readableSiblings)
                            if (changed) {
                                timelineDao.clearTimelineMosaicArtifactsForBuckets(listOf(timeBucket))
                            }
                            changed to removedAssets
                        } ?: return@useWriterConnection false
                        retainRemovedAssetMetadata(removedAssets)
                        incomingIds.forEach { removedAssetMetadata.remove(it) }
                        bucketChanged
                    }
                }
            }
            log.d {
                "Timeline bucket asset sync completed bucket=<redacted> previous=<redacted> " +
                        "current=<redacted> changed=<redacted>"
            }
            Result.success(
                TimelineBucketAssetSyncResult(
                    timeBucket = timeBucket,
                    changed = changed
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.e { "Timeline bucket asset sync failed bucket=<redacted>" }
            Result.failure(if (e is SQLiteException) TimelineCacheException(e) else e)
        } }
    }

    // Called in the same transaction as membership replacement, even for a first verified empty month.
    private suspend fun verifyMonth(timeBucket: String) {
        assetDao.refreshTimelineBucketSnapshots(listOf(timeBucket))
        syncMetadataDao.upsert(SyncMetadataEntity(TIMELINE_MONTH_SCOPE_PREFIX + timeBucket, currentEpochMillis()))
    }

    // Call under the session commit boundary, on IO, so DB pruning cannot race the fallback read.
    private suspend fun readAssetPreparation(ids: List<String>): AssetPreparation {
        val persisted = readAssetRows(ids).associateBy { it.id }
        val retained = ids.filterNot { it in persisted }.mapNotNull { id ->
            removedAssetMetadata[id]?.let { id to it }
        }.toMap()
        return AssetPreparation(persisted, retained)
    }

    private suspend fun readAssetRows(ids: List<String>): List<AssetEntity> =
        ids.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).flatMap { assetDao.getAssetsByIds(it) }

    private suspend fun competingBuckets(timeBucket: String, ids: List<String>): Set<String> =
        ids.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
            .flatMap { assetDao.getTimelineBucketsForAssetIds(it) }.toSet() - timeBucket

    private fun retainRemovedAssetMetadata(assets: List<AssetEntity>) {
        assets.forEach { asset ->
            removedAssetMetadata[asset.id] = RemovedAssetMetadata(asset, ++removalRevision)
        }
    }

    private data class RemovedAssetMetadata(
        val asset: AssetEntity,
        val removalRevision: Long
    )

    private data class AssetPreparation(
        val persisted: Map<String, AssetEntity>,
        val retained: Map<String, RemovedAssetMetadata>
    )

    private data class RemovalCleanupSnapshot(
        val metadataRevision: Long,
        val bucketIds: Set<String>,
        val candidates: Map<String, RemovedAssetMetadata>
    )

    private suspend fun prepareTimelineAssets(
        responses: List<AssetResponse>,
        cachedById: Map<String, AssetEntity>,
        locallyEdited: Set<String>
    ): List<AssetEntity> {
        val knownEdited = responses.filter { it.id in locallyEdited || cachedById[it.id]?.isEdited == true }
        val refreshedEdits = knownEdited.chunked(EDITED_ASSET_REFRESH_PARALLELISM).flatMap { chunk ->
            coroutineScope {
                chunk.map { response ->
                    async(Dispatchers.IO) {
                        editedAssetRefreshPermits.withPermit {
                            // Columnar Timeline data omits edit state. Revalidate known edits rather
                            // than overwriting them with false or retaining an obsolete crop forever.
                            val detail = apiService.getAssetInfo(response.id)
                            require(detail.id == response.id) { "Asset detail identity mismatch" }
                            check(!detail.isArchived && detail.visibility == "timeline") {
                                "Asset detail no longer belongs to Timeline"
                            }
                            val detailEntity = detail.toAssetEntity()
                            when {
                                response.id in locallyEdited -> editsEnricher.resolveLocalEdit(detail)
                                !detail.isEdited -> detailEntity
                                detail.exifInfo?.orientedDimensions() != null ->
                                    detailEntity.copy(
                                        aspectRatio = editsEnricher.resolveTimelineAspect(detail),
                                        editsResolved = true
                                    )
                                cachedById[response.id]?.editsResolved == false -> {
                                    val provisional = response.ratio?.takeIf { it.isFinite() && it > 0f }
                                        ?: error("Missing valid provisional Timeline dimensions")
                                    detailEntity.copy(aspectRatio = provisional)
                                }
                                else -> error("Missing dimensions for a previously resolved edit")
                            }
                        }
                    }
                }.awaitAll()
            }
        }.associateBy { it.id }
        return responses.map { response ->
            val candidate = response.toAssetEntity().copy(
                fileName = response.originalFileName.ifEmpty { cachedById[response.id]?.fileName.orEmpty() }
            )
            val refreshed = refreshedEdits[response.id]
            if (refreshed == null) candidate else candidate.copy(
                fileName = refreshed.fileName,
                isEdited = refreshed.isEdited,
                aspectRatio = refreshed.aspectRatio,
                editsResolved = refreshed.editsResolved
            )
        }
    }

    suspend fun syncAllBucketAssets(
        buckets: List<TimelineBucket>
    ): Result<TimelineAssetSyncResult> {
        return sessionStateRepository.withOperation { token -> try {
            val cleanup = sessionStateRepository.withCommit(token) {
                withContext(Dispatchers.IO) {
                    val bucketIds = buckets.map { it.timeBucket }.toSet()
                    if (metadataRevision == 0L || bucketIds != timelineDao.getBuckets().map { it.timeBucket }.toSet()) {
                        null
                    } else {
                        RemovalCleanupSnapshot(
                            metadataRevision,
                            bucketIds,
                            removedAssetMetadata.filterValues { it.removalRevision <= metadataRemovalWatermark }
                        )
                    }
                }
            }
            log.d { "Starting timeline asset sync for <redacted> buckets with parallelism=<redacted>" }
            val semaphore = Semaphore(FULL_SYNC_BUCKET_PARALLELISM)
            val progressMutex = Mutex()
            var completed = 0
            var successful = 0
            var failed = 0
            val syncResult = syncTimelineBucketAssetsConcurrently(
                buckets = buckets,
                syncBucketAssets = { bucket ->
                    semaphore.withPermit {
                        syncBucketAssets(bucket.timeBucket)
                    }
                },
                onProgress = { success ->
                    progressMutex.withLock {
                        completed++
                        if (success) successful++ else failed++
                        log.d {
                            "Timeline asset sync progress <redacted>/<redacted>: " +
                                    "<redacted> success=<redacted> successful=<redacted> failed=<redacted>"
                        }
                    }
                }
            )
            syncResult.exceptionOrNull()?.let { error ->
                return@withOperation Result.failure(error)
            }
            val assetResult = syncResult.getOrThrow()
            if (assetResult.failedBucketIds.isEmpty() && cleanup != null) {
                // Only a metadata-certified full pass can retire unused copies. A partial retry,
                // changed metadata, or a newer removal must retain them for a later full refresh.
                try {
                    sessionStateRepository.withCommit(token) {
                        withContext(Dispatchers.IO) {
                            if (metadataRevision == cleanup.metadataRevision &&
                                cleanup.bucketIds == timelineDao.getBuckets().map { it.timeBucket }.toSet()
                            ) {
                                cleanup.candidates.forEach { (id, candidate) ->
                                    if (removedAssetMetadata[id] == candidate) removedAssetMetadata.remove(id)
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Cache maintenance must not hide bucket changes that already committed.
                    log.e { "Timeline removed metadata cleanup deferred" }
                }
            }
            log.d { "Finished timeline asset sync: successful=<redacted> failed=<redacted> total=<redacted>" }
            Result.success(assetResult)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(if (e is SQLiteException) TimelineCacheException(e) else e)
        } }
    }

    suspend fun getAssetFileName(id: String): String {
        val response = apiService.getAssetInfo(id)
        return response.originalFileName
    }

    internal suspend fun clearCacheForSessionMutation() {
        withContext(NonCancellable + Dispatchers.IO) {
            database.useWriterConnection { transactor ->
                transactor.immediateTransaction {
                    timelineDao.clearBuckets()
                    timelineDao.clearAllTimelineRefs()
                    timelineDao.clearAllBucketSnapshots()
                    syncMetadataDao.clearScopes(listOf(TIMELINE_CATALOG_SCOPE, TIMELINE_COLD_COMPLETE_SCOPE))
                    syncMetadataDao.clearScopePrefix(TIMELINE_MONTH_SCOPE_PREFIX)
                }
                removedAssetMetadata.clear()
                removalRevision = 0L
                metadataRevision = 0L
                catalogRemovalRevision = 0L
                metadataRemovalWatermark = 0L
            }
        }
    }

    private fun currentEpochMillis(): Long =
        kotlin.time.Clock.System.now().toEpochMilliseconds()

    companion object {
        const val SYNC_SCOPE_TIMELINE_BUCKETS = TIMELINE_CATALOG_SCOPE
        const val SYNC_SCOPE_TIMELINE_COLD_COMPLETE = TIMELINE_COLD_COMPLETE_SCOPE
        private const val FULL_SYNC_BUCKET_PARALLELISM = 4
        private const val EDITED_ASSET_REFRESH_PARALLELISM = 8
    }
}

// Verification and skeleton reads can start independently on an existing v5 database.
// Scan the ref index once per reader, and never retire fallback evidence on an offline open.
internal class TimelineOwnership(
    private val database: AppDatabase,
    private val sessions: SessionStateRepository
) {
    private val mutex = Mutex()
    private var unresolved: Set<String>? = null

    suspend fun reconcile(timeBucket: String? = null) = mutex.withLock {
        val pending = unresolved
        if (pending != null && (timeBucket == null || timeBucket !in pending)) return@withLock
        unresolved = sessions.withOperation { token ->
            sessions.withCommit(token) {
                database.useWriterConnection { writer ->
                    writer.immediateTransaction {
                        // Retry only the requested month if its refs were incomplete on first open.
                        val candidates = if (pending == null) {
                            database.timelineDao().getDuplicateRefBuckets()
                        } else {
                            listOfNotNull(timeBucket)
                        }
                        val check = database.assetDao().checkTimelineSnapshots(candidates)
                        database.applyTimelineSnapshotChanges(check.corrections)
                        (pending.orEmpty() - candidates.toSet()) + check.unreadable
                    }
                }
            }
        }
    }
}

// Caller owns the writer transaction. Keep verification markers, including for now-empty sources.
private suspend fun AppDatabase.refreshChangedTimelineSnapshots(buckets: Collection<String>) {
    val timeline = timelineDao()
    val assets = assetDao()
    buckets.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { chunk ->
        val previous = timeline.getVerifiedBucketSnapshots(chunk).associateBy { it.timeBucket }
        applyTimelineSnapshotChanges(assets.changedTimelineSnapshots(previous))
    }
}

private suspend fun AppDatabase.applyTimelineSnapshotChanges(changes: List<TimelineBucketSnapshotEntity>) {
    changes.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { chunk ->
        assetDao().upsertTimelineBucketSnapshots(chunk)
        timelineDao().clearTimelineMosaicArtifactsForBuckets(chunk.map { it.timeBucket })
    }
}

private suspend fun TimelineDao.clearTimelineMosaicArtifactsForBuckets(bucketIds: List<String>) {
    clearMosaicAssignmentsForBuckets(bucketIds)
    clearMosaicGeometryForBuckets(bucketIds)
    clearMosaicDisplayCacheForBuckets(bucketIds)
    clearBucketGeometryForBuckets(bucketIds)
}

internal data class TimelineVerification(
    val buckets: List<TimelineBucket>,
    val catalogVerified: Boolean,
    val hasPendingMonths: Boolean,
    val fingerprints: Map<String, String>
)

private fun TimelineBucketVerificationRow.toVerifiedBucket(): TimelineBucket? =
    verifiedCount?.let { count -> bucket?.toDomain()?.copy(count = count) }

internal suspend fun syncTimelineBucketAssetsConcurrently(
    buckets: List<TimelineBucket>,
    syncBucketAssets: suspend (TimelineBucket) -> Result<TimelineBucketAssetSyncResult>,
    onProgress: suspend (Boolean) -> Unit = {}
): Result<TimelineAssetSyncResult> {
    data class BucketSyncOutcome(
        val timeBucket: String,
        val result: TimelineBucketAssetSyncResult?,
        val error: Throwable?
    )

    val outcomes = coroutineScope {
        buckets.map { bucket ->
            async(Dispatchers.IO) {
                try {
                    val result = syncBucketAssets(bucket)
                    onProgress(result.isSuccess)
                    BucketSyncOutcome(bucket.timeBucket, result.getOrNull(), result.exceptionOrNull())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onProgress(false)
                    BucketSyncOutcome(bucket.timeBucket, null, e)
                }
            }
        }.awaitAll()
    }
    val partialResult = TimelineAssetSyncResult(
        successfulBucketIds = outcomes.filter { it.result != null }.map { it.timeBucket }.toSet(),
        failedBucketIds = outcomes.filter { it.result == null }.map { it.timeBucket }.toSet(),
        changedBucketIds = outcomes.mapNotNull { it.result }
            .filter { it.changed }
            .map { it.timeBucket }
            .toSet(),
        cacheFailedBucketIds = outcomes.filter { it.error is TimelineCacheException }.map { it.timeBucket }.toSet()
    )
    outcomes.firstNotNullOfOrNull { it.error as? TimelineApiCompatibilityException }?.let { error ->
        return Result.failure(TimelineAssetSyncCompatibilityException(partialResult, error))
    }
    return Result.success(partialResult)
}

internal data class TimelineBucketMetadataChanges(
    val metadataChanged: Boolean,
    val staleBucketIds: Set<String>,
    val removedBucketIds: Set<String>
)

internal fun timelineBucketMetadataChanges(
    oldEntities: List<TimelineBucketEntity>,
    newEntities: List<TimelineBucketEntity>
): TimelineBucketMetadataChanges {
    val oldById = oldEntities.associateBy { it.timeBucket }
    val newIds = newEntities.map { it.timeBucket }.toSet()
    val staleBucketIds = newEntities
        .filter { entity ->
            val old = oldById[entity.timeBucket]
            old != null && old.count != entity.count
        }
        .map { it.timeBucket }
        .toSet()
    return TimelineBucketMetadataChanges(
        metadataChanged = oldEntities != newEntities,
        staleBucketIds = staleBucketIds,
        removedBucketIds = oldById.keys - newIds
    )
}

// Timeline sync may write the same rows on every app launch. Layout invalidation
// must be based on content that can affect the grid, not on write success. The
// input lists are already ordered by timeline_asset_refs.sortOrder.
internal fun timelineBucketAssetsChanged(
    before: List<com.udnahc.immichgallery.data.local.entity.AssetEntity>,
    after: List<com.udnahc.immichgallery.data.local.entity.AssetEntity>
): Boolean =
    orderedAssetsChanged(before, after)

internal fun shouldSkipTimelineBucketAssetWrite(
    before: List<AssetEntity>,
    candidateAssets: List<AssetEntity>,
    editedAssetIdsWithDimensions: Set<String>
): Boolean {
    val orderedSame = !orderedAssetsChanged(before, candidateAssets)
    val refsSame = before.map { it.id } == candidateAssets.map { it.id }
    if (!orderedSame || !refsSame) return false
    val cachedById = before.associateBy { it.id }
    val needsEditEnrichment = editedAssetIdsWithDimensions.any { assetId ->
        cachedById[assetId]?.editsResolved != true
    }
    return !needsEditEnrichment
}
