package eu.kanade.tachiyomi.ui.readingorder

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.comics.ComicTitles
import eu.kanade.tachiyomi.data.readingorder.OrderComic
import eu.kanade.tachiyomi.data.readingorder.OrderEntry
import eu.kanade.tachiyomi.data.readingorder.OrderLibrary
import eu.kanade.tachiyomi.data.readingorder.OrderSeries
import eu.kanade.tachiyomi.data.readingorder.ReadingOrder
import eu.kanade.tachiyomi.data.readingorder.SeriesRecord
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.main.FloatingSearchInterface
import eu.kanade.tachiyomi.util.system.materialAlertDialog
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.view.activityBinding
import eu.kanade.tachiyomi.util.view.setOnQueryTextChangeListener
import eu.kanade.tachiyomi.widget.EmptyView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber

/** Lets the user say which BatCave comic, and if needed which chapter of it, an issue of a list is */
class OrderPickController(
    bundle: Bundle,
) : BaseOrderController(bundle),
    FloatingSearchInterface {
    constructor(orderId: String, position: Int) : this(bundleOf(KEY_ORDER to orderId, KEY_POSITION to position))

    private var order: ReadingOrder? = null
    private var comics = emptyList<OrderComic>()
    private var isSearched = false
    private var work: Job? = null

    private val entry: OrderEntry?
        get() = order?.entries?.getOrNull(args.getInt(KEY_POSITION))

    private val series: OrderSeries?
        get() = entry?.let { wanted -> order?.series()?.find { it.key == wanted.seriesKey } }

    override fun getTitle(): String? = activity?.getString(R.string.order_choose)

    override fun getSearchTitle(): String? = view?.context?.getString(R.string.order_pick_search)

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        run {
            order = withIOContext { library.store.get(args.getString(KEY_ORDER).orEmpty()) }
            val series = series ?: return@run
            comics = withIOContext { library.store.series[series.key] }?.options.orEmpty()
            show()
            if (comics.isEmpty()) search(queryOf(series))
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
                        val text = if (library.isSourceMissing) R.string.order_open_extensions else R.string.order_open_batcave
                        val action = EmptyView.Action(text) { openBatCave() }
                        binding.emptyView.show(R.drawable.ic_warning_white_24dp, describe(e), listOf(action))
                    } else {
                        activity?.toast(describe(e))
                    }
                }
                binding.progress.isVisible = false
            }
    }

    /** Without what is in brackets, which BatCave seldom has in a name */
    private fun queryOf(series: OrderSeries): String = ComicTitles.query(series.name.replace(Regex("""\s*\([^)]*\)"""), ""))

    private suspend fun search(query: String) {
        isSearched = true
        comics = library.search(query).first.map { OrderComic(it.url, it.title, it.thumbnail_url) }
        show()
        if (comics.isEmpty()) binding.emptyView.show(R.drawable.ic_search_24dp, R.string.no_results_found)
    }

    private fun show() {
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
        adapter?.submitList(listOf(header) + rows)
        showFab(
            context.getString(R.string.order_pick_search).takeIf { !isSearched },
            R.drawable.ic_search_24dp,
        ) { run { search(queryOf(series)) } }
    }

    override fun onHeaderAction(id: String) {
        val order = order ?: return
        val key = entry?.seriesKey ?: return
        library.store.changeIssues(order.entries.filter { it.seriesKey == key }.map { it.issueKey }) { it.copy(isSkipped = true) }
        router.popController(this)
    }

    override fun onItemClick(id: String) {
        val comic = comics.find { it.url == id } ?: return
        val series = series ?: return
        val entry = entry ?: return
        run {
            val sManga =
                SManga.create().apply {
                    url = comic.url
                    title = comic.title
                    thumbnail_url = comic.cover
                }
            val chapters = library.getChapters(sManga)
            val numbers = OrderLibrary.numbered(chapters).keys
            when {
                chapters.isEmpty() -> activity?.toast(R.string.order_pick_empty)
                entry.number in numbers -> {
                    library.save(sManga, chapters)
                    val record = SeriesRecord(comic.copy(issues = numbers.size), isChosen = true, checkedAt = System.currentTimeMillis())
                    withIOContext {
                        library.store.setSeries(series.key, record)
                        library.store.changeIssues(
                            listOf(entry.issueKey),
                        ) { it.copy(comicUrl = null, chapterUrl = null, isSkipped = false) }
                        library.settle()
                    }
                    router.popController(this@OrderPickController)
                }
                else -> chooseChapter(entry, sManga, chapters)
            }
        }
    }

    /** For an issue that goes by another name on BatCave, such as one of its Free Comic Book Day comics */
    private fun chooseChapter(
        entry: OrderEntry,
        comic: SManga,
        chapters: List<SChapter>,
    ) {
        val activity = activity ?: return
        activity
            .materialAlertDialog()
            .setTitle(activity.getString(R.string.order_pick_issue, entry.title))
            .setItems(chapters.map { it.name }.toTypedArray()) { _, index ->
                run {
                    library.save(comic, chapters)
                    withIOContext {
                        library.store.changeIssues(listOf(entry.issueKey)) {
                            it.copy(comicUrl = comic.url, chapterUrl = chapters[index].url, isSkipped = false)
                        }
                        library.settle()
                    }
                    router.popController(this@OrderPickController)
                }
            }.setNegativeButton(android.R.string.cancel, null)
            .show()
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

    private companion object {
        const val KEY_ORDER = "order"
        const val KEY_POSITION = "position"
        const val ID_HEADER = ":header"
    }
}
