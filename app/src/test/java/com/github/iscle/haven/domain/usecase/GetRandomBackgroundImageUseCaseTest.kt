package com.github.iscle.haven.domain.usecase

import com.github.iscle.haven.domain.model.*
import com.github.iscle.haven.domain.repository.PhotoRepository
import com.github.iscle.haven.domain.repository.PreferencesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*
import java.io.IOException

class GetRandomBackgroundImageUseCaseTest {
    private val preferences = mock(PreferencesRepository::class.java)
    private val photos = mock(PhotoRepository::class.java)
    private val useCase = GetRandomBackgroundImageUseCase(photos, preferences)
    private val image = BackgroundImage("one", "image-one", "Author", "author")
    private val nothing = Result.failure<BackgroundImage>(IOException("offline"))

    init {
        // Mockito answers a suspend Boolean with null, which cannot be unboxed.
        runBlocking { `when`(photos.isPicsumEnabled()).thenReturn(false) }
    }

    @Test fun `bookkeeping failures do not discard a usable photo`() = runTest {
        val source = PhotoSource("device", PhotoSourceType.DEVICE, "Device", "content://photo/1")
        `when`(preferences.photoSources).thenReturn(flowOf(listOf(source)))
        `when`(photos.getPhotoForSource(source, false)).thenReturn(Result.success(image))
        doThrow(IllegalStateException("storage unavailable")).`when`(preferences).setLastPhotoSourceId(source.id)
        doThrow(IllegalStateException("database unavailable")).`when`(photos).addToHistory(image)
        assertEquals(image, useCase().getOrThrow())
    }

    @Test fun `every source is asked for something new before any repeat`() = runTest {
        val first = PhotoSource("first", PhotoSourceType.UNSPLASH_QUERY, "First", "first")
        val second = first.copy(id = "second", value = "second")
        val disabled = first.copy(id = "disabled", enabled = false)
        `when`(preferences.photoSources).thenReturn(flowOf(listOf(first, second, disabled)))
        `when`(photos.getPhotoForSource(first, false)).thenReturn(nothing)
        `when`(photos.getPhotoForSource(second, false)).thenReturn(nothing)
        `when`(photos.getPhotoForSource(first, true)).thenReturn(Result.success(image))
        `when`(photos.getPhotoForSource(second, true)).thenReturn(Result.success(image))

        assertEquals(image, useCase().getOrThrow())
        // Both new-photo requests come before the first repeat request.
        val order = inOrder(photos)
        order.verify(photos, times(2)).getPhotoForSource(anySource(), eq(false))
        order.verify(photos).getPhotoForSource(anySource(), eq(true))
        verify(photos, never()).getPhotoForSource(disabled, false)
        verify(photos, never()).getFallbackPhoto()
    }

    @Test fun `history keeps the clock rotating when no source has anything`() = runTest {
        val source = PhotoSource("first", PhotoSourceType.UNSPLASH_QUERY, "First", "first")
        `when`(preferences.photoSources).thenReturn(flowOf(listOf(source)))
        `when`(photos.getPhotoForSource(source, false)).thenReturn(nothing)
        `when`(photos.getPhotoForSource(source, true)).thenReturn(nothing)
        `when`(photos.getFallbackPhoto()).thenReturn(Result.success(image))
        assertEquals(image, useCase().getOrThrow())
        verify(photos).addToHistory(image)
    }

    @Test fun `picsum joins the shuffle when switched on`() = runTest {
        `when`(preferences.photoSources).thenReturn(flowOf(emptyList()))
        `when`(photos.isPicsumEnabled()).thenReturn(true)
        `when`(photos.getPhotoForSource(DEFAULT_PHOTO_SOURCES.first(), false)).thenReturn(nothing)
        `when`(photos.getPicsumPhoto(false)).thenReturn(Result.success(image))
        assertEquals(image, useCase().getOrThrow())
    }

    @Test fun `history cancellation propagates`() = runTest {
        `when`(preferences.photoSources).thenReturn(flowOf(emptyList()))
        `when`(photos.getPhotoForSource(DEFAULT_PHOTO_SOURCES.first(), false)).thenReturn(Result.success(image))
        doThrow(CancellationException("cancelled")).`when`(photos).addToHistory(image)
        try {
            useCase()
            fail("Cancellation was swallowed")
        } catch (_: CancellationException) { }
    }

    private fun anySource(): PhotoSource {
        any(PhotoSource::class.java)
        return DEFAULT_PHOTO_SOURCES.first()
    }
}
