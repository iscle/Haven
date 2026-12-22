package com.github.iscle.haven.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.github.iscle.haven.data.local.database.entity.BufferedPhotoEntity
import com.github.iscle.haven.data.local.database.entity.PhotoFeedEntity
import com.github.iscle.haven.data.local.database.entity.SeenPhotoEntity
import com.github.iscle.haven.data.local.database.entity.WallpaperHistoryEntity

@Dao
interface PhotoRotationDao {
    @Query("SELECT * FROM photo_feeds WHERE feedKey = :feedKey")
    suspend fun getFeed(feedKey: String): PhotoFeedEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveFeed(feed: PhotoFeedEntity)

    /** Keeps the first copy of a photo already waiting in the buffer. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBuffered(photos: List<BufferedPhotoEntity>)

    @Query("DELETE FROM photo_buffer WHERE fetchedAt < :fetchedBefore")
    suspend fun pruneBuffer(fetchedBefore: Long)

    @Query("DELETE FROM photo_buffer WHERE feedKey = :feedKey AND photoId = :photoId")
    suspend fun deleteBuffered(feedKey: String, photoId: String)

    /** A buffered photo that has not been on screen since [seenBefore], at random. */
    @Query(
        """
        SELECT b.* FROM photo_buffer b
        LEFT JOIN seen_photos s ON s.photoId = b.photoId
        WHERE b.feedKey = :feedKey AND (s.photoId IS NULL OR s.lastShownAt < :seenBefore)
        ORDER BY RANDOM() LIMIT 1
        """
    )
    suspend fun freshBuffered(feedKey: String, seenBefore: Long): BufferedPhotoEntity?

    /** The buffered photo shown longest ago, if that was before [seenBefore]. */
    @Query(
        """
        SELECT b.* FROM photo_buffer b
        LEFT JOIN seen_photos s ON s.photoId = b.photoId
        WHERE b.feedKey = :feedKey AND (s.photoId IS NULL OR s.lastShownAt < :seenBefore)
        ORDER BY COALESCE(s.lastShownAt, 0) ASC LIMIT 1
        """
    )
    suspend fun stalestBuffered(feedKey: String, seenBefore: Long): BufferedPhotoEntity?

    @Query("SELECT COUNT(*) FROM seen_photos WHERE photoId IN (:photoIds) AND lastShownAt >= :seenSince")
    suspend fun countSeenSince(photoIds: List<String>, seenSince: Long): Int

    @Query("SELECT * FROM seen_photos WHERE photoId = :photoId")
    suspend fun getSeen(photoId: String): SeenPhotoEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSeen(seen: SeenPhotoEntity)

    @Transaction
    suspend fun markShown(photoId: String, shownAt: Long) {
        val previous = getSeen(photoId)
        saveSeen(SeenPhotoEntity(photoId, shownAt, (previous?.timesShown ?: 0) + 1))
    }

    @Query("SELECT lastShownAt FROM seen_photos WHERE photoId = :photoId")
    suspend fun lastShownAt(photoId: String): Long?

    @Query(
        """
        DELETE FROM seen_photos WHERE photoId IN (
            SELECT photoId FROM seen_photos ORDER BY lastShownAt DESC LIMIT -1 OFFSET :keep
        )
        """
    )
    suspend fun trimSeen(keep: Int)

    /**
     * Wallpapers from history to fall back on when no feed can give a new one:
     * the stalest few, never one shown after [shownBefore].
     */
    @Query(
        """
        SELECT h.* FROM wallpaper_history h
        LEFT JOIN seen_photos s ON s.photoId = h.imageId
        WHERE COALESCE(s.lastShownAt, h.shownAt) < :shownBefore
        ORDER BY COALESCE(s.lastShownAt, h.shownAt) ASC LIMIT :limit
        """
    )
    suspend fun stalestHistory(shownBefore: Long, limit: Int): List<WallpaperHistoryEntity>
}
