package eu.kanade.tachiyomi.data.track

import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.comics.HttpStatusException
import eu.kanade.tachiyomi.data.comics.TOO_MANY_REQUESTS
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.util.system.executeOnIO
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.tryToSetForeground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit

/**
 * Finds every BatCave comic that was read on the site of an [IssueTrackService] and sends what was read
 * of it. These sites take a limited number of requests, so the first time this can go on for hours.
 */
class IssueSyncJob(
    private val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    private val service by lazy {
        Injekt.get<TrackManager>().getService(inputData.getInt(KEY_SERVICE, 0)) as? IssueTrackService
    }
    private var step = IssueSyncStep(0, 0, "")

    override suspend fun doWork(): Result {
        val service = service
        if (service?.isLogged != true) return Result.success()
        val db = Injekt.get<DatabaseHelper>()
        val sourceManager = Injekt.get<SourceManager>()
        val notFound = context.getSharedPreferences(notFoundName(service.id), Context.MODE_PRIVATE)
        val outcome = context.getSharedPreferences(outcomeName(service.id), Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        var missing = 0
        var failed = 0
        outcome.edit { putBoolean(KEY_STARTED, true) }

        val comics =
            db.getMangas().executeOnIO().filter { manga ->
                service.accept(sourceManager.getOrStub(manga.source)) && db.getChapters(manga).executeOnIO().any { it.read }
            }

        fun isMissing(key: String) = now - notFound.getLong(key, 0) < TimeUnit.DAYS.toMillis(7)
        // Going through what was already sent is quick and needs no notification
        val isNotified =
            !outcome.getBoolean(KEY_FINISHED, false) ||
                comics.any { manga ->
                    !isMissing(manga.id.toString()) && db.getTracks(manga).executeOnIO().none { it.sync_id == service.id }
                }

        comics.forEachIndexed { index, manga ->
            show(IssueSyncStep(index, comics.size, manga.title), isNotified)
            val key = manga.id.toString()
            try {
                val chapters = db.getChapters(manga).executeOnIO()
                var track = db.getTracks(manga).executeOnIO().find { it.sync_id == service.id }
                if (track == null) {
                    if (isMissing(key)) {
                        missing++
                        return@forEachIndexed
                    }
                    track = service.match(manga)
                    if (track == null) {
                        notFound.edit { putLong(key, now) }
                        missing++
                        return@forEachIndexed
                    }
                    track.manga_id = manga.id!!
                }
                service.sendLocal(track, chapters)
                db.insertTrack(service.refresh(track)).executeOnIO()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e)
                when ((e as? HttpStatusException)?.code) {
                    TOO_MANY_REQUESTS -> return Result.retry()
                    // Every other comic would get the same answer
                    401, 403 -> {
                        outcome.edit(commit = true) { putBoolean(KEY_REFUSED, true) }
                        return Result.failure()
                    }
                }
                failed++
            }
        }
        outcome.edit(commit = true) {
            putBoolean(KEY_REFUSED, false)
            putBoolean(KEY_FINISHED, true)
            putInt(KEY_MISSING, missing)
            putInt(KEY_FAILED, failed)
        }
        return Result.success()
    }

    private suspend fun show(
        step: IssueSyncStep,
        isNotified: Boolean,
    ) {
        this.step = step
        setProgress(workDataOf(KEY_DONE to step.done, KEY_TOTAL to step.total, KEY_TITLE to step.title))
        if (isNotified) tryToSetForeground()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val texts = context.localeContext
        val name = service?.let { texts.getString(it.nameRes()) }.orEmpty()
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val notification =
            context
                .notificationBuilder(Notifications.CHANNEL_BACKUP_RESTORE_PROGRESS) {
                    setContentTitle(texts.getString(R.string.issue_sync_title, name))
                    if (step.total > 0) {
                        setContentText(
                            texts.getString(R.string.issue_sync_step, step.done + 1, step.total, step.title),
                        )
                    }
                    setSmallIcon(R.drawable.ic_tachij2k_notification)
                    intent?.let { setContentIntent(PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE)) }
                    setProgress(step.total, step.done, step.total == 0)
                    setOngoing(true)
                    setOnlyAlertOnce(true)
                }.build()
        val id = Notifications.ID_ISSUE_SYNC_PROGRESS - (service?.id ?: 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    companion object {
        private const val KEY_SERVICE = "service"
        private const val KEY_DONE = "done"
        private const val KEY_TOTAL = "total"
        private const val KEY_TITLE = "title"
        private const val KEY_STARTED = "started"
        private const val KEY_REFUSED = "refused"
        private const val KEY_FINISHED = "finished"
        private const val KEY_MISSING = "missing"
        private const val KEY_FAILED = "failed"

        private fun tag(id: Int) = "IssueSync:$id"

        private fun laterTag(id: Int) = "${tag(id)}:later"

        private fun notFoundName(id: Int) = "issue_sync_not_found_$id"

        /** How the last run went */
        private fun outcomeName(id: Int) = "issue_sync_outcome_$id"

        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Now and every day from now on */
        fun start(
            context: Context,
            id: Int,
        ) {
            context.getSharedPreferences(notFoundName(id), Context.MODE_PRIVATE).edit { clear() }
            context.getSharedPreferences(outcomeName(id), Context.MODE_PRIVATE).edit { clear() }
            val request =
                PeriodicWorkRequestBuilder<IssueSyncJob>(1, TimeUnit.DAYS)
                    .setInputData(workDataOf(KEY_SERVICE to id))
                    .setConstraints(online)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.MINUTES)
                    .build()
            WorkManager
                .getInstance(context)
                .enqueueUniquePeriodicWork(tag(id), ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, request)
        }

        /** Once, when the site takes requests again */
        fun sendLater(
            context: Context,
            id: Int,
        ) {
            val request =
                OneTimeWorkRequestBuilder<IssueSyncJob>()
                    .setInputData(workDataOf(KEY_SERVICE to id))
                    .setConstraints(online)
                    .setInitialDelay(1, TimeUnit.HOURS)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.MINUTES)
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(laterTag(id), ExistingWorkPolicy.KEEP, request)
        }

        /** Once, when there is nothing to show yet: runs of older versions didn't keep how they went */
        fun checkIfUnknown(
            context: Context,
            id: Int,
        ) {
            if (context.getSharedPreferences(outcomeName(id), Context.MODE_PRIVATE).all.isNotEmpty()) return
            val request =
                OneTimeWorkRequestBuilder<IssueSyncJob>()
                    .setInputData(workDataOf(KEY_SERVICE to id))
                    .setConstraints(online)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.MINUTES)
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(laterTag(id), ExistingWorkPolicy.KEEP, request)
        }

        fun stop(
            context: Context,
            id: Int,
        ) {
            WorkManager.getInstance(context).cancelUniqueWork(tag(id))
            WorkManager.getInstance(context).cancelUniqueWork(laterTag(id))
        }

        /** How far it is, or null when nothing is sent to this site */
        fun getStatus(
            context: Context,
            id: Int,
        ): Flow<IssueSyncStatus?> {
            val manager = WorkManager.getInstance(context)
            val outcome = context.getSharedPreferences(outcomeName(id), Context.MODE_PRIVATE)
            return combine(
                manager.getWorkInfosForUniqueWorkFlow(tag(id)),
                manager.getWorkInfosForUniqueWorkFlow(laterTag(id)),
            ) { daily, later ->
                val works = (daily + later).filter { !it.state.isFinished }
                val running = works.find { it.state == WorkInfo.State.RUNNING }
                when {
                    works.isEmpty() -> null
                    running != null ->
                        IssueSyncStatus.Sending(
                            IssueSyncStep(
                                running.progress.getInt(KEY_DONE, 0),
                                running.progress.getInt(KEY_TOTAL, 0),
                                running.progress.getString(KEY_TITLE).orEmpty(),
                            ),
                        )
                    outcome.getBoolean(KEY_REFUSED, false) -> IssueSyncStatus.Refused
                    // It was stopped halfway, or the site had enough requests
                    works.any { it.runAttemptCount > 0 } || !outcome.getBoolean(KEY_FINISHED, false) ->
                        IssueSyncStatus.Waiting
                    else -> IssueSyncStatus.Finished(outcome.getInt(KEY_MISSING, 0), outcome.getInt(KEY_FAILED, 0))
                }
            }.distinctUntilChanged()
        }
    }
}

/** The comic it is at: [done] of [total] comics came before it */
data class IssueSyncStep(
    val done: Int,
    val total: Int,
    val title: String,
)

sealed interface IssueSyncStatus {
    data class Sending(
        val step: IssueSyncStep,
    ) : IssueSyncStatus

    data object Waiting : IssueSyncStatus

    data object Refused : IssueSyncStatus

    data class Finished(
        /** Comics the site doesn't have */
        val missing: Int,
        val failed: Int,
    ) : IssueSyncStatus
}
