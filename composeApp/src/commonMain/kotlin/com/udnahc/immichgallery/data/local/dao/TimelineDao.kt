package com.udnahc.immichgallery.data.local.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.deferredTransaction
import androidx.room.useReaderConnection
import com.udnahc.immichgallery.data.local.AppDatabase
import com.udnahc.immichgallery.data.local.entity.TimelineAssetCrossRef
import com.udnahc.immichgallery.data.local.entity.TimelineBucketEntity
import com.udnahc.immichgallery.data.local.entity.TimelineBucketGeometryEntity
import com.udnahc.immichgallery.data.local.entity.TimelineBucketSnapshotEntity
import com.udnahc.immichgallery.data.local.entity.TimelineMosaicAssignmentEntity
import com.udnahc.immichgallery.data.local.entity.TimelineMosaicDisplayCacheEntity
import com.udnahc.immichgallery.data.local.entity.TimelineMosaicGeometryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TimelineDao {
    @Upsert
    suspend fun upsertBuckets(buckets: List<TimelineBucketEntity>)

    @Query("SELECT * FROM timeline_buckets ORDER BY sortOrder ASC")
    fun observeBuckets(): Flow<List<TimelineBucketEntity>>

    @Query("SELECT * FROM timeline_buckets ORDER BY sortOrder ASC")
    suspend fun getBuckets(): List<TimelineBucketEntity>

    @Query("SELECT count FROM timeline_buckets WHERE timeBucket = :timeBucket")
    suspend fun getBucketAssetCount(timeBucket: String): Int?

    @Query(TIMELINE_VERIFICATION_QUERY)
    fun observeVerification(scopePrefix: String): Flow<List<TimelineBucketVerificationRow>>

    @Query(TIMELINE_VERIFICATION_QUERY)
    suspend fun getVerification(scopePrefix: String): List<TimelineBucketVerificationRow>

    @Query(
        """
        SELECT s.assetCount
        FROM timeline_bucket_snapshots s
        JOIN timeline_buckets b ON b.timeBucket = s.timeBucket
        JOIN sync_metadata m ON m.scope = :scopePrefix || s.timeBucket
        WHERE s.timeBucket = :timeBucket
        """
    )
    suspend fun getVerifiedBucketCount(timeBucket: String, scopePrefix: String): Int?

    @Upsert
    suspend fun upsertTimelineRefs(refs: List<TimelineAssetCrossRef>)

    @Query("DELETE FROM timeline_asset_refs WHERE timeBucket = :timeBucket")
    suspend fun clearTimelineRefsForBucket(timeBucket: String)

    @Query("SELECT assetId FROM timeline_asset_refs WHERE timeBucket = :timeBucket")
    suspend fun getTimelineAssetIds(timeBucket: String): List<String>

    @Query(
        """
        SELECT DISTINCT r.timeBucket FROM timeline_asset_refs r
        JOIN timeline_buckets b ON b.timeBucket = r.timeBucket
        JOIN timeline_bucket_snapshots s ON s.timeBucket = r.timeBucket
        JOIN sync_metadata m ON m.scope = '$TIMELINE_MONTH_SCOPE_PREFIX' || r.timeBucket
        WHERE r.assetId IN (
            SELECT assetId FROM timeline_asset_refs GROUP BY assetId HAVING COUNT(*) > 1
        )
        """
    )
    suspend fun getDuplicateRefBuckets(): List<String>

    @Query("DELETE FROM timeline_asset_refs WHERE assetId IN (:assetIds) AND timeBucket != :timeBucket")
    suspend fun removeCompetingRefs(timeBucket: String, assetIds: List<String>)

    // Transfers leave gaps in sortOrder. Rank just the indexed target's visible predecessors.
    @Query(
        """
        SELECT target.timeBucket, s.assetCount,
            (SELECT COUNT(*) FROM timeline_asset_refs r JOIN assets a ON a.id = r.assetId
             WHERE r.timeBucket = target.timeBucket AND $TIMELINE_OWNER
               AND (r.sortOrder < target.sortOrder OR
                   (r.sortOrder = target.sortOrder AND r.assetId < target.assetId))) AS localOffset
        FROM timeline_asset_refs target
        JOIN assets asset ON asset.id = target.assetId
        JOIN timeline_buckets b ON b.timeBucket = target.timeBucket
        JOIN timeline_bucket_snapshots s ON s.timeBucket = target.timeBucket
        JOIN sync_metadata m ON m.scope = '$TIMELINE_MONTH_SCOPE_PREFIX' || target.timeBucket
        WHERE target.assetId = :assetId
        ORDER BY target.timeBucket LIMIT 1
        """
    )
    suspend fun getVerifiedAssetLocation(assetId: String): TimelineAssetLocation?

    @Query("SELECT COUNT(*) FROM timeline_buckets")
    suspend fun getBucketCount(): Int

    @Query("DELETE FROM timeline_buckets")
    suspend fun clearBuckets()

    @Query("DELETE FROM timeline_asset_refs")
    suspend fun clearAllTimelineRefs()

    @Upsert
    suspend fun upsertMosaicAssignments(assignments: List<TimelineMosaicAssignmentEntity>)

    @Upsert
    suspend fun upsertMosaicDisplayCache(rows: List<TimelineMosaicDisplayCacheEntity>)

    @Upsert
    suspend fun upsertMosaicGeometry(geometry: List<TimelineMosaicGeometryEntity>)

    @Upsert
    suspend fun upsertBucketGeometry(geometry: List<TimelineBucketGeometryEntity>)

    @Query(
        """
        SELECT * FROM timeline_mosaic_assignments
        WHERE timeBucket IN (:timeBuckets)
            AND groupMode = :groupMode
            AND columnCount = :columnCount
            AND familiesKey = :familiesKey
        """
    )
    suspend fun getMosaicAssignments(
        timeBuckets: List<String>,
        groupMode: String,
        columnCount: Int,
        familiesKey: String
    ): List<TimelineMosaicAssignmentEntity>

    @Query(
        """
        SELECT * FROM timeline_mosaic_display_cache
        WHERE timeBucket IN (:timeBuckets)
            AND groupMode = :groupMode
            AND columnCount = :columnCount
            AND familiesKey = :familiesKey
            AND availableWidthKey = :availableWidthKey
            AND displayVersion = :displayVersion
        """
    )
    suspend fun getMosaicDisplayCache(
        timeBuckets: List<String>,
        groupMode: String,
        columnCount: Int,
        familiesKey: String,
        availableWidthKey: Int,
        displayVersion: Int
    ): List<TimelineMosaicDisplayCacheEntity>

    @Query(
        """
        SELECT * FROM timeline_mosaic_geometry
        WHERE timeBucket IN (:timeBuckets)
            AND groupMode = :groupMode
            AND columnCount = :columnCount
            AND familiesKey = :familiesKey
            AND availableWidthKey = :availableWidthKey
            AND geometryVersion = :geometryVersion
        """
    )
    suspend fun getMosaicGeometry(
        timeBuckets: List<String>,
        groupMode: String,
        columnCount: Int,
        familiesKey: String,
        availableWidthKey: Int,
        geometryVersion: Int
    ): List<TimelineMosaicGeometryEntity>

    @Query(
        """
        SELECT * FROM timeline_bucket_geometry
        WHERE timeBucket IN (:timeBuckets)
            AND groupMode = :groupMode
            AND columnCount = :columnCount
            AND familiesKey = :familiesKey
            AND availableWidthKey = :availableWidthKey
            AND geometryVersion = :geometryVersion
        """
    )
    suspend fun getBucketGeometry(
        timeBuckets: List<String>,
        groupMode: String,
        columnCount: Int,
        familiesKey: String,
        availableWidthKey: Int,
        geometryVersion: Int
    ): List<TimelineBucketGeometryEntity>

    @Query(
        """
        SELECT * FROM timeline_mosaic_geometry
        WHERE groupMode = :groupMode
            AND columnCount = :columnCount
            AND familiesKey = :familiesKey
            AND availableWidthKey = :availableWidthKey
            AND geometryVersion = :geometryVersion
        """
    )
    suspend fun getAllMosaicGeometryForConfig(
        groupMode: String,
        columnCount: Int,
        familiesKey: String,
        availableWidthKey: Int,
        geometryVersion: Int
    ): List<TimelineMosaicGeometryEntity>

    @Query(
        """
        SELECT * FROM timeline_bucket_geometry
        WHERE groupMode = :groupMode
            AND columnCount = :columnCount
            AND familiesKey = :familiesKey
            AND availableWidthKey = :availableWidthKey
            AND geometryVersion = :geometryVersion
        """
    )
    suspend fun getAllBucketGeometryForConfig(
        groupMode: String,
        columnCount: Int,
        familiesKey: String,
        availableWidthKey: Int,
        geometryVersion: Int
    ): List<TimelineBucketGeometryEntity>

    @Query("SELECT * FROM timeline_bucket_snapshots")
    suspend fun getAllBucketSnapshots(): List<TimelineBucketSnapshotEntity>

    @Query("SELECT * FROM timeline_bucket_snapshots WHERE timeBucket IN (:timeBuckets)")
    suspend fun getBucketSnapshots(timeBuckets: List<String>): List<TimelineBucketSnapshotEntity>

    @Query(
        """
        SELECT s.* FROM timeline_bucket_snapshots s
        JOIN timeline_buckets b ON b.timeBucket = s.timeBucket
        JOIN sync_metadata m ON m.scope = '$TIMELINE_MONTH_SCOPE_PREFIX' || s.timeBucket
        """
    )
    suspend fun getAllVerifiedBucketSnapshots(): List<TimelineBucketSnapshotEntity>

    @Query(VERIFIED_TIMELINE_SNAPSHOTS_QUERY)
    suspend fun getVerifiedBucketSnapshots(timeBuckets: List<String>): List<TimelineBucketSnapshotEntity>

    @Upsert
    suspend fun upsertBucketSnapshots(snapshots: List<TimelineBucketSnapshotEntity>)

    @Query("DELETE FROM timeline_bucket_snapshots WHERE timeBucket = :timeBucket")
    suspend fun deleteBucketSnapshot(timeBucket: String)

    @Query("DELETE FROM timeline_bucket_snapshots")
    suspend fun clearAllBucketSnapshots()

    @Query(
        """
        DELETE FROM timeline_mosaic_assignments
        WHERE timeBucket = :timeBucket
            AND groupMode = :groupMode
            AND columnCount = :columnCount
            AND familiesKey = :familiesKey
        """
    )
    suspend fun clearMosaicAssignmentsForBucketConfig(
        timeBucket: String,
        groupMode: String,
        columnCount: Int,
        familiesKey: String
    )

    @Query(
        """
        DELETE FROM timeline_mosaic_geometry
        WHERE timeBucket = :timeBucket
            AND groupMode = :groupMode
            AND columnCount = :columnCount
            AND familiesKey = :familiesKey
        """
    )
    suspend fun clearMosaicGeometryForBucketConfig(
        timeBucket: String,
        groupMode: String,
        columnCount: Int,
        familiesKey: String
    )

    @Query(
        """
        DELETE FROM timeline_mosaic_display_cache
        WHERE timeBucket = :timeBucket
            AND groupMode = :groupMode
            AND columnCount = :columnCount
            AND familiesKey = :familiesKey
        """
    )
    suspend fun clearMosaicDisplayCacheForBucketConfig(
        timeBucket: String,
        groupMode: String,
        columnCount: Int,
        familiesKey: String
    )

    @Query(
        """
        DELETE FROM timeline_bucket_geometry
        WHERE timeBucket = :timeBucket
            AND groupMode = :groupMode
            AND columnCount = :columnCount
            AND familiesKey = :familiesKey
        """
    )
    suspend fun clearBucketGeometryForBucketConfig(
        timeBucket: String,
        groupMode: String,
        columnCount: Int,
        familiesKey: String
    )

    @Query("DELETE FROM timeline_mosaic_assignments WHERE timeBucket IN (:timeBuckets)")
    suspend fun clearMosaicAssignmentsForBuckets(timeBuckets: List<String>)

    @Query("DELETE FROM timeline_mosaic_geometry WHERE timeBucket IN (:timeBuckets)")
    suspend fun clearMosaicGeometryForBuckets(timeBuckets: List<String>)

    @Query("DELETE FROM timeline_mosaic_display_cache WHERE timeBucket IN (:timeBuckets)")
    suspend fun clearMosaicDisplayCacheForBuckets(timeBuckets: List<String>)

    @Query("DELETE FROM timeline_bucket_geometry WHERE timeBucket IN (:timeBuckets)")
    suspend fun clearBucketGeometryForBuckets(timeBuckets: List<String>)

    @Query("DELETE FROM timeline_mosaic_assignments")
    suspend fun clearAllTimelineMosaicAssignments()

    @Query("DELETE FROM timeline_mosaic_geometry")
    suspend fun clearAllTimelineMosaicGeometry()

    @Query("DELETE FROM timeline_mosaic_display_cache")
    suspend fun clearAllTimelineMosaicDisplayCache()

    @Query("DELETE FROM timeline_bucket_geometry")
    suspend fun clearAllTimelineBucketGeometry()

    @Transaction
    suspend fun replaceBuckets(buckets: List<TimelineBucketEntity>) {
        clearBuckets()
        upsertBuckets(buckets)
    }

    @Transaction
    suspend fun replaceBucketRefs(
        timeBucket: String,
        refs: List<TimelineAssetCrossRef>
    ) {
        clearTimelineRefsForBucket(timeBucket)
        upsertTimelineRefs(refs)
    }

    @Transaction
    suspend fun replaceMosaicAssignmentsForBucketConfig(
        timeBucket: String,
        groupMode: String,
        columnCount: Int,
        familiesKey: String,
        assignments: List<TimelineMosaicAssignmentEntity>,
        displayCache: List<TimelineMosaicDisplayCacheEntity> = emptyList(),
        geometry: List<TimelineMosaicGeometryEntity> = emptyList(),
        bucketGeometry: TimelineBucketGeometryEntity? = null
    ) {
        clearMosaicAssignmentsForBucketConfig(timeBucket, groupMode, columnCount, familiesKey)
        clearMosaicDisplayCacheForBucketConfig(timeBucket, groupMode, columnCount, familiesKey)
        clearMosaicGeometryForBucketConfig(timeBucket, groupMode, columnCount, familiesKey)
        clearBucketGeometryForBucketConfig(timeBucket, groupMode, columnCount, familiesKey)
        if (assignments.isNotEmpty()) {
            upsertMosaicAssignments(assignments)
        }
        if (displayCache.isNotEmpty()) {
            upsertMosaicDisplayCache(displayCache)
        }
        if (geometry.isNotEmpty()) {
            upsertMosaicGeometry(geometry)
        }
        if (bucketGeometry != null) {
            upsertBucketGeometry(listOf(bucketGeometry))
        }
    }
}

