package com.github.iscle.haven.data.rotation

import com.github.iscle.haven.data.local.database.dao.PhotoRotationDao
import com.github.iscle.haven.data.local.database.entity.BufferedPhotoEntity
import com.github.iscle.haven.data.local.database.entity.PhotoFeedEntity
import com.github.iscle.haven.data.local.database.entity.SeenPhotoEntity
import com.github.iscle.haven.data.local.database.entity.WallpaperHistoryEntity
import com.github.iscle.haven.data.remote.PhotoHttpException
import com.github.iscle.haven.domain.model.BackgroundImage
import com.github.iscle.haven.domain.model.PhotoProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PhotoRotationTest {
    private var now = 1_000_000_000L
    private val dao = FakeRotationDao()
    private val throttle = ProviderThrottle { now }
    private val rotation = PhotoRotation(dao, throttle, { now }, Random(42))
    private val requested = mutableListOf<Int>()

    /** A provider with [pages] pages of [perPage] photos, ids "p<page>-<n>". */
    private fun feed(pages: Int, perPage: Int = 3, key: String = "test:search:x") =
        PhotoFeed(key, PhotoProvider.PIXABAY) { page ->
            requested += page
            Result.success(
                FeedPage(
                    (1..perPage).map { image("p$page-$it") },
                    pages
                )
            )
        }

    private fun image(id: String) = BackgroundImage(id, "https://img/$id", "Author", "author")

    private suspend fun showNext(feed: PhotoFeed): String {
        now += 60_000
        return rotation.next(feed, allowRepeats = false).getOrThrow().id
    }

    @Test fun `one request serves a whole page`() = runTest {
        val feed = feed(pages = 5, perPage = 3)
        repeat(3) { showNext(feed) }
        assertEquals(listOf(1), requested)
    }

    @Test fun `a full cycle visits every page once and never repeats a photo`() = runTest {
        val feed = feed(pages = 6, perPage = 4)
        val shown = (1..24).map { showNext(feed) }
        assertEquals(24, shown.toSet().size)
        assertEquals((1..6).toSet(), requested.toSet())
        assertEquals(6, requested.size)
        assertEquals(1, requested.first()) // Page 1 tells the feed how many pages exist.
    }

    @Test fun `later cycles start from a shuffled page, not page 1`() = runTest {
        val feed = feed(pages = 8, perPage = 1, key = "a")
        repeat(8) { showNext(feed) }
        // Every photo has been seen: the next cycle finds nothing new and pauses.
        assertTrue(rotation.next(feed, allowRepeats = false).isFailure)
        val firstPagesOfCycle2 = requested.drop(8)
        assertTrue(firstPagesOfCycle2.isNotEmpty())
        assertTrue(firstPagesOfCycle2.size <= PhotoRotation.MAX_FETCHES_PER_PICK)
    }

    @Test fun `an exhausted feed stops calling the API until its pause ends`() = runTest {
        val feed = feed(pages = 1, perPage = 2)
        repeat(2) { showNext(feed) }
        repeat(5) {
            now += 60_000
            assertTrue(rotation.next(feed, allowRepeats = false).isFailure)
        }
        val callsWhileExhausted = requested.size
        repeat(20) {
            now += 60_000
            rotation.next(feed, allowRepeats = false)
        }
        assertEquals(callsWhileExhausted, requested.size)
    }

    @Test fun `photos seen through another feed are not shown again`() = runTest {
        val a = feed(pages = 1, perPage = 3, key = "a")
        val b = feed(pages = 1, perPage = 3, key = "b") // Same ids: overlapping searches.
        val fromA = (1..3).map { showNext(a) }.toSet()
        assertTrue(rotation.next(b, allowRepeats = false).isFailure)
        assertEquals(setOf("p1-1", "p1-2", "p1-3"), fromA)
    }

    @Test fun `repeats return the stalest buffered photo without fetching`() = runTest {
        val feed = feed(pages = 1, perPage = 3)
        dao.insertBuffered(listOf("old", "older", "recent").map { buffered("test:search:x", it) })
        dao.saveSeen(SeenPhotoEntity("old", now - 10 * HOUR))
        dao.saveSeen(SeenPhotoEntity("older", now - 20 * HOUR))
        dao.saveSeen(SeenPhotoEntity("recent", now - HOUR))
        val pick = rotation.next(feed, allowRepeats = true).getOrThrow()
        assertEquals("older", pick.id)
        assertTrue(requested.isEmpty())
    }

    @Test fun `a rate limited provider rests instead of being retried every rotation`() = runTest {
        var calls = 0
        val limited = PhotoFeed("limited", PhotoProvider.UNSPLASH) {
            calls++
            Result.failure(PhotoHttpException(403, "Rate Limit Exceeded"))
        }
        repeat(30) {
            now += 10_000 // A rotation every 10 seconds for five minutes.
            assertTrue(rotation.next(limited, allowRepeats = false).isFailure)
        }
        assertEquals(1, calls)
    }

    @Test fun `the hourly budget caps requests even when every page is useless`() = runTest {
        var calls = 0
        val empty = PhotoFeed("empty", PhotoProvider.UNSPLASH) { page ->
            calls++
            // Endless pages of photos that were all shown already.
            Result.success(FeedPage(listOf(image("seen")), 100))
        }
        dao.saveSeen(SeenPhotoEntity("seen", now))
        repeat(360) { // One hour at a 10 s interval.
            now += 10_000
            rotation.next(empty, allowRepeats = false)
        }
        val budget = throttle.budget(PhotoProvider.UNSPLASH)
        assertTrue("$calls calls", calls <= budget.perHour + budget.burst)
    }

    @Test fun `buffered photos expire with their links`() = runTest {
        val feed = feed(pages = 3, perPage = 3)
        showNext(feed)
        now += PhotoRotation.BUFFER_TTL_MS + 1
        showNext(feed)
        assertEquals(2, requested.size)
    }

    private fun buffered(feedKey: String, id: String) = BufferedPhotoEntity(
        feedKey = feedKey, photoId = id, url = "https://img/$id", photographer = "A",
        photographerUsername = "a", fetchedAt = now
    )

    private companion object {
        const val HOUR = 60 * 60 * 1000L
    }
}

