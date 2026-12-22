package com.github.iscle.haven.data.remote

import com.github.iscle.haven.di.PhotoClient
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Plain HTTPS GET for the photo APIs, returning the response body. */
interface PhotoHttp {
    /** @throws PhotoHttpException for a non-2xx response, IOException for network failures. */
    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String
}

class PhotoHttpException(
    val statusCode: Int,
    body: String = ""
) : IOException("HTTP $statusCode${body.take(160).let { if (it.isBlank()) "" else ": $it" }}") {
    /** Unsplash answers an exhausted hourly limit with 403 and this text. */
    val isRateLimit: Boolean = statusCode == 429 ||
        (statusCode == 403 && body.contains("Rate Limit", ignoreCase = true))
}

@Singleton
class KtorPhotoHttp @Inject constructor(
    @PhotoClient private val client: HttpClient
) : PhotoHttp {
    override suspend fun get(url: String, headers: Map<String, String>): String {
        val response = client.get(url) {
            headers.forEach { (name, value) -> header(name, value) }
        }
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) throw PhotoHttpException(response.status.value, body)
        return body
    }
}
