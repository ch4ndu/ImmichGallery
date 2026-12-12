package com.udnahc.immichgallery.data.local.dao

import androidx.room.Dao
import androidx.room.MapColumn
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.udnahc.immichgallery.data.local.entity.AssetEditRevisionEntity
import com.udnahc.immichgallery.data.local.entity.AssetEntity
import com.udnahc.immichgallery.data.local.entity.TimelineBucketSnapshotEntity
import com.udnahc.immichgallery.data.repository.orderedAssetFingerprintChanged
import com.udnahc.immichgallery.data.repository.orderedAssetsFingerprint
import kotlinx.coroutines.flow.Flow

@Dao
interface AssetDao {
    @Query("SELECT * FROM asset_edit_revisions")
    suspend fun getEditRevisions(): List<AssetEditRevisionEntity>

    @Query("SELECT * FROM asset_edit_revisions WHERE assetId IN (:assetIds)")
    suspend fun getEditRevisionsForAssets(assetIds: List<String>): List<AssetEditRevisionEntity>

    @Query(
        """
        SELECT r.assetId, r.revision, a.aspectRatio, a.isEdited
        FROM asset_edit_revisions r JOIN assets a ON a.id = r.assetId
        WHERE a.isEdited = 0 OR a.editsResolved = 1
        """
    )
    fun observeCachedEditGeometry(): Flow<List<CachedEditGeometry>>

    @Query("SELECT * FROM asset_edit_revisions WHERE assetId = :assetId")
    suspend fun getEditRevision(assetId: String): AssetEditRevisionEntity?

    @Upsert
    suspend fun upsertEditRevision(revision: AssetEditRevisionEntity)

    @Query("DELETE FROM asset_edit_revisions")
    suspend fun clearEditRevisions()

    @Upsert
    suspend fun upsertAssets(assets: List<AssetEntity>)

    @Query("SELECT DISTINCT timeBucket FROM timeline_asset_refs WHERE assetId IN (:assetIds)")
    suspend fun getTimelineBucketsForAssetIds(assetIds: List<String>): List<String>

    @Upsert
    suspend fun upsertTimelineBucketSnapshots(snapshots: List<TimelineBucketSnapshotEntity>)

    // Album, Person, and Timeline syncs share asset rows; every writer must refresh Timeline snapshots.
    @Transaction
    suspend fun upsertAssetsRefreshingTimelineSnapshots(assets: List<AssetEntity>) {
        if (assets.isEmpty()) return
        // Compare each chunk only against its own existing rows; never rescan the whole input per chunk.
        val changedIds = assets.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
            .flatMap { chunk ->
                val existing = getAssetsByIds(chunk.map { it.id }).associateBy { it.id }
                chunk.filter { orderedAssetFingerprintChanged(existing[it.id], it) }
                    .map { it.id }
            }
        val affectedBuckets = changedIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
            .flatMap { ids -> getTimelineBucketsForAssetIds(ids) }
            .distinct()
        val unreadable = checkTimelineSnapshots(affectedBuckets).unreadable
        upsertAssets(assets)
        refreshTimelineBucketSnapshots(affectedBuckets - unreadable)
    }

    @Transaction
    suspend fun refreshTimelineBucketSnapshots(timeBuckets: List<String>) {
        timeBuckets.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { chunk ->
            upsertTimelineBucketSnapshots(buildTimelineBucketSnapshots(chunk))
        }
    }

    suspend fun buildTimelineBucketSnapshots(timeBuckets: List<String>): List<TimelineBucketSnapshotEntity> {
        val rows = getTimelineSnapshotAssets(timeBuckets)
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        return timeBuckets.map { timeBucket ->
            val assets = rows[timeBucket].orEmpty()
            TimelineBucketSnapshotEntity(timeBucket, assets.size, orderedAssetsFingerprint(assets), now)
        }
    }

    @Transaction
    @Query(TIMELINE_ASSETS_QUERY)
    fun observeTimelineAssets(timeBucket: String): Flow<List<AssetEntity>>

