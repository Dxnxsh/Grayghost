package eu.kanade.tachiyomi.ui.readingorder

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.readingorder.IssueSuggestion
import eu.kanade.tachiyomi.data.readingorder.OrderComic
import eu.kanade.tachiyomi.data.readingorder.OwnList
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
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Adds issues to a list of the user's own, from the library or anything an extension finds */
class OrderAddController(
    bundle: Bundle,
) : BaseOrderController(bundle),
    FloatingSearchInterface {
    constructor(orderId: String) : this(bundleOf(KEY_ORDER to orderId))

    /** Only the issues of [manga]. Which list they go to is asked at the end. */
    constructor(manga: Manga) : this(bundleOf(KEY_MANGA to manga.id))

    private val db: DatabaseHelper = Injekt.get()
    private val orderId: String? = bundle.getString(KEY_ORDER)
    private val mangaId: Long? = bundle.getLong(KEY_MANGA).takeIf { it != 0L }

    private var sources = emptyList<CatalogueSource>()

    /** Null for the library */
    private var source: CatalogueSource? = null
    private var saved = emptyList<OrderComic>()
    private var comics = emptyList<OrderComic>()
    private var query = ""
    private var picking: Picking? = null
    private var work: Job? = null

    override fun getTitle(): String? = activity?.getString(if (orderId == null) R.string.order_add_to else R.string.order_add_issues)

    override fun getSearchTitle(): String? = query.ifEmpty { view?.context?.getString(R.string.order_search_comics) }

    /** There is nothing to search for when the comic is known */
    override fun showFloatingBar() = mangaId == null

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        if (picking != null || comics.isNotEmpty()) {
            binding.progress.isVisible = false
            return show()
        }
        run {
            if (mangaId != null) {
                val manga = withIOContext { db.getManga(mangaId).executeAsBlocking() } ?: return@run
                return@run open(comicOf(manga))
            }
            sources = library.getSources()
            saved =
                withIOContext { db.getFavoriteMangas().executeAsBlocking() }
                    .sortedBy { it.title.lowercase() }
                    .map(::comicOf)
            if (saved.isEmpty()) source = sources.find { library.idOf(it) == library.lastPicked } ?: sources.firstOrNull()
            search()
        }
    }

    private fun comicOf(manga: Manga) =
        OrderComic(manga.url, manga.title, manga.thumbnail_url, source = manga.source.takeIf { it != library.sourceId })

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
                    if (comics.isEmpty() && picking == null) {
                        binding.emptyView.show(R.drawable.ic_warning_white_24dp, describe(e), listOfNotNull(openAction()))
                    } else {
                        activity?.toast(describe(e))
                    }
                }
                binding.progress.isVisible = false
            }
    }

    /** The site may want to check the browser */
    private fun openAction(): EmptyView.Action? {
        val source = source as? HttpSource ?: return null
        return EmptyView.Action(R.string.open_in_webview) {
            val context = activity ?: return@Action
            startActivity(WebViewActivity.newIntent(context, source.baseUrl, source.id, source.name))
        }
    }

    private suspend fun search() {
        picking = null
        val source = source
        comics = emptyList()
        if (source == null) {
            comics = saved.filter { it.title.contains(query, ignoreCase = true) }
        } else if (query.isNotEmpty()) {
            show()
            val id = library.idOf(source)
            comics =
                library
                    .search(query, sourceId = id)
                    .first
                    .distinctBy { it.url }
                    .map { OrderComic(it.url, it.title, it.thumbnail_url, source = id) }
        }
        show()
        if (comics.isNotEmpty()) return
        when {
            source == null && sources.isEmpty() -> {
                val action = EmptyView.Action(R.string.order_open_extensions) { openExtensions() }
                binding.emptyView.show(R.drawable.ic_warning_white_24dp, R.string.order_pick_no_source, listOf(action))
            }
            source != null && query.isEmpty() ->
                binding.emptyView.show(R.drawable.ic_search_24dp, binding.root.context.getString(R.string.order_search_in, source.name))
            else -> binding.emptyView.show(R.drawable.ic_search_24dp, R.string.no_results_found)
        }
    }

    private fun show() {
        picking?.let { return showIssues(it) }
        val context = binding.root.context
        val names = listOf(context.getString(R.string.library)) + namesOf(sources)
        val chips = OrderRow.Chips(ID_SOURCES, names, sources.indexOfFirst { it.id == source?.id } + 1)
        val rows = comics.map { OrderRow.Item(id = "${it.source}|${it.url}", title = it.title, description = "", cover = coverOf(it)) }
        adapter?.submitList(listOf(chips) + rows)
        showFab(null, R.drawable.ic_add_24dp) {}
    }

    private fun showIssues(picking: Picking) {
        val context = binding.root.context
        val header =
            OrderRow.Header(
                id = ID_ISSUES,
                title = picking.comic.title,
                description = context.getString(R.string.order_add_issues_info),
                action = context.getString(if (picking.isAllChosen) R.string.order_select_none else R.string.select_all),
            )
        val rows =
            picking.chapters.mapIndexed { index, chapter ->
                val isThere = chapter.url in picking.added
                OrderRow.Item(
                    id = chapter.url,
                    title = picking.labels[index],
                    description = if (isThere) context.getString(R.string.order_in_list) else "",
                    hasCover = false,
                    mark =
                        when {
                            isThere -> R.drawable.ic_check_24dp
                            chapter.url in picking.chosen -> R.drawable.ic_check_box_24dp
                            else -> R.drawable.ic_check_box_outline_blank_24dp
                        },
                    isDimmed = isThere,
                    canHold = !isThere,
                )
            }
        adapter?.submitList(listOf(header) + rows)
        val count = picking.chosen.size
        val add = context.resources.getQuantityString(R.plurals.order_add_count, count, count)
        showFab(add.takeIf { count > 0 }, R.drawable.ic_add_24dp) { add() }
    }

    override fun onChip(
        id: String,
        index: Int,
    ) {
        val chosen = sources.getOrNull(index - 1)
        if (chosen?.id == source?.id) return
        source = chosen
        run { search() }
    }

    override fun onItemClick(id: String) {
        val picking = picking
        if (picking != null) {
            if (id in picking.added) return
            val chosen = if (id in picking.chosen) picking.chosen - id else picking.chosen + id
            this.picking = picking.copy(chosen = chosen, last = id)
            return show()
        }
        val comic = comics.find { "${it.source}|${it.url}" == id } ?: return
        run { open(comic) }
    }

    /** Takes all from the one tapped last to this one */
    override fun onItemMenu(id: String) {
        val picking = picking ?: return
        val urls = picking.chapters.map { it.url }
        val index = urls.indexOf(id)
        val last = picking.last?.let(urls::indexOf) ?: index
        val range = urls.subList(minOf(index, last), maxOf(index, last) + 1)
        this.picking = picking.copy(chosen = picking.chosen + range - picking.added, last = id)
        show()
    }

    override fun onHeaderAction(id: String) {
        val picking = picking ?: return
        this.picking = picking.copy(chosen = if (picking.isAllChosen) emptySet() else picking.open)
        show()
    }

    private suspend fun open(comic: OrderComic) {
        val sManga =
            SManga.create().apply {
                url = comic.url
                title = comic.title
                thumbnail_url = comic.cover
            }
        val manga = withIOContext { db.getManga(comic.url, comic.source ?: library.sourceId).executeAsBlocking() }
        // Those of the library are kept up to date by the app
        val known =
            if (manga != null && (manga.favorite || mangaId != null)) {
                withIOContext { db.getChapters(manga).executeAsBlocking() }.sortedByDescending { it.source_order }
            } else {
                emptyList()
            }
        val found = if (known.isEmpty()) library.getChapters(sManga, comic.source) else emptyList()
        val chapters = known.ifEmpty { found.reversed() }.distinctBy { it.url }
        if (chapters.isEmpty()) {
            activity?.toast(R.string.order_pick_empty)
            return
        }
        val order = orderId?.let { withIOContext { library.store.get(it) } }
        val added =
            order
                ?.entries
                .orEmpty()
                .mapNotNull { it.own }
                .filter { it.comicUrl == comic.url && it.source == comic.source }
        picking =
            Picking(
                comic = comic,
                name = manga?.originalTitle ?: comic.title,
                chapters = chapters,
                labels = IssueSuggestion.labels(chapters.map { it.name }),
                found = found,
                added = added.mapTo(HashSet()) { it.chapterUrl },
            )
        show()
        binding.recycler.scrollToPosition(0)
    }

    private fun add() {
        val orderId = orderId
        if (orderId != null) return addTo(orderId)
        chooseList(activity ?: return, library.store) { if (isBindingInitialized && view != null) addTo(it) }
    }

    private fun addTo(orderId: String) {
        val picking = picking ?: return
        val comic = picking.comic
        run {
            // So that they can be opened without looking them up again
            if (picking.found.isNotEmpty()) {
                val sManga =
                    SManga.create().apply {
                        url = comic.url
                        title = comic.title
                        thumbnail_url = comic.cover
                    }
                library.save(sManga, picking.found, comic.source)
            }
            val entries =
                picking.chapters
                    .filter { it.url in picking.chosen }
                    .map { OwnList.entry(comic, it.url, it.name, OwnList.numberOf(it.name, picking.name, comic.source == null)) }
            withIOContext { library.store.edit(orderId) { OwnList.add(it, entries) } }
            if (source != null) library.lastPicked = comic.source
            activity?.let { it.toast(it.resources.getQuantityString(R.plurals.order_added_count, entries.size, entries.size)) }
            if (mangaId != null) {
                router.popController(this@OrderAddController)
            } else {
                // There may be more to add from others
                this.picking = null
                show()
            }
        }
    }

    /** Back from the issues to the comics */
    override fun handleBack(): Boolean {
        if (picking == null || mangaId != null) return super.handleBack()
        work?.cancel()
        binding.progress.isVisible = false
        picking = null
        show()
        return true
    }

    override fun onCreateOptionsMenu(
        menu: Menu,
        inflater: MenuInflater,
    ) {
        val toolbar = activityBinding?.searchToolbar ?: return
        toolbar.searchQueryHint = view?.context?.getString(R.string.order_search_comics)
        setOnQueryTextChangeListener(toolbar.searchView, onlyOnSubmit = true) { text ->
            if (mangaId == null && !text.isNullOrBlank()) {
                query = text.trim()
                run { search() }
            }
            true
        }
    }

    /** The issues of a comic, and which of them the user wants */
    private data class Picking(
        val comic: OrderComic,
        /** What its source calls it */
        val name: String,
        /** The oldest first */
        val chapters: List<SChapter>,
        val labels: List<String>,
        /** The same in the order of the source, when the app doesn't have them yet */
        val found: List<SChapter>,
        /** In the list already */
        val added: Set<String>,
        val chosen: Set<String> = emptySet(),
        val last: String? = null,
    ) {
        val open: Set<String> get() = chapters.mapTo(LinkedHashSet()) { it.url } - added
        val isAllChosen get() = chosen.isNotEmpty() && chosen.size == open.size
    }

    private companion object {
        const val KEY_ORDER = "order"
        const val KEY_MANGA = "manga"
        const val ID_SOURCES = ":sources"
        const val ID_ISSUES = ":issues"
    }
}
