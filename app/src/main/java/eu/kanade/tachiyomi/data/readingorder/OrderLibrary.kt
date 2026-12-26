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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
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
    /** Null for BatCave, where it is also looked for */
    val source: Long? = null,
    /** Its extension isn't installed, so that it can't be opened */
    val isSourceMissing: Boolean = false,
) {
    val place get() = entry.own?.place ?: ComicPlace.of(record, comic?.let(::SeriesRecord))
    val isSkipped get() = record.isSkipped && !isRead
    val isToChoose get() = state == IssueState.CHOICE && !isRead && !isSkipped && entry.own == null

    /** Its extension has to be installed first */
    val isExtensionMissing get() = isSourceMissing || (state == IssueState.CHOICE && entry.own != null)

    /** Can be read, though its comic may still have to be looked up */
    val isNext get() = (state == IssueState.READY || state == IssueState.WAITING) && !isRead && !isSkipped
}

class OrderDetails(
    val order: ReadingOrder,
    val issues: List<OrderIssue>,
    private val series: Map<String, SeriesRecord>,
    /** Whether there is an extension for a source, which is null for BatCave */
    private val isInstalled: (Long?) -> Boolean = { true },
) {
    val read = issues.count { it.isRead }
    val next: OrderIssue? = issues.firstOrNull { it.isNext }
    val firstToChoose: OrderIssue? = issues.firstOrNull { it.isToChoose }

    /** What is left to read. When there is no [next], it can't be opened. */
    val firstUnread: OrderIssue? = issues.firstOrNull { !it.isRead && !it.isSkipped }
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

    /** Series that weren't looked up yet */
    val waitingSeries: Set<String> =
        issues.filter { it.state == IssueState.WAITING && !it.isSkipped }.mapTo(LinkedHashSet()) { it.entry.seriesKey }

    /** The ones among them that are left until the user gets closer, or asks for them */
    val rest: Set<String> = waitingSeries - nearSeries

    /**
     * Series to look up now, the ones needed first at the start
     *
     * @param isWhole also those that are read much later
     */
    fun toLookUp(
        now: Long = System.currentTimeMillis(),
        isWhole: Boolean = false,
    ): List<OrderSeries> {
        val states = issues.groupBy({ it.entry.seriesKey }, { it.state })
        val nextKey = next?.entry?.seriesKey
        val wantedSeries = order.series().associateBy { it.key }
        return (if (isWhole) nearSeries + rest else nearSeries).mapNotNull { wantedSeries[it] }.filter { wanted ->
            val record = series[wanted.key]
            val age = now - (record?.checkedAt ?: 0)
            when {
                IssueState.WAITING in states.getValue(wanted.key) -> true
                wanted.isOwn -> false
                !isInstalled(record?.comic?.source) -> false
                record == null -> true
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

/** Something went wrong at another source than BatCave */
class OtherSourceException(
    val source: String,
    cause: Throwable,
) : IOException(cause.message, cause)

/**
 * Brings together the lists, BatCave and what the app has of it. Nothing here needs an account.
 *
 * Only BatCave is searched by itself. In other sources it is the user who chooses the comics, and they are
 * just kept up to date. BatCave's own id is never saved: null stands for it.
 */
class OrderLibrary(
    context: Context,
    /** The user waits for what is asked here, instead of it going on in the background */
    private val isAsked: Boolean = true,
    private val db: DatabaseHelper = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
) {
    val store = OrderStore(context)
    val pace = RequestPace(context)

    /** For what the user doesn't wait for */
    @Volatile
    var rate = RequestPace.Rate.BACKGROUND
    private val otherPaces = ConcurrentHashMap<Long, RequestPace>()
    private val appContext = context.applicationContext
    private val state = context.getSharedPreferences("reading_order_state", Context.MODE_PRIVATE)

    /** The series this one is looking up, which the user may start to wait for */
    @Volatile
    private var busyWith: String? = null

    /** For the log */
    @Volatile
    private var busyName = ""

    private fun isUrgent() = isAsked || busyWith?.let { it in urgent } == true

    /** Looks up [series], unless that was just done or is being done elsewhere in the app. */
    suspend fun lookUp(series: OrderSeries) {
        val key = series.key
        if (isAsked) urgent += key
        try {
            locks.getOrPut(key) { Mutex() }.withLock {
                refreshSingle(series)
                if (series.isOwn) return settle()
                val record = store.series[key]
                if (System.currentTimeMillis() - (record?.checkedAt ?: 0) < JUST_NOW_MS) return
                busyWith = key
                busyName = series.title
                val comic = record?.comic
                if (comic != null) {
                    refresh(comic)
                    store.setChecked(key)
                } else if (!isSourceMissing) {
                    store.setFound(key, find(series))
                }
                settle()
            }
        } finally {
            busyWith = null
            busyName = ""
            if (isAsked) urgent -= key
        }
    }

    /** The comics chosen for single issues of [series], when the app has nothing of them, as after a restore */
    private suspend fun refreshSingle(series: OrderSeries) {
        val issues = store.issues
        val places =
            store
                .getAll()
                .flatMap { it.entries }
                .filter { it.seriesKey == series.key }
                .mapNotNull { ComicPlace.of(it, issues, emptyMap()) }
                .distinct()
        places.filter { isInstalled(it.source) }.forEach { place ->
            val manga = db.getManga(place.url, place.source ?: sourceId).executeAsBlocking()
            if (manga != null && db.getChapters(manga).executeAsBlocking().isNotEmpty()) return@forEach
            refresh(OrderComic(place.url, manga?.title ?: series.name, manga?.thumbnail_url, source = place.source))
        }
    }

    /** The source with [id], which is null for BatCave. Null when its extension is missing. */
    fun getSource(id: Long?): CatalogueSource? = if (id == null) findSource() else sourceManager.get(id) as? CatalogueSource

    /** While the app starts it isn't known yet, and nothing should look missing */
    fun isInstalled(id: Long?): Boolean = sourceManager.getCatalogueSources().isEmpty() || getSource(id) != null

    /** Where the user can choose a comic, BatCave first and the others the way they are in Browse */
    fun getSources(): List<CatalogueSource> {
        val preferences = Injekt.get<PreferencesHelper>()
        val languages = preferences.enabledLanguages().get()
        val hidden = preferences.hiddenSources().get()
        val others =
            sourceManager
                .getCatalogueSources()
                .filter { it.lang in languages && it.id.toString() !in hidden && !isBatCave(it) }
                .sortedBy { it.name.lowercase() }
        return listOfNotNull(findSource()) + others
    }

    /** The source a comic was chosen from last, as the next one is probably there too. Null for BatCave. */
    var lastPicked: Long?
        get() = state.getLong(KEY_PICKED, 0).takeIf { it != 0L }
        set(value) = state.edit { putLong(KEY_PICKED, value ?: 0) }

    /** What to save for [source] */
    fun idOf(source: CatalogueSource): Long? = source.id.takeUnless { isBatCave(source) }

    fun findSource(): CatalogueSource? = sourceManager.getCatalogueSources().firstOrNull(::isBatCave)

    /** Whether the extension is installed and trusted, from when the app knows it on */
    val hasSource: Flow<Boolean> =
        sourceManager.catalogueSources
            .filter { it.isNotEmpty() }
            .map { it.any(::isBatCave) }
            .distinctUntilChanged()

    private fun isBatCave(source: CatalogueSource) =
        (source as? HttpSource)?.baseUrl?.toHttpUrlOrNull()?.host == BatCaveApi.BASE_URL.toHttpUrl().host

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

    private fun source(id: Long? = null): CatalogueSource =
        getSource(id)
            ?: throw if (id ==
                null
            ) {
                NoBatCaveException()
            } else {
                OtherSourceException(sourceManager.getOrStub(id).toString(), NoBatCaveException())
            }

    /** Asks the source with [id] for something, when it is its turn */
    private suspend fun <T> ask(
        id: Long?,
        kind: String,
        block: suspend (CatalogueSource) -> T,
    ): T =
        withIOContext {
            val source = source(id)
            if (id == null) {
                pace.await("$kind $busyName".trim(), rate, ::isUrgent)
                return@withIOContext block(source)
            }
            try {
                otherPaces.getOrPut(id) { RequestPace(appContext, id) }.await(kind, isAsked = ::isUrgent)
                block(source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw OtherSourceException(source.name, e)
            }
        }

    suspend fun load(order: ReadingOrder): OrderDetails = load(listOf(order)).single()

    suspend fun load(orders: List<ReadingOrder>): List<OrderDetails> =
        withIOContext {
            val series = store.series
            val issues = store.issues
            val sourceId = sourceId
            val shelves = HashMap<ComicPlace, Shelf?>()
            val installed = HashMap<Long?, Boolean>()

            fun isKnown(source: Long?) = installed.getOrPut(source) { isInstalled(source) }

            fun shelf(place: ComicPlace) =
                shelves.getOrPut(place) {
                    val manga = db.getManga(place.url, place.source ?: sourceId).executeAsBlocking() ?: return@getOrPut null
                    Shelf(manga, db.getChapters(manga).executeAsBlocking(), place.source)
                }

            orders.map { order ->
                val found =
                    order.entries.mapIndexed { position, entry ->
                        val record = issues[entry.issueKey] ?: IssueRecord()
                        val comic = series[entry.seriesKey]
                        val place = ComicPlace.of(entry, issues, series)
                        val shelf = place?.let(::shelf)
                        val isMissing = !isKnown(place?.source)
                        val chapterUrl =
                            entry.own?.chapterUrl
                                ?: record.chapterUrl
                                // That one belongs to the comic of the series, and not to one chosen for this issue
                                ?: comic?.chapters?.get(entry.number)?.takeIf { record.comicUrl == null }
                        val chapter =
                            if (chapterUrl != null) shelf?.byUrl?.get(chapterUrl) else shelf?.byNumber?.get(entry.number)
                        val state =
                            when {
                                chapter != null -> IssueState.READY
                                place != null && !shelf?.chapters.isNullOrEmpty() -> IssueState.NO_ISSUE
                                // Nothing else can find it
                                isMissing -> IssueState.CHOICE
                                place != null || comic == null -> IssueState.WAITING
                                comic.options.isNotEmpty() -> IssueState.CHOICE
                                else -> IssueState.NO_COMIC
                            }
                        OrderIssue(
                            position = position,
                            entry = entry,
                            state = state,
                            isRead = record.isTicked || chapter?.read == true,
                            record = record,
                            comic = entry.own?.let { OrderComic(it.comicUrl, entry.series, it.cover, source = it.source) } ?: comic?.comic,
                            manga = shelf?.manga,
                            chapter = chapter,
                            source = place?.source,
                            isSourceMissing = isMissing,
                        )
                    }
                OrderDetails(order, found, series, ::isInstalled)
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
        source: Long?,
    ) {
        val byUrl = chapters.associateBy { it.url }
        val byNumber = numbered(chapters, manga.originalTitle.takeIf { source != null })
    }

    suspend fun search(
        query: String,
        page: Int = 1,
        sourceId: Long? = null,
    ): Pair<List<SManga>, Boolean> =
        ask(sourceId, "search") { source ->
            val found = source.getSearchManga(page, query, source.getFilterList())
            found.mangas to found.hasNextPage
        }

    suspend fun getChapters(
        comic: SManga,
        sourceId: Long? = null,
    ): List<SChapter> =
        ask(sourceId, "issues") { source ->
            source.getMangaUpdate(comic, emptyList(), fetchDetails = false, fetchChapters = true).chapters
        }

    /** Address of the first page of [chapter], or null when it has none */
    suspend fun getFirstPage(
        chapter: SChapter,
        sourceId: Long? = null,
    ): String? =
        ask(sourceId, "pages") { source ->
            val page = source.getPageList(chapter).firstOrNull() ?: return@ask null
            page.imageUrl?.ifEmpty { null } ?: (source as? HttpSource)?.getImageUrl(page)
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
            null -> findByParts(series) ?: SeriesRecord(checkedAt = now)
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

    /**
     * For a series whose whole name isn't on BatCave, such as one issue of an anthology that is a chapter
     * there. Only one that fits exactly is taken, and otherwise the user chooses among what may be it.
     */
    private suspend fun findByParts(series: OrderSeries): SeriesRecord? {
        val parts = OrderMatching.parts(series.name)
        val number = series.numbers.singleOrNull()
        if (number == null || parts.size !in 2..MAX_PARTS) return null
        val options = mutableListOf<OrderComic>()
        parts.forEach { part ->
            val found = search(ComicTitles.query(part)).first.associateBy { it.url }
            val plausible = OrderMatching.plausible(series.copy(name = part), found.values.map { SeriesOption(it.url, it.title) })
            plausible.take(MAX_OPTIONS_OF_PART).forEach { option ->
                val comic = found.getValue(option.url)
                val chapters = getChapters(comic)
                val numbers = numberedNames(chapters)
                val result = OrderComic(comic.url, comic.title, comic.thumbnail_url, numbers.size)
                val index = OrderMatching.chapterOf(series, part, comic.title, chapters.map { it.name })
                if (index != null) {
                    save(comic, chapters)
                    val chapter = mapOf(number to chapters[index].url)
                    return SeriesRecord(result, checkedAt = System.currentTimeMillis(), chapters = chapter)
                }
                if (OrderMatching.mayHave(series, option.copy(numbers = numbers))) options += result
            }
        }
        if (options.isEmpty()) return null
        return SeriesRecord(options = options.distinctBy { it.url }, checkedAt = System.currentTimeMillis())
    }

    private suspend fun getAuthor(comic: SManga): String? =
        withIOContext {
            pace.await("writer", rate, ::isUrgent)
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
        return save(sManga, getChapters(sManga, comic.source), comic.source)
    }

    /** Takes [comic] for [entry], and for the rest of its series unless that has another one already */
    suspend fun choose(
        entry: OrderEntry,
        comic: OrderComic,
        chapters: List<SChapter>,
    ) = withIOContext {
        val sManga =
            SManga.create().apply {
                url = comic.url
                title = comic.title
                thumbnail_url = comic.cover
            }
        // Before it is saved, as that can bring marks from the account
        val issues =
            load(store.getAll())
                .flatMap { it.issues }
                .filter { it.entry.seriesKey == entry.seriesKey }
                .distinctBy { it.entry.issueKey }
        save(sManga, chapters, comic.source)
        val numbers = numbered(chapters, comic.title.takeIf { comic.source != null }).keys
        val choice = ComicChoice.of(issues, entry, comic, numbers, System.currentTimeMillis())
        choice.issues.forEach { (key, record) -> store.changeIssues(listOf(key)) { record } }
        choice.series?.let { store.setSeries(entry.seriesKey, it) }
        settle()
    }

    /** Without this it would only be at its source. It doesn't add it to the library. */
    suspend fun save(
        comic: SManga,
        chapters: List<SChapter>,
        sourceId: Long? = null,
    ): Manga =
        withIOContext {
            val source = source(sourceId)
            val manga =
                db.getManga(comic.url, source.id).executeAsBlocking()
                    ?: Manga.create(comic.url, comic.title, source.id).apply {
                        copyFrom(comic)
                        id = db.insertManga(this).executeAsBlocking().insertedId()
                    }
            if (chapters.isNotEmpty()) syncChaptersWithSource(db, chapters, manga, source)
            if (sourceId == null) takeOverReads(manga)
            manga
        }

    /** Takes over what was read on other devices, but only for who is signed in to BatCave */
    private suspend fun takeOverReads(manga: Manga) {
        val service = Injekt.get<TrackManager>().services.firstOrNull { it is BatCave } as? BatCave ?: return
        if (!service.isLogged) return
        try {
            pace.await("read status", rate, ::isUrgent)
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
        private const val KEY_PICKED = "picked_source"

        /** What the extension's source has as its id, made from its name, language and version */
        private const val BATCAVE_ID = 7422099479605463706L
        private const val JUST_NOW_MS = 60_000L

        /** Series the user is waiting for, also when they are being looked up in the background */
        private val urgent: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val locks = ConcurrentHashMap<String, Mutex>()

        private const val MAX_OPTIONS = 5
        private const val MAX_PARTS = 3
        private const val MAX_OPTIONS_OF_PART = 2

        /**
         * The single issues among [chapters] by their number
         *
         * @param title of a comic that isn't on BatCave, where a number may be written in other ways
         */
        fun <T : SChapter> numbered(
            chapters: List<T>,
            title: String? = null,
        ): Map<String, T> {
            fun issue(name: String) = if (title == null) ComicTitles.issue(name) else ComicTitles.issueOf(name, title)
            val single = chapters.singleOrNull()
            if (single != null && issue(single.name) == null && ComicTitles.edition(single.name) == null) {
                // A one-shot often has no number
                return mapOf("1" to single)
            }
            val numbered = LinkedHashMap<String, T>()
            chapters.forEach { chapter -> issue(chapter.name)?.let { numbered.putIfAbsent(it, chapter) } }
            return numbered
        }

        private fun numberedNames(chapters: List<SChapter>): Set<String> = numbered(chapters).keys
    }
}
