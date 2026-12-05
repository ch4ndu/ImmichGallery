package com.udnahc.immichgallery.data.repository

import com.udnahc.immichgallery.data.remote.ImmichApiService
import com.udnahc.immichgallery.domain.model.ThumbnailSizes
import com.udnahc.immichgallery.runSuspendCatching

internal class ThumbnailSizesRepository(private val api: ImmichApiService) {
    suspend fun read(): ThumbnailSizes =
        runSuspendCatching { api.getThumbnailSizes() }.getOrDefault(ThumbnailSizes())
}
