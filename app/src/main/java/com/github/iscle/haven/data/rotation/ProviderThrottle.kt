package com.github.iscle.haven.data.rotation

import com.github.iscle.haven.data.remote.PhotoHttpException
import com.github.iscle.haven.domain.model.PhotoProvider
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps Haven well inside each provider's rate limit: a token bucket per
 * provider, plus an exponential cool-down after errors so a failing or
 * rate-limited service is left alone instead of retried every rotation.
 */
@Singleton
class ProviderThrottle internal constructor(
    private val clock: () -> Long
) {
    @Inject constructor() : this(System::currentTimeMillis)

    /** Requests per hour Haven allows itself, and how many may come in a burst. */
    internal data class Budget(val perHour: Int, val burst: Int)

    private class State(var tokens: Double, var refilledAt: Long) {
        var coolUntil: Long = 0
        var failures: Int = 0
        var lastError: Throwable? = null
    }

    private val states = mutableMapOf<PhotoProvider, State>()

    @Synchronized
    fun tryAcquire(provider: PhotoProvider, reserve: Double = 0.0): Boolean {
        val state = refill(provider)
        if (clock() < state.coolUntil) return false
        val budget = budget(provider)
        // A reserve keeps optional calls (download tracking) from starving photo fetches.
        if (state.tokens - 1 < reserve * budget.burst) return false
        state.tokens -= 1
        return true
    }

    @Synchronized
    fun onSuccess(provider: PhotoProvider) {
        val state = refill(provider)
        state.failures = 0
        state.coolUntil = 0
        state.lastError = null
    }

    @Synchronized
    fun onFailure(provider: PhotoProvider, error: Throwable) {
        val state = refill(provider)
        state.failures += 1
        state.lastError = error
        val (base, max) = when {
            error is PhotoHttpException && error.statusCode in setOf(401, 403) && !error.isRateLimit ->
                HOUR to 6 * HOUR // Bad or revoked key: retrying soon cannot help.
            error is PhotoHttpException && (error.isRateLimit || error.statusCode == 429) ->
                15 * MINUTE to 6 * HOUR
            error is PhotoHttpException && error.statusCode >= 500 -> 2 * MINUTE to HOUR
            error is IOException -> 30 * SECOND to 15 * MINUTE
            else -> 5 * MINUTE to HOUR
        }
        val delay = (base shl (state.failures - 1).coerceAtMost(10)).coerceAtMost(max)
        state.coolUntil = clock() + delay
    }

    /** Why a provider is resting, if it is. */
    @Synchronized
    fun coolingError(provider: PhotoProvider): Throwable? {
        val state = refill(provider)
        return if (clock() < state.coolUntil) state.lastError else null
    }

    private fun refill(provider: PhotoProvider): State {
        val budget = budget(provider)
        val now = clock()
        val state = states.getOrPut(provider) { State(budget.burst.toDouble(), now) }
        val earned = (now - state.refilledAt).coerceAtLeast(0) * budget.perHour / HOUR.toDouble()
        state.tokens = (state.tokens + earned).coerceAtMost(budget.burst.toDouble())
        state.refilledAt = now
        return state
    }

    internal fun budget(provider: PhotoProvider): Budget = when (provider) {
        // Unsplash demo keys allow 50 requests an hour; leave room for download tracking.
        PhotoProvider.UNSPLASH -> Budget(perHour = 30, burst = 6)
        // Pixabay allows 100 a minute; Haven never needs more than a page a minute.
        PhotoProvider.PIXABAY -> Budget(perHour = 60, burst = 10)
        PhotoProvider.PICSUM -> Budget(perHour = 60, burst = 10)
    }

    private companion object {
        const val SECOND = 1_000L
        const val MINUTE = 60 * SECOND
        const val HOUR = 60 * MINUTE
    }
}
