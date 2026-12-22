package com.github.iscle.haven.data.remote

import com.github.iscle.haven.data.remote.model.UnsplashCollection
import com.github.iscle.haven.data.remote.model.UnsplashPhoto
import com.github.iscle.haven.data.remote.model.UnsplashSearchResponse
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.JsonObject

/** Unsplash's public API (api.unsplash.com), authorised with the user's Access Key. */
@Singleton
class UnsplashApiService @Inject constructor(
    private val http: PhotoHttp,
    private val json: Json
) {
    suspend fun searchPhotos(
        apiKey: String,
        query: String,
        page: Int,
        perPage: Int
    ): Result<UnsplashSearchResponse> = request(
        apiKey,
        listOf("search", "photos"),
        mapOf(
            "query" to query,
            "orientation" to "landscape",
            "content_filter" to "high",
            "page" to page.toString(),
            "per_page" to perPage.toString()
        )
    )

    suspend fun getCollectionPhotos(
        apiKey: String,
        collectionId: String,
        page: Int,
        perPage: Int
    ): Result<List<UnsplashPhoto>> = request(
        apiKey,
        listOf("collections", collectionId, "photos"),
        mapOf(
            "orientation" to "landscape",
            "page" to page.toString(),
            "per_page" to perPage.toString()
        )
    )

    suspend fun getCollection(apiKey: String, collectionId: String): Result<UnsplashCollection> =
        request(apiKey, listOf("collections", collectionId))

    /**
     * Unsplash's API guidelines ask apps to report each photo they use. The
     * endpoint is the photo's `download_location`; it returns a JSON link.
     */
    suspend fun trackDownload(apiKey: String, photoId: String): Result<Unit> =
        request<JsonObject>(
            apiKey,
            listOf("photos", photoId, "download")
        ).map { }

    private suspend inline fun <reified T> request(
        apiKey: String,
        path: List<String>,
        queryParameters: Map<String, String> = emptyMap()
    ): Result<T> {
        if (apiKey.isBlank()) return Result.failure(MissingApiKeyException("Unsplash"))
        val url = URLBuilder(BASE_URL).apply {
            appendPathSegments(path, encodeSlash = true)
            queryParameters.forEach { (key, value) -> parameters.append(key, value) }
        }.buildString()
        return try {
            val body = http.get(
                url,
                mapOf("Authorization" to "Client-ID ${apiKey.trim()}", "Accept-Version" to "v1")
            )
            Result.success(json.decodeFromString<T>(body))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    companion object {
        const val BASE_URL = "https://api.unsplash.com/"
        const val PAGE_SIZE = 30 // The API's maximum.
    }
}

class MissingApiKeyException(provider: String) :
    IllegalStateException("Add your $provider API key in Settings")
