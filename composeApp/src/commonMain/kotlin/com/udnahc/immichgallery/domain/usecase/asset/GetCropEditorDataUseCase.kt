package com.udnahc.immichgallery.domain.usecase.asset

import com.udnahc.immichgallery.data.repository.AssetRepository
import com.udnahc.immichgallery.domain.model.CropEditorData
import com.udnahc.immichgallery.domain.model.CropPermissions

internal class GetCropEditorDataUseCase(private val repository: AssetRepository) {
    suspend operator fun invoke(assetId: String, permissions: CropPermissions): Result<CropEditorData> =
        repository.getCropEditorData(assetId, permissions)
}
