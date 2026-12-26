package eu.kanade.tachiyomi.ui.readingorder

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.comics.ComicTitles
import eu.kanade.tachiyomi.data.readingorder.CblFile
import eu.kanade.tachiyomi.data.readingorder.FeaturedOrder
import eu.kanade.tachiyomi.data.readingorder.FeaturedOrders
import eu.kanade.tachiyomi.data.readingorder.FeaturedSection
import eu.kanade.tachiyomi.data.readingorder.OrderCatalogue
import eu.kanade.tachiyomi.data.readingorder.OrderDetails
import eu.kanade.tachiyomi.data.readingorder.OrderStore
import eu.kanade.tachiyomi.data.readingorder.ReadingOrder
import eu.kanade.tachiyomi.ui.main.FloatingSearchInterface
import eu.kanade.tachiyomi.ui.main.RootSearchInterface
import eu.kanade.tachiyomi.util.system.materialAlertDialog
import eu.kanade.tachiyomi.util.system.pxToDp
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.view.activityBinding
import eu.kanade.tachiyomi.util.view.setOnQueryTextChangeListener
import eu.kanade.tachiyomi.util.view.withFadeTransaction
import eu.kanade.tachiyomi.widget.EmptyView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.IOException

/** The tab with the reading orders that were added */
class ReadingOrdersController :
    BaseOrderController(),
    RootSearchInterface,
    FloatingSearchInterface {
    private var orders: List<OrderDetails>? = null
    private var featured = emptyList<FeaturedSection>()
    private var shownWidth = 0

    /** Without BatCave nothing of the featured lists can be read. Null until the app knows its extensions. */
    private var hasSource: Boolean? = null

    override fun getTitle(): String? = view?.context?.getString(R.string.reading_orders)

    override fun getSearchTitle(): String? = view?.context?.getString(R.string.order_search_hint)

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        binding.recycler.addOnLayoutChangeListener { recycler, _, _, _, _, _, _, _, _ ->
            // Also when the menu at the side opens or closes
            if (recycler.width == shownWidth || recycler.width == 0) return@addOnLayoutChangeListener
            shownWidth = recycler.width
            recycler.post { if (isBindingInitialized && this.view != null) show() }
        }
        val loading = Job()
        viewScope.launch {
            library.hasSource.collect { found ->
                hasSource = found
                show()
                if (found || withIOContext { library.store.getAll().isNotEmpty() }) loadFeatured(view.context.applicationContext)
                loading.complete()
            }
        }
        viewScope.launch {
            // The own lists get their covers from there, which are usually saved
            withTimeoutOrNull(FEATURED_WAIT_MS) { loading.join() }
            OrderStore.changes.collect { load() }
        }
    }

    override fun onActivityResumed(activity: Activity) {
        super.onActivityResumed(activity)
        // Something may have been read
        if (isBindingInitialized && view != null) viewScope.launch { load() }
    }

    private suspend fun loadFeatured(context: Context) {
        if (featured.isNotEmpty() && featured.none { section -> section.orders.any { it.missing != null && it.comic == null } }) return
        try {
            val source = FeaturedOrders(context)
            featured = source.getSections()
            show()
            viewScope.launch {
                try {
                    source.addMissing(featured) {
                        featured = it
                        show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The next time then
                    Log.w("ReadingOrders", "Can't look up covers: $e")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The own lists are fine without them
            Timber.w(e)
        }
    }

    private fun featuredRows(
        context: Context,
        orders: List<OrderDetails>,
    ): List<OrderRow> {
        if (hasSource == false) return emptyList()
        val added = orders.associateBy { it.order.id }
        val rows =
            featured.map { section ->
                val cards =
                    section.orders.map { (item, cover, release, comic) ->
                        val issues = item.issues?.let { context.resources.getQuantityString(R.plurals.order_about_issues, it, it) }
                        val own = added[OrderCatalogue.idOf(item)]
                        FeaturedCard(
                            id = ID_FEATURED + item.path,
                            title = item.title,
                            details = issues.orEmpty(),
                            cover = cover,
                            release = release?.toString(),
                            comic = if (cover == null) coverOf(comic) ?: own?.issues?.firstNotNullOfOrNull(::coverOf) else null,
                            isAdded = own != null,
                        )
                    }
                // Those with a date are in the order of that
                val sorted = if (cards.any { it.release != null }) cards else cards.sortedBy { it.cover == null && it.comic == null }
                OrderRow.Featured(ID_FEATURED + section.name, context.getString(section.name), sorted)
            }
        val discover =
            OrderRow.Section(
                id = ID_FEATURED,
                title = context.getString(R.string.order_discover),
                description = if (rows.isEmpty()) "" else context.getString(R.string.order_featured_info),
                action = context.getString(R.string.order_browse_all),
            )
        val width = shownWidth.pxToDp
        val shown =
            rows.chunked(2).flatMap { pair ->
                if (pair.size == 2 && OwnLayout.isPair(width, pair.map { it.cards.size })) {
                    listOf(OrderRow.Pair(pair.first().id, pair.first(), pair.last(), width / 2))
                } else {
                    pair
                }
            }
        return listOf(discover) + shown
    }

    /** What is being read first, then the rest */
    private fun ownRows(
        context: Context,
        orders: List<OrderDetails>,
    ): List<OrderRow> {
        val (finished, open) = orders.partition { it.issues.isNotEmpty() && it.read == it.issues.size }
        val (started, waiting) = open.partition { it.read > 0 }
        val covers =
            featured.flatMap { it.orders }.associateBy { OrderCatalogue.idOf(it.item) }

        fun row(
            @StringRes name: Int,
            orders: List<OrderDetails>,
        ) = OrderRow.Featured(ID_OWN + name, context.getString(name), orders.map { card(context, it, covers[it.order.id]) })

        val layout = OwnLayout.of(shownWidth.pxToDp, started.size, waiting.size)
        val readingRow = row(R.string.order_reading, started).copy(cardWidth = layout.cardWidth, lines = layout.lines)
        val waitingRow = row(R.string.order_not_started, waiting)
        val rows = listOf(readingRow, waitingRow).filter { it.cards.isNotEmpty() }
        val own = if (layout.isBeside) listOf(OrderRow.Pair(ID_OWN, readingRow, waitingRow, layout.readingWidth)) else rows
        return own + listOf(row(R.string.order_finished, finished)).filter { it.cards.isNotEmpty() }
    }

    private fun card(
        context: Context,
        details: OrderDetails,
        known: FeaturedOrder?,
    ): FeaturedCard {
        val total = details.issues.size
        val isStarted = details.read in 1 until total
        val issues = context.resources.getQuantityString(R.plurals.order_issues, total, total)
        val next = details.next?.let { context.getString(R.string.order_next, it.entry.title) }
        return FeaturedCard(
            id = details.order.id,
            title = details.order.name,
            details = if (isStarted) next.orEmpty() else issues,
            cover = known?.cover,
            comic = coverOf(known?.comic) ?: details.next?.let(::coverOf) ?: details.issues.firstNotNullOfOrNull(::coverOf),
            bar = if (isStarted) OrderBar(details.read, total) else null,
            progress = context.getString(R.string.order_progress, details.read, total),
            hasMenu = true,
        )
    }

    private suspend fun load() {
        orders = withIOContext { library.load(library.store.getAll()) }
        show()
    }

    private fun show() {
        val adapter = adapter ?: return
        val context = binding.root.context
        val orders = orders ?: return
        if (shownWidth == 0 || hasSource == null) return
        binding.progress.isVisible = false
        val isEmpty = orders.isEmpty() && (featured.isEmpty() || hasSource == false)
        adapter.submitList(if (isEmpty) emptyList() else ownRows(context, orders) + featuredRows(context, orders))
        if (isEmpty) {
            val action = EmptyView.Action(R.string.order_add) { openCatalogue() }
            val create = EmptyView.Action(R.string.order_create) { createList() }
            binding.emptyView.show(R.drawable.ic_format_list_numbered_24dp, R.string.order_none, listOf(action, create))
        } else {
            binding.emptyView.hide()
        }
        // Otherwise the button is beside the featured lists
        val isAlone = !isEmpty && hasSource == false
        showFab(if (isAlone) context.getString(R.string.order_add) else null, R.drawable.ic_add_24dp) { openCatalogue() }
    }

    override fun onHeaderAction(id: String) = openCatalogue()

    private fun openCatalogue(query: String = "") {
        router.pushController(OrderCatalogueController(query).withFadeTransaction())
    }

    private fun open(id: String) {
        router.pushController(OrderController(id).withFadeTransaction())
    }

    override fun onItemClick(id: String) {
        if (!id.startsWith(ID_FEATURED)) return open(id)
        val path = id.removePrefix(ID_FEATURED)
        val item = featured.firstNotNullOfOrNull { section -> section.orders.find { it.item.path == path } }?.item ?: return
        val orderId = OrderCatalogue.idOf(item)
        if (orders?.any { it.order.id == orderId } == true) return open(orderId)
        add(item) { open(orderId) }
    }

    override fun onItemMenu(id: String) {
        val order = orders?.find { it.order.id == id }?.order ?: return
        activity
            ?.materialAlertDialog()
            ?.setTitle(order.name)
            ?.setItems(arrayOf(activity?.getString(R.string.order_remove))) { _, _ -> askToRemove(order) }
            ?.show()
    }

    private fun askToRemove(order: ReadingOrder) {
        val activity = activity ?: return
        activity
            .materialAlertDialog()
            .setTitle(R.string.order_remove)
            .setMessage(activity.getString(R.string.order_remove_info, order.name))
            .setPositiveButton(R.string.remove) { _, _ -> library.store.remove(order.id) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onCreateOptionsMenu(
        menu: Menu,
        inflater: MenuInflater,
    ) {
        inflater.inflate(R.menu.reading_orders, menu)
        activityBinding?.searchToolbar?.searchQueryHint = getSearchTitle()
        setOnQueryTextChangeListener(activityBinding?.searchToolbar?.searchView, onlyOnSubmit = true) {
            if (!it.isNullOrBlank()) openCatalogue(it.trim())
            true
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_create) {
            createList()
            return true
        }
        if (item.itemId != R.id.action_open_file) return super.onOptionsItemSelected(item)
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try {
            startActivityForResult(intent, CODE_OPEN)
        } catch (e: ActivityNotFoundException) {
            activity?.toast(R.string.file_picker_error)
        }
        return true
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        val uri = data?.data ?: return
        if (requestCode != CODE_OPEN || resultCode != Activity.RESULT_OK || view == null) return
        viewScope.launch {
            val order = withIOContext { runCatching { read(uri) } }.getOrNull()
            if (order == null) {
                activity?.toast(R.string.order_bad_file)
            } else {
                ask(order) { open(order.id) }
            }
        }
    }

    private fun read(uri: Uri): ReadingOrder {
        val resolver = applicationContext!!.contentResolver
        val bytes =
            resolver.openInputStream(uri)?.use { stream ->
                val buffer = java.io.ByteArrayOutputStream()
                val part = ByteArray(8192)
                while (true) {
                    val count = stream.read(part)
                    if (count < 0) break
                    buffer.write(part, 0, count)
                    if (buffer.size() > MAX_FILE_SIZE) throw IOException("Too large for a reading list")
                }
                buffer.toByteArray()
            } ?: throw IOException("Can't read the file")
        val text = bytes.decodeToString()
        return CblFile.parse(text, OrderStore.idOf(text), info = "CBL")
    }

    private companion object {
        const val CODE_OPEN = 509
        const val FEATURED_WAIT_MS = 600L
        const val ID_OWN = ":own:"
        const val ID_FEATURED = ":featured:"
        const val MAX_FILE_SIZE = 5 * 1024 * 1024
    }
}

/** Says what is in [order], and adds it when the user wants that. */
internal fun askToAdd(
    activity: Activity,
    store: OrderStore,
    order: ReadingOrder,
    /** Without BatCave the user chooses the comics */
    isFoundByItself: Boolean,
    /** Searches for a series by its name */
    onSearch: (String) -> Unit,
    onAdded: () -> Unit,
) {
    fun add() {
        store.add(order.copy(added = System.currentTimeMillis()))
        onAdded()
    }

    val dialog = activity.materialAlertDialog().setNegativeButton(android.R.string.cancel, null)
    val series = order.series()
    val plain = order.plainSeries()
    if (plain != null) {
        // Adding it is possible, but not what is suggested
        dialog
            .setTitle(R.string.order_not_needed)
            .setMessage(activity.getString(R.string.order_not_needed_info, order.name, plain.title, order.entries.size))
            .setPositiveButton(R.string.order_search_instead) { _, _ -> onSearch(ComicTitles.query(plain.name)) }
            .setNeutralButton(R.string.order_add_anyway) { _, _ -> add() }
    } else {
        dialog
            .setTitle(order.name)
            .setMessage(
                activity.getString(
                    if (isFoundByItself) R.string.order_add_info else R.string.order_add_info_choose,
                    order.entries.size,
                    series.size,
                    order.info,
                ),
            ).setPositiveButton(R.string.add) { _, _ -> add() }
    }
    dialog.show()
}
