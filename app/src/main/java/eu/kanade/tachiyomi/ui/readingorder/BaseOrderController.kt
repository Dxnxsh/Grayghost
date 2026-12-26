package eu.kanade.tachiyomi.ui.readingorder

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.DrawableRes
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type.systemBars
import androidx.core.view.isVisible
import androidx.core.view.marginBottom
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.RecyclerView
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.readingorder.CatalogueItem
import eu.kanade.tachiyomi.data.readingorder.NoBatCaveException
import eu.kanade.tachiyomi.data.readingorder.OrderCatalogue
import eu.kanade.tachiyomi.data.readingorder.OrderComic
import eu.kanade.tachiyomi.data.readingorder.OrderIssue
import eu.kanade.tachiyomi.data.readingorder.OrderLibrary
import eu.kanade.tachiyomi.data.readingorder.OtherSourceException
import eu.kanade.tachiyomi.data.readingorder.OwnList
import eu.kanade.tachiyomi.data.readingorder.ReadingOrder
import eu.kanade.tachiyomi.data.track.batcave.BatCaveApi
import eu.kanade.tachiyomi.databinding.ReadingOrderControllerBinding
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.ui.base.controller.BaseController
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.source.browse.BrowseSourceController
import eu.kanade.tachiyomi.ui.source.globalsearch.GlobalSearchController
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.view.activityBinding
import eu.kanade.tachiyomi.util.view.scrollViewWith
import eu.kanade.tachiyomi.util.view.withFadeTransaction
import eu.kanade.tachiyomi.widget.LinearLayoutManagerAccurateOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber

/** What the reading order screens have in common: a list, and a button over it */
abstract class BaseOrderController(
    bundle: Bundle? = null,
) : BaseController<ReadingOrderControllerBinding>(bundle),
    OrderAdapter.Listener {
    protected lateinit var library: OrderLibrary
    protected var adapter: OrderAdapter? = null
    private var adding: Job? = null
    protected var insets: WindowInsetsCompat? = null
    private var fabMargin = 0

    override fun createBinding(inflater: LayoutInflater) = ReadingOrderControllerBinding.inflate(inflater)

    override val mainRecycler: RecyclerView?
        get() = if (isBindingInitialized) binding.recycler else null

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        library = OrderLibrary(view.context.applicationContext)
        adapter = OrderAdapter(this)
        binding.recycler.adapter = adapter
        binding.recycler.layoutManager = LinearLayoutManagerAccurateOffset(view.context)
        binding.recycler.itemAnimator = null
        fabMargin = binding.fab.marginBottom
        setUpScrolling()
    }

    protected open fun setUpScrolling() {
        scrollViewWith(
            binding.recycler,
            afterInsets = {
                insets = it
                updateBottom()
            },
            onBottomNavUpdate = { updateBottom() },
        )
    }

    protected fun updateBottom() {
        val bottom = activityBinding?.bottomNav?.height?.takeIf { it > 0 } ?: insets?.getInsets(systemBars())?.bottom ?: 0
        binding.fab.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = bottom + fabMargin }
        binding.recycler.updatePadding(bottom = bottom + FAB_SPACE_DP.dpToPx)
        binding.sideRecycler.updatePadding(bottom = bottom)
    }

    override fun onDestroyView(view: View) {
        binding.recycler.adapter = null
        adapter = null
        super.onDestroyView(view)
    }

    protected fun showFab(
        text: String?,
        @DrawableRes icon: Int,
        onClick: () -> Unit,
    ) {
        binding.fab.isVisible = text != null
        binding.fab.text = text
        binding.fab.setIconResource(icon)
        binding.fab.setOnClickListener { onClick() }
    }

    protected fun coverOf(comic: OrderComic?): OrderCover? =
        comic?.cover?.let {
            OrderCover(
                comic.url,
                comic.title,
                it,
                comic.source ?: library.sourceId,
            )
        }

    /** The app may have a newer cover than when the comic was found */
    protected fun coverOf(issue: OrderIssue): OrderCover? {
        val manga = issue.manga ?: return coverOf(issue.comic)
        return coverOf(OrderComic(manga.url, manga.title, manga.thumbnail_url, source = manga.source))
    }

    protected fun openBatCave() {
        val source = library.findSource() ?: return openExtensions()
        val context = activity ?: return
        startActivity(WebViewActivity.newIntent(context, BatCaveApi.BASE_URL, source.id, source.name))
    }

    /** Where a missing extension can be installed */
    protected fun openExtensions() {
        val activity = activity ?: return
        val intent =
            Intent(activity, MainActivity::class.java)
                .setAction(MainActivity.SHORTCUT_EXTENSIONS)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
    }

    /** Loads [item], and adds it when the user wants that */
    protected fun add(
        item: CatalogueItem,
        onAdded: () -> Unit,
    ) {
        if (adding?.isActive == true) return
        val context = binding.root.context.applicationContext
        binding.progress.isVisible = true
        adding =
            viewScope.launch {
                try {
                    val order = OrderCatalogue(context).load(item)
                    ask(order, onAdded)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e)
                    activity?.toast(describe(e))
                }
                binding.progress.isVisible = false
            }
    }

    /** With the language where two have the same name */
    protected fun namesOf(sources: List<CatalogueSource>): List<String> {
        val counts = sources.groupingBy { it.name }.eachCount()
        return sources.map { if (counts.getValue(it.name) > 1) "${it.name} (${it.lang.uppercase()})" else it.name }
    }

    /** Makes a list of the user's own, and opens its page, which has a button to add issues */
    protected fun createList() {
        val activity = activity ?: return
        askForName(activity, R.string.order_create) { name ->
            val order = OwnList.create(name)
            library.store.add(order)
            openNew(OrderController(order.id))
        }
    }

    /** Opens [pages] above each other. Going back from them leads to the tab, not to where lists are added. */
    protected fun openNew(vararg pages: BaseOrderController) {
        // All pages share it, so it would still be open on the next one
        activityBinding?.searchToolbar?.searchItem?.collapseActionView()
        val transactions = pages.map { it.withFadeTransaction() }
        val others = router.backstack.filter { it.controller !is OrderCatalogueController }
        router.setBackstack(others + transactions, transactions.last().pushChangeHandler())
    }

    protected fun ask(
        order: ReadingOrder,
        onAdded: () -> Unit,
    ) {
        val activity = activity ?: return
        val search = { name: String ->
            val source = library.findSource()
            val controller = if (source == null) GlobalSearchController(name) else BrowseSourceController(source, name)
            router.pushController(controller.withFadeTransaction())
        }
        askToAdd(activity, library.store, order, isFoundByItself = !library.isSourceMissing, search, onAdded)
    }

    /** Something to show for [error] */
    protected fun describe(error: Throwable): String =
        if (error is NoBatCaveException) {
            activity?.getString(R.string.order_no_extension).orEmpty()
        } else if (error is OtherSourceException) {
            activity?.getString(R.string.order_source_problem, error.source).orEmpty()
        } else {
            error.message ?: error.cause?.message ?: error.javaClass.simpleName
        }

    private companion object {
        const val FAB_SPACE_DP = 88
    }
}
