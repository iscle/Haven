package com.github.iscle.haven.data.rotation

import com.github.iscle.haven.data.local.database.dao.PhotoRotationDao
import com.github.iscle.haven.data.local.database.entity.BufferedPhotoEntity
import com.github.iscle.haven.data.local.database.entity.PhotoFeedEntity
import com.github.iscle.haven.domain.model.BackgroundImage
import com.github.iscle.haven.domain.model.PhotoProvider
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** One page of a feed, already filtered to photos Haven can use. */
data class FeedPage(
    val photos: List<BackgroundImage>,
    /** Pages the provider can serve for this feed. */
    val totalPages: Int
)

/** A provider answering one query or collection. */
class PhotoFeed(
    val key: String,
    val provider: PhotoProvider,
    val fetch: suspend (page: Int) -> Result<FeedPage>
)

class NoNewPhotosException(feedKey: String) :
    IllegalStateException("Nothing new to show from $feedKey")

class ProviderResting(provider: PhotoProvider) :
    IllegalStateException("${provider.displayName} is resting to stay within its rate limit")

/**
 * Picks wallpapers so they rarely repeat, while spending as few API calls as
 * possible:
 *
 * - **Pages without replacement.** Each feed walks its result pages in a
 *   shuffled order, fetching every page once per cycle. Page 1 comes first
 *   only in the very first cycle, because it reports how many pages exist.
 * - **One call buys a page.** Fetched photos wait in a buffer and are shown
 *   one per rotation, so a 30-photo page costs one request per 30 wallpapers.
 * - **Long memory.** Every displayed photo is remembered for
 *   [REPEAT_WINDOW_MS], across feeds and providers, so overlapping searches and
 *   later cycles skip what was already on screen.
 * - **Exhaustion pauses.** A full cycle with nothing new marks the feed
 *   exhausted for [EXHAUSTED_PAUSE_MS] instead of re-reading it every rotation.
 * - **Repeats come last and stalest.** Only when no feed can give something
 *   new does the caller ask again with repeats allowed, and then the photo
 *   shown longest ago is chosen.
 */
