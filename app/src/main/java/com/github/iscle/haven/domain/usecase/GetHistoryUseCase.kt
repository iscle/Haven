package com.github.iscle.haven.domain.usecase

import com.github.iscle.haven.domain.model.WallpaperHistory
import com.github.iscle.haven.domain.repository.PhotoRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class GetHistoryUseCase @Inject constructor(
    private val photoRepository: PhotoRepository
) {
    operator fun invoke(): Flow<List<WallpaperHistory>> {
        return photoRepository.getHistory()
    }
}


