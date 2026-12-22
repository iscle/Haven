package com.github.iscle.haven.domain.repository

import com.github.iscle.haven.domain.model.BackgroundImage
import com.github.iscle.haven.domain.model.PhotoSource
import com.github.iscle.haven.domain.model.WallpaperHistory
import kotlinx.coroutines.flow.Flow

interface PhotoRepository {
    /**
     * A wallpaper drawn from one configured source. With [allowRepeats] false
     * only something not shown recently is returned; with it true, the photo
     * shown longest ago may come back, and no network is used.
     */
    suspend fun getPhotoForSource(source: PhotoSource, allowRepeats: Boolean): Result<BackgroundImage>

    /** A random photo from Picsum, when that provider is switched on. */
    suspend fun getPicsumPhoto(allowRepeats: Boolean): Result<BackgroundImage>

    /** Whether Picsum is switched on, so it joins the shuffle as its own source. */
    suspend fun isPicsumEnabled(): Boolean

    /** An older wallpaper from history, for when nothing else is available. */
    suspend fun getFallbackPhoto(): Result<BackgroundImage>

    /** Title and size of a public Unsplash collection, for the source picker. */
    suspend fun getCollectionInfo(collectionId: String): Result<Pair<String, Int>>

    suspend fun addToHistory(image: BackgroundImage)

    fun getHistory(): Flow<List<WallpaperHistory>>

    suspend fun toggleFavorite(imageId: String): Boolean

    suspend fun isFavorite(imageId: String): Boolean

    suspend fun getFavorites(): List<BackgroundImage>
}
