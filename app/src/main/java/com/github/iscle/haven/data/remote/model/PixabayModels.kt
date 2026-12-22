package com.github.iscle.haven.data.remote.model

import kotlinx.serialization.Serializable

@Serializable
data class PixabaySearchResponse(
    val total: Int = 0,
    /** Hits the API will page through; capped at 500 by Pixabay. */
    val totalHits: Int = 0,
    val hits: List<PixabayHit> = emptyList()
)

@Serializable
data class PixabayHit(
    val id: Long,
    val pageURL: String,
    /** Up to 1280 px wide; a temporary link that expires after about a day. */
    val largeImageURL: String,
    val webformatURL: String? = null,
    val imageWidth: Int,
    val imageHeight: Int,
    val user: String,
    val user_id: Long,
    val userImageURL: String? = null
)

/** An item of Picsum's /v2/list. Picsum serves Unsplash photos without a key. */
@Serializable
data class PicsumPhoto(
    val id: String,
    val author: String,
    val width: Int,
    val height: Int,
    /** The photo's Unsplash page. */
    val url: String
)
