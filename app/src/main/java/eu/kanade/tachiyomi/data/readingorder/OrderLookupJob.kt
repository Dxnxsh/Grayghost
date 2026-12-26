package eu.kanade.tachiyomi.data.readingorder

import android.content.Context
import android.content.SharedPreferences
import android.text.format.DateFormat
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import timber.log.Timber
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Finds the comics that are read soon in the reading order the user opened last. Nobody has to wait for it:
 * what the user opens before that is looked up right away. It asks one thing at a time, as [RequestPace]
 * allows, and never tries again by itself after BatCave wanted a check.
 */
class OrderLookupJob(
    private val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    private val library = OrderLibrary(context, isAsked = false)
    private val state = context.getSharedPreferences(STATE_NAME, Context.MODE_PRIVATE)

    /** Series this run was busy with, by list */
    private val tried = HashMap<String, MutableSet<String>>()

    override suspend fun doWork(): Result =
        try {
            findAll()
        } finally {
            searching.value = null
        }

    private suspend fun findAll(): Result {
        setWaiting(context, 0)
        setProblem(context, null)
        var failures = 0
        while (true) {
            val (order, left) = findWork() ?: break
            val series = left.first()
            val done = tried.getOrPut(order.id) { HashSet() }
            searching.value = OrderSearch(order.id, series.title)
            library.rate = if (isWhole(context, order.id)) RequestPace.Rate.WHOLE else RequestPace.Rate.BACKGROUND
            try {
                library.lookUp(series)
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Can't look up ${series.name}")
                val failure = OrderFailure.of(context, e, library.pace)
                if (failure.until != null) {
                    continueAt(failure.until)
                    return Result.success()
                }
                if (failure.problem == null) {
                    // Only that one is affected, so the others go on
                    done += series.key
                    continue
                }
                if (failure.problem != OrderProblem.CONNECTION) {
                    setProblem(context, failure.problem)
                    return Result.success()
                }
                if (++failures >= MAX_FAILURES) {
                    if (runAttemptCount < MAX_RETRIES) return Result.retry()
                    setProblem(context, OrderProblem.CONNECTION)
                    return Result.success()
                }
            }
            done += series.key
        }
        return Result.success()
    }

    /** The list the user opened last with the series to look up for it, and then those that are wanted as a whole */
    private suspend fun findWork(): Pair<ReadingOrder, List<OrderSeries>>? {
        val whole = getWhole(state)
        (listOfNotNull(state.getString(KEY_WANTED, null)) + whole).distinct().forEach { id ->
            val order = library.store.get(id)
            val done = tried[id].orEmpty()
            val left = order?.let { library.load(it).toLookUp(isWhole = id in whole) }.orEmpty().filter { it.key !in done }
            if (order != null && left.isNotEmpty()) return order to left
            if (id in whole) setWhole(context, id, false)
        }
        return null
    }

    private fun continueAt(time: Long) {
        setWaiting(context, time)
        WorkManager
            .getInstance(context)
            .enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, request(time - System.currentTimeMillis()))
    }

    companion object {
        private const val TAG = "OrderLookup"
        private const val STATE_NAME = "reading_order_state"
        private const val KEY_WANTED = "wanted"
        private const val KEY_PROBLEM = "problem"
        private const val KEY_WHOLE = "whole"
        private const val KEY_UNTIL = "until"
        private const val MAX_FAILURES = 3
        private const val MAX_RETRIES = 4

        private val problemChanges = MutableStateFlow(0)
        private val searching = MutableStateFlow<OrderSearch?>(null)

        /** What is being looked up right now */
        val search: StateFlow<OrderSearch?> = searching

        /** What keeps the comics from being found, or null when nothing does (anymore) */
        fun setProblem(
            context: Context,
            problem: OrderProblem?,
        ) {
            context.getSharedPreferences(STATE_NAME, Context.MODE_PRIVATE).edit { putString(KEY_PROBLEM, problem?.name) }
            problemChanges.update { it + 1 }
        }

        /** BatCave isn't asked anything until the user opened it */
        fun isCheckNeeded(context: Context): Boolean =
            context.getSharedPreferences(STATE_NAME, Context.MODE_PRIVATE).getString(KEY_PROBLEM, null) == OrderProblem.CHECK.name

        private fun setWaiting(
            context: Context,
            until: Long,
        ) {
            context.getSharedPreferences(STATE_NAME, Context.MODE_PRIVATE).edit { putLong(KEY_UNTIL, until) }
            problemChanges.update { it + 1 }
        }

        /** When it goes on, after BatCave was asked enough for now. Null when it isn't waiting for that. */
        fun waitingUntil(context: Context): Long? =
            context
                .getSharedPreferences(STATE_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_UNTIL, 0)
                .takeIf { it > System.currentTimeMillis() }

        private fun getWhole(state: SharedPreferences): Set<String> = state.getStringSet(KEY_WHOLE, null).orEmpty().toSet()

        /** Whether all of the list with [orderId] is being looked up, and not only what is read soon */
        fun isWhole(
            context: Context,
            orderId: String,
        ): Boolean = orderId in getWhole(context.getSharedPreferences(STATE_NAME, Context.MODE_PRIVATE))

        /** It stays that way until everything was looked for, also when that takes several hours */
        fun setWhole(
            context: Context,
            orderId: String,
            isWhole: Boolean,
        ) {
            val state = context.getSharedPreferences(STATE_NAME, Context.MODE_PRIVATE)
            synchronized(this) {
                val current = getWhole(state)
                state.edit { putStringSet(KEY_WHOLE, if (isWhole) current + orderId else current - orderId) }
            }
            problemChanges.update { it + 1 }
        }

        private fun request(waitMs: Long) =
            OneTimeWorkRequestBuilder<OrderLookupJob>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
                .setInitialDelay(waitMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .build()

        /**
         * Looks up what is read soon in the list with [orderId].
         *
         * @param isAsked the user wants it now. Otherwise nothing happens while BatCave wants a check.
         */
        fun start(
            context: Context,
            orderId: String,
            isAsked: Boolean = false,
        ) {
            val state = context.getSharedPreferences(STATE_NAME, Context.MODE_PRIVATE)
            state.edit { putString(KEY_WANTED, orderId) }
            if (!isAsked && isCheckNeeded(context)) return
            val policy =
                when {
                    !isAsked -> ExistingWorkPolicy.KEEP
                    // It sees by itself what is wanted now. Stopping it would waste what it just asked for.
                    searching.value != null -> ExistingWorkPolicy.APPEND_OR_REPLACE
                    else -> ExistingWorkPolicy.REPLACE
                }
            WorkManager.getInstance(context).enqueueUniqueWork(TAG, policy, request(0))
        }

        /** What keeps the comics from being found, while nothing is going on about it */
        fun getProblem(context: Context): Flow<OrderProblem?> {
            val state = context.getSharedPreferences(STATE_NAME, Context.MODE_PRIVATE)
            return WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(TAG).combine(problemChanges) { infos, _ ->
                val name = state.getString(KEY_PROBLEM, null)
                OrderProblem.entries.find { it.name == name }?.takeIf { infos.all { info -> info.state.isFinished } }
            }
        }
    }
}

