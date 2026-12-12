package com.udnahc.immichgallery.domain.model

import androidx.compose.runtime.Immutable

@Immutable
data class Album(
    val id: String,
    val name: String,
    val assetCount: Int,
    val thumbnailUrl: String?,
    val thumbnailAssetId: String? = null
)

@Immutable
data class AlbumDetail(
    val id: String,
    val name: String,
    val assets: List<Asset>,
    val assetCount: Int
)

@Immutable
data class AlbumDetailSyncResult(
    val albumName: String,
    val changed: Boolean,
    val nextPage: Int? = null,
    val order: String = "desc",
    val completeAssets: List<Asset>? = null
) {
    val hasMore: Boolean get() = nextPage != null
}
