package eu.kanade.tachiyomi.data.readingorder

import android.content.Context
import androidx.core.content.edit
import eu.kanade.tachiyomi.data.comics.ComicTitles
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.data.track.TrackManager
import eu.kanade.tachiyomi.data.track.batcave.BatCave
import eu.kanade.tachiyomi.data.track.batcave.BatCaveApi
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.chapter.syncChaptersWithSource
import eu.kanade.tachiyomi.util.chapter.syncChaptersWithTrackServiceTwoWay
import eu.kanade.tachiyomi.util.chapter.updateTrackChapterRead
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

enum class IssueState {
    READY,

    /** Not looked up yet */
    WAITING,

    /** More than one comic could be it */
    CHOICE,
    NO_COMIC,

    /** The comic is there, but not this issue */
    NO_ISSUE,
}

/** An issue of a list, and what the app has of it */
data class OrderIssue(
    val position: Int,
    val entry: OrderEntry,
    val state: IssueState,
    val isRead: Boolean,
    val record: IssueRecord,
    val comic: OrderComic? = null,
    val manga: Manga? = null,
    val chapter: Chapter? = null,
) {
    val isSkipped get() = record.isSkipped && !isRead
    val isToChoose get() = state == IssueState.CHOICE && !isRead && !isSkipped

    /** Can be read, though its comic may still have to be looked up */
    val isNext get() = (state == IssueState.READY || state == IssueState.WAITING) && !isRead && !isSkipped
}

class OrderDetails(
    val order: ReadingOrder,
    val issues: List<OrderIssue>,
    private val series: Map<String, SeriesRecord>,
) {
    val read = issues.count { it.isRead }
    val next: OrderIssue? = issues.firstOrNull { it.isNext }
    val toChoose = issues.filter { it.isToChoose }.distinctBy { it.entry.seriesKey }.size

    /**
     * The series that will be read soon. A list can have thousands of issues, and BatCave isn't asked
     * about those until they are near.
     */
    private val nearSeries: Set<String> =
        issues
            .asSequence()
            .filter { !it.isRead && !it.isSkipped }
            .take(NEAR_ISSUES)
            .map { it.entry.seriesKey }
            .distinct()
            .take(NEAR_SERIES)
            .toSet()

    /** Whether [issue] is looked up already, instead of when the user gets closer */
    fun isNear(issue: OrderIssue) = issue.entry.seriesKey in nearSeries

    /** Something that is read soon wasn't looked up yet */
    val isWaiting = issues.any { it.state == IssueState.WAITING && isNear(it) }

    /** Series to look up now, the ones needed first at the start */
    fun toLookUp(now: Long = System.currentTimeMillis()): List<OrderSeries> {
        val states = issues.groupBy({ it.entry.seriesKey }, { it.state })
        val nextKey = next?.entry?.seriesKey
        val wantedSeries = order.series().associateBy { it.key }
        return nearSeries.mapNotNull { wantedSeries[it] }.filter { wanted ->
            val record = series[wanted.key]
            val age = now - (record?.checkedAt ?: 0)
            when {
                record == null || IssueState.WAITING in states.getValue(wanted.key) -> true
                record.comic == null -> record.options.isEmpty() && age > NOT_FOUND_MS
                IssueState.NO_ISSUE in states.getValue(wanted.key) -> age > NO_ISSUE_MS
                // What was read elsewhere, and issues that came out since
                else -> wanted.key == nextKey && age > NEXT_MS
            }
        }
    }

    private companion object {
        const val NEAR_ISSUES = 50
        const val NEAR_SERIES = 12
        const val HOUR_MS = 60 * 60 * 1000L
        const val NOT_FOUND_MS = 7 * 24 * HOUR_MS
        const val NO_ISSUE_MS = 24 * HOUR_MS
        const val NEXT_MS = 6 * HOUR_MS
    }
}

/** The BatCave extension is missing */
class NoBatCaveException : Exception()

