package eu.kanade.tachiyomi.ui.readingorder

import android.content.Context
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.readingorder.CatalogueItem
import eu.kanade.tachiyomi.data.readingorder.OrderCatalogue
import eu.kanade.tachiyomi.ui.main.FloatingSearchInterface
import eu.kanade.tachiyomi.util.system.withDefContext
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.view.activityBinding
import eu.kanade.tachiyomi.util.view.setOnQueryTextChangeListener
import eu.kanade.tachiyomi.util.view.withFadeTransaction
import eu.kanade.tachiyomi.widget.EmptyView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber

/** The reading orders that can be added. What is searched for is shown by who made it, like comics by their source. */
class OrderCatalogueController(
    bundle: Bundle,
) : BaseOrderController(bundle),
    FloatingSearchInterface {
    /** @param source shows only the lists of that [CatalogueItem.group] */
    constructor(query: String, source: String? = null) : this(bundleOf(KEY_QUERY to query, KEY_SOURCE to source))

    private val source: String? = bundle.getString(KEY_SOURCE)

    private var query = bundle.getString(KEY_QUERY).orEmpty()
    private var publisher: String? = null
    private var kind: String? = null
    private var items: List<CatalogueItem>? = null
    private var added = emptySet<String>()
    private var showing: Job? = null

    /** What was searched for and chosen when the lists were last shown */
    private var shownFor: Triple<String, String?, String?>? = null

    override fun getTitle(): String? = view?.context?.let { if (source == null) it.getString(R.string.order_add) else nameOf(it, source) }

    private fun nameOf(
        context: Context,
        source: String,
    ) = when (source) {
        CatalogueItem.GROUP_RUNS -> context.getString(R.string.order_group_runs)
        CatalogueItem.GROUP_HISTORIES -> context.getString(R.string.order_group_histories)
        CatalogueItem.GROUP_OTHER -> context.getString(R.string.order_group_other)
        else -> source
    }

    override fun getSearchTitle(): String? = query.ifEmpty { view?.context?.getString(R.string.order_search_hint) }

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        load()
    }

    private fun load() {
        val context = binding.root.context.applicationContext
        binding.emptyView.hide()
        binding.progress.isVisible = true
        viewScope.launch {
            try {
                added = withIOContext { library.store.getAll().mapTo(HashSet()) { it.id } }
                items = OrderCatalogue(context).getItems().filter { source == null || it.group == source }
                show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e)
                val action = EmptyView.Action(R.string.retry) { load() }
                binding.emptyView.show(R.drawable.ic_warning_white_24dp, describe(e), listOf(action))
            }
            binding.progress.isVisible = false
        }
    }

    private fun getPublishers(): List<String> =
        items
            .orEmpty()
            .groupingBy { it.publisher }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key }

    private fun getKinds(): List<String> =
        items
            .orEmpty()
            .filter { it.publisher == publisher }
            .mapNotNull { it.kind }
            .distinct()
            .sorted()

    private fun show() {
        showing?.cancel()
        showing =
            viewScope.launch {
                val items = items ?: return@launch
                val query = query
                val chosen = items.filter { (publisher == null || it.publisher == publisher) && (kind == null || it.kind == kind) }
                show(withDefContext { CatalogueItem.search(chosen, query) })
            }
    }

    private fun show(found: List<CatalogueItem>) {
        val context = binding.root.context
        val all = context.getString(R.string.all)
        val publishers = getPublishers()
        val kinds = getKinds()
        val rows = mutableListOf<OrderRow>(OrderRow.Chips(ID_PUBLISHERS, listOf(all) + publishers, publishers.indexOf(publisher) + 1))
        if (kinds.size > 1) rows += OrderRow.Chips(ID_KINDS, listOf(all) + kinds, kinds.indexOf(kind) + 1)
        if (source == null && query.isNotBlank()) {
            addBySource(context, found, rows)
        } else {
            addResults(context, found, rows)
        }
        rows += OrderRow.Header(ID_CREDIT, "", context.getString(R.string.order_credit))
        // Other lists start at the top, but the same ones stay where they are
        val shown = Triple(query, publisher, kind)
        val isOther = shownFor != null && shownFor != shown
        shownFor = shown
        adapter?.submitList(rows) { if (isOther && isBindingInitialized) binding.recycler.scrollToPosition(0) }
        if (found.isEmpty()) {
            binding.emptyView.show(R.drawable.ic_search_24dp, R.string.no_results_found)
        } else {
            binding.emptyView.hide()
        }
    }

    /** The best few of each source, and first the sources that have what was searched for */
    private fun addBySource(
        context: Context,
        found: List<CatalogueItem>,
        rows: MutableList<OrderRow>,
    ) {
        // The best come first in what was found, and so do their sources
        val groups = found.groupBy { it.group }.entries.sortedBy { CatalogueItem.GROUPS.indexOf(it.key) }
        groups.forEach { (source, items) ->
            // Those that are only in a folder of that name are left for later
            val best = items.filter { it.isNamed(query) }.ifEmpty { items }.take(FEW_LISTS)
            val more = if (items.size > best.size) context.getString(R.string.order_see_all, items.size) else null
            rows += OrderRow.Source(ID_SOURCE + source, nameOf(context, source), more)
            addResults(context, best, rows)
        }
    }

    private fun addResults(
        context: Context,
        items: List<CatalogueItem>,
        rows: MutableList<OrderRow>,
    ) {
        // Whose it is stands above it already, unless all lists are shown
        val isSourceNeeded = source == null && query.isBlank()
        items.forEachIndexed { index, item ->
            val issues = item.issues?.let { context.resources.getQuantityString(R.plurals.order_about_issues, it, it) }
            val details = listOfNotNull(issues, item.details.ifEmpty { null }, item.source?.takeIf { isSourceNeeded })
            rows +=
                OrderRow.Result(
                    id = item.path,
                    title = item.title,
                    details = details.joinToString(" · "),
                    isAdded = OrderCatalogue.idOf(item) in added,
                    isFirst = index == 0,
                    isLast = index == items.lastIndex,
                )
        }
    }

    override fun onHeaderAction(id: String) {
        if (!id.startsWith(ID_SOURCE)) return
        router.pushController(OrderCatalogueController(query, id.removePrefix(ID_SOURCE)).withFadeTransaction())
    }

    override fun onChip(
        id: String,
        index: Int,
    ) {
        if (id == ID_PUBLISHERS) {
            publisher = getPublishers().getOrNull(index - 1)
            kind = null
        } else {
            kind = getKinds().getOrNull(index - 1)
        }
        show()
    }

    override fun onItemClick(id: String) {
        val item = items?.find { it.path == id } ?: return
        val orderId = OrderCatalogue.idOf(item)
        if (orderId in added) {
            open(orderId)
            return
        }
        add(item) { open(orderId) }
    }

    /** Going back from it leads to the tab, not to this screen or the one of all sources */
    private fun open(id: String) {
        // All pages share it, so it would still be open on the tab
        activityBinding?.searchToolbar?.searchItem?.collapseActionView()
        val transaction = OrderController(id).withFadeTransaction()
        val others = router.backstack.filter { it.controller !is OrderCatalogueController }
        router.setBackstack(others + transaction, transaction.pushChangeHandler())
    }

    override fun onCreateOptionsMenu(
        menu: Menu,
        inflater: MenuInflater,
    ) {
        val toolbar = activityBinding?.searchToolbar ?: return
        toolbar.searchQueryHint = view?.context?.getString(R.string.order_search_hint)
        // On the page of one source it only stands in the bar, so that going back leads to the results of all
        if (source != null) {
            // It is still open from the page before
            toolbar.searchItem?.collapseActionView()
        } else if (query.isNotEmpty()) {
            toolbar.searchItem?.expandActionView()
            toolbar.searchView?.setQuery(query, false)
            toolbar.searchView?.clearFocus()
        }
        setOnQueryTextChangeListener(toolbar.searchView) {
            if (query != it.orEmpty()) {
                query = it.orEmpty()
                toolbar.title = getSearchTitle()
                show()
            }
            true
        }
    }

    private companion object {
        const val KEY_QUERY = "query"
        const val KEY_SOURCE = "source"
        const val ID_SOURCE = ":source:"
        const val FEW_LISTS = 3
        const val ID_PUBLISHERS = ":publishers"
        const val ID_KINDS = ":kinds"
        const val ID_CREDIT = ":credit"
    }
}
