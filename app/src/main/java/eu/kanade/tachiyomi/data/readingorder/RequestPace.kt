package eu.kanade.tachiyomi.data.readingorder

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import kotlin.random.Random

/** BatCave was asked enough for now. It may be asked again at [until]. */
class EnoughRequestsException(
    val until: Long,
) : IOException("Enough requests for now")

/**
 * Every request the reading orders make to BatCave goes through here, whatever list it is for, so that
 * large lists neither burden the site nor look like a robot to it.
 */
class RequestPace(
    context: Context,
) {
    private val state = context.getSharedPreferences("reading_order_pace", Context.MODE_PRIVATE)

    /**
     * Waits for the turn of the next request. What the user waits for goes before what goes on in the
     * background.
     *
     * @param kind what is asked, for the log
     * @param isAsked whether the user is waiting for it, so that it only has to keep some distance to the
     * last one. This may change while it waits.
     */
    suspend fun await(
        kind: String,
        isAsked: () -> Boolean,
    ) {
        val backgroundGap = Random.nextLong(GAP_MS, 2 * GAP_MS)
        while (true) {
            val wait =
                turn.withLock {
                    val now = System.currentTimeMillis()
                    val times = read().filter { it in now - HOUR_MS..now }
                    val paused = state.getLong(KEY_PAUSED, 0)
                    val until = if (isAsked()) paused else maxOf(freeAt(times, now), paused)
                    if (until > now) throw EnoughRequestsException(until)
                    val gap = if (isAsked()) ASKED_GAP_MS else backgroundGap
                    val left = (times.maxOrNull() ?: 0) + gap - now
                    if (left <= 0) {
                        Log.i("ReadingOrders", "BatCave request: $kind" + if (isAsked()) " (asked)" else "")
                        state.edit { putString(KEY_TIMES, (times + now).joinToString(",")) }
                    }
                    left
                }
            if (wait <= 0) return
            delay(wait.coerceAtMost(STEP_MS))
        }
    }

    /** Leaves BatCave alone for an hour, after it said that it had too many requests */
    fun pause(): Long = (System.currentTimeMillis() + HOUR_MS).also { until -> state.edit { putLong(KEY_PAUSED, until) } }

    private fun read(): List<Long> =
        state
            .getString(KEY_TIMES, "")
            .orEmpty()
            .split(",")
            .mapNotNull { it.toLongOrNull() }

    companion object {
        private const val KEY_TIMES = "times"
        private const val KEY_PAUSED = "paused_until"
        private const val ASKED_GAP_MS = 1000L

        /** At least this long between two requests, and up to twice as long */
        private const val GAP_MS = 4000L
        private const val STEP_MS = 200L
        const val HOUR_MS = 60 * 60 * 1000L
        const val MAX_PER_HOUR = 60
        private val turn = Mutex()

        /** When there may be another request after those at [times]; [now] or earlier means right away */
        fun freeAt(
            times: List<Long>,
            now: Long,
        ): Long {
            val recent = times.filter { it > now - HOUR_MS }.sorted()
            return if (recent.size < MAX_PER_HOUR) now else recent[recent.size - MAX_PER_HOUR] + HOUR_MS
        }
    }
}
