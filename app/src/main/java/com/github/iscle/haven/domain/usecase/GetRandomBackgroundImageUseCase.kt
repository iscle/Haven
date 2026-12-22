package com.github.iscle.haven.domain.usecase

import com.github.iscle.haven.domain.model.BackgroundImage
import com.github.iscle.haven.domain.model.DEFAULT_PHOTO_SOURCES
import com.github.iscle.haven.domain.model.PhotoSource
import com.github.iscle.haven.domain.repository.PhotoRepository
import com.github.iscle.haven.domain.repository.PreferencesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import timber.log.Timber
import javax.inject.Inject

/**
 * Picks the next wallpaper so the clock keeps rotating without repeating:
 *
 * 1. Every source that is switched on (plus Picsum, when that provider is on)
 *    is asked, in random order, for something not shown recently.
 * 2. Only if none has anything new are they asked again with repeats
 *    allowed, which returns each one's longest-unseen photo without using
 *    the network.
 * 3. Failing that, an older wallpaper from history is shown, so a network
 *    outage or exhausted API budget still leaves the clock rotating.
 */
class GetRandomBackgroundImageUseCase @Inject constructor(
    private val photoRepository: PhotoRepository,
    private val preferencesRepository: PreferencesRepository
) {
    private sealed interface Candidate {
        val id: String
        data class Source(val source: PhotoSource) : Candidate {
            override val id: String get() = source.id
        }
        data object Picsum : Candidate {
            override val id: String = "picsum"
        }
    }

    suspend operator fun invoke(): Result<BackgroundImage> {
        val sources = preferencesRepository.photoSources.first().filter { it.enabled }
            // Nothing switched on: fall back to the search Haven shipped with.
            .ifEmpty { DEFAULT_PHOTO_SOURCES.take(1) }
        val candidates = buildList {
            sources.forEach { add(Candidate.Source(it)) }
            if (photoRepository.isPicsumEnabled()) add(Candidate.Picsum)
        }.shuffled()
        Timber.d("UseCase: Choosing among ${candidates.size} candidates")

        var lastFailure: Throwable? = null
        for (allowRepeats in listOf(false, true)) {
            for (candidate in candidates) {
                val attempt = fetch(candidate, allowRepeats)
                attempt.onSuccess { image ->
                    Timber.d("UseCase: ${candidate.id} gave ${image.id} (repeat allowed: $allowRepeats)")
                    record(candidate, image)
                    return attempt
                }
                lastFailure = attempt.exceptionOrNull()
                // Expected often (nothing new, provider resting), so no stack trace.
                Timber.d("UseCase: ${candidate.id} gave nothing: ${lastFailure?.message}")
            }
        }

        val fallback = photoRepository.getFallbackPhoto()
        fallback.onSuccess { image ->
            Timber.i("UseCase: Showing ${image.id} again from history")
            addToHistory(image)
            return fallback
        }
        return Result.failure(lastFailure ?: fallback.exceptionOrNull()!!)
    }

    private suspend fun fetch(candidate: Candidate, allowRepeats: Boolean): Result<BackgroundImage> =
        try {
            when (candidate) {
                is Candidate.Source -> photoRepository.getPhotoForSource(candidate.source, allowRepeats)
                Candidate.Picsum -> photoRepository.getPicsumPhoto(allowRepeats)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }

    private suspend fun record(candidate: Candidate, image: BackgroundImage) {
        if (candidate is Candidate.Source) {
            try {
                preferencesRepository.setLastPhotoSourceId(candidate.source.id)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.w(error, "Could not save last photo source")
            }
        }
        addToHistory(image)
    }

    private suspend fun addToHistory(image: BackgroundImage) {
        try {
            photoRepository.addToHistory(image)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // History bookkeeping must not prevent an otherwise valid photo loading.
            Timber.w(error, "Could not save wallpaper history")
        }
    }
}
