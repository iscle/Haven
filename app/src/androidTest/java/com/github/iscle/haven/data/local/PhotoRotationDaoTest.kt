package com.github.iscle.haven.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.github.iscle.haven.data.local.database.HavenDatabase
import com.github.iscle.haven.data.local.database.entity.BufferedPhotoEntity
import com.github.iscle.haven.data.local.database.entity.PhotoFeedEntity
import com.github.iscle.haven.data.local.database.entity.SeenPhotoEntity
import com.github.iscle.haven.data.local.database.entity.WallpaperHistoryEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** The rotation queries run against real SQLite, plus the upgrade from version 7. */
class PhotoRotationDaoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, HavenDatabase::class.java).build()
    private val dao = database.photoRotationDao()

    @After fun close() = database.close()

    private fun buffered(feed: String, id: String, fetchedAt: Long = 1_000) = BufferedPhotoEntity(
        feedKey = feed, photoId = id, url = "url-$id", photographer = "A",
        photographerUsername = "a", fetchedAt = fetchedAt
    )

    @Test fun freshPhotosSkipRecentlySeenOnesAcrossFeeds() = runBlocking {
        dao.insertBuffered(listOf(buffered("a", "1"), buffered("a", "2"), buffered("b", "1")))
        dao.markShown("1", shownAt = 5_000)
        assertEquals("2", dao.freshBuffered("a", seenBefore = 4_000)?.photoId)
        assertNull(dao.freshBuffered("b", seenBefore = 4_000))
        // Long enough ago, it counts as fresh again.
        assertEquals("1", dao.freshBuffered("b", seenBefore = 6_000)?.photoId)
    }

    @Test fun stalestPrefersTheLongestUnseen() = runBlocking {
        dao.insertBuffered(listOf("old", "older", "never").map { buffered("a", it) })
        dao.saveSeen(SeenPhotoEntity("old", 3_000))
        dao.saveSeen(SeenPhotoEntity("older", 2_000))
        assertEquals("never", dao.stalestBuffered("a", seenBefore = 10_000)?.photoId)
        dao.deleteBuffered("a", "never")
        assertEquals("older", dao.stalestBuffered("a", seenBefore = 10_000)?.photoId)
        assertNull(dao.stalestBuffered("a", seenBefore = 1_000))
    }

    @Test fun bufferKeepsFirstCopyAndPrunesByAge() = runBlocking {
        dao.insertBuffered(listOf(buffered("a", "1", fetchedAt = 100)))
        dao.insertBuffered(listOf(buffered("a", "1", fetchedAt = 900), buffered("a", "2", fetchedAt = 900)))
        dao.pruneBuffer(fetchedBefore = 500)
        assertEquals("2", dao.freshBuffered("a", seenBefore = 0)?.photoId)
        dao.deleteBuffered("a", "2")
        assertNull(dao.freshBuffered("a", seenBefore = 0))
    }

    @Test fun seenCountsAndTrimming() = runBlocking {
        (1..10).forEach { dao.markShown("p$it", shownAt = it * 1_000L) }
        dao.markShown("p1", shownAt = 20_000)
        assertEquals(2, dao.getSeen("p1")?.timesShown)
        assertEquals(2, dao.countSeenSince(listOf("p1", "p2", "p10"), seenSince = 10_000))
        dao.trimSeen(keep = 3)
        assertEquals(setOf("p1", "p9", "p10"), (1..10).mapNotNull { dao.getSeen("p$it")?.photoId }.toSet())
    }

    @Test fun feedStateRoundTrips() = runBlocking {
        val feed = PhotoFeedEntity("pixabay:search:fog", "3,1,2", 1, 3, 2, 4, 99, 7)
        dao.saveFeed(feed)
        assertEquals(feed, dao.getFeed("pixabay:search:fog"))
    }

    @Test fun historyFallbackUsesSeenTimesAndSkipsRecent() = runBlocking {
        val history = database.wallpaperHistoryDao()
        history.insert(WallpaperHistoryEntity("h1", "u1", "A", "a", shownAt = 1_000))
        history.insert(WallpaperHistoryEntity("h2", "u2", "A", "a", shownAt = 2_000))
        dao.markShown("h1", shownAt = 9_000)
        assertEquals(listOf("h2"), dao.stalestHistory(shownBefore = 5_000, limit = 5).map { it.imageId })
    }

    @Test fun version7UpgradeKeepsHistoryAndSeedsSeenPhotos() {
        val name = "migration-test.db"
        context.deleteDatabase(name)
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `wallpaper_history` (`imageId` TEXT NOT NULL, `url` TEXT NOT NULL, " +
                    "`photographer` TEXT NOT NULL, `photographerUsername` TEXT NOT NULL, `unsplashUrl` TEXT, " +
                    "`artistProfileUrl` TEXT, `profileImageUrl` TEXT, `shownAt` INTEGER NOT NULL, " +
                    "`isFavorite` INTEGER NOT NULL, `timesShown` INTEGER NOT NULL, PRIMARY KEY(`imageId`))"
            )
            db.execSQL("CREATE TABLE cache_metadata (cacheKey TEXT NOT NULL PRIMARY KEY, cachedAt INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE photo_cache (id TEXT NOT NULL PRIMARY KEY, cacheKey TEXT NOT NULL)")
            db.execSQL("CREATE TABLE shown_photos (id TEXT NOT NULL PRIMARY KEY, cacheKey TEXT NOT NULL)")
            db.execSQL(
                "INSERT INTO wallpaper_history VALUES ('fav', 'u', 'A', 'a', 'https://unsplash.com/photos/fav', " +
                    "NULL, NULL, 1234, 1, 3)"
            )
            db.version = 7
        }

        val upgraded = Room.databaseBuilder(context, HavenDatabase::class.java, name)
            .addMigrations(HavenDatabase.MIGRATION_7_8)
            .build()
        try {
            runBlocking {
                val favorite = upgraded.wallpaperHistoryDao().getFavorites().single()
                assertEquals("fav", favorite.imageId)
                assertEquals("https://unsplash.com/photos/fav", favorite.unsplashUrl)
                val seen = upgraded.photoRotationDao().getSeen("fav")
                assertEquals(1234L, seen?.lastShownAt)
                assertEquals(3, seen?.timesShown)
            }
        } finally {
            upgraded.close()
            context.deleteDatabase(name)
        }
    }
}
