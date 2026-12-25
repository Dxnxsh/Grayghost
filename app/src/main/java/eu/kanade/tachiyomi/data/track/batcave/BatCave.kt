package eu.kanade.tachiyomi.data.track.batcave

import android.content.Context
import android.graphics.Color
import androidx.annotation.StringRes
import androidx.core.content.edit
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.ChapterSyncTrackService
import eu.kanade.tachiyomi.data.track.EnhancedTrackService
import eu.kanade.tachiyomi.data.track.TrackService
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.executeOnIO
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap

class BatCave(
    private val context: Context,
    id: Int,
) : TrackService(id),
    EnhancedTrackService,
    ChapterSyncTrackService {
    private val api by lazy { BatCaveApi(client) }

    /** What the site last said about each comic, by its path */
    private val known = ConcurrentHashMap<String, BatCaveProgress>()
    private val sending = Mutex()

    /** Page of each chapter that this app and BatCave agreed on last */
    private val syncedPages by lazy { context.getSharedPreferences("batcave_pages", Context.MODE_PRIVATE) }

    @StringRes
    override fun nameRes() = R.string.batcave

    override fun getLogo() = R.drawable.ic_tracker_batcave

    override fun getTrackerColor() = Color.rgb(38, 50, 56)

    override fun getLogoColor() = Color.TRANSPARENT

    companion object {
        const val UNREAD = 1
        const val READING = 2
        const val COMPLETED = 3
        private const val PAUSE_MS = 500L
    }

    override fun getStatusList() = listOf(UNREAD, READING, COMPLETED)

    override fun isCompletedStatus(index: Int): Boolean = getStatusList()[index] == COMPLETED

    override fun getStatus(status: Int): String =
        with(context) {
            when (status) {
                UNREAD -> getString(R.string.unread)
                READING -> getString(R.string.reading)
                COMPLETED -> getString(R.string.completed)
                else -> ""
            }
        }

    override fun getGlobalStatus(status: Int): String =
        with(context) {
            when (status) {
                UNREAD -> getString(R.string.plan_to_read)
                READING -> getString(R.string.reading)
                COMPLETED -> getString(R.string.completed)
                else -> ""
            }
        }

    override fun completedStatus(): Int = COMPLETED

    override fun readingStatus() = READING

    override fun planningStatus() = UNREAD

    override fun getScoreList(): List<String> = emptyList()

    override fun displayScore(track: Track): String = ""

    override fun accept(source: Source): Boolean =
        (source as? HttpSource)?.baseUrl?.toHttpUrlOrNull()?.host == BatCaveApi.BASE_URL.toHttpUrl().host

    /** Tracks keep the comic's path, which is what they are matched to it by */
    override fun webUrl(track: Track): String = BatCaveApi.webUrl(track.tracking_url)

    override fun getAcceptedSources(): List<String> = emptyList()

    override suspend fun add(track: Track): Track = bind(track)

    override suspend fun bind(track: Track): Track = track

    /**
     * Called with [setToRead] when a chapter was finished, whose number is then the last one read.
     * Others may have been read since the last time, so everything read here is compared.
     */
    override suspend fun update(
        track: Track,
        setToRead: Boolean,
    ): Track {
        if (setToRead) {
            val finished =
                db
                    .getChapters(track.manga_id)
                    .executeOnIO()
                    .filter { it.read || it.chapter_number == track.last_chapter_read }
            track.setProgress(send(track, finished))
        }
        return track
    }

    override suspend fun search(query: String): List<TrackSearch> = throw UnsupportedOperationException()

    override suspend fun refresh(track: Track): Track {
        val (_, progress) = load(track.tracking_url)
        track.setProgress(progress)
        return track
    }

    override suspend fun match(manga: Manga): TrackSearch? {
        val (title, progress) = load(manga.url)
        return TrackSearch.create(id).apply {
            this.title = title.ifEmpty { manga.title }
            tracking_url = manga.url
            media_id = progress.comicId.toLong()
            setProgress(progress)
        }
    }

    override fun applyRemote(
        track: Track,
        chapters: List<Chapter>,
    ): List<Chapter> {
        val progress = known[track.tracking_url] ?: return emptyList()
        return chapters.filter { chapter ->
            val id = BatCaveParser.chapterId(chapter.url)
            when {
                chapter.read || id == null -> false
                id in progress.readIds -> {
                    chapter.read = true
                    true
                }
                else -> applyPage(chapter, id, progress)
            }
        }
    }

    /** Moves [chapter] to the page BatCave has when that is the one to continue at. */
    private fun applyPage(
        chapter: Chapter,
        id: String,
        progress: BatCaveProgress,
    ): Boolean {
        val count = progress.pageCounts[id] ?: 0
        val remote = (progress.bookmarks[id] ?: 0).let { if (count > 0) it.coerceAtMost(count) else it }
        val local = chapter.page
        val page = mergePage(local, remote, syncedPage(id))
        if (page == remote && remote > 0) saveSyncedPage(id, remote)
        if (page == local) return false
        chapter.last_page_read = page - 1
        chapter.pages_left = (count - chapter.last_page_read).coerceAtLeast(0)
        return true
    }

    override suspend fun sendLocal(
        track: Track,
        chapters: List<Chapter>,
    ) {
        val progress = send(track, chapters.filter { it.read })
        chapters
            .filter { !it.read && it.page > 0 }
            .filter { chapter ->
                val id = BatCaveParser.chapterId(chapter.url)
                id in progress.chapters && progress.bookmarks[id] != chapter.page
            }.forEach { chapter ->
                sendPage(chapter)
                delay(PAUSE_MS)
            }
    }

    override suspend fun sendPage(chapter: Chapter) {
        val (comicId, id) = BatCaveParser.ids(chapter.url) ?: return
        val page = chapter.page
        if (page == 0) return
        sending.withLock {
            if (syncedPage(id) == page) return
            api.setBookmark(comicId, id, page)
            saveSyncedPage(id, page)
            known.entries
                .find { it.value.comicId == comicId }
                ?.let { (url, progress) -> known[url] = progress.withBookmark(id, page) }
        }
    }

    /** Page this chapter was left at, counted from 1 like BatCave does, or 0 when still at the start */
    private val Chapter.page: Int
        get() = if (last_page_read > 0) last_page_read + 1 else 0

    private fun syncedPage(chapterId: String): Int? = syncedPages.getInt(chapterId, 0).takeIf { it > 0 }

    private fun saveSyncedPage(
        chapterId: String,
        page: Int,
    ) = syncedPages.edit { putInt(chapterId, page) }

    /** Marks [chapters] on the account one at a time, skipping those it already has. */
    private suspend fun send(
        track: Track,
        chapters: List<Chapter>,
    ): BatCaveProgress =
        sending.withLock {
            val url = track.tracking_url
            var progress = known[url] ?: load(url).second
            progress.unsent(chapters.map { it.url }).forEachIndexed { index, chapterId ->
                if (index > 0) delay(PAUSE_MS)
                api.markRead(progress.comicId, chapterId)
                progress = progress.withRead(chapterId)
                known[url] = progress
            }
            progress
        }

    private suspend fun load(url: String): Pair<String, BatCaveProgress> = api.getComic(url).also { (_, progress) -> known[url] = progress }

    private fun Track.setProgress(progress: BatCaveProgress) {
        total_chapters = progress.chapters.size
        last_chapter_read = progress.lastContinuousRead
        status =
            when {
                progress.readIds.isEmpty() -> UNREAD
                progress.isAllRead -> COMPLETED
                else -> READING
            }
    }

    /** Takes over the account signed in to in the WebView, and returns its name if there is one. */
    suspend fun signIn(): String? = api.getAccount()?.also { account -> saveCredentials(account, "cookies") }

    override suspend fun login(
        username: String,
        password: String,
    ) = throw UnsupportedOperationException()

    /** Signing in needs the site: see [signIn] */
    override fun loginNoop() = Unit

    override fun logout() {
        super.logout()
        known.clear()
        syncedPages.edit { clear() }
    }
}
