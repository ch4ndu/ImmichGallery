package com.udnahc.immichgallery.domain.model

internal data class ThumbnailSizes(
    val reportedThumbnail: Int? = null,
    val reportedPreview: Int? = null
) {
    val thumbnail: Int get() = reportedThumbnail ?: 250
    val preview: Int get() = reportedPreview ?: 1440
}
