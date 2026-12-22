package com.github.iscle.haven.data.remote

import com.github.iscle.haven.data.remote.model.PixabaySearchResponse
import io.ktor.http.URLBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Pixabay's image search API (pixabay.com/api), authorised with an API key. */
@Singleton
class PixabayApiService @Inject constructor(
    private val http: PhotoHttp,
    private val json: Json
) {
    suspend fun searchPhotos(
        apiKey: String,
        query: String,
        page: Int,
        perPage: Int
    ): Result<PixabaySearchResponse> {
        if (apiKey.isBlank()) return Result.failure(MissingApiKeyException("Pixabay"))
        val url = URLBuilder(BASE_URL).apply {
            parameters.append("key", apiKey.trim())
            // Pixabay rejects queries over 100 characters.
            parameters.append("q", query.take(100))
            parameters.append("image_type", "photo")
            parameters.append("orientation", "horizontal")
            parameters.append("min_width", "1280")
            parameters.append("safesearch", "true")
            parameters.append("page", page.toString())
            parameters.append("per_page", perPage.toString())
        }.buildString()
        return try {
            Result.success(json.decodeFromString<PixabaySearchResponse>(http.get(url)))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    companion object {
        const val BASE_URL = "https://pixabay.com/api/"
        const val PAGE_SIZE = 50

        /** Pixabay only pages through the first 500 hits of any search. */
        const val MAX_HITS = 500
    }
}
