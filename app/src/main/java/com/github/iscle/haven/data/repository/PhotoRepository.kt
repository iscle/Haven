package com.github.iscle.haven.data.repository

import com.github.iscle.haven.data.local.HistoryDataSource
import com.github.iscle.haven.data.local.PreferencesDataSource
import com.github.iscle.haven.data.remote.MissingApiKeyException
import com.github.iscle.haven.data.remote.PicsumApiService
import com.github.iscle.haven.data.remote.PixabayApiService
import com.github.iscle.haven.data.remote.UnsplashApiService
import com.github.iscle.haven.data.remote.model.PicsumPhoto
import com.github.iscle.haven.data.remote.model.PixabayHit
import com.github.iscle.haven.data.remote.model.UnsplashPhoto
import com.github.iscle.haven.data.rotation.FeedPage
import com.github.iscle.haven.data.rotation.PhotoFeed
import com.github.iscle.haven.data.rotation.PhotoRotation
import com.github.iscle.haven.data.rotation.ProviderThrottle
import com.github.iscle.haven.domain.model.BackgroundImage
import com.github.iscle.haven.domain.model.PICSUM_ID_PREFIX
import com.github.iscle.haven.domain.model.PIXABAY_ID_PREFIX
import com.github.iscle.haven.domain.model.PhotoProvider
import com.github.iscle.haven.domain.model.PhotoProviderSettings
import com.github.iscle.haven.domain.model.PhotoSource
import com.github.iscle.haven.domain.model.PhotoSourceType
import com.github.iscle.haven.domain.model.WallpaperHistory
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import com.github.iscle.haven.domain.repository.PhotoRepository as PhotoRepositoryInterface

