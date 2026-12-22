package com.github.iscle.haven.data.remote

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PhotoApiServicesTest {
    private val json = Json { ignoreUnknownKeys = true }

    private class FakeHttp(private val body: String) : PhotoHttp {
        var url: String? = null
        var headers: Map<String, String> = emptyMap()
        override suspend fun get(url: String, headers: Map<String, String>): String {
            this.url = url
            this.headers = headers
            return body
        }
    }

    private val unsplashPhoto = """
        {"id":"abc","created_at":"2026-01-01","width":3000,"height":2000,"color":"#000",
         "urls":{"raw":"r","full":"https://images.unsplash.com/abc","regular":"g","small":"s","thumb":"t"},
         "links":{"html":"https://unsplash.com/photos/abc","download_location":"https://api.unsplash.com/photos/abc/download"},
         "user":{"id":"u","username":"jane","name":"Jane","links":{"html":"https://unsplash.com/@jane"}}}
    """.trimIndent()

    @Test fun `unsplash search uses the public API with the user's key`() = runTest {
        val http = FakeHttp("""{"total":1,"total_pages":7,"results":[$unsplashPhoto]}""")
        val response = UnsplashApiService(http, json).searchPhotos(" key123 ", "fog city", 2, 30).getOrThrow()
        assertEquals(7, response.totalPages)
        assertEquals("abc", response.results.single().id)
        val url = http.url!!
        assertTrue(url, url.startsWith("https://api.unsplash.com/search/photos?"))
        assertTrue(url, url.contains("query=fog+city") || url.contains("query=fog%20city"))
        assertTrue(url, url.contains("orientation=landscape") && url.contains("page=2") && url.contains("per_page=30"))
        assertEquals("Client-ID key123", http.headers["Authorization"])
        assertEquals("v1", http.headers["Accept-Version"])
    }

    @Test fun `unsplash without a key fails before any request`() = runTest {
        val http = FakeHttp("{}")
        val result = UnsplashApiService(http, json).searchPhotos("", "fog", 1, 30)
        assertTrue(result.exceptionOrNull() is MissingApiKeyException)
        assertNull(http.url)
    }

    @Test fun `unsplash collections and download tracking use their endpoints`() = runTest {
        val photos = FakeHttp("[$unsplashPhoto]")
        UnsplashApiService(photos, json).getCollectionPhotos("k", "123", 3, 30).getOrThrow()
        assertTrue(photos.url!!.startsWith("https://api.unsplash.com/collections/123/photos?"))

        val tracking = FakeHttp("""{"url":"https://images.unsplash.com/abc?dl"}""")
        UnsplashApiService(tracking, json).trackDownload("k", "abc").getOrThrow()
        assertEquals("https://api.unsplash.com/photos/abc/download", tracking.url)
    }

    @Test fun `pixabay search sends its key and filters in the query`() = runTest {
        val http = FakeHttp(
            """{"total":900,"totalHits":500,"hits":[{"id":42,"pageURL":"https://pixabay.com/photos/x-42/",
               "largeImageURL":"https://pixabay.com/get/abc","imageWidth":1980,"imageHeight":1300,
               "user":"Bessi","user_id":7,"userImageURL":""}]}"""
        )
        val response = PixabayApiService(http, json).searchPhotos("k", "night sky", 4, 50).getOrThrow()
        assertEquals(500, response.totalHits)
        assertEquals(42L, response.hits.single().id)
        val url = http.url!!
        assertTrue(url, url.startsWith("https://pixabay.com/api/?key=k&q=night"))
        listOf("image_type=photo", "orientation=horizontal", "safesearch=true", "page=4", "per_page=50")
            .forEach { assertTrue("$url lacks $it", url.contains(it)) }
    }

    @Test fun `picsum lists pages and builds resized image links`() = runTest {
        val http = FakeHttp(
            """[{"id":"10","author":"Paul","width":2500,"height":1667,"url":"https://unsplash.com/photos/x","download_url":"d"}]"""
        )
        val photo = PicsumApiService(http, json).listPhotos(3, 100).getOrThrow().single()
        assertEquals("https://picsum.photos/v2/list?page=3&limit=100", http.url)
        assertEquals("https://picsum.photos/id/10/1920/1280", PicsumApiService.imageUrl(photo))
    }

    @Test fun `unsplash rate limit errors are recognised`() {
        assertTrue(PhotoHttpException(403, "Rate Limit Exceeded").isRateLimit)
        assertTrue(PhotoHttpException(429).isRateLimit)
        assertFalse(PhotoHttpException(401, "OAuth error").isRateLimit)
    }
}
