package eu.kanade.tachiyomi.ui.recents

import eu.davidea.flexibleadapter.items.AbstractHeaderItem
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.ChapterHistory
import eu.kanade.tachiyomi.data.database.models.History
import eu.kanade.tachiyomi.data.database.models.HistoryImpl
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.database.models.MangaChapterHistory
import eu.kanade.tachiyomi.data.download.DownloadJob
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.download.model.DownloadQueue
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.data.readingorder.IssueState
import eu.kanade.tachiyomi.data.readingorder.OrderDetails
import eu.kanade.tachiyomi.data.readingorder.OrderHistory
import eu.kanade.tachiyomi.data.readingorder.OrderLibrary
import eu.kanade.tachiyomi.data.readingorder.issueAfter
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.ui.base.presenter.BaseCoroutinePresenter
import eu.kanade.tachiyomi.util.chapter.ChapterFilter
import eu.kanade.tachiyomi.util.chapter.ChapterFilter.Companion.filterChaptersByScanlators
import eu.kanade.tachiyomi.util.chapter.ChapterSort
import eu.kanade.tachiyomi.util.system.executeOnIO
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.launchUI
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.system.withUIContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

class RecentsPresenter(
    val preferences: PreferencesHelper = Injekt.get(),
    val downloadManager: DownloadManager = Injekt.get(),
    val db: DatabaseHelper = Injekt.get(),
    private val chapterFilter: ChapterFilter = Injekt.get(),
) : BaseCoroutinePresenter<RecentsController>(),
    DownloadQueue.DownloadListener {
    private var recentsJob: Job? = null
    var recentItems = listOf<RecentMangaItem>()
        private set
    var query = ""
        set(value) {
            field = value
            resetOffsets()
        }
    private val newAdditionsHeader = RecentMangaHeaderItem(RecentMangaHeaderItem.NEWLY_ADDED)
    private val newChaptersHeader = RecentMangaHeaderItem(RecentMangaHeaderItem.NEW_CHAPTERS)
    private val continueReadingHeader =
        RecentMangaHeaderItem(RecentMangaHeaderItem.CONTINUE_READING)
    var finished = false
    private var shouldMoveToTop = false
    var viewType: RecentsViewType = RecentsViewType.valueOf(preferences.recentsViewType().get())
        private set
    var groupHistory: GroupType = preferences.groupChaptersHistory().get()
        private set
    val expandedSectionsMap = mutableMapOf<String, Boolean>()
    val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())

    private fun resetOffsets() {
        finished = false
        shouldMoveToTop = true
        pageOffset = 0
        expandedSectionsMap.clear()
    }

    private var pageOffset = 0
    var isLoading = false
        private set

    private val isOnFirstPage: Boolean
        get() = pageOffset == 0

    override fun onCreate() {
        super.onCreate()
        downloadManager.addListener(this)
        DownloadJob.downloadFlow.onEach(::downloadStatusChanged).launchIn(presenterScope)
        LibraryUpdateJob.updateFlow.onEach(::onUpdateManga).launchIn(presenterScope)
        if (lastRecents != null) {
            if (recentItems.isEmpty() && lastRecentsType == viewType) {
                recentItems = lastRecents ?: emptyList()
            }
            lastRecents = null
            lastRecentsType = null
        }
        getRecents()
        if (!downloadManager.isCacheInitialized) {
            presenterScope.launch {
                downloadManager.awaitDownloadCacheReady()
                setDownloadedChapters(recentItems)
                withContext(Dispatchers.Main) { view?.showLists(recentItems, false) }
            }
        }
        listOf(
            preferences.groupChaptersHistory(),
            preferences.showReadInAllRecents(),
            preferences.sortFetchedTime(),
        ).forEach {
            it
                .asFlow()
                .drop(1)
                .onEach {
                    resetOffsets()
                    getRecents()
                }.launchIn(presenterScope)
        }
    }

    fun getRecents(updatePageCount: Boolean = false) {
        val oldQuery = query
        recentsJob?.cancel()
        recentsJob = presenterScope.launch { runRecents(oldQuery, updatePageCount) }
    }

    /**
     * Gets a set of recent entries based on preferred view type
     *
     * @param oldQuery used to determine while running this method the query has changed, and to cancel this
     * @param updatePageCount make true when fetching for more pages in the pagination scroll, otherwise make false to restart the list
     * @param retryCount used to not burden the db with infinite calls, should not be set as its a recursive param
     * @param itemCount also used in recursion to know how many items have been collected so far
     * @param limit used by the companion method to not recursively call this method, since the first batch is good enough
     * @param includeReadAnyway also used by companion method to include the read manga, by default only unread manga is used
     */
    private suspend fun runRecents(
        oldQuery: String = "",
        updatePageCount: Boolean = false,
        retryCount: Int = 0,
        itemCount: Int = 0,
        limit: Int = -1,
        includeReadAnyway: Boolean = false,
    ) {
        if (retryCount > 5) {
            finished = true
            setDownloadedChapters(recentItems)
            withContext(Dispatchers.Main) {
                view?.showLists(recentItems, false)
                isLoading = false
            }
            return
        }
        val viewType = viewType

        val showRead = ((preferences.showReadInAllRecents().get() || query.isNotEmpty()) && limit != 0) || includeReadAnyway
        val isUngrouped = viewType != RecentsViewType.GroupedAll || query.isNotEmpty()
        val groupChaptersHistory = preferences.groupChaptersHistory().get()
        groupHistory = groupChaptersHistory
        var extraCount = 0
        val cReading: List<MangaChapterHistory> =
            when (viewType) {
                RecentsViewType.GroupedAll, RecentsViewType.UngroupedAll -> {
                    db
                        .getAllRecentsTypes(
                            query,
                            showRead,
                            isUngrouped,
                            pageOffset,
                            !updatePageCount && !isOnFirstPage,
                            if (limit == 0) {
                                if (includeReadAnyway) {
                                    50
                                } else {
                                    25
                                }
                            } else {
                                limit
                            },
                        ).executeOnIO()
                }
                RecentsViewType.History -> {
                    val items =
                        if (groupChaptersHistory == GroupType.BySeries) {
                            db.getRecentMangaLimit(
                                query,
                                pageOffset,
                                !updatePageCount && !isOnFirstPage,
                            )
                        } else {
                            db.getHistoryUngrouped(
                                query,
                                pageOffset,
                                !updatePageCount && !isOnFirstPage,
                            )
                        }
                    if (groupChaptersHistory.isByTime) {
                        dateFormat.applyPattern(
                            when (groupChaptersHistory) {
                                GroupType.ByWeek -> "yyyy-w"
                                else -> "yyyy-MM-dd"
                            },
                        )
                        val dayOfWeek = Calendar.getInstance().get(Calendar.DAY_OF_WEEK) % 7 + 1
                        dateFormat.calendar.firstDayOfWeek = dayOfWeek
                        items
                            .executeOnIO()
                            .groupBy {
                                val date = it.history.last_read
                                it.manga.id to if (date <= 0L) "-1" else dateFormat.format(Date(date))
                            }.mapNotNull { (key, mchs) ->
                                val manga = mchs.first().manga
                                val chapters =
                                    mchs
                                        .map { mch ->
                                            ChapterHistory(mch.chapter, mch.history)
                                        }.filterChaptersByScanlators(manga)
                                extraCount += mchs.size - chapters.size
                                if (chapters.isEmpty()) return@mapNotNull null
                                val lastAmount =
                                    if (groupChaptersHistory == GroupType.ByDay) {
                                        ENDLESS_LIMIT
                                    } else {
                                        recentItems.size
                                    }
                                val existingItem =
                                    recentItems
                                        .takeLast(lastAmount)
                                        .find {
                                            val date = Date(it.mch.history.last_read)
                                            key == it.manga_id to dateFormat.format(date)
                                        }?.takeIf { updatePageCount }
                                val sort =
                                    Comparator<ChapterHistory> { c1, c2 ->
                                        c2.history!!.last_read.compareTo(c1.history!!.last_read)
                                    }
                                val (sortedChapters, firstChapter, subCount) =
                                    setupExtraChapters(existingItem, chapters, sort)
                                extraCount += subCount
                                if (firstChapter == null) return@mapNotNull null
                                mchs.find { firstChapter.id == it.chapter.id }?.also {
                                    it.extraChapters = sortedChapters
                                }
                            }
                    } else {
                        items.executeOnIO()
                    }
                }
                RecentsViewType.Updates -> {
                    dateFormat.applyPattern("yyyy-MM-dd")
                    dateFormat.calendar.firstDayOfWeek =
                        Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
                    db
                        .getRecentChapters(
                            query,
                            pageOffset,
                            !updatePageCount && !isOnFirstPage,
                        ).executeOnIO()
                        .groupBy {
                            val date = it.chapter.date_fetch
                            it.manga.id to if (date <= 0L) "-1" else dateFormat.format(Date(date))
                        }.mapNotNull { (key, mcs) ->
                            val manga = mcs.first().manga
                            val chapters =
                                mcs
                                    .map { ChapterHistory(it.chapter) }
                                    .filterChaptersByScanlators(manga)
                            extraCount += mcs.size - chapters.size
                            if (chapters.isEmpty()) return@mapNotNull null
                            val existingItem =
                                recentItems
                                    .takeLast(ENDLESS_LIMIT)
                                    .find {
                                        val date = Date(it.chapter.date_fetch)
                                        key == it.manga_id to dateFormat.format(date)
                                    }?.takeIf { updatePageCount }
                            val sort: Comparator<ChapterHistory> =
                                ChapterSort(manga, chapterFilter, preferences)
                                    .sortComparator(true)
                            val (sortedChapters, firstChapter, subCount) =
                                setupExtraChapters(existingItem, chapters, sort)
                            extraCount += subCount
                            if (firstChapter == null) return@mapNotNull null
                            MangaChapterHistory(
                                manga,
                                firstChapter,
                                HistoryImpl().apply { last_read = firstChapter.date_fetch },
                                sortedChapters,
                            )
                        }
                }
            }
        val extraChapterCount = cReading.sumOf { it.extraChapters.size }
        if (cReading.size + extraChapterCount + extraCount < ENDLESS_LIMIT) {
            finished = true
        }

        if (pageOffset == 0 || updatePageCount) {
            pageOffset += cReading.size + extraChapterCount + extraCount
        }

        if (query != oldQuery) return
        val foundList =
            cReading
                .distinctBy {
                    if (query.isEmpty() && viewType.isAll) it.manga.id else it.chapter.id
                }.filter { mch ->
                    if (updatePageCount && !isOnFirstPage && query.isEmpty()) {
                        if (viewType.isAll) {
                            recentItems.none { mch.manga.id == it.mch.manga.id || mch.manga.id == it.shownManga.id }
                        } else {
                            recentItems.none { mch.chapter.id == it.mch.chapter.id }
                        }
                    } else {
                        true
                    }
                }
        val places =
            if (limit == -1 && !viewType.isUpdates) {
                findOrders(foundList, updatePageCount, isSearch = query.isNotEmpty())
            } else {
                OrderPlaces()
            }
        val mangaList = places.entries ?: foundList
        val chaptersByManga =
            db
                .getChapters(mangaList.mapNotNull { it.manga.id }.distinct())
                .executeOnIO()
                .groupBy { it.manga_id }
        val pairs: List<Pair<MangaChapterHistory, Chapter>> =
            mangaList
                .mapNotNull {
                    val mangaChapters = chaptersByManga[it.manga.id].orEmpty()
                    val chapter: Chapter? =
                        when {
                            places.nextOf(it) != null -> {
                                val next = places.nextOf(it)!!.second
                                if (viewType.isHistory && next.id != it.chapter.id) {
                                    it.extraChapters = listOf(ChapterHistory(it.chapter, it.history)) + it.extraChapters
                                }
                                next
                            }
                            // If the chapter is read in history/all or this mch is for a newly added manga
                            (it.chapter.read && !viewType.isUpdates) || it.chapter.id == null -> {
                                val unreadChapterIsAlreadyInList by lazy {
                                    val fIndex = mangaList.indexOfFirst { item -> item.manga.id == it.manga.id }
                                    (
                                        updatePageCount && recentItems.any { item -> item.mch.manga.id == it.manga.id }
                                    ) ||
                                        fIndex < mangaList.indexOf(it)
                                }
                                if (viewType.isHistory && unreadChapterIsAlreadyInList) {
                                    it.chapter
                                } else {
                                    val nextChapter =
                                        getNextChapter(it.manga, mangaChapters)
                                            ?: if (showRead && it.chapter.id != null) it.chapter else null
                                    if (viewType.isHistory && nextChapter?.id in places.shownIds) {
                                        // It is there already, as what comes next in a reading order
                                        it.chapter
                                    } else {
                                        if (viewType.isHistory &&
                                            nextChapter?.id != null &&
                                            nextChapter.id != it.chapter.id
                                        ) {
                                            it.extraChapters = listOf(ChapterHistory(it.chapter, it.history)) +
                                                it.extraChapters
                                        }
                                        nextChapter
                                    }
                                }
                            }
                            // if in all view type and mch is a newly updated item
                            it.history.id == null && !viewType.isUpdates -> {
                                getFirstUpdatedChapter(it.manga, it.chapter, mangaChapters)
                                    ?: if ((showRead && it.chapter.id != null)) it.chapter else null
                            }
                            else -> it.chapter
                        }
                    if (chapter == null) {
                        if ((query.isNotEmpty() || !viewType.isAll) && it.chapter.id != null) {
                            Pair(it, it.chapter)
                        } else {
                            null
                        }
                    } else {
                        Pair(it, chapter)
                    }
                }.filter { (mch, chapter) ->
                    // Not twice, when it is new and also next in a reading order
                    !viewType.isAll || chapter.id !in places.shownIds || places.nextOf(mch) != null
                }

        fun item(
            pair: Pair<MangaChapterHistory, Chapter>,
            header: AbstractHeaderItem<*>?,
        ) = RecentMangaItem(pair.first, pair.second, header, places.orderOf(pair.first, pair.second))
        val newItems =
            if (query.isEmpty() && !isUngrouped) {
                val nChaptersItems =
                    pairs
                        .asSequence()
                        .filter { it.first.history.id == null && it.first.chapter.id != null }
                        .sortedWith { f1, f2 ->
                            if (abs(f1.second.date_fetch - f2.second.date_fetch) <=
                                TimeUnit.HOURS.toMillis(12)
                            ) {
                                f2.second.date_upload.compareTo(f1.second.date_upload)
                            } else {
                                f2.second.date_fetch.compareTo(f1.second.date_fetch)
                            }
                        }.take(4)
                        .map {
                            item(it, newChaptersHeader)
                        }.toMutableList()
                val cReadingItems =
                    pairs
                        .filter { it.first.history.id != null }
                        .take(9 - nChaptersItems.size)
                        .map {
                            item(it, continueReadingHeader)
                        }.toMutableList()
                if (nChaptersItems.isNotEmpty()) {
                    nChaptersItems.add(RecentMangaItem(header = newChaptersHeader))
                }
                if (cReadingItems.isNotEmpty()) {
                    cReadingItems.add(RecentMangaItem(header = continueReadingHeader))
                }
                val nAdditionsItems =
                    pairs
                        .filter { it.first.chapter.id == null }
                        .take(4)
                        .map { item(it, newAdditionsHeader) }
                listOf(nChaptersItems, cReadingItems, nAdditionsItems)
                    .sortedByDescending {
                        it
                            .firstOrNull()
                            ?.mch
                            ?.history
                            ?.last_read ?: 0L
                    }.flatten()
            } else {
                if (viewType.isUpdates) {
                    val map =
                        TreeMap<Date, MutableList<Pair<MangaChapterHistory, Chapter>>> { d1, d2 ->
                            d2.compareTo(d1)
                        }
                    val byDay = pairs.groupByTo(map) { getMapKey(it.first.history.last_read) }
                    byDay.flatMap {
                        val dateItem = DateItem(it.key, true)
                        val sortByFetched = preferences.sortFetchedTime().get()
                        it.value
                            .map { item -> RecentMangaItem(item.first, item.second, dateItem) }
                            .sortedByDescending { item ->
                                if (sortByFetched) item.date_fetch else item.date_upload
                            }
                    }
                } else {
                    pairs.map { item(it, null) }
                }
            }
        recentItems =
            if (isOnFirstPage || !updatePageCount) {
                newItems
            } else {
                recentItems + newItems
            }
        val newCount = itemCount + newItems.size + newItems.sumOf { it.mch.extraChapters.size } + extraCount
        val hasNewItems = newItems.isNotEmpty()
        if (updatePageCount &&
            (newCount < if (limit > 0) limit else 25) &&
            (viewType != RecentsViewType.GroupedAll || query.isNotEmpty()) &&
            limit != 0
        ) {
            runRecents(oldQuery, true, retryCount + 1, newCount, limit)
            return
        }
        if (limit == -1) {
            // Must be the whole accumulated list, not just newItems: setupExtraChapters() merges a
            // new page's chapters by mutating extraChapters in place on the item from the earlier
            // page (and dropping the new one), so those items' downloadInfo goes stale on every
            // page load. Passing only newItems leaves them with no status for the merged chapters.
            setDownloadedChapters(recentItems)
            withContext(Dispatchers.Main) {
                view?.showLists(recentItems, hasNewItems, shouldMoveToTop)
                isLoading = false
                shouldMoveToTop = false
            }
        }
    }

    /** Which entries go on in a reading order. Empty for who doesn't read any. */
    private class OrderPlaces(
        /** The entries to show instead of the ones that were found, or null when they stay the same */
        val entries: List<MangaChapterHistory>? = null,
        /** The lists that chapters were read in */
        private val orders: Map<Long, RecentOrder> = emptyMap(),
        /** What comes after a finished chapter in its list */
        private val next: Map<Long, Pair<RecentOrder, Chapter>> = emptyMap(),
        /** Chapters shown because they come next in a list */
        val shownIds: Set<Long?> = emptySet(),
    ) {
        fun nextOf(entry: MangaChapterHistory) = next[entry.chapter.id].takeIf { entry.history.id != null }

        fun orderOf(
            entry: MangaChapterHistory,
            shown: Chapter,
        ): RecentOrder? =
            nextOf(entry)?.first
                ?: orders[entry.chapter.id].takeIf { entry.history.id != null && shown.id == entry.chapter.id }
    }

    /** Kept while more pages are loaded, as every one of them can have entries of the same list */
    private var orderDetails = emptyMap<String, OrderDetails>()

    private suspend fun findOrders(
        found: List<MangaChapterHistory>,
        isMore: Boolean,
        isSearch: Boolean,
    ): OrderPlaces =
        withIOContext {
            if (!isMore) orderDetails = emptyMap()
            val readIn = OrderHistory(preferences.context).getAll()
            if (readIn.isEmpty()) return@withIOContext OrderPlaces()
            try {
                val library = OrderLibrary(preferences.context)
                if (library.findSource() == null) return@withIOContext OrderPlaces()
                findOrders(library, readIn, found, isMore, isSearch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Without it everything goes on in its own series
                Timber.e(e)
                OrderPlaces()
            }
        }

    private suspend fun findOrders(
        library: OrderLibrary,
        readIn: Map<Long, String>,
        found: List<MangaChapterHistory>,
        isMore: Boolean,
        isSearch: Boolean,
    ): OrderPlaces {
        val newest = OrderHistory.newest(readIn)
        val entries =
            if (viewType.isAll && !isSearch && !isMore) found + finishedSeries(newest.values, found) else found
        val read = entries.filter { it.history.id != null && it.chapter.id in readIn }
        if (read.isEmpty()) return OrderPlaces()

        val missing = read.mapNotNull { readIn[it.chapter.id] }.distinct() - orderDetails.keys
        orderDetails = orderDetails +
            library.load(missing.mapNotNull(library.store::get)).associateBy { it.order.id }

        val orders = HashMap<Long, RecentOrder>()
        val next = HashMap<Long, Pair<RecentOrder, Chapter>>()
        read.forEach { entry ->
            val chapterId = entry.chapter.id ?: return@forEach
            val details = orderDetails[readIn[chapterId]] ?: return@forEach
            if (details.issues.none { it.chapter?.id == chapterId }) return@forEach
            val order = RecentOrder(details.order.id, details.order.name, entry.manga)
            orders[chapterId] = order
            // The others were read before it, and would all go on with the same issue
            if (!entry.chapter.read || newest[order.id] != chapterId) return@forEach
            val issue = details.issueAfter(chapterId) ?: return@forEach
            val chapter = issue.chapter
            val manga = issue.manga
            val isShown =
                next.values.any { (_, other) -> other.id == chapter?.id } ||
                    (isMore && recentItems.any { it.chapter.id == chapter?.id }) ||
                    (viewType.isHistory && found.any { it.chapter.id == chapter?.id })
            next[chapterId] =
                if (issue.state == IssueState.READY && chapter != null && manga != null && !isShown) {
                    RecentOrder(order.id, order.name, manga) to chapter
                } else {
                    // The reader goes on from there once the next one is found
                    order to entry.chapter
                }
        }
        val advanced = next.filter { (chapterId, place) -> place.second.id != chapterId }
        val advancedManga = advanced.values.mapNotNull { it.first.manga.id }.toSet()
        val shown =
            entries.filter { entry ->
                val isAdded = entry !in found
                when {
                    entry.history.id == null -> true
                    // It would not be here without the reading order
                    isAdded -> entry.chapter.id in next
                    entry.chapter.id in next -> true
                    // The same comic is there already with what comes next in the reading order
                    else -> !viewType.isAll || isSearch || entry.manga.id !in advancedManga
                }
            }
        val before = recentItems.filter { isMore && it.order != null && it.chapter.id != it.mch.chapter.id }
        return OrderPlaces(
            shown.sortedAsFound(found),
            orders,
            next,
            advanced.values.map { it.second.id }.toSet() + before.map { it.chapter.id },
        )
    }

    /** All leaves out what is read completely, though a reading order goes on after the last chapter of a series */
    private fun finishedSeries(
        chapterIds: Collection<Long>,
        found: List<MangaChapterHistory>,
    ): List<MangaChapterHistory> {
        val foundManga = found.filter { it.history.id != null }.map { it.manga.id }.toSet()
        return chapterIds.toList().takeLast(MAX_FINISHED).mapNotNull { chapterId ->
            val chapter = db.getChapter(chapterId).executeAsBlocking()?.takeIf { it.read } ?: return@mapNotNull null
            val mangaId = chapter.manga_id?.takeIf { it !in foundManga } ?: return@mapNotNull null
            val history =
                db
                    .getHistoryByMangaId(mangaId)
                    .executeAsBlocking()
                    .maxByOrNull { it.last_read }
                    ?.takeIf { it.chapter_id == chapterId && it.last_read > 0 && it.id != null } ?: return@mapNotNull null
            val manga = db.getManga(mangaId).executeAsBlocking() ?: return@mapNotNull null
            MangaChapterHistory(manga, chapter, history)
        }
    }

    /** Puts what was added to [found] where it belongs by the time it was read */
    private fun List<MangaChapterHistory>.sortedAsFound(found: List<MangaChapterHistory>): List<MangaChapterHistory> {
        val (kept, added) = partition { it in found }
        val sorted = kept.toMutableList()
        added.forEach { entry ->
            val position = sorted.indexOfFirst { it.history.last_read < entry.history.last_read }
            sorted.add(if (position == -1) sorted.size else position, entry)
        }
        return sorted
    }

    private fun setupExtraChapters(
        existingItem: RecentMangaItem?,
        chapters: List<ChapterHistory>,
        sort: Comparator<ChapterHistory>,
    ): Triple<MutableList<ChapterHistory>, Chapter?, Int> {
        var extraCount = 0
        val firstChapter: Chapter
        var sortedChapters: MutableList<ChapterHistory>
        val reverseRead = !viewType.isHistory
        if (existingItem != null) {
            extraCount += chapters.size
            val newChapters = existingItem.mch.extraChapters + chapters
            sortedChapters = newChapters.sortedWith(sort).toMutableList()
            sortedChapters =
                (
                    sortedChapters.filter { !it.read } +
                        sortedChapters
                            .filter { it.read }
                            .run { if (reverseRead) reversed() else this }
                ).toMutableList()
            existingItem.mch.extraChapters = sortedChapters
            return Triple(mutableListOf(), null, extraCount)
        }
        if (chapters.size == 1) {
            firstChapter = chapters.first()
            sortedChapters = mutableListOf()
        } else {
            sortedChapters = chapters.sortedWith(sort).toMutableList()
            firstChapter = sortedChapters.firstOrNull { !it.read }
                ?: sortedChapters.run { if (reverseRead) last() else first() }
            sortedChapters.last()
            sortedChapters.remove(firstChapter)
            sortedChapters =
                (
                    sortedChapters.filter { !it.read } +
                        sortedChapters
                            .filter { it.read }
                            .run { if (reverseRead) reversed() else this }
                ).toMutableList()
        }
        return Triple(sortedChapters, firstChapter, extraCount)
    }

    private fun getNextChapter(
        manga: Manga,
        chapters: List<Chapter>,
    ): Chapter? = ChapterSort(manga, chapterFilter, preferences).getNextUnreadChapter(chapters, false)

    private fun getFirstUpdatedChapter(
        manga: Manga,
        chapter: Chapter,
        chapters: List<Chapter>,
    ): Chapter? =
        chapters
            .filterChaptersByScanlators(manga)
            .sortedWith(ChapterSort(manga, chapterFilter, preferences).sortComparator(true))
            .find {
                !it.read && abs(it.date_fetch - chapter.date_fetch) <= TimeUnit.HOURS.toMillis(12)
            }

    override fun onDestroy() {
        super.onDestroy()
        downloadManager.removeListener(this)
        lastRecents = recentItems
        lastRecentsType = viewType
    }

    fun toggleGroupRecents(
        pref: RecentsViewType,
        updatePref: Boolean = true,
        getRecents: Boolean = true,
    ) {
        if (updatePref) {
            preferences.recentsViewType().set(pref.mainValue)
        }
        viewType = pref
        if (getRecents) {
            resetOffsets()
            getRecents()
        }
    }

    /**
     * Finds and assigns the list of downloaded chapters.
     *
     * @param chapters the list of chapter from the database.
     */
    private fun setDownloadedChapters(chapters: List<RecentMangaItem>) {
        for (item in chapters.filter { it.chapter.id != null }) {
            if (downloadManager.isChapterDownloaded(item.chapter, item.shownManga)) {
                item.status = Download.State.DOWNLOADED
            } else if (downloadManager.hasQueue()) {
                item.download = downloadManager.queue.find { it.chapter.id == item.chapter.id }
                item.status = item.download?.status ?: Download.State.default
            } else if (!downloadManager.isCacheInitialized) {
                item.status = Download.State.PENDING
            } else {
                item.status = Download.State.NOT_DOWNLOADED
            }

            item.downloadInfo =
                item.mch.extraChapters.map { chapter ->
                    val downloadInfo = RecentMangaItem.DownloadInfo()
                    downloadInfo.chapterId = chapter.id
                    if (downloadManager.isChapterDownloaded(chapter, item.mch.manga)) {
                        downloadInfo.status = Download.State.DOWNLOADED
                    } else if (downloadManager.hasQueue()) {
                        downloadInfo.download = downloadManager.queue.find { it.chapter.id == chapter.id }
                        downloadInfo.status = downloadInfo.download?.status ?: Download.State.default
                    } else if (!downloadManager.isCacheInitialized) {
                        downloadInfo.status = Download.State.PENDING
                    } else {
                        downloadInfo.status = Download.State.NOT_DOWNLOADED
                    }
                    downloadInfo
                }
        }
    }

    override fun updateDownload(download: Download) {
        recentItems
            .find {
                download.chapter.id == it.chapter.id ||
                    download.chapter.id in it.mch.extraChapters.map { ch -> ch.id }
            }?.apply {
                if (chapter.id != download.chapter.id) {
                    val downloadInfo =
                        downloadInfo.find { it.chapterId == download.chapter.id }
                            ?: return@apply
                    downloadInfo.download = download
                } else {
                    this.download = download
                }
            }
        presenterScope.launchUI { view?.updateChapterDownload(download) }
    }

    override fun updateDownloads() {
        presenterScope.launch {
            setDownloadedChapters(recentItems)
            withContext(Dispatchers.Main) {
                view?.showLists(recentItems, true)
                view?.updateDownloadStatus(!downloadManager.isPaused())
            }
        }
    }

    private fun downloadStatusChanged(downloading: Boolean) {
        presenterScope.launchUI {
            view?.updateDownloadStatus(downloading)
        }
    }

    private fun onUpdateManga(mangaId: Long?) {
        when (mangaId) {
            null -> {
                presenterScope.launchUI { view?.setRefreshing(false) }
            }
            LibraryUpdateJob.STARTING_UPDATE_SOURCE -> {
                presenterScope.launchUI { view?.setRefreshing(true) }
            }
            else -> {
                getRecents()
            }
        }
    }

    /**
     * Deletes the given list of chapter.
     * @param chapter the chapter to delete.
     */
    fun deleteChapter(
        chapter: Chapter,
        manga: Manga,
        update: Boolean = true,
    ) {
        val source = Injekt.get<SourceManager>().getOrStub(manga.source)
        launchIO {
            downloadManager.deleteChapters(listOf(chapter), manga, source, true)
        }
        if (update) {
            val item =
                recentItems.find {
                    chapter.id == it.chapter.id ||
                        chapter.id in it.mch.extraChapters.map { ch -> ch.id }
                } ?: return
            item.apply {
                if (chapter.id != item.chapter.id) {
                    val extraChapter = mch.extraChapters.find { it.id == chapter.id } ?: return@apply
                    val downloadInfo = downloadInfo.find { it.chapterId == chapter.id } ?: return@apply
                    if (extraChapter.bookmark && !preferences.removeBookmarkedChapters().get()) {
                        return@apply
                    }
                    downloadInfo.status = Download.State.NOT_DOWNLOADED
                    downloadInfo.download = null
                } else {
                    if (chapter.bookmark && !preferences.removeBookmarkedChapters().get()) {
                        return@apply
                    }
                    status = Download.State.NOT_DOWNLOADED
                    download = null
                }
            }

            view?.showLists(recentItems, true)
        }
    }

    /**
     * Get date as time key
     *
     * @param date desired date
     * @return date as time key
     */
    private fun getMapKey(date: Long): Date {
        val cal = Calendar.getInstance()
        cal.time = Date(date)
        cal[Calendar.HOUR_OF_DAY] = 0
        cal[Calendar.MINUTE] = 0
        cal[Calendar.SECOND] = 0
        cal[Calendar.MILLISECOND] = 0
        return cal.time
    }

    /**
     * Downloads the given list of chapters with the manager.
     * @param chapter the chapter to download.
     */
    fun downloadChapter(
        manga: Manga,
        chapter: Chapter,
    ) {
        downloadManager.downloadChapters(manga, listOf(chapter))
    }

    fun startDownloadChapterNow(chapter: Chapter) {
        downloadManager.startDownloadNow(chapter)
    }

    /**
     * Mark the selected chapter list as read/unread.
     * @param read whether to mark chapters as read or unread.
     */
    fun markChapterRead(
        chapter: Chapter,
        read: Boolean,
        lastRead: Int? = null,
        pagesLeft: Int? = null,
    ) {
        presenterScope.launch(Dispatchers.IO) {
            chapter.apply {
                this.read = read
                if (!read) {
                    last_page_read = lastRead ?: 0
                    pages_left = pagesLeft ?: 0
                }
            }
            db.updateChaptersProgress(listOf(chapter)).executeAsBlocking()
            getRecents()
        }
    }

    // History

    /**
     * Reset last read of chapter to 0L
     * @param history history belonging to chapter
     */
    fun removeFromHistory(history: History) {
        history.last_read = 0L
        history.time_read = 0L
        db.upsertHistoryLastRead(history).executeAsBlocking()
        getRecents()
    }

    /**
     * Removes all chapters belonging to manga from history.
     * @param mangaId id of manga
     */
    fun removeAllFromHistory(mangaId: Long) {
        val history = db.getHistoryByMangaId(mangaId).executeAsBlocking()
        history.forEach {
            it.last_read = 0L
            it.time_read = 0L
        }
        db.upsertHistoryLastRead(history).executeAsBlocking()
        getRecents()
    }

    fun requestNext() {
        if (!isLoading) {
            isLoading = true
            getRecents(true)
        }
    }

    fun deleteAllHistory() {
        presenterScope.launchIO {
            db.deleteHistory().executeAsBlocking()
            withUIContext {
                view?.activity?.toast(R.string.clear_history_completed)
                getRecents()
            }
        }
    }

    enum class GroupType {
        BySeries,
        ByWeek,
        ByDay,
        Never,
        ;

        val isByTime get() = this == ByWeek || this == ByDay
    }

    companion object {
        private var lastRecents: List<RecentMangaItem>? = null
        private var lastRecentsType: RecentsViewType? = null

        fun onLowMemory() {
            lastRecents = null
            lastRecentsType = null
        }

        const val ENDLESS_LIMIT = 50
        const val SHORT_LIMIT = 25

        private const val MAX_FINISHED = 10

        suspend fun getRecentManga(
            includeRead: Boolean = false,
            customAmount: Int = 0,
        ): List<Pair<Manga, Long>> {
            val presenter = RecentsPresenter()
            presenter.viewType = RecentsViewType.UngroupedAll
            presenter.runRecents(
                updatePageCount = customAmount > 0,
                limit = (customAmount * 1.5).roundToInt(),
                includeReadAnyway = includeRead,
            )
            return presenter.recentItems
                .filter { it.mch.manga.id != null }
                .map { it.mch.manga to it.mch.history.last_read }
        }
    }
}