@Singleton
class PhotoRepositoryImpl @Inject constructor(
    private val unsplashApi: UnsplashApiService,
    private val pixabayApi: PixabayApiService,
    private val picsumApi: PicsumApiService,
    private val rotation: PhotoRotation,
    private val throttle: ProviderThrottle,
    private val preferences: PreferencesDataSource,
    private val historyDataSource: HistoryDataSource
) : PhotoRepositoryInterface {

    /** Photos already reported to Unsplash this session. */
    private val trackedDownloads: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val collectionPages = ConcurrentHashMap<String, Int>()

    override suspend fun getPhotoForSource(
        source: PhotoSource,
        allowRepeats: Boolean
    ): Result<BackgroundImage> {
        val settings = preferences.photoProviders.first()
        return when (source.type) {
            PhotoSourceType.UNSPLASH_QUERY -> searchAcrossProviders(source.value, settings, allowRepeats)

            PhotoSourceType.UNSPLASH_COLLECTION -> {
                if (!settings.isUsable(PhotoProvider.UNSPLASH)) {
                    Result.failure(
                        if (PhotoProvider.UNSPLASH in settings.enabled) {
                            MissingApiKeyException("Unsplash")
                        } else {
                            IllegalStateException("Turn on Unsplash to use collections")
                        }
                    )
                } else {
                    rotation.next(collectionFeed(source.value, settings.unsplashApiKey), allowRepeats)
                        .onSuccess { trackUnsplashUse(it, settings) }
                }
            }

            PhotoSourceType.FAVORITES -> {
                val favorite = rotation.pickLeastRecent(
                    historyDataSource.getFavorites(),
                    minGapMs = if (allowRepeats) 0 else PERSONAL_REPEAT_GAP_MS
                )
                favorite?.let { Result.success(it) }
                    ?: Result.failure(IllegalStateException("No favorites to show yet"))
            }

            PhotoSourceType.DEVICE -> {
                val photo = BackgroundImage(
                    id = source.id,
                    url = source.value,
                    photographer = source.label,
                    photographerUsername = ""
                )
                rotation.pickLeastRecent(
                    listOf(photo),
                    minGapMs = if (allowRepeats) 0 else PERSONAL_REPEAT_GAP_MS
                )?.let { Result.success(it) }
                    ?: Result.failure(IllegalStateException("${source.label} was shown recently"))
            }
        }
    }

    override suspend fun isPicsumEnabled(): Boolean =
        preferences.photoProviders.first().isUsable(PhotoProvider.PICSUM)

    override suspend fun getPicsumPhoto(allowRepeats: Boolean): Result<BackgroundImage> =
        rotation.next(picsumFeed(), allowRepeats)

    override suspend fun getFallbackPhoto(): Result<BackgroundImage> {
        // Pixabay's image links expire within a day, so old ones would not load.
        val photo = rotation.fallbackFromHistory { id -> id.startsWith(PIXABAY_ID_PREFIX) }
        return photo?.let { Result.success(it) }
            ?: Result.failure(IllegalStateException("No wallpapers available yet"))
    }

    override suspend fun getCollectionInfo(collectionId: String): Result<Pair<String, Int>> {
        val key = preferences.photoProviders.first().unsplashApiKey
        return unsplashApi.getCollection(key, collectionId).map { it.title to it.totalPhotos }
    }

    /** Searchable providers in random order; the first with something new wins. */
    private suspend fun searchAcrossProviders(
        query: String,
        settings: PhotoProviderSettings,
        allowRepeats: Boolean
    ): Result<BackgroundImage> {
        val providers = PhotoProvider.entries
            .filter { it.supportsSearch && settings.isUsable(it) }
            .shuffled()
        if (providers.isEmpty()) {
            val missingKey = PhotoProvider.entries.firstOrNull {
                it.supportsSearch && it in settings.enabled && !settings.isUsable(it)
            }
            return Result.failure(
                missingKey?.let { MissingApiKeyException(it.displayName) }
                    ?: IllegalStateException("Turn on Unsplash or Pixabay to search for \"$query\"")
            )
        }

        var lastFailure: Throwable? = null
        for (provider in providers) {
            val feed = when (provider) {
                PhotoProvider.UNSPLASH -> unsplashSearchFeed(query, settings.unsplashApiKey)
                PhotoProvider.PIXABAY -> pixabaySearchFeed(query, settings.pixabayApiKey)
                PhotoProvider.PICSUM -> continue
            }
            val result = rotation.next(feed, allowRepeats)
            result.onSuccess { image ->
                if (provider == PhotoProvider.UNSPLASH) trackUnsplashUse(image, settings)
                return result
            }
            lastFailure = result.exceptionOrNull()
        }
        return Result.failure(lastFailure ?: IllegalStateException("Nothing to show for \"$query\""))
    }

    private fun unsplashSearchFeed(query: String, apiKey: String) = PhotoFeed(
        key = feedKey(PhotoProvider.UNSPLASH, "search", query),
        provider = PhotoProvider.UNSPLASH
    ) { page ->
        unsplashApi.searchPhotos(apiKey, query, page, UnsplashApiService.PAGE_SIZE).map { response ->
            FeedPage(response.results.landscape().map(::fromUnsplash), response.totalPages)
        }
    }

    private fun collectionFeed(collectionId: String, apiKey: String) = PhotoFeed(
        key = feedKey(PhotoProvider.UNSPLASH, "collection", collectionId),
        provider = PhotoProvider.UNSPLASH
    ) { page ->
        // Collection pages carry no total, so the collection's size gives it, once per session.
        val totalPages = collectionPages[collectionId]
            ?: unsplashApi.getCollection(apiKey, collectionId)
                .map { pagesFor(it.totalPhotos, UnsplashApiService.PAGE_SIZE) }
                .getOrElse { error -> return@PhotoFeed Result.failure(error) }
                .also { collectionPages[collectionId] = it }
        unsplashApi.getCollectionPhotos(apiKey, collectionId, page, UnsplashApiService.PAGE_SIZE)
            .map { photos -> FeedPage(photos.landscape().map(::fromUnsplash), totalPages) }
    }

    private fun pixabaySearchFeed(query: String, apiKey: String) = PhotoFeed(
        key = feedKey(PhotoProvider.PIXABAY, "search", query),
        provider = PhotoProvider.PIXABAY
    ) { page ->
        pixabayApi.searchPhotos(apiKey, query, page, PixabayApiService.PAGE_SIZE).map { response ->
            val reachable = response.totalHits.coerceAtMost(PixabayApiService.MAX_HITS)
            FeedPage(
                response.hits.filter { it.imageWidth > it.imageHeight }.map(::fromPixabay),
                pagesFor(reachable, PixabayApiService.PAGE_SIZE)
            )
        }
    }

    private fun picsumFeed() = PhotoFeed(
        key = feedKey(PhotoProvider.PICSUM, "random", ""),
        provider = PhotoProvider.PICSUM
    ) { page ->
        picsumApi.listPhotos(page, PicsumApiService.PAGE_SIZE).map { photos ->
            // Picsum reports no total: a short page is the last one.
            val totalPages = when {
                photos.isEmpty() -> (page - 1).coerceAtLeast(1)
                photos.size < PicsumApiService.PAGE_SIZE -> page
                else -> maxOf(PicsumApiService.ASSUMED_PAGES, page + 1)
            }
            FeedPage(photos.filter { it.width > it.height }.map(::fromPicsum), totalPages)
        }
    }

    /**
     * Unsplash asks apps to report the photos they display. This spends API
     * budget, so it only happens while there is room to spare.
     */
    private suspend fun trackUnsplashUse(image: BackgroundImage, settings: PhotoProviderSettings) {
        if (PhotoProvider.of(image) != PhotoProvider.UNSPLASH) return
        if (!trackedDownloads.add(image.id)) return
        if (!throttle.tryAcquire(PhotoProvider.UNSPLASH, reserve = TRACKING_RESERVE)) return
        unsplashApi.trackDownload(settings.unsplashApiKey, image.id)
            .onFailure { Timber.w(it, "Could not report Unsplash photo ${image.id}") }
    }

    override suspend fun addToHistory(image: BackgroundImage) {
        historyDataSource.addToHistory(image)
    }

    override fun getHistory(): Flow<List<WallpaperHistory>> = historyDataSource.getHistory()

    override suspend fun toggleFavorite(imageId: String): Boolean =
        historyDataSource.toggleFavorite(imageId)

    override suspend fun isFavorite(imageId: String): Boolean =
        historyDataSource.isFavorite(imageId)

    override suspend fun getFavorites(): List<BackgroundImage> = historyDataSource.getFavorites()

    private fun List<UnsplashPhoto>.landscape() = filter { it.width > it.height }

    private fun fromUnsplash(photo: UnsplashPhoto) = BackgroundImage(
        id = photo.id,
        url = photo.urls.full,
        photographer = photo.user.name,
        photographerUsername = photo.user.username,
        pageUrl = photo.links.html.withUnsplashReferral(),
        artistProfileUrl = photo.user.links.html.withUnsplashReferral(),
        profileImageUrl = photo.user.profileImage?.large
    )

    private fun fromPixabay(hit: PixabayHit) = BackgroundImage(
        id = "$PIXABAY_ID_PREFIX${hit.id}",
        url = hit.largeImageURL,
        photographer = hit.user,
        photographerUsername = hit.user,
        pageUrl = hit.pageURL,
        artistProfileUrl = "https://pixabay.com/users/${hit.user}-${hit.user_id}/",
        profileImageUrl = hit.userImageURL?.takeIf { it.isNotBlank() }
    )

    private fun fromPicsum(photo: PicsumPhoto) = BackgroundImage(
        id = "$PICSUM_ID_PREFIX${photo.id}",
        url = PicsumApiService.imageUrl(photo),
        photographer = photo.author,
        photographerUsername = "",
        pageUrl = photo.url
    )

    /** Unsplash's attribution guidelines ask for these on links back to the site. */
    private fun String.withUnsplashReferral(): String =
        this + (if ('?' in this) "&" else "?") + "utm_source=haven&utm_medium=referral"

    companion object {
        /** Favorites and device photos are few; they may return after this long. */
        private const val PERSONAL_REPEAT_GAP_MS = 6 * 60 * 60 * 1000L

        /** Fraction of Unsplash's burst kept for wallpaper fetches over tracking. */
        private const val TRACKING_RESERVE = 0.5

        fun feedKey(provider: PhotoProvider, kind: String, value: String): String =
            "${provider.name.lowercase()}:$kind:${value.trim().lowercase()}"

        private fun pagesFor(items: Int, pageSize: Int): Int =
            ceil(items / pageSize.toDouble()).toInt().coerceAtLeast(1)
    }
}
