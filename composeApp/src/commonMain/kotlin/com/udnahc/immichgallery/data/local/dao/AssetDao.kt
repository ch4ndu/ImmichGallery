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
        upsertAssets(assets)
        if (changedIds.isEmpty()) return
        val affectedBuckets = changedIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
            .flatMap { ids -> getTimelineBucketsForAssetIds(ids) }
            .distinct()
        refreshTimelineBucketSnapshots(affectedBuckets)
    }

    @Transaction
    suspend fun refreshTimelineBucketSnapshots(timeBuckets: List<String>) {
        if (timeBuckets.isEmpty()) return
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        upsertTimelineBucketSnapshots(
            timeBuckets.map { timeBucket ->
                val assets = getTimelineAssets(timeBucket)
                TimelineBucketSnapshotEntity(
                    timeBucket = timeBucket,
                    assetCount = assets.size,
                    fingerprintHash = orderedAssetsFingerprint(assets),
                    updatedAt = now
                )
            }
        )
    }

    @Transaction
    @Query(
        """
        SELECT a.id, a.type, a.fileName, COALESCE(r.captureTime, a.createdAt) AS createdAt,
            a.isFavorite, a.stackCount, a.aspectRatio, a.isEdited, a.editsResolved
        FROM assets a
        INNER JOIN timeline_asset_refs r ON a.id = r.assetId
        WHERE r.timeBucket = :timeBucket
        ORDER BY r.sortOrder ASC
        """
    )
    fun observeTimelineAssets(timeBucket: String): Flow<List<AssetEntity>>

    @Transaction
    @Query(
        """
        SELECT a.id, a.type, a.fileName, COALESCE(r.captureTime, a.createdAt) AS createdAt,
            a.isFavorite, a.stackCount, a.aspectRatio, a.isEdited, a.editsResolved
        FROM assets a
        INNER JOIN timeline_asset_refs r ON a.id = r.assetId
        WHERE r.timeBucket = :timeBucket
        ORDER BY r.sortOrder ASC
        """
    )
    suspend fun getTimelineAssets(timeBucket: String): List<AssetEntity>

    @Query(
        """
        SELECT r.timeBucket, a.id, a.type, a.fileName, COALESCE(r.captureTime, a.createdAt) AS createdAt,
            a.isFavorite, a.stackCount, a.aspectRatio, a.isEdited, a.editsResolved
        FROM timeline_asset_refs r
        JOIN assets a ON a.id = r.assetId
        JOIN timeline_buckets b ON b.timeBucket = r.timeBucket
        JOIN sync_metadata m ON m.scope = '$TIMELINE_MONTH_SCOPE_PREFIX' || r.timeBucket
        WHERE r.timeBucket IN (:timeBuckets)
        ORDER BY r.timeBucket, r.sortOrder
        """
    )
    suspend fun getTimelineAssetsForBuckets(
        timeBuckets: List<String>
    ): Map<@MapColumn(columnName = "timeBucket") String, List<AssetEntity>>

    @Query("SELECT COUNT(*) FROM timeline_asset_refs WHERE timeBucket = :timeBucket")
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
