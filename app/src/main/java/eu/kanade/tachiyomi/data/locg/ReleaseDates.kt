package eu.kanade.tachiyomi.data.locg

import eu.kanade.tachiyomi.data.comics.CatalogueSeries
import eu.kanade.tachiyomi.data.comics.HttpStatusException
import eu.kanade.tachiyomi.data.comics.TOO_MANY_REQUESTS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import timber.log.Timber
import java.io.IOException

/** Where release dates come from */
interface ReleaseDates {
    suspend fun findSeries(title: String): CatalogueSeries?

    /** Day the issue went on sale, or null when that isn't certain */
    suspend fun releaseDate(
        series: CatalogueSeries,
        number: String,
    ): String?

    /** The collected edition called [title]; without a [volume] it has to be the only one */
    suspend fun findEdition(
        title: String,
        volume: String?,
    ): Edition? = null
}

/** The source can't answer now, but may later */
class UnansweredException : IOException("There is no answer yet")

/** Asks [source] until it has had enough or fails, and leaves it alone from then on. */
class CarefulDates(
    private val source: ReleaseDates,
    pausedUntil: Long = 0,
) : ReleaseDates {
    /** When it can be asked again */
    var pausedUntil = pausedUntil
        private set

    /** It doesn't accept the token */
    var isRefused = false
        private set

    /** What went wrong, other than having had enough requests */
    var problem: String? = null
        private set

    override suspend fun findSeries(title: String) = ask { source.findSeries(title) }

    override suspend fun releaseDate(
        series: CatalogueSeries,
        number: String,
    ) = ask { source.releaseDate(series, number) }

    override suspend fun findEdition(
        title: String,
        volume: String?,
    ) = ask { source.findEdition(title, volume) }

    private suspend fun <T> ask(question: suspend () -> T?): T? {
        if (isRefused) return null
        if (System.currentTimeMillis() < pausedUntil) throw UnansweredException()
        return try {
            try {
                question()
            } catch (e: HttpStatusException) {
                val wait = e.retryAfter
                if (e.code != TOO_MANY_REQUESTS || wait == null || wait > SHORT_WAIT_S) throw e
                delay((wait + 1) * 1000)
                question()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e)
            if (e is HttpStatusException && e.code == UNAUTHORIZED) {
                isRefused = true
                return null
            }
            val isFull = e is HttpStatusException && e.code == TOO_MANY_REQUESTS
            if (!isFull) problem = e.message ?: e.javaClass.simpleName
            val wait = (e as? HttpStatusException)?.retryAfter ?: if (isFull) FULL_WAIT_S else FAILED_WAIT_S
            pausedUntil = System.currentTimeMillis() + (wait.coerceIn(MIN_WAIT_S, MAX_WAIT_S) + EXTRA_WAIT_S) * 1000
            throw UnansweredException()
        }
    }

    private companion object {
        const val UNAUTHORIZED = 401

        /** Metron counts by the minute: worth waiting for */
        const val SHORT_WAIT_S = 70L
        const val MIN_WAIT_S = 60L
        const val FAILED_WAIT_S = 15 * 60L
        const val FULL_WAIT_S = 3600L
        const val MAX_WAIT_S = 4 * 3600L
        const val EXTRA_WAIT_S = 30L
    }
}

class Edition(
    val publisher: String,
    val releaseDate: String,
    val isHardcover: Boolean,
)