/** Brings together the lists, BatCave and what the app has of it. Nothing here needs an account. */
class OrderLibrary(
    context: Context,
    /** The user waits for what is asked here, instead of it going on in the background */
    private val isAsked: Boolean = true,
    private val db: DatabaseHelper = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
) {
    val store = OrderStore(context)
    val pace = RequestPace(context)
    private val state = context.getSharedPreferences("reading_order_state", Context.MODE_PRIVATE)

    /** The series this one is looking up, which the user may start to wait for */
    @Volatile
    private var busyWith: String? = null

    private fun isUrgent() = isAsked || busyWith?.let { it in urgent } == true

    /** Looks up [series], unless that was just done or is being done elsewhere in the app. */
    suspend fun lookUp(series: OrderSeries) {
        val key = series.key
        if (isAsked) urgent += key
        try {
            locks.getOrPut(key) { Mutex() }.withLock {
                val record = store.series[key]
                if (System.currentTimeMillis() - (record?.checkedAt ?: 0) < JUST_NOW_MS) return
                busyWith = key
                val comic = record?.comic
                if (comic != null) {
                    refresh(comic)
                    store.setChecked(key)
                } else {
                    store.setFound(key, find(series))
                }
                settle()
            }
        } finally {
            busyWith = null
            if (isAsked) urgent -= key
        }
    }

    fun findSource(): CatalogueSource? =
        sourceManager.getCatalogueSources().firstOrNull { source ->
            (source as? HttpSource)?.baseUrl?.toHttpUrlOrNull()?.host == BatCaveApi.BASE_URL.toHttpUrl().host
        }

    /** The user has to install the extension. While the app starts it isn't known yet whether that is so. */
    val isSourceMissing: Boolean
        get() = sourceManager.getCatalogueSources().isNotEmpty() && findSource() == null

    /** What the app has of BatCave belongs to this, which stays when the extension is removed */
    val sourceId: Long
        get() {
            val known = state.getLong(KEY_SOURCE, BATCAVE_ID)
            val id = findSource()?.id ?: return known
            if (id != known) state.edit { putLong(KEY_SOURCE, id) }
            return id
        }

    private fun source() = findSource() ?: throw NoBatCaveException()

    suspend fun load(order: ReadingOrder): OrderDetails = load(listOf(order)).single()

    suspend fun load(orders: List<ReadingOrder>): List<OrderDetails> =
        withIOContext {
            val series = store.series
            val issues = store.issues
            val sourceId = sourceId
            val shelves = HashMap<String, Shelf?>()

            fun shelf(url: String) =
                shelves.getOrPut(url) {
                    val manga = db.getManga(url, sourceId).executeAsBlocking() ?: return@getOrPut null
                    Shelf(manga, db.getChapters(manga).executeAsBlocking())
                }

            orders.map { order ->
                val found =
                    order.entries.mapIndexed { position, entry ->
                        val record = issues[entry.issueKey] ?: IssueRecord()
                        val comic = series[entry.seriesKey]
                        val url = record.comicUrl ?: comic?.comic?.url
                        val shelf = url?.let(::shelf)
                        val chapter =
                            if (record.chapterUrl != null) {
                                shelf?.chapters?.find { it.url == record.chapterUrl }
                            } else {
                                shelf?.byNumber?.get(entry.number)
                            }
                        val state =
                            when {
                                chapter != null -> IssueState.READY
                                comic == null -> IssueState.WAITING
                                url != null && shelf?.chapters.isNullOrEmpty() -> IssueState.WAITING
                                url != null -> IssueState.NO_ISSUE
                                comic.options.isNotEmpty() -> IssueState.CHOICE
                                else -> IssueState.NO_COMIC
                            }
                        OrderIssue(
                            position = position,
                            entry = entry,
                            state = state,
                            isRead = record.isTicked || chapter?.read == true,
                            record = record,
                            comic = comic?.comic,
                            manga = shelf?.manga,
                            chapter = chapter,
                        )
                    }
                OrderDetails(order, found, series)
            }
        }

    /**
     * Marks [issues] as read or not, in their comics and so everywhere in the app. Issues whose comic isn't
     * found yet are marked in the lists, until it is.
     */
    suspend fun mark(
        issues: List<OrderIssue>,
        isRead: Boolean,
    ) = withIOContext {
        val changed =
            issues
                .filter { it.chapter != null && it.chapter.read != isRead }
                .distinctBy { it.chapter!!.id }
                .groupBy({ it.manga!! }, { it.chapter!! })
        changed.values.flatten().let { chapters ->
            chapters.forEach { chapter ->
                chapter.read = isRead
                if (!isRead) {
                    chapter.last_page_read = 0
                    chapter.pages_left = 0
                }
            }
            if (chapters.isNotEmpty()) db.updateChaptersProgress(chapters).executeAsBlocking()
        }
        val (found, missing) = issues.partition { it.chapter != null }
        if (missing.isNotEmpty()) {
            store.changeIssues(missing.map { it.entry.issueKey }) { it.copy(isTicked = isRead, isPending = isRead) }
        }
        if (found.isNotEmpty()) {
            // The comic says it from here on
            store.changeIssues(found.map { it.entry.issueKey }) { it.copy(isTicked = false, isPending = false) }
        }
        if (isRead && changed.isNotEmpty()) {
            deleteDownloads(changed)
            launchIO { send(changed) }
        }
    }

    /** The same as when they are marked on the page of the comic */
    private fun deleteDownloads(chapters: Map<Manga, List<Chapter>>) {
        if (!Injekt.get<PreferencesHelper>().removeAfterMarkedAsRead()) return
        chapters.forEach { (manga, read) ->
            val source = sourceManager.get(manga.source) ?: return@forEach
            Injekt.get<DownloadManager>().deleteChapters(read, manga, source)
        }
    }

    /** One comic after the other, as there can be many. What fails is sent with the next sync. */
    private suspend fun send(chapters: Map<Manga, List<Chapter>>) {
        val preferences = Injekt.get<PreferencesHelper>()
        val batCave = Injekt.get<TrackManager>().batCave
        chapters.forEach { (manga, read) ->
            try {
                val tracks = db.getTracks(manga).executeAsBlocking()
                val last = read.maxOf { it.chapter_number }
                val track = tracks.find { it.sync_id == batCave.id }?.takeIf { batCave.isLogged }
                if (track != null) pace.await("read status") { true }
                if (preferences.trackMarkedAsRead()) {
                    updateTrackChapterRead(db, preferences, manga.id, last)
                } else if (track != null) {
                    // The account is the record of what was read on every device
                    track.last_chapter_read = last
                    db.insertTrack(batCave.update(track, true)).executeAsBlocking()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e)
            }
        }
    }

    /** Marks what was marked before its comic was found */
    suspend fun settle() {
        val pending = withIOContext { store.issues.filterValues { it.isPending }.keys }
        if (pending.isEmpty()) return
        val orders = withIOContext { store.getAll().filter { order -> order.entries.any { it.issueKey in pending } } }
        val found =
            load(orders)
                .flatMap { it.issues }
                .filter { it.record.isPending && it.chapter != null }
                .distinctBy { it.entry.issueKey }
        if (found.isNotEmpty()) mark(found, true)
    }

    private class Shelf(
        val manga: Manga,
        val chapters: List<Chapter>,
    ) {
        val byNumber = numbered(chapters)
    }

    suspend fun search(
        query: String,
        page: Int = 1,
    ): Pair<List<SManga>, Boolean> =
        withIOContext {
            val source = source()
            pace.await("search", ::isUrgent)
            val found = source.getSearchManga(page, query, source.getFilterList())
            found.mangas to found.hasNextPage
        }

    suspend fun getChapters(comic: SManga): List<SChapter> =
        withIOContext {
            val source = source()
            pace.await("issues", ::isUrgent)
            source.getMangaUpdate(comic, emptyList(), fetchDetails = false, fetchChapters = true).chapters
        }

    /** The comic of [series] when the app has it already */
    private suspend fun findSaved(series: OrderSeries): SeriesRecord? =
        withIOContext {
            val sourceId = source().id
            val saved = db.getMangas().executeAsBlocking().filter { it.source == sourceId }
            val named = OrderMatching.plausible(series, saved.map { SeriesOption(it.url, it.originalTitle) })
            val options =
                named.map { option ->
                    val manga = saved.first { it.url == option.url }
                    option.copy(numbers = numberedNames(db.getChapters(manga).executeAsBlocking()))
                }
            OrderMatching.certain(series, options)?.let { option ->
                val manga = saved.first { it.url == option.url }
                val comic = OrderComic(option.url, option.title, manga.thumbnail_url, option.numbers.size)
                SeriesRecord(comic, checkedAt = System.currentTimeMillis())
            }
        }

    /** Looks for [series] in the app, and then on BatCave. */
    suspend fun find(series: OrderSeries): SeriesRecord {
        findSaved(series)?.let { return it }
        val name = ComicTitles.query(series.name)
        val results = LinkedHashMap<String, SManga>()

        suspend fun ask(
            query: String,
            page: Int = 1,
        ): Boolean {
            val (found, hasMore) = search(query, page)
            found.forEach { results.putIfAbsent(it.url, it) }
            return hasMore
        }

        fun plausible() = OrderMatching.plausible(series, results.values.map { SeriesOption(it.url, it.title) })

        var hasMore = ask(name)
        if (plausible().isEmpty() && series.volume != null) {
            ask("$name ${series.volume}")
        }
        var page = 2
        while (plausible().isEmpty() && hasMore && page <= MAX_PAGES) {
            hasMore = ask(name, page++)
        }

        val chapters = HashMap<String, List<SChapter>>()
        val options =
            plausible().take(MAX_OPTIONS).map { option ->
                val found = getChapters(results.getValue(option.url))
                chapters[option.url] = found
                option.copy(numbers = numberedNames(found))
            }
        val now = System.currentTimeMillis()

        fun comic(option: SeriesOption) =
            results.getValue(option.url).let { OrderComic(it.url, it.title, it.thumbnail_url, option.numbers.size) }

        return when (val decision = OrderMatching.decide(series, options)) {
            null -> SeriesRecord(checkedAt = now)
            is SeriesDecision.Found -> {
                val url = decision.option.url
                save(results.getValue(url), chapters.getValue(url))
                SeriesRecord(comic(decision.option), checkedAt = now)
            }
            is SeriesDecision.Unsure -> {
                val described =
                    decision.options.map { option ->
                        comic(option).copy(author = getAuthor(results.getValue(option.url)))
                    }
                SeriesRecord(options = described, checkedAt = now)
            }
        }
    }

    private suspend fun getAuthor(comic: SManga): String? =
        withIOContext {
            pace.await("writer", ::isUrgent)
            source()
                .getMangaUpdate(comic, emptyList(), fetchDetails = true, fetchChapters = false)
                .manga
                .author
                ?.ifBlank { null }
        }

    /** Gets the newest issues of [comic], and puts them in the app when they aren't there yet. */
    suspend fun refresh(comic: OrderComic): Manga {
        val sManga =
            SManga.create().apply {
                url = comic.url
                title = comic.title
                thumbnail_url = comic.cover
            }
        return save(sManga, getChapters(sManga))
    }

    /** Without this it would only be on BatCave. It doesn't add it to the library. */
    suspend fun save(
        comic: SManga,
        chapters: List<SChapter>,
    ): Manga =
        withIOContext {
            val source = source()
            val manga =
                db.getManga(comic.url, source.id).executeAsBlocking()
                    ?: Manga.create(comic.url, comic.title, source.id).apply {
                        copyFrom(comic)
                        id = db.insertManga(this).executeAsBlocking().insertedId()
                    }
            if (chapters.isNotEmpty()) syncChaptersWithSource(db, chapters, manga, source)
            takeOverReads(manga)
            manga
        }

    /** Takes over what was read on other devices, but only for who is signed in to BatCave */
    private suspend fun takeOverReads(manga: Manga) {
        val service = Injekt.get<TrackManager>().services.firstOrNull { it is BatCave } as? BatCave ?: return
        if (!service.isLogged) return
        try {
            pace.await("read status", ::isUrgent)
            val known = db.getTracks(manga).executeAsBlocking().find { it.sync_id == service.id }
            val track =
                if (known != null) {
                    service.refresh(known)
                } else {
                    service.match(manga)?.also { it.manga_id = manga.id!! } ?: return
                }
            db.insertTrack(track).executeAsBlocking()
            syncChaptersWithTrackServiceTwoWay(db, db.getChapters(manga).executeAsBlocking(), track, service)
        } catch (e: IOException) {
            // The list works without it
            Timber.w(e)
        }
    }

    companion object {
        private const val MAX_PAGES = 3
        private const val KEY_SOURCE = "source"

        /** What the extension's source has as its id, made from its name, language and version */
        private const val BATCAVE_ID = 7422099479605463706L
        private const val JUST_NOW_MS = 60_000L

        /** Series the user is waiting for, also when they are being looked up in the background */
        private val urgent: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val locks = ConcurrentHashMap<String, Mutex>()

        private const val MAX_OPTIONS = 5

        /** The single issues among [chapters] by their number */
        fun <T : SChapter> numbered(chapters: List<T>): Map<String, T> {
            val single = chapters.singleOrNull()
            if (single != null && ComicTitles.issue(single.name) == null && ComicTitles.edition(single.name) == null) {
                // A one-shot often has no number
                return mapOf("1" to single)
            }
            val numbered = LinkedHashMap<String, T>()
            chapters.forEach { chapter -> ComicTitles.issue(chapter.name)?.let { numbered.putIfAbsent(it, chapter) } }
            return numbered
        }

        private fun numberedNames(chapters: List<SChapter>): Set<String> = numbered(chapters).keys
    }
}
