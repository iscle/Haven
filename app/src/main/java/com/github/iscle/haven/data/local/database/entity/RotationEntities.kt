package com.github.iscle.haven.data.local.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Where one feed (a provider answering one query or collection) is in its
 * walk through the result pages. Pages are visited in a shuffled order
 * without replacement; a cycle ends when every page has been fetched once.
 */
@Entity(tableName = "photo_feeds")
data class PhotoFeedEntity(
    @PrimaryKey val feedKey: String,
    /** The cycle's shuffled page numbers, comma separated. */
    val pageOrder: String = "",
    /** How many entries of [pageOrder] have been fetched. */
    val cursor: Int = 0,
    /** Pages the provider reports, or 0 while unknown. */
    val totalPages: Int = 0,
    val cycle: Int = 0,
    /** Photos fetched this cycle that had not been shown recently. */
    val freshInCycle: Int = 0,
    /** A cycle with nothing new pauses fetching for this feed until then. */
    val exhaustedUntil: Long = 0,
    val updatedAt: Long = 0
)

/** Photos fetched for a feed and not shown yet. */
@Entity(
    tableName = "photo_buffer",
    primaryKeys = ["feedKey", "photoId"],
    indices = [Index(value = ["feedKey"])]
)
data class BufferedPhotoEntity(
    val feedKey: String,
    val photoId: String,
    val url: String,
    val photographer: String,
    val photographerUsername: String,
    val pageUrl: String? = null,
    val artistProfileUrl: String? = null,
    val profileImageUrl: String? = null,
    val fetchedAt: Long
)

/** Every photo Haven has displayed, kept far longer than the visible history. */
@Entity(
    tableName = "seen_photos",
    indices = [Index(value = ["lastShownAt"])]
)
data class SeenPhotoEntity(
    @PrimaryKey val photoId: String,
    val lastShownAt: Long,
    val timesShown: Int = 1
)
