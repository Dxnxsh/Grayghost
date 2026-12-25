package eu.kanade.tachiyomi.data.locg

import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notificationManager
import eu.kanade.tachiyomi.util.system.tryToSetForeground
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.flow.Flow
import java.util.concurrent.TimeUnit

/**
 * Looks up the release dates the export for League of Comic Geeks still needs. The answers are kept,
 * which is where [LocgPlan] finds them. When a service has had enough requests, this continues later.
 */
class LocgLookupJob(
    private val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    private val texts = context.localeContext
    private val store = LocgStore(context)

    override suspend fun doWork(): Result {
        store.continuesAt = 0
        store.problem = ""
        val plan = LocgPlan(context)
        // What was exported before needs no date any more, unless the user wants it again
        val isWithExported = inputData.getBoolean(KEY_EXPORTED, false)
        val exported = if (isWithExported) emptySet() else store.exported
        val before = plan.load().filter { it.key !in exported }
        val waiting = before.filter { it.isWaiting }.mapTo(HashSet()) { it.key }
        if (waiting.isEmpty()) return Result.success()

        tryToSetForeground()
        try {
            val metron = plan.metron(isKeptOnly = false)?.let { CarefulDates(it) }
            val gcd = CarefulDates(plan.gcd(isKeptOnly = false), store.gcdPausedUntil)
            val sources = listOfNotNull(metron, gcd)
            var count = 0
            withIOContext {
                LocgExporter(sources, store.onLocg, plan.dates).export(plan.getReadComics(), waiting) {
                    setProgress(workDataOf(KEY_COUNT to ++count))
                }
            }
            store.gcdPausedUntil = gcd.pausedUntil
            if (metron?.isRefused == true) store.isMetronRefused = true

            val after = plan.load().filter { it.key !in exported }
            val left = after.count { it.isWaiting }
            val ready = after.count { it.row != null }
            if (left > 0) continueLater(sources, isStuck = left == waiting.size, isWithExported)
            when {
                left == 0 -> {
                    notify(texts.getString(R.string.locg_checked_info, ready, after.count { it.reason != null }))
                }
                store.problem.isNotEmpty() -> notify(texts.getString(R.string.locg_stopped_info, store.problem))
                ready > before.count { it.row != null } -> {
                    notify(texts.getString(R.string.locg_ready_info, ready, left), isAlertedOnce = true)
                }
            }
            return Result.success()
        } finally {
            context.notificationManager.cancel(Notifications.ID_LOCG_PROGRESS)
        }
    }

    private fun continueLater(
        sources: List<CarefulDates>,
        isStuck: Boolean,
        isWithExported: Boolean,
    ) {
        val now = System.currentTimeMillis()
        val next = sources.map { it.pausedUntil }.filter { it > now }.minOrNull() ?: return
        val problem = sources.firstNotNullOfOrNull { it.problem }
        val failures = if (isStuck && problem != null) inputData.getInt(KEY_FAILURES, 0) + 1 else 0
        if (failures >= MAX_FAILURES) {
            store.problem = problem.orEmpty()
            return
        }
        store.continuesAt = next
        WorkManager
            .getInstance(context)
            .enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, request(next - now, failures, isWithExported))
    }

    private fun notify(
        text: String,
        isAlertedOnce: Boolean = false,
    ) {
        if (isPreviewOpen) return
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        val notification =
            context
                .notificationBuilder(Notifications.CHANNEL_BACKUP_RESTORE_COMPLETE) {
                    setContentTitle(texts.getString(R.string.locg_export))
                    setContentText(text)
                    setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    setSmallIcon(R.drawable.ic_tachij2k_notification)
                    setContentIntent(PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE))
                    setAutoCancel(true)
                    setOnlyAlertOnce(isAlertedOnce)
                }.build()
        context.notificationManager.notify(Notifications.ID_LOCG_COMPLETE, notification)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification =
            context
                .notificationBuilder(Notifications.CHANNEL_BACKUP_RESTORE_PROGRESS) {
                    setContentTitle(texts.getString(R.string.locg_looking_up))
                    setSmallIcon(R.drawable.ic_tachij2k_notification)
                    setProgress(0, 0, true)
                    setOngoing(true)
                }.build()
        val id = Notifications.ID_LOCG_PROGRESS
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    companion object {
        private const val TAG = "LocgLookup"
        private const val KEY_COUNT = "count"
        private const val KEY_FAILURES = "failures"
        private const val KEY_EXPORTED = "exported"

        /** Runs in a row that got nowhere because of an error */
        private const val MAX_FAILURES = 5

        /** The preview shows what was found, so no notification is needed */
        @Volatile
        var isPreviewOpen = false

        private fun request(
            waitMs: Long,
            failures: Int,
            isWithExported: Boolean,
        ) = OneTimeWorkRequestBuilder<LocgLookupJob>()
            .setInputData(workDataOf(KEY_FAILURES to failures, KEY_EXPORTED to isWithExported))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(waitMs, TimeUnit.MILLISECONDS)
            .build()

        /**
         * @param isRestart doesn't wait for the time it would continue by itself
         * @param isWithExported also looks up what was exported before
         */
        fun start(
            context: Context,
            isRestart: Boolean = false,
            isWithExported: Boolean = false,
        ) {
            val policy = if (isRestart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniqueWork(TAG, policy, request(0, 0, isWithExported))
        }

        /** What it looked up is kept. */
        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(TAG)
            LocgStore(context).continuesAt = 0
        }

        fun getInfo(context: Context): Flow<List<WorkInfo>> = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(TAG)
    }
}
