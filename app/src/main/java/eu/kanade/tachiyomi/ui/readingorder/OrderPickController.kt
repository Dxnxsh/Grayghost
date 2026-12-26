package eu.kanade.tachiyomi.ui.readingorder

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.comics.ComicTitles
import eu.kanade.tachiyomi.data.locg.LocgPlan
import eu.kanade.tachiyomi.data.readingorder.ComicPlace
import eu.kanade.tachiyomi.data.readingorder.IssueSuggestion
import eu.kanade.tachiyomi.data.readingorder.OrderComic
import eu.kanade.tachiyomi.data.readingorder.OrderEntry
import eu.kanade.tachiyomi.data.readingorder.OrderLibrary
import eu.kanade.tachiyomi.data.readingorder.OrderSeries
import eu.kanade.tachiyomi.data.readingorder.ReadingOrder
import eu.kanade.tachiyomi.data.readingorder.Suggestion
import eu.kanade.tachiyomi.data.readingorder.SuggestionReason
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.main.FloatingSearchInterface
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.view.activityBinding
import eu.kanade.tachiyomi.util.view.setOnQueryTextChangeListener
import eu.kanade.tachiyomi.widget.EmptyView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber

/** Lets the user say which comic of an extension, and if needed which chapter of it, an issue of a list is */
class OrderPickController(
    bundle: Bundle,
) : BaseOrderController(bundle),
    FloatingSearchInterface {
    constructor(orderId: String, position: Int) : this(bundleOf(KEY_ORDER to orderId, KEY_POSITION to position))

    private var order: ReadingOrder? = null
    private var comics = emptyList<OrderComic>()
    private var isSearched = false

    /** BatCave first, which is the only one that is searched by itself elsewhere */
    private var sources = emptyList<CatalogueSource>()
    private var source: CatalogueSource? = null
    private val sourceId get() = source?.let(library::idOf)
    private var choice: Choice? = null
    private var work: Job? = null

    private val entry: OrderEntry?
        get() = order?.entries?.getOrNull(args.getInt(KEY_POSITION))

    private val series: OrderSeries?
        get() = entry?.let { wanted -> order?.series()?.find { it.key == wanted.seriesKey } }

    override fun getTitle(): String? = activity?.getString(R.string.order_choose)

    override fun getSearchTitle(): String? = view?.context?.getString(R.string.search)

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        run {
            order = withIOContext { library.store.get(args.getString(KEY_ORDER).orEmpty()) }
            val series = series ?: return@run
            sources = library.getSources()
            source = sources.find { library.idOf(it) == library.lastPicked } ?: sources.firstOrNull()
            val options = withIOContext { library.store.series[series.key] }?.options.orEmpty()
            // They were found on BatCave
            if (options.isNotEmpty() && library.findSource() != null) source = library.findSource()
            comics = options.takeIf { sourceId == null }.orEmpty()
            show()
            if (source == null) {
                showNoSource()
            } else if (comics.isEmpty()) {
                search(queryOf(series))
            }
        }
    }

    private fun run(block: suspend () -> Unit) {
        work?.cancel()
        binding.emptyView.hide()
        binding.progress.isVisible = true
        work =
            viewScope.launch {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e)
                    if (comics.isEmpty()) {
                        binding.emptyView.show(R.drawable.ic_warning_white_24dp, describe(e), listOfNotNull(openAction()))
                    } else {
                        activity?.toast(describe(e))
                    }
                }
                binding.progress.isVisible = false
            }
    }

    private fun showNoSource() {
        val action = EmptyView.Action(R.string.order_open_extensions) { openExtensions() }
        binding.emptyView.show(R.drawable.ic_warning_white_24dp, R.string.order_pick_no_source, listOf(action))
    }

    /** The site may want to check the browser */
    private fun openAction(): EmptyView.Action? {
        val source = source as? HttpSource ?: return null
        if (sourceId == null) return EmptyView.Action(R.string.order_open_batcave) { openBatCave() }
        return EmptyView.Action(R.string.open_in_webview) {
            val context = activity ?: return@Action
            startActivity(WebViewActivity.newIntent(context, source.baseUrl, source.id, source.name))
        }
    }

    override fun onChip(
        id: String,
        index: Int,
    ) {
        val series = series ?: return
        val chosen = sources.getOrNull(index) ?: return
        if (chosen.id == source?.id) return
        source = chosen
        comics = emptyList()
        run {
            show()
            search(queryOf(series))
        }
    }

    /** Without what is in brackets, which sites seldom have in a name */
    private fun queryOf(series: OrderSeries): String = ComicTitles.query(series.name.replace(Regex("""\s*\([^)]*\)"""), ""))

    private suspend fun search(query: String) {
        isSearched = true
        choice = null
        val source = sourceId
        if (this.source == null) return showNoSource()
        comics = library.search(query, sourceId = source).first.map { OrderComic(it.url, it.title, it.thumbnail_url, source = source) }
        show()
        if (comics.isEmpty()) binding.emptyView.show(R.drawable.ic_search_24dp, R.string.no_results_found)
    }

    private fun show() {
        choice?.let { return showChoice(it) }
        val series = series ?: return
        val context = binding.root.context
        val numbers = series.numbers.joinToString(", ") { "#$it" }
        val name = series.volume?.let { "${series.name} ($it)" } ?: series.name
        val header =
            OrderRow.Header(
                id = ID_HEADER,
                title = context.getString(R.string.order_pick_title, name),
                description = context.getString(R.string.order_pick_needed, numbers),
                action = context.getString(R.string.order_pick_skip),
            )
        val rows =
            comics.map { comic ->
                val issues = comic.issues.takeIf { it > 0 }?.let { context.resources.getQuantityString(R.plurals.order_issues, it, it) }
                OrderRow.Item(
                    id = comic.url,
                    title = comic.title,
                    description = listOfNotNull(issues, comic.author).joinToString(" · "),
                    cover = coverOf(comic),
                )
            }
        val chips =
            OrderRow.Chips(ID_SOURCES, namesOf(sources), sources.indexOfFirst { it.id == source?.id }).takeIf { sources.size > 1 }
        adapter?.submitList(listOfNotNull(header, chips) + rows)
        showFab(
            context.getString(R.string.order_pick_search, source?.name).takeIf { !isSearched && source != null },
            R.drawable.ic_search_24dp,
        ) { run { search(queryOf(series)) } }
    }

    override fun onHeaderAction(id: String) {
        if (id == ID_CHOICE) return run { showFirstPages() }
        val order = order ?: return
        val key = entry?.seriesKey ?: return
        library.store.changeIssues(order.entries.filter { it.seriesKey == key }.map { it.issueKey }) { it.copy(isSkipped = true) }
        router.popController(this)
    }

    override fun onItemClick(id: String) {
        choice?.let { choice ->
            choice.chapters.find { it.url == id }?.let { pick(choice, it) }
            return
        }
        val comic = comics.find { it.url == id } ?: return
        val entry = entry ?: return
        run {
            val sManga =
                SManga.create().apply {
                    url = comic.url
                    title = comic.title
                    thumbnail_url = comic.cover
                }
            val chapters = library.getChapters(sManga, comic.source)
            val numbers = OrderLibrary.numbered(chapters, comic.title.takeIf { comic.source != null }).keys
            when {
                chapters.isEmpty() -> activity?.toast(R.string.order_pick_empty)
                entry.number in numbers -> {
                    library.choose(entry, comic, chapters)
                    library.lastPicked = comic.source
                    router.popController(this@OrderPickController)
                }
                else -> chooseChapter(entry, sManga, comic.source, chapters)
            }
        }
    }

    /** For an issue that goes by another name at its source, such as one of its Free Comic Book Day comics */
    private suspend fun chooseChapter(
        entry: OrderEntry,
        comic: SManga,
        source: Long?,
        chapters: List<SChapter>,
    ) {
        val order = order ?: return
        val place = ComicPlace(source, comic.url)
        val records = withIOContext { library.store.issues }
        val usedFor =
            order.entries
                .filter { it.issueKey != entry.issueKey }
                .mapNotNull { other ->
                    val record = records[other.issueKey]?.takeIf { ComicPlace.of(it, null) == place }
                    record?.chapterUrl?.let { it to other }
                }.toMap()
        choice = Choice(comic, source, chapters, chapters.map { usedFor[it.url] })
        show()
        binding.recycler.scrollToPosition(0)
        val suggestion = suggest(entry, comic.title, chapters.map { it.name }, choice?.used.orEmpty())
        choice = choice?.copy(suggestion = suggestion, isChecked = true)
        show()
    }

    /** It is only a help, so without an answer from the database there is just none */
    private suspend fun suggest(
        entry: OrderEntry,
        comic: String,
        names: List<String>,
        used: Set<Int>,
    ): Suggestion? {
        val wanted = series?.numbers?.size ?: 0
        IssueSuggestion.byElimination(names, used, wanted)?.let { return it }
        if (names.size < 2) return null
        IssueSuggestion.byList(entry, comic, names, used)?.let { return it }
        return try {
            withIOContext {
                val gcd = LocgPlan(binding.root.context.applicationContext).gcd(isKeptOnly = false)
                IssueSuggestion.byName(entry, names, used, gcd.findNames(entry.series))
                    ?: IssueSuggestion.byStory(names, used, gcd.findStories(entry.series, entry.volume, entry.number))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e)
            null
        }
    }

    private fun showChoice(choice: Choice) {
        val entry = entry ?: return
        val context = binding.root.context
        val header =
            OrderRow.Header(
                id = ID_CHOICE,
                title =
                    if (entry.year != null && entry.year.toString() !in entry.title) {
                        context.getString(R.string.order_pick_issue_year, entry.title, entry.year)
                    } else {
                        context.getString(R.string.order_pick_issue, entry.title)
                    },
                description = choice.comic.title,
                status =
                    when {
                        !choice.isChecked -> context.getString(R.string.order_pick_checking)
                        choice.suggestion == null -> context.getString(R.string.order_pick_no_suggestion)
                        else -> ""
                    },
                action = context.getString(R.string.order_pick_first_pages).takeIf { choice.isChecked && choice.pages.isEmpty() },
            )
        val labels = IssueSuggestion.labels(choice.chapters.map { it.name })
        val rows =
            choice.sorted.map { index ->
                val chapter = choice.chapters[index]
                val used = choice.usedFor[index]
                val reason = choice.suggestion?.takeIf { it.index == index }?.reason
                OrderRow.Item(
                    id = chapter.url,
                    title = labels[index],
                    description =
                        when {
                            reason != null -> context.getString(R.string.order_pick_suggested, describe(reason))
                            used != null -> context.getString(R.string.order_pick_used, "#${used.number}")
                            else -> ""
                        },
                    // Not the address of a comic, so that it isn't kept as the cover of one
                    cover = choice.pages[chapter.url]?.let { OrderCover(chapter.url, chapter.name, it, choice.source ?: library.sourceId) },
                    hasCover = choice.pages.isNotEmpty(),
                    mark = if (reason != null) R.drawable.ic_check_24dp else 0,
                    isDimmed = used != null,
                )
            }
        adapter?.submitList(listOf(header) + rows)
        showFab(null, R.drawable.ic_search_24dp) {}
    }

    private fun describe(reason: SuggestionReason): String {
        val context = binding.root.context
        return when (reason) {
            is SuggestionReason.Name -> context.getString(R.string.order_pick_by_name, reason.name, reason.year)
            is SuggestionReason.Story -> context.getString(R.string.order_pick_by_story, reason.title)
            is SuggestionReason.Listed -> context.getString(R.string.order_pick_by_list, reason.name)
            SuggestionReason.OnlyOneLeft -> context.getString(R.string.order_pick_only_left)
        }
    }

    /** Each takes a request to the site, so this is only done when asked for, and not for a long list */
    private suspend fun showFirstPages() {
        val start = choice ?: return
        start.sorted.take(MAX_PAGES).map { start.chapters[it] }.forEach { chapter ->
            val page = library.getFirstPage(chapter, start.source) ?: return@forEach
            choice = choice?.let { it.copy(pages = it.pages + (chapter.url to page)) }
            show()
        }
    }

    private fun pick(
        choice: Choice,
        chapter: SChapter,
    ) {
        val entry = entry ?: return
        run {
            library.save(choice.comic, choice.chapters, choice.source)
            library.lastPicked = choice.source
            withIOContext {
                library.store.changeIssues(listOf(entry.issueKey)) {
                    it.copy(comicUrl = choice.comic.url, comicSource = choice.source, chapterUrl = chapter.url, isSkipped = false)
                }
                library.settle()
            }
            router.popController(this@OrderPickController)
        }
    }

    /** Back from the chapters to the comics */
    override fun handleBack(): Boolean {
        if (choice == null) return super.handleBack()
        work?.cancel()
        binding.progress.isVisible = false
        choice = null
        show()
        return true
    }

    override fun onCreateOptionsMenu(
        menu: Menu,
        inflater: MenuInflater,
    ) {
        val toolbar = activityBinding?.searchToolbar ?: return
        toolbar.searchQueryHint = getSearchTitle()
        setOnQueryTextChangeListener(toolbar.searchView, onlyOnSubmit = true) { query ->
            if (!query.isNullOrBlank()) run { search(query.trim()) }
            true
        }
    }

    /** The chapters of a comic, one of which is the issue */
    private data class Choice(
        val comic: SManga,
        val source: Long?,
        val chapters: List<SChapter>,
        /** The issue of the list that each one was already chosen for */
        val usedFor: List<OrderEntry?>,
        val suggestion: Suggestion? = null,
        val isChecked: Boolean = false,
        /** Addresses of the first pages by the chapter's */
        val pages: Map<String, String> = emptyMap(),
    ) {
        val used: Set<Int> = usedFor.indices.filterTo(HashSet()) { usedFor[it] != null }

        /** The suggestion first and what is taken last */
        val sorted: List<Int> =
            chapters.indices.sortedBy {
                if (it == suggestion?.index) {
                    0
                } else if (it in used) {
                    2
                } else {
                    1
                }
            }
    }

    private companion object {
        const val KEY_ORDER = "order"
        const val KEY_POSITION = "position"
        const val ID_HEADER = ":header"
        const val ID_SOURCES = ":sources"
        const val ID_CHOICE = ":choice"
        const val MAX_PAGES = 8
    }
}
