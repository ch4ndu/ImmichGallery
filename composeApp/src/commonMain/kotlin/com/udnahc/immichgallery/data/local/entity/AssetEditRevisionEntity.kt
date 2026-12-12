package com.udnahc.immichgallery.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

// Live search results may never have a cached asset row. Membership pruning
// must not make a previously used image cache key current again.
@Entity(tableName = "asset_edit_revisions")
data class AssetEditRevisionEntity(
    @PrimaryKey val assetId: String,
    val revision: String,
    val needsRefresh: Boolean
)