    @Transaction
    @Query(TIMELINE_ASSETS_QUERY)
    suspend fun getTimelineAssets(timeBucket: String): List<AssetEntity>

    // Snapshot construction also runs before a newly accepted month has its verification marker.
    @Query(
        """
        SELECT r.timeBucket, $TIMELINE_ASSET_COLUMNS
        FROM timeline_asset_refs r JOIN assets a ON a.id = r.assetId
        WHERE r.timeBucket IN (:timeBuckets) AND $TIMELINE_OWNER
        ORDER BY r.timeBucket, r.sortOrder, r.assetId
        """
    )
    suspend fun getTimelineSnapshotAssets(
        timeBuckets: List<String>
    ): Map<@MapColumn(columnName = "timeBucket") String, List<AssetEntity>>

    @Query(VERIFIED_TIMELINE_SNAPSHOTS_QUERY)
    suspend fun getVerifiedTimelineSnapshots(timeBuckets: List<String>): List<TimelineBucketSnapshotEntity>

    @Query(
        """
        SELECT r.timeBucket, $TIMELINE_ASSET_COLUMNS
        FROM timeline_asset_refs r JOIN assets a ON a.id = r.assetId
        WHERE r.timeBucket IN (:timeBuckets)
        ORDER BY r.timeBucket, r.sortOrder, r.assetId
        """
    )
    suspend fun getTimelineAssetsBeforeSuppression(
        timeBuckets: List<String>
    ): Map<@MapColumn(columnName = "timeBucket") String, List<AssetEntity>>

    @Query(
        """
        SELECT r.timeBucket, $TIMELINE_ASSET_COLUMNS
        FROM timeline_asset_refs r
        JOIN assets a ON a.id = r.assetId
        JOIN timeline_buckets b ON b.timeBucket = r.timeBucket
        JOIN timeline_bucket_snapshots s ON s.timeBucket = r.timeBucket
        JOIN sync_metadata m ON m.scope = '$TIMELINE_MONTH_SCOPE_PREFIX' || r.timeBucket
        WHERE r.timeBucket IN (:timeBuckets) AND $TIMELINE_OWNER
        ORDER BY r.timeBucket, r.sortOrder, r.assetId
        """
    )
    suspend fun getTimelineAssetsForBuckets(
        timeBuckets: List<String>
    ): Map<@MapColumn(columnName = "timeBucket") String, List<AssetEntity>>

    @Query(
        """SELECT COUNT(*) FROM timeline_asset_refs r JOIN assets a ON a.id = r.assetId
           WHERE r.timeBucket = :timeBucket AND $TIMELINE_OWNER"""
    )
    suspend fun getTimelineAssetCount(timeBucket: String): Int

    @Query("SELECT DISTINCT timeBucket FROM timeline_asset_refs")
    suspend fun getLoadedTimelineBuckets(): List<String>

    @Query("DELETE FROM assets")
    suspend fun clearAll()

    @Query(
        """
        DELETE FROM assets WHERE id IN (:ids)
        AND NOT EXISTS (SELECT 1 FROM timeline_asset_refs WHERE assetId = assets.id)
        AND NOT EXISTS (SELECT 1 FROM album_asset_refs WHERE assetId = assets.id)
        AND NOT EXISTS (SELECT 1 FROM person_asset_refs WHERE assetId = assets.id)
        """
    )
    suspend fun deleteUnreferencedAssetCandidates(ids: List<String>)

    // Call inside the ref-removal writer transaction, after all replacement refs are installed.
    suspend fun pruneRemovedAssetCandidates(ids: List<String>) {
        ids.distinct().chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { chunk ->
            deleteUnreferencedAssetCandidates(chunk)
        }
    }

    @Query("SELECT * FROM assets WHERE id IN (:ids)")
    suspend fun getAssetsByIds(ids: List<String>): List<AssetEntity>

