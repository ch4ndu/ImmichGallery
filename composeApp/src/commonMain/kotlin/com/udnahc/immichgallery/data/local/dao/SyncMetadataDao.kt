package com.udnahc.immichgallery.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.udnahc.immichgallery.data.local.entity.SyncMetadataEntity

internal const val TIMELINE_CATALOG_SCOPE = "timeline_catalog_v4"
internal const val TIMELINE_MONTH_SCOPE_PREFIX = "timeline_month_v4:"
internal const val TIMELINE_COLD_COMPLETE_SCOPE = "timeline_cold_complete_v4"

@Dao
interface SyncMetadataDao {
    @Upsert
    suspend fun upsert(metadata: SyncMetadataEntity)

    @Query("SELECT lastSyncedAt FROM sync_metadata WHERE scope = :scope")
    suspend fun getLastSyncedAt(scope: String): Long?

    @Query("DELETE FROM sync_metadata WHERE substr(scope, 1, length(:prefix)) = :prefix")
    suspend fun clearScopePrefix(prefix: String)

    @Query("DELETE FROM sync_metadata WHERE scope IN (:scopes)")
    suspend fun clearScopes(scopes: List<String>)

    @Query("DELETE FROM sync_metadata")
    suspend fun clearAll()
}