internal const val VERIFIED_TIMELINE_SNAPSHOTS_QUERY = """
    SELECT s.* FROM timeline_bucket_snapshots s
    JOIN timeline_buckets b ON b.timeBucket = s.timeBucket
    JOIN sync_metadata m ON m.scope = '$TIMELINE_MONTH_SCOPE_PREFIX' || s.timeBucket
    WHERE s.timeBucket IN (:timeBuckets)
"""

// The catalog subquery supplies one row even when there are no months.
private const val TIMELINE_VERIFICATION_QUERY = """
    SELECT catalog.catalogVerified, b.*, s.assetCount AS verifiedCount, s.fingerprintHash AS fingerprint
    FROM (SELECT EXISTS(SELECT 1 FROM sync_metadata WHERE scope = '$TIMELINE_CATALOG_SCOPE') AS catalogVerified) catalog
    LEFT JOIN timeline_buckets b ON 1
    LEFT JOIN sync_metadata m ON m.scope = :scopePrefix || b.timeBucket
    LEFT JOIN timeline_bucket_snapshots s ON s.timeBucket = b.timeBucket AND m.scope IS NOT NULL
    ORDER BY b.sortOrder
"""

data class TimelineAssetLocation(val timeBucket: String, val assetCount: Int, val localOffset: Int)

