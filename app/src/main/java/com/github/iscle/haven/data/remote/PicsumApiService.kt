package com.github.iscle.haven.data.remote

import com.github.iscle.haven.data.remote.model.PicsumPhoto
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Lorem Picsum (picsum.photos): random photos, no key, no search. */
@Singleton
class PicsumApiService @Inject constructor(
    private val http: PhotoHttp,
    private val json: Json
) {
    suspend fun listPhotos(page: Int, limit: Int): Result<List<PicsumPhoto>> = try {
        Result.success(
            json.decodeFromString<List<PicsumPhoto>>(
                http.get("${BASE_URL}v2/list?page=$page&limit=$limit")
            )
        )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }

    companion object {
        const val BASE_URL = "https://picsum.photos/"
        const val PAGE_SIZE = 100

        /** Picsum has no total; about 1,100 photos, so this many pages until one comes back short. */
        const val ASSUMED_PAGES = 11

        /** Wallpapers are requested at this width; Picsum resizes on its side. */
        const val IMAGE_WIDTH = 1920

        fun imageUrl(photo: PicsumPhoto): String {
            val height = (IMAGE_WIDTH.toLong() * photo.height / photo.width.coerceAtLeast(1)).toInt()
            return "${BASE_URL}id/${photo.id}/$IMAGE_WIDTH/$height"
        }
    }
}
