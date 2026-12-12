package com.udnahc.immichgallery.domain.usecase.asset

import com.udnahc.immichgallery.data.repository.AssetRepository
import com.udnahc.immichgallery.domain.model.AssetEditState
import kotlinx.coroutines.flow.Flow

internal class ObserveAssetEditsUseCase(private val repository: AssetRepository) {
    operator fun invoke(ownerEpoch: Long): Flow<Map<String, AssetEditState>> =
        repository.observeAssetEdits(ownerEpoch)
}