data class TimelineBucketVerificationRow(
    @Embedded val bucket: TimelineBucketEntity?,
    val verifiedCount: Int?,
    val fingerprint: String?,
    val catalogVerified: Boolean
)

data class TimelineMosaicSkeletonRows(
    val snapshots: List<TimelineBucketSnapshotEntity>,
    val bucketGeometry: List<TimelineBucketGeometryEntity>,
    val sectionGeometry: List<TimelineMosaicGeometryEntity>
)

internal suspend fun AppDatabase.getTimelineSkeletonRowsForBuckets(
    timeBuckets: Set<String>?,
    groupMode: String,
    columnCount: Int,
    familiesKey: String,
    availableWidthKey: Int,
    geometryVersion: Int
): TimelineMosaicSkeletonRows = useReaderConnection { reader ->
    reader.deferredTransaction {
        val dao = timelineDao()
        if (timeBuckets == null) {
            TimelineMosaicSkeletonRows(
                snapshots = dao.getAllVerifiedBucketSnapshots(),
                bucketGeometry = dao.getAllBucketGeometryForConfig(
                    groupMode, columnCount, familiesKey, availableWidthKey, geometryVersion
                ),
                sectionGeometry = dao.getAllMosaicGeometryForConfig(
                    groupMode, columnCount, familiesKey, availableWidthKey, geometryVersion
                )
            )
        } else {
            val chunks = timeBuckets.chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
            TimelineMosaicSkeletonRows(
                snapshots = chunks.flatMap { dao.getVerifiedBucketSnapshots(it) },
                bucketGeometry = chunks.flatMap {
                    dao.getBucketGeometry(it, groupMode, columnCount, familiesKey, availableWidthKey, geometryVersion)
                },
                sectionGeometry = chunks.flatMap {
                    dao.getMosaicGeometry(it, groupMode, columnCount, familiesKey, availableWidthKey, geometryVersion)
                }
            )
        }
    }
}
