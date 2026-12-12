package com.udnahc.immichgallery.domain.action.asset

import com.udnahc.immichgallery.data.repository.AssetRepository
import com.udnahc.immichgallery.domain.model.AssetEditRevision
import com.udnahc.immichgallery.domain.model.CropChange
import com.udnahc.immichgallery.domain.model.CropEditorData
import com.udnahc.immichgallery.domain.model.CropSaveResult

internal class SaveAssetCropAction(private val repository: AssetRepository) {
    suspend operator fun invoke(editor: CropEditorData, change: CropChange): CropSaveResult =
        repository.saveCrop(editor, change)

    suspend fun refresh(image: AssetEditRevision, reload: suspend (previewUrl: String) -> Boolean): Boolean =
        repository.refreshCrop(image, reload)
}