@Singleton
class PhotoRotation internal constructor(
    private val dao: PhotoRotationDao,
    private val throttle: ProviderThrottle,
    private val clock: () -> Long,
    private val random: Random
) {
    @Inject constructor(dao: PhotoRotationDao, throttle: ProviderThrottle) :
        this(dao, throttle, System::currentTimeMillis, Random.Default)

    suspend fun next(feed: PhotoFeed, allowRepeats: Boolean): Result<BackgroundImage> {
        val now = clock()
        dao.pruneBuffer(now - BUFFER_TTL_MS)

        if (allowRepeats) {
            return dao.stalestBuffered(feed.key, now - MIN_REPEAT_GAP_MS)
                ?.let { Result.success(consume(it, now)) }
                ?: Result.failure(NoNewPhotosException(feed.key))
        }

        val freshSince = now - REPEAT_WINDOW_MS
        var lastError: Throwable? = null
        for (attempt in 0 until MAX_FETCHES_PER_PICK) {
            dao.freshBuffered(feed.key, freshSince)?.let { return Result.success(consume(it, now)) }

            val state = dao.getFeed(feed.key) ?: PhotoFeedEntity(feed.key)
            if (state.exhaustedUntil > now) break
            if (!throttle.tryAcquire(feed.provider)) {
                lastError = throttle.coolingError(feed.provider) ?: ProviderResting(feed.provider)
                break
            }

            val (page, planned) = planNextPage(state)
            val result = feed.fetch(page)
            val fetched = result.getOrElse { error ->
                Timber.w(error, "Rotation: ${feed.key} page $page failed")
                throttle.onFailure(feed.provider, error)
                lastError = error
                break
            }
            throttle.onSuccess(feed.provider)
            recordPage(planned, page, fetched, freshSince, now)
            Timber.d("Rotation: ${feed.key} page $page gave ${fetched.photos.size} photos")
        }

        dao.freshBuffered(feed.key, freshSince)?.let { return Result.success(consume(it, now)) }
        return Result.failure(lastError ?: NoNewPhotosException(feed.key))
    }

    /** Of [images], one not shown for [minGap], preferring the stalest few. */
    suspend fun pickLeastRecent(
        images: List<BackgroundImage>,
        minGapMs: Long
    ): BackgroundImage? {
        if (images.isEmpty()) return null
        val now = clock()
        val ranked = images
            .map { it to (dao.lastShownAt(it.id) ?: 0L) }
            .filter { (_, shownAt) -> now - shownAt >= minGapMs }
            .sortedBy { (_, shownAt) -> shownAt }
        // A little randomness among the stalest keeps small sets from cycling in lockstep.
        val pick = ranked.take(STALEST_POOL).randomOrNull(random)?.first ?: return null
        markShown(pick.id, now)
        return pick
    }

    /** A wallpaper from history, for when no source can give anything. */
    suspend fun fallbackFromHistory(skipIds: (String) -> Boolean): BackgroundImage? {
        val now = clock()
        val candidates = dao.stalestHistory(now - HISTORY_FALLBACK_GAP_MS, STALEST_POOL * 4)
            .filterNot { skipIds(it.imageId) }
            .take(STALEST_POOL)
        val pick = candidates.randomOrNull(random) ?: return null
        markShown(pick.imageId, now)
        return BackgroundImage(
            id = pick.imageId,
            url = pick.url,
            photographer = pick.photographer,
            photographerUsername = pick.photographerUsername,
            pageUrl = pick.unsplashUrl,
            artistProfileUrl = pick.artistProfileUrl,
            profileImageUrl = pick.profileImageUrl
        )
    }

    suspend fun markShown(photoId: String, now: Long = clock()) {
        dao.markShown(photoId, now)
        if (random.nextInt(TRIM_EVERY) == 0) dao.trimSeen(MAX_SEEN)
    }

    private suspend fun consume(photo: BufferedPhotoEntity, now: Long): BackgroundImage {
        dao.deleteBuffered(photo.feedKey, photo.photoId)
        markShown(photo.photoId, now)
        return BackgroundImage(
            id = photo.photoId,
            url = photo.url,
            photographer = photo.photographer,
            photographerUsername = photo.photographerUsername,
            pageUrl = photo.pageUrl,
            artistProfileUrl = photo.artistProfileUrl,
            profileImageUrl = photo.profileImageUrl
        )
    }

    /** The page to fetch next, and the feed state with it marked as taken. */
    internal fun planNextPage(state: PhotoFeedEntity): Pair<Int, PhotoFeedEntity> {
        val order = state.pageOrder.toPages()
        if (state.cursor < order.size) {
            return order[state.cursor] to state.copy(cursor = state.cursor + 1)
        }
        // A new cycle. Until the size is known, page 1 is the only page there is.
        val pages = if (state.totalPages <= 0) {
            listOf(1)
        } else {
            (1..state.totalPages.coerceAtMost(MAX_PAGES)).shuffled(random)
        }
        return pages.first() to state.copy(
            pageOrder = pages.joinToString(","),
            cursor = 1,
            cycle = state.cycle + 1,
            freshInCycle = 0
        )
    }

    private suspend fun recordPage(
        planned: PhotoFeedEntity,
        page: Int,
        fetched: FeedPage,
        freshSince: Long,
        now: Long
    ) {
        val ids = fetched.photos.map { it.id }.distinct()
        val fresh = if (ids.isEmpty()) 0 else ids.size - dao.countSeenSince(ids, freshSince)
        var state = planned.copy(freshInCycle = planned.freshInCycle + fresh, updatedAt = now)

        // Learn (or correct) the page count, keeping the pages already visited this cycle.
        val known = fetched.totalPages.coerceIn(1, MAX_PAGES)
        if (known != state.totalPages) {
            val visited = state.pageOrder.toPages().take(state.cursor).filter { it <= known }
            val remaining = ((1..known) - visited.toSet()).shuffled(random)
            state = state.copy(
                totalPages = known,
                pageOrder = (visited + remaining).joinToString(","),
                cursor = visited.size
            )
        }

        val cycleDone = state.cursor >= state.pageOrder.toPages().size
        if (cycleDone && state.freshInCycle == 0) {
            Timber.i("Rotation: ${state.feedKey} has nothing new; pausing it")
            state = state.copy(exhaustedUntil = now + EXHAUSTED_PAUSE_MS)
        }

        dao.insertBuffered(
            fetched.photos.distinctBy { it.id }.map { image ->
                BufferedPhotoEntity(
                    feedKey = state.feedKey,
                    photoId = image.id,
                    url = image.url,
                    photographer = image.photographer,
                    photographerUsername = image.photographerUsername,
                    pageUrl = image.pageUrl,
                    artistProfileUrl = image.artistProfileUrl,
                    profileImageUrl = image.profileImageUrl,
                    fetchedAt = now
                )
            }
        )
        dao.saveFeed(state)
    }

    private fun String.toPages(): List<Int> =
        split(',').mapNotNull { it.trim().toIntOrNull() }

    companion object {
        private const val HOUR_MS = 60 * 60 * 1000L
        private const val DAY_MS = 24 * HOUR_MS

        /** A photo shown within this window counts as seen. */
        const val REPEAT_WINDOW_MS = 30 * DAY_MS

        /** Buffered photos are dropped after this; Pixabay image links expire after a day. */
        const val BUFFER_TTL_MS = 20 * HOUR_MS

        /** A feed with nothing new is not fetched again for this long. */
        const val EXHAUSTED_PAUSE_MS = 6 * HOUR_MS

        /** Repeats from a feed's buffer must be at least this old. */
        const val MIN_REPEAT_GAP_MS = 6 * HOUR_MS

        /** History fallbacks must not have been on screen within this window. */
        const val HISTORY_FALLBACK_GAP_MS = HOUR_MS

        /** Requests one rotation may spend on a single feed. */
        const val MAX_FETCHES_PER_PICK = 2

        /** Pages a feed walks per cycle. */
        const val MAX_PAGES = 100

        private const val STALEST_POOL = 5
        private const val MAX_SEEN = 50_000
        private const val TRIM_EVERY = 100
    }
}
