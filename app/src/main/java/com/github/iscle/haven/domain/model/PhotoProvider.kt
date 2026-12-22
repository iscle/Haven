package com.github.iscle.haven.domain.model

/** An online service Haven can draw wallpapers from. */
enum class PhotoProvider(
    val displayName: String,
    /** Whether the service needs the user's own API key. */
    val needsApiKey: Boolean,
    /** Whether search sources ("fog", "nordic") can be answered by it. */
    val supportsSearch: Boolean,
    val keyUrl: String? = null
) {
    UNSPLASH(
        displayName = "Unsplash",
        needsApiKey = true,
        supportsSearch = true,
        keyUrl = "https://unsplash.com/oauth/applications"
    ),
    PIXABAY(
        displayName = "Pixabay",
        needsApiKey = true,
        supportsSearch = true,
        keyUrl = "https://pixabay.com/api/docs/"
    ),

    /** Random photos only; it cannot search, so it ignores search sources. */
    PICSUM(
        displayName = "Picsum",
        needsApiKey = false,
        supportsSearch = false
    );

    companion object {
        /** Which service an image came from, read from its id prefix. */
        fun of(image: BackgroundImage): PhotoProvider? = when {
            image.id.startsWith(PIXABAY_ID_PREFIX) -> PIXABAY
            image.id.startsWith(PICSUM_ID_PREFIX) -> PICSUM
            image.id.startsWith("device-") -> null
            // Unsplash ids stay unprefixed so existing history and favorites keep matching.
            else -> UNSPLASH
        }
    }
}

const val PIXABAY_ID_PREFIX = "pixabay-"
const val PICSUM_ID_PREFIX = "picsum-"

/** The key Haven ships for Pixabay, used until the user enters their own. */
const val DEFAULT_PIXABAY_API_KEY = "59330558-60248536797cbfe27261c8c5e"

/** Which providers are switched on, and the keys entered for them. */
data class PhotoProviderSettings(
    val enabled: Set<PhotoProvider> = setOf(PhotoProvider.PIXABAY),
    val unsplashApiKey: String = "",
    val pixabayApiKey: String = DEFAULT_PIXABAY_API_KEY
) {
    fun apiKey(provider: PhotoProvider): String = when (provider) {
        PhotoProvider.UNSPLASH -> unsplashApiKey
        PhotoProvider.PIXABAY -> pixabayApiKey
        PhotoProvider.PICSUM -> ""
    }

    /** Switched on and, where a key is needed, has one. */
    fun isUsable(provider: PhotoProvider): Boolean =
        provider in enabled && (!provider.needsApiKey || apiKey(provider).isNotBlank())
}

/** The service an image came from, as shown in credits ("View on Pixabay"). */
val BackgroundImage.providerName: String?
    get() = PhotoProvider.of(this)?.displayName
