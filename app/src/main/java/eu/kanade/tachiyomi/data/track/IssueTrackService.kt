package eu.kanade.tachiyomi.data.track

import android.content.Context
import androidx.core.content.edit
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.comics.CatalogueSeries
import eu.kanade.tachiyomi.data.comics.ComicTitles
import eu.kanade.tachiyomi.data.comics.HttpStatusException
import eu.kanade.tachiyomi.data.comics.TOO_MANY_REQUESTS
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.batcave.BatCaveApi
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.executeOnIO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps an account on a comics site up to date with the BatCave issues read here. It only sends; what
 * was read elsewhere comes from BatCave.
 */
abstract class IssueTrackService(
    private val context: Context,
    id: Int,
    /** Where it keeps which of the site's issues were sent */
    sentName: String,
) : TrackService(id),
    EnhancedTrackService,
    ChapterSyncTrackService {
    /** Issues of each series, and when they were looked up */
    private val known = ConcurrentHashMap<Long, Pair<Long, SeriesIssues>>()
    private val sending = Mutex()

    /** By the site's issue: true once all of it was sent, false when only a part was */
    protected val sent by lazy { context.getSharedPreferences(sentName, Context.MODE_PRIVATE) }

    /** The only series on the site that a BatCave comic called [title] can be, or null */
    protected abstract suspend fun findSeries(title: String): CatalogueSeries?

    protected abstract fun seriesUrl(series: CatalogueSeries): String

    protected abstract suspend fun loadIssues(seriesId: Long): SeriesIssues

    /** Sends [reads] of one series, and notes each in [sent] */
    protected abstract suspend fun sendReads(
        seriesId: Long,
        reads: List<IssueRead>,
    )

    /** Signs in with an API token made on the site; throws when it isn't accepted. Returns the account's name. */
    abstract suspend fun signIn(token: String): String

    companion object {
        const val UNREAD = 1
        const val READING = 2
        const val COMPLETED = 3
        private const val KNOWN_FOR_MS = 12 * 60 * 60 * 1000L
    }

    override fun getStatusList() = listOf(UNREAD, READING, COMPLETED)

    override fun isCompletedStatus(index: Int): Boolean = getStatusList()[index] == COMPLETED

    override fun getStatus(status: Int): String =
        when (status) {
            UNREAD -> context.getString(R.string.unread)
            READING -> context.getString(R.string.reading)
            COMPLETED -> context.getString(R.string.completed)
            else -> ""
        }

    override fun getGlobalStatus(status: Int): String =
        if (status == UNREAD) context.getString(R.string.plan_to_read) else getStatus(status)

    override fun completedStatus(): Int = COMPLETED

    override fun readingStatus() = READING

    override fun planningStatus() = UNREAD

    override fun getScoreList(): List<String> = emptyList()

    override fun displayScore(track: Track): String = ""

    override fun accept(source: Source): Boolean =
        (source as? HttpSource)?.baseUrl?.toHttpUrlOrNull()?.host == BatCaveApi.BASE_URL.toHttpUrl().host

    override fun getAcceptedSources(): List<String> = emptyList()

    override fun isTrackFrom(
        track: Track,
        manga: Manga,
        source: Source?,
    ): Boolean = source?.let(::accept) == true

    /** The series is looked up again for the new entry */
    override fun migrateTrack(
        track: Track,
        manga: Manga,
        newSource: Source,
    ): Track? = null

    override suspend fun add(track: Track): Track = bind(track)

    override suspend fun bind(track: Track): Track = track

    override suspend fun update(
        track: Track,
        setToRead: Boolean,
    ): Track {
        if (setToRead) {
            val chapters = db.getChapters(track.manga_id).executeOnIO()
            // The reader saves the chapter that was just finished later on
            val finished = chapters.filter { !it.read && it.chapter_number == track.last_chapter_read }
            try {
                send(track, chapters.filter { it.read } + finished, finished.mapNotNull { it.id }.toSet())
                setProgress(track)
            } catch (e: HttpStatusException) {
                if (e.code != TOO_MANY_REQUESTS) throw e
                IssueSyncJob.sendLater(context, id)
            }
        }
        return track
    }

    override suspend fun search(query: String): List<TrackSearch> = throw UnsupportedOperationException()

    override suspend fun refresh(track: Track): Track {
        setProgress(track)
        return track
    }

    override suspend fun match(manga: Manga): TrackSearch? {
        val series = findSeries(manga.originalTitle) ?: return null
        return TrackSearch.create(id).apply {
            title = series.title
            tracking_url = seriesUrl(series)
            media_id = series.id
            total_chapters = getIssues(series.id).count
            status = UNREAD
        }
    }

    /** Nothing: BatCave is the one that knows what was read elsewhere */
    override fun applyRemote(
        track: Track,
        chapters: List<Chapter>,
    ): List<Chapter> = emptyList()

    override suspend fun sendLocal(
        track: Track,
        chapters: List<Chapter>,
    ) = send(track, chapters.filter { it.read })

    override suspend fun sendPage(chapter: Chapter) = Unit

    private suspend fun getIssues(seriesId: Long): SeriesIssues {
        val now = System.currentTimeMillis()
        known[seriesId]?.let { (time, issues) -> if (now - time < KNOWN_FOR_MS) return issues }
        return loadIssues(seriesId).also { known[seriesId] = now to it }
    }

    /**
     * Sends the issues among [chapters] that weren't yet, each with the day it was last read here if
     * known. The ones in [justFinished] were read today.
     */
    private suspend fun send(
        track: Track,
        chapters: List<Chapter>,
        justFinished: Set<Long> = emptySet(),
    ) = sending.withLock {
        val issues = getIssues(track.media_id)
        val unsent =
            chapters
                .mapNotNull { chapter ->
                    val issue = ComicTitles.issue(chapter.name)?.let(issues.idByNumber::get)
                    if (issue == null || sent.getBoolean(issue.toString(), false)) null else chapter to issue
                }.distinctBy { (_, issue) -> issue }
        if (unsent.isEmpty()) return@withLock

        val readAt = db.getHistoryByMangaId(track.manga_id).executeOnIO().associate { it.chapter_id to it.last_read }
        val reads =
            unsent.map { (chapter, issue) ->
                val time = if (chapter.id in justFinished) System.currentTimeMillis() else readAt[chapter.id] ?: 0
                IssueRead(issue, time.takeIf { it > 0 })
            }
        sendReads(track.media_id, reads)
    }

    private suspend fun setProgress(track: Track) {
        track.total_chapters = getIssues(track.media_id).count
        track.last_chapter_read = getLastChapterRead(track)
        val chapters = db.getChapters(track.manga_id).executeOnIO()
        track.status =
            when {
                chapters.none { it.read } -> UNREAD
                chapters.all { it.read } -> COMPLETED
                else -> READING
            }
    }

    protected fun saveToken(
        account: String,
        token: String,
    ) {
        saveCredentials(account, token)
        IssueSyncJob.start(context, id)
    }

    override suspend fun login(
        username: String,
        password: String,
    ) = throw UnsupportedOperationException()

    /** Signing in needs a token: see [signIn] */
    override fun loginNoop() = Unit

    override fun logout() {
        super.logout()
        IssueSyncJob.stop(context, id)
        known.clear()
        // Another account hasn't got any of it
        sent.edit { clear() }
    }
}

class SeriesIssues(
    val count: Int,
    /** Only numbers that a single issue has */
    val idByNumber: Map<String, Long>,
)

class IssueRead(
    val issueId: Long,
    /** When it was read, or null when that isn't known */
    val time: Long?,
)