/** An in-memory stand-in for the Room DAO, with the same query semantics. */
private class FakeRotationDao : PhotoRotationDao {
    val feeds = mutableMapOf<String, PhotoFeedEntity>()
    val buffer = mutableListOf<BufferedPhotoEntity>()
    val seen = mutableMapOf<String, SeenPhotoEntity>()
    val history = mutableListOf<WallpaperHistoryEntity>()

    override suspend fun getFeed(feedKey: String) = feeds[feedKey]
    override suspend fun saveFeed(feed: PhotoFeedEntity) { feeds[feed.feedKey] = feed }

    override suspend fun insertBuffered(photos: List<BufferedPhotoEntity>) {
        photos.forEach { photo ->
            if (buffer.none { it.feedKey == photo.feedKey && it.photoId == photo.photoId }) buffer += photo
        }
    }

    override suspend fun pruneBuffer(fetchedBefore: Long) { buffer.removeAll { it.fetchedAt < fetchedBefore } }

    override suspend fun deleteBuffered(feedKey: String, photoId: String) {
        buffer.removeAll { it.feedKey == feedKey && it.photoId == photoId }
    }

    private fun eligible(feedKey: String, seenBefore: Long) = buffer.filter {
        it.feedKey == feedKey && (seen[it.photoId]?.lastShownAt ?: Long.MIN_VALUE) < seenBefore
    }

    override suspend fun freshBuffered(feedKey: String, seenBefore: Long) =
        eligible(feedKey, seenBefore).randomOrNull()

    override suspend fun stalestBuffered(feedKey: String, seenBefore: Long) =
        eligible(feedKey, seenBefore).minByOrNull { seen[it.photoId]?.lastShownAt ?: 0L }

    override suspend fun countSeenSince(photoIds: List<String>, seenSince: Long) =
        photoIds.count { (seen[it]?.lastShownAt ?: Long.MIN_VALUE) >= seenSince }

    override suspend fun getSeen(photoId: String) = seen[photoId]
    override suspend fun saveSeen(seen: SeenPhotoEntity) { this.seen[seen.photoId] = seen }
    override suspend fun lastShownAt(photoId: String) = seen[photoId]?.lastShownAt

    override suspend fun trimSeen(keep: Int) {
        seen.values.sortedByDescending { it.lastShownAt }.drop(keep).forEach { seen.remove(it.photoId) }
    }

    override suspend fun stalestHistory(shownBefore: Long, limit: Int) = history
        .filter { (seen[it.imageId]?.lastShownAt ?: it.shownAt) < shownBefore }
        .sortedBy { seen[it.imageId]?.lastShownAt ?: it.shownAt }
        .take(limit)
}
