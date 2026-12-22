package com.github.iscle.haven.data.local.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.github.iscle.haven.data.local.database.dao.PhotoRotationDao
import com.github.iscle.haven.data.local.database.dao.WallpaperHistoryDao
import com.github.iscle.haven.data.local.database.entity.BufferedPhotoEntity
import com.github.iscle.haven.data.local.database.entity.PhotoFeedEntity
import com.github.iscle.haven.data.local.database.entity.SeenPhotoEntity
import com.github.iscle.haven.data.local.database.entity.WallpaperHistoryEntity

@Database(
    entities = [
        WallpaperHistoryEntity::class,
        PhotoFeedEntity::class,
        BufferedPhotoEntity::class,
        SeenPhotoEntity::class
    ],
    version = 8,
    exportSchema = false
)
abstract class HavenDatabase : RoomDatabase() {
    abstract fun wallpaperHistoryDao(): WallpaperHistoryDao
    abstract fun photoRotationDao(): PhotoRotationDao

    companion object {
        /**
         * Replaces the single-page photo cache with rotation state. History and
         * favorites are kept, and seed the seen list so they are not repeated.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS shown_photos")
                db.execSQL("DROP TABLE IF EXISTS photo_cache")
                db.execSQL("DROP TABLE IF EXISTS cache_metadata")
                CREATE_STATEMENTS.forEach(db::execSQL)
                db.execSQL(
                    "INSERT OR REPLACE INTO seen_photos (photoId, lastShownAt, timesShown) " +
                        "SELECT imageId, shownAt, timesShown FROM wallpaper_history"
                )
            }
        }

        /** Must match what Room generates for the version 8 entities. */
        internal val CREATE_STATEMENTS = listOf(
            "CREATE TABLE IF NOT EXISTS `photo_feeds` (`feedKey` TEXT NOT NULL, `pageOrder` TEXT NOT NULL, `cursor` INTEGER NOT NULL, `totalPages` INTEGER NOT NULL, `cycle` INTEGER NOT NULL, `freshInCycle` INTEGER NOT NULL, `exhaustedUntil` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`feedKey`))",
            "CREATE TABLE IF NOT EXISTS `photo_buffer` (`feedKey` TEXT NOT NULL, `photoId` TEXT NOT NULL, `url` TEXT NOT NULL, `photographer` TEXT NOT NULL, `photographerUsername` TEXT NOT NULL, `pageUrl` TEXT, `artistProfileUrl` TEXT, `profileImageUrl` TEXT, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`feedKey`, `photoId`))",
            "CREATE INDEX IF NOT EXISTS `index_photo_buffer_feedKey` ON `photo_buffer` (`feedKey`)",
            "CREATE TABLE IF NOT EXISTS `seen_photos` (`photoId` TEXT NOT NULL, `lastShownAt` INTEGER NOT NULL, `timesShown` INTEGER NOT NULL, PRIMARY KEY(`photoId`))",
            "CREATE INDEX IF NOT EXISTS `index_seen_photos_lastShownAt` ON `seen_photos` (`lastShownAt`)"
        )
    }
}