/** The [series] that is being looked up for a list */
data class OrderSearch(
    val orderId: String,
    val series: String,
)

enum class OrderProblem(
    val text: Int,
) {
    CHECK(R.string.order_check_needed),
    CONNECTION(R.string.order_connection_problem),
    NO_EXTENSION(R.string.order_no_extension),
}

/**
 * Why a comic could not be looked up. When BatCave was asked too much it can go on at [until]. There is no
 * [problem] when it was another source, as that keeps nothing else from being found.
 */
class OrderFailure private constructor(
    val problem: OrderProblem?,
    val until: Long? = null,
    private val source: String = "",
) {
    /** The page of the list tells about it */
    fun save(context: Context) {
        if (until == null && problem != null) OrderLookupJob.setProblem(context, problem)
    }

    fun getText(context: Context): String =
        if (problem == null) {
            context.getString(R.string.order_source_problem, source)
        } else if (until != null) {
            context.getString(R.string.order_waiting_until, DateFormat.getTimeFormat(context).format(Date(until)))
        } else {
            context.getString(problem.text)
        }

    companion object {
        private val TOO_MANY = listOf(429, 503)

        fun of(
            context: Context,
            error: Throwable,
            pace: RequestPace,
        ): OrderFailure {
            val causes = generateSequence(error) { it.cause }.take(5).toList()
            val messages = causes.map { it.message.orEmpty() }
            val check = context.getString(R.string.failed_to_bypass_cloudflare)
            return when {
                error is OtherSourceException -> OrderFailure(null, source = error.source)
                error is NoBatCaveException -> OrderFailure(OrderProblem.NO_EXTENSION)
                error is EnoughRequestsException -> OrderFailure(OrderProblem.CONNECTION, error.until)
                messages.any { message -> TOO_MANY.any { "HTTP error $it" in message } } ->
                    OrderFailure(OrderProblem.CONNECTION, pace.pause())
                messages.any { check in it || "HTTP error 403" in it || it.contains("cloudflare", ignoreCase = true) } ->
                    OrderFailure(OrderProblem.CHECK)
                else -> OrderFailure(OrderProblem.CONNECTION)
            }
        }
    }
}
