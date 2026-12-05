package com.udnahc.immichgallery.domain.usecase.auth

import com.udnahc.immichgallery.data.repository.ThumbnailSizesRepository
import com.udnahc.immichgallery.domain.action.auth.SessionOperationRunner

internal class GetThumbnailSizesUseCase(
    private val repository: ThumbnailSizesRepository,
    private val session: SessionOperationRunner
) {
    fun ownerEpoch(): Long = session.ownerEpochSnapshot()

    suspend operator fun invoke(ownerEpoch: Long) =
        session.runForOwner(ownerEpoch) { repository.read() }
}
