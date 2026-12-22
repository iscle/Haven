package com.github.iscle.haven.domain.usecase

import com.github.iscle.haven.domain.repository.PhotoRepository
import javax.inject.Inject

class ToggleFavoriteUseCase @Inject constructor(
    private val photoRepository: PhotoRepository
) {
    suspend operator fun invoke(imageId: String): Boolean {
        return photoRepository.toggleFavorite(imageId)
    }
}


