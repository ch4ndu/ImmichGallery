package com.udnahc.immichgallery.domain.usecase.auth

import com.udnahc.immichgallery.data.repository.AuthRepository
import com.udnahc.immichgallery.domain.model.AuthenticatedUser
import com.udnahc.immichgallery.runSuspendCatching

class GetCurrentUserUseCase(private val authRepository: AuthRepository) {
    suspend operator fun invoke(): Result<AuthenticatedUser> = runSuspendCatching {
        AuthenticatedUser(authRepository.getCurrentUser().id)
    }
}
