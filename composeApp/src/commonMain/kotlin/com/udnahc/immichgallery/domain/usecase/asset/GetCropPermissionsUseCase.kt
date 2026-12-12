package com.udnahc.immichgallery.domain.usecase.asset

import com.udnahc.immichgallery.data.repository.AssetRepository
import com.udnahc.immichgallery.domain.model.CropPermissions
import kotlinx.coroutines.flow.StateFlow

internal class GetCropPermissionsUseCase(private val repository: AssetRepository) {
    suspend operator fun invoke(ownerEpoch: Long): CropPermissions? =
        repository.cropPermissions(ownerEpoch)

    suspend fun awaitPermissions(ownerEpoch: Long, isOnline: StateFlow<Boolean>): CropPermissions? =
        repository.cropPermissions(ownerEpoch, isOnline)
}