    // A crop may be the first operation after an upgrade, before detail sync
    // has had a chance to invalidate legacy edit geometry.
    @Query(
        """UPDATE assets SET editsResolved = 0 WHERE isEdited = 1 AND editsResolved = 1
           AND id NOT IN (SELECT assetId FROM asset_edit_revisions)"""
    )
    suspend fun clearLegacyEditsResolved()

    @Query("UPDATE assets SET editsResolved = 1 WHERE id IN (:assetIds)")
    suspend fun markEditsResolved(assetIds: List<String>)
}

data class CachedEditGeometry(
    val assetId: String,
    val revision: String,
    val aspectRatio: Float,
    val isEdited: Boolean
)

internal const val SQLITE_IN_QUERY_CHUNK_SIZE = 500

internal data class TimelineSnapshotCheck(
    val corrections: List<TimelineBucketSnapshotEntity>,
    val unreadable: Set<String>
)

internal fun TimelineBucketSnapshotEntity.matchesAssets(assets: List<AssetEntity>): Boolean =
    assetCount == assets.size && fingerprintHash == orderedAssetsFingerprint(assets)

internal suspend fun AssetDao.changedTimelineSnapshots(
    previous: Map<String, TimelineBucketSnapshotEntity>
): List<TimelineBucketSnapshotEntity> {
    if (previous.isEmpty()) return emptyList()
    return buildTimelineBucketSnapshots(previous.keys.toList()).filter { next ->
        val old = previous.getValue(next.timeBucket)
        old.assetCount != next.assetCount || old.fingerprintHash != next.fingerprintHash
    }
}

// Check before changing refs or shared rows. Only a complete pre-suppression match
// proves that ownership alone explains a change to a verified snapshot.
internal suspend fun AssetDao.checkTimelineSnapshots(buckets: Collection<String>): TimelineSnapshotCheck {
    val corrections = mutableListOf<TimelineBucketSnapshotEntity>()
    val unreadable = mutableSetOf<String>()
    buckets.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { chunk ->
        val previous = getVerifiedTimelineSnapshots(chunk).associateBy { it.timeBucket }
        val changed = changedTimelineSnapshots(previous)
        if (changed.isEmpty()) return@forEach
        val raw = getTimelineAssetsBeforeSuppression(changed.map { it.timeBucket })
        for (next in changed) {
            val key = next.timeBucket
            if (previous.getValue(key).matchesAssets(raw[key].orEmpty())) {
                corrections += next
            } else {
                unreadable += key
            }
        }
    }
    return TimelineSnapshotCheck(corrections, unreadable)
}

// Old caches can have two verified refs without evidence of which arrived last.
// Keep both, but expose the first verified month key until a payload resolves ownership.
// A writer constructing the first snapshot has no verified owner yet.
internal const val TIMELINE_OWNER = """
    r.timeBucket = COALESCE((
        SELECT owner.timeBucket FROM timeline_asset_refs owner
        JOIN timeline_buckets catalog ON catalog.timeBucket = owner.timeBucket
        JOIN timeline_bucket_snapshots snapshot ON snapshot.timeBucket = owner.timeBucket
        JOIN sync_metadata marker ON marker.scope = '$TIMELINE_MONTH_SCOPE_PREFIX' || owner.timeBucket
        WHERE owner.assetId = r.assetId
        ORDER BY owner.timeBucket LIMIT 1
    ), r.timeBucket)
"""

private const val TIMELINE_ASSET_COLUMNS = """
    a.id, a.type, a.fileName, COALESCE(r.captureTime, a.createdAt) AS createdAt,
    a.isFavorite, a.stackCount, a.aspectRatio, a.isEdited, a.editsResolved
"""

private const val TIMELINE_ASSETS_QUERY = """
    SELECT $TIMELINE_ASSET_COLUMNS
    FROM timeline_asset_refs r JOIN assets a ON a.id = r.assetId
    WHERE r.timeBucket = :timeBucket AND $TIMELINE_OWNER
    ORDER BY r.sortOrder, r.assetId
"""
