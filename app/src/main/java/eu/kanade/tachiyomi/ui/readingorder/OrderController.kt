package eu.kanade.tachiyomi.ui.readingorder

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.core.os.bundleOf
import androidx.core.view.WindowInsetsCompat.Type.systemBars
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.palette.graphics.Palette
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bluelinelabs.conductor.ControllerChangeHandler
import com.bluelinelabs.conductor.ControllerChangeType
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.image.coil.getBestColor
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.data.readingorder.IssueState
import eu.kanade.tachiyomi.data.readingorder.OrderAbout
import eu.kanade.tachiyomi.data.readingorder.OrderAboutFinder
import eu.kanade.tachiyomi.data.readingorder.OrderDetails
import eu.kanade.tachiyomi.data.readingorder.OrderFailure
import eu.kanade.tachiyomi.data.readingorder.OrderIssue
import eu.kanade.tachiyomi.data.readingorder.OrderLookupJob
import eu.kanade.tachiyomi.data.readingorder.OrderProblem
import eu.kanade.tachiyomi.data.readingorder.OrderStore
import eu.kanade.tachiyomi.data.track.TrackManager
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.ui.base.SeeThroughToolbarInterface
import eu.kanade.tachiyomi.ui.base.controller.DialogController
import eu.kanade.tachiyomi.ui.main.FloatingSearchInterface
import eu.kanade.tachiyomi.ui.manga.MangaDetailsController
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.getResourceColor
import eu.kanade.tachiyomi.util.system.isLandscape
import eu.kanade.tachiyomi.util.system.isTablet
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.materialAlertDialog
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.view.GroupedRowDivider
import eu.kanade.tachiyomi.util.view.activityBinding
import eu.kanade.tachiyomi.util.view.gradientBackgroundColor
import eu.kanade.tachiyomi.util.view.isControllerVisible
import eu.kanade.tachiyomi.util.view.scrollViewWith
import eu.kanade.tachiyomi.util.view.setTextColorAlpha
import eu.kanade.tachiyomi.util.view.toolbarHeight
import eu.kanade.tachiyomi.util.view.withFadeTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.max

/** One reading order: its issues in order, how far the user is, and what still has to be found */
class OrderController(
    bundle: Bundle,
) : BaseOrderController(bundle),
    SeeThroughToolbarInterface {
    constructor(orderId: String) : this(bundleOf(KEY_ORDER to orderId))

    private val orderId = bundle.getString(KEY_ORDER).orEmpty()
    private var details: OrderDetails? = null
    private var problem: OrderProblem? = null
    private var isReadHidden = false
    private var isToolbarColored = false
    private var divider: GroupedRowDivider? = null

    /** Holds the page when it is beside the issues, as on the page of a comic. Null when it is above them. */
    private var sideAdapter: OrderAdapter? = null
    private val isWide get() = sideAdapter != null

    /** What the event is about, when that could be found */
    private var about: OrderAbout? = null
    private var isSummaryLong = false

    /** BatCave was opened to get past its check, so the search can go on afterwards */
    private var isCheckOpened = false

    /** Position of the issue that opens as soon as its comic is found */
    private var opening: Int? = null
    private var openJob: Job? = null

    override fun getTitle(): String? = details?.order?.name ?: activity?.getString(R.string.reading_orders)

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        val context = view.context.applicationContext
        viewScope.launch {
            load()
            startLookup(context)
            launch { loadAbout(context) }
            launch { findFirst(context) }
            // Also when the extension is installed or removed meanwhile
            val sources = Injekt.get<SourceManager>().catalogueSources
            combine(OrderStore.changes, OrderLookupJob.getProblem(context), sources) { _, problem, _ -> problem }
                .conflate()
                .collect {
                    problem = it
                    load()
                    if (it == OrderProblem.NO_EXTENSION) startLookup(context)
                }
        }
    }

    override fun onActivityResumed(activity: Activity) {
        super.onActivityResumed(activity)
        if (!isBindingInitialized || !isAttached) return
        if (isCheckOpened) {
            isCheckOpened = false
            OrderLookupJob.start(activity.applicationContext, orderId, isAsked = true)
        }
        // Something may have been read, so that others are next
        viewScope.launch {
            load()
            startLookup(activity.applicationContext)
        }
    }

    private fun startLookup(
        context: Context,
        isAsked: Boolean = false,
    ) {
        if (details?.toLookUp()?.isNotEmpty() == true) OrderLookupJob.start(context, orderId, isAsked)
    }

    /**
     * A list that was just added has no cover to show, so its first comic is looked up at once instead of
     * in the background. When that one isn't on BatCave, the next ones are tried.
     */
    private suspend fun findFirst(context: Context) {
        try {
            repeat(MAX_FIRST) {
                val details = details ?: return
                if (details.issues.any { coverOf(it) != null } || OrderLookupJob.isCheckNeeded(context)) return
                val series = details.toLookUp().firstOrNull() ?: return
                withIOContext { library.lookUp(series) }
                load()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e)
            val failure = OrderFailure.of(context, e, library.pace)
            // The page tells what is wrong. Otherwise it goes on in the background.
            if (failure.until == null) OrderLookupJob.setProblem(context, failure.problem)
        }
    }

    private suspend fun loadAbout(context: Context) {
        val order = details?.order ?: return
        if (about != null) return
        try {
            about = OrderAboutFinder(context).find(order) ?: return
            show()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The page is fine without it, and it is tried again next time
            Timber.w(e)
        }
    }

    private suspend fun load() {
        val order = withIOContext { library.store.get(orderId) }
        if (order == null) {
            if (isAttached) router.popController(this)
            return
        }
        details = library.load(order)
        show()
        setTitle()
    }

    private fun show() {
        val adapter = adapter ?: return
        val details = details ?: return
        val context = binding.root.context
        binding.progress.isVisible = false
        val page = page(context, details)
        val issues = shownIssues(details).map { row(context, it) }
        sideAdapter?.submitList(listOf(page))
        adapter.submitList(listOf(if (isWide) OrderRow.Count(ID_COUNT, page.count, page.filter) else page) + issues)
        val start = startText(context, details)
        binding.fab.text = start
        binding.fab.setIconResource(R.drawable.ic_play_arrow_24dp)
        binding.fab.setOnClickListener { startNext() }
        updateFab()
    }

    private fun shownIssues(details: OrderDetails) = details.issues.filter { !isReadHidden || !it.isRead }

    /** The page has its own button, which this one stands in for further down */
    private fun updateFab() {
        val first = (binding.recycler.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition() ?: 0
        val isShown = !isWide && first > 0 && (opening != null || details?.next != null)
        if (binding.fab.isVisible == isShown) return
        // The list says so while it is being laid out, when nothing else can be
        binding.fab.post { if (isBindingInitialized) binding.fab.isVisible = isShown }
    }

    private fun startNext() {
        if (opening == null) details?.next?.let { open(it, isNext = true) }
    }

    private fun startText(
        context: Context,
        details: OrderDetails,
    ): String {
        val issue = opening?.let(details.issues::getOrNull) ?: details.next
        val text =
            when {
                issue == null -> return context.getString(R.string.order_finished)
                opening != null -> R.string.order_getting
                details.read > 0 -> R.string.order_continue
                else -> R.string.order_start
            }
        return context.getString(text, issue.entry.title)
    }

    private fun page(
        context: Context,
        details: OrderDetails,
    ): OrderRow.Page {
        val issues = details.issues
        val problem =
            if (library.isSourceMissing) {
                OrderProblem.NO_EXTENSION
            } else {
                problem?.takeIf { details.isWaiting && it != OrderProblem.NO_EXTENSION }
            }
        val ready = issues.count { it.state == IssueState.READY }
        var action: String? = null
        val status =
            when {
                problem != null -> {
                    val text =
                        when (problem) {
                            OrderProblem.CHECK -> R.string.order_open_batcave
                            OrderProblem.NO_EXTENSION -> R.string.order_open_extensions
                            else -> R.string.retry
                        }
                    action = context.getString(text)
                    context.getString(problem.text)
                }
                details.toChoose > 0 -> {
                    action = context.getString(R.string.order_choose)
                    context.resources.getQuantityString(R.plurals.order_to_choose, details.toChoose, details.toChoose)
                }
                issues.any { it.state == IssueState.WAITING } -> context.getString(R.string.order_found_later, ready, issues.size)
                ready < issues.size -> context.getString(R.string.order_found, ready, issues.size)
                else -> null
            }
        val plain = details.order.plainSeries()
        val contents =
            if (plain != null) {
                context.getString(R.string.order_not_needed_page, plain.title, issues.size)
            } else {
                context.getString(R.string.order_contents, issues.size, details.order.series().size)
            }
        if (plain != null && action == null && comicOf(details) != null) action = context.getString(R.string.order_open_comic_instead)
        // "Marvel · Events · 2015–2016 · Comic Book Herald": whose list it is comes last
        val info = details.order.info.split(INFO_SEPARATOR)
        val shown = shownIssues(details).size
        return OrderRow.Page(
            id = ID_PAGE,
            title = details.order.name,
            author = info.last(),
            info = info.dropLast(1).joinToString(INFO_SEPARATOR),
            progress = context.getString(R.string.order_progress, details.read, issues.size),
            bar = OrderBar(details.read, issues.size),
            cover = details.next?.let(::coverOf) ?: issues.firstNotNullOfOrNull(::coverOf),
            summary = about?.text,
            isSummaryLong = isSummaryLong,
            about = listOfNotNull(contents, status).joinToString(" "),
            action = action,
            library = libraryState(details),
            canFindMissing =
                problem != OrderProblem.NO_EXTENSION &&
                    issues.any { it.state == IssueState.NO_COMIC || it.state == IssueState.NO_ISSUE },
            start = startText(context, details),
            canStart = details.next != null,
            count = context.resources.getQuantityString(R.plurals.order_issues, shown, shown),
            filter = if (isReadHidden) context.getString(R.string.unread) else "",
            isBeside = isWide,
        )
    }

    private fun row(
        context: Context,
        issue: OrderIssue,
    ): OrderRow.Item {
        val problem =
            when {
                issue.isRead -> null
                issue.isSkipped -> R.string.order_state_skipped
                else ->
                    when (issue.state) {
                        IssueState.READY -> null
                        IssueState.WAITING -> null
                        IssueState.CHOICE -> R.string.order_state_choice
                        IssueState.NO_COMIC -> R.string.order_state_no_comic
                        IssueState.NO_ISSUE -> R.string.order_state_no_issue
                    }
            }
        val page = issue.chapter?.takeIf { !issue.isRead && it.last_page_read > 0 }?.last_page_read
        val texts =
            listOfNotNull(
                (issue.position + 1).toString(),
                issue.entry.year?.toString(),
                page?.let { context.getString(R.string.page_, it + 1) },
                problem?.let(context::getString),
                context.getString(R.string.loading).takeIf { issue.position == opening },
            )
        return OrderRow.Item(
            id = issue.position.toString(),
            title = issue.entry.title,
            description = texts.joinToString(" · "),
            cover = coverOf(issue),
            mark =
                when {
                    issue.isRead -> R.drawable.ic_check_24dp
                    issue.isToChoose -> R.drawable.ic_help_outline_24dp
                    else -> 0
                },
            isDimmed = issue.isRead || issue.isSkipped || problem != null,
            hasMenu = true,
        )
    }

    /** Of the comic it is read in, which the user may have chosen for just this issue */
    private fun find(id: String): OrderIssue? = id.toIntOrNull()?.let { details?.issues?.getOrNull(it) }

    private fun read(issue: OrderIssue) {
        val activity = activity ?: return
        val manga = issue.manga ?: return
        val chapter = issue.chapter ?: return
        startActivity(ReaderActivity.newIntent(activity, manga, chapter).putExtra(ReaderActivity.READING_ORDER, orderId))
    }

    /**
     * Opens [issue], after looking up its comic when that wasn't done yet.
     *
     * @param isNext the user wants to go on with the list, so when [issue] turns out to be read already
     * the one after it is opened
     */
    private fun open(
        issue: OrderIssue,
        isNext: Boolean = false,
    ) {
        openJob?.cancel()
        if (library.isSourceMissing && !isDownloaded(issue)) {
            // The page has a button to the extensions
            activity?.toast(R.string.order_no_extension)
            return
        }
        if (issue.state == IssueState.READY) {
            opening = null
            show()
            return read(issue)
        }
        val context = activity?.applicationContext ?: return
        if (OrderLookupJob.isCheckNeeded(context)) {
            // Asking before that would only fail again
            activity?.toast(R.string.order_check_needed)
            isCheckOpened = true
            return openBatCave()
        }
        openJob =
            viewScope.launch {
                var wanted = issue
                try {
                    for (attempt in 1..MAX_LOOK_UPS) {
                        opening = wanted.position
                        show()
                        val series = details?.order?.series()?.find { it.key == wanted.entry.seriesKey } ?: return@launch
                        withIOContext { library.lookUp(series) }
                        load()
                        val found = find(wanted.position.toString()) ?: return@launch
                        wanted = if (isNext) details?.next ?: return@launch else found
                        if (wanted.state != IssueState.WAITING) break
                    }
                    OrderLookupJob.setProblem(context, null)
                    opening = null
                    if (wanted.state == IssueState.READY) {
                        read(wanted)
                    } else if (!isNext) {
                        choose(wanted)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e)
                    val failure = OrderFailure.of(context, e, library.pace)
                    if (failure.until == null) OrderLookupJob.setProblem(context, failure.problem)
                    activity?.toast(failure.getText(context))
                    opening = null
                }
                show()
                startLookup(context)
            }
    }

    private fun isDownloaded(issue: OrderIssue): Boolean {
        val chapter = issue.chapter ?: return false
        return Injekt.get<DownloadManager>().isChapterDownloaded(chapter, issue.manga ?: return false)
    }

    private fun choose(issue: OrderIssue) {
        router.pushController(OrderPickController(orderId, issue.position).withFadeTransaction())
    }

    override fun onItemClick(id: String) {
        val issue = find(id) ?: return
        when {
            issue.state == IssueState.READY || issue.state == IssueState.WAITING -> open(issue)
            else -> choose(issue)
        }
    }

    override fun onPageAction(
        action: PageAction,
        view: View,
    ) {
        val context = activity?.applicationContext ?: return
        when (action) {
            PageAction.START -> startNext()
            PageAction.COVER -> details?.let(::comicOf)?.let(::openComic)
            PageAction.ADDED -> askToRemove()
            PageAction.LIBRARY -> addToLibrary()
            PageAction.MISSING -> lookUpMissing(context)
            PageAction.SUMMARY -> {
                isSummaryLong = !isSummaryLong
                show()
            }
            PageAction.SOURCE -> about?.url?.let { activity?.openInBrowser(it) }
            PageAction.PROBLEM -> solveProblem(context)
            PageAction.FILTER -> showFilter(view)
        }
    }

    private fun solveProblem(context: Context) {
        val details = details ?: return
        if (library.isSourceMissing) {
            openExtensions()
        } else if (!details.isWaiting) {
            val issue = details.issues.firstOrNull { it.isToChoose }
            if (issue != null) choose(issue) else comicOf(details)?.let(::openComic)
        } else if (problem == OrderProblem.CHECK) {
            isCheckOpened = true
            openBatCave()
        } else {
            startLookup(context, isAsked = true)
        }
    }

    private fun showFilter(anchor: View) {
        val popup = PopupMenu(anchor.context, anchor, Gravity.END)
        popup.menu.add(0, MENU_HIDE_READ, 0, R.string.order_hide_read).apply {
            isCheckable = true
            isChecked = isReadHidden
        }
        if (details?.next != null) popup.menu.add(0, MENU_GO_TO_NEXT, 1, R.string.order_go_to_next)
        popup.setOnMenuItemClickListener { item ->
            if (item.itemId == MENU_HIDE_READ) {
                isReadHidden = !isReadHidden
                show()
            } else {
                goToNext()
            }
            true
        }
        popup.show()
    }

    private fun goToNext() {
        val details = details ?: return
        val position = shownIssues(details).indexOfFirst { it.position == details.next?.position }
        // After the page's top, and with some of what comes before it in sight
        (binding.recycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position + 1, adapter?.topHeight ?: 0)
    }

    private fun comicOf(details: OrderDetails): Manga? = (details.next ?: details.issues.firstOrNull { it.manga != null })?.manga

    private fun openComic(manga: Manga) = router.pushController(MangaDetailsController(manga, true).withFadeTransaction())

    override fun onPageCover(cover: Bitmap) {
        if (!Injekt.get<PreferencesHelper>().themeMangaDetails()) return
        Palette.from(cover).generate { palette ->
            val color = palette?.getBestColor() ?: return@generate
            val view = view ?: return@generate
            if (!isBindingInitialized) return@generate
            val colors = OrderColors.of(view.context, color)
            adapter?.colors = colors
            sideAdapter?.colors = colors
            binding.sideRecycler.setBackgroundColor(colors.background)
            binding.topOverlay.setBackgroundColor(colors.background)
            divider?.accentColor = colors.accent
            binding.recycler.setBackgroundColor(colors.background)
            binding.fab.backgroundTintList = ColorStateList.valueOf(colors.accent)
            binding.fab.setTextColor(contrastTo(colors.accent))
            binding.fab.iconTint = ColorStateList.valueOf(contrastTo(colors.accent))
            if (isControllerVisible) showToolbar()
        }
    }

    override fun onDestroyView(view: View) {
        binding.sideRecycler.adapter = null
        sideAdapter = null
        divider = null
        super.onDestroyView(view)
    }

    private fun setTopHeight(height: Int) {
        if (!isWide) {
            adapter?.topHeight = height
            return
        }
        sideAdapter?.topHeight = height
        binding.recycler.updatePadding(top = height + 4.dpToPx)
        binding.topOverlay.updateLayoutParams<ViewGroup.LayoutParams> { this.height = height }
    }

    override fun setUpScrolling() {
        val recycler = binding.recycler
        val context = recycler.context
        val isSplit = context.isTablet() && context.isLandscape()
        binding.sideRecycler.isVisible = isSplit
        binding.sideDivider.isVisible = isSplit
        binding.topOverlay.isVisible = isSplit
        sideAdapter = if (isSplit) OrderAdapter(this) else null
        if (isSplit) {
            binding.recycler.updateLayoutParams<ViewGroup.LayoutParams> { width = 0 }
            binding.sideRecycler.adapter = sideAdapter
            binding.sideRecycler.layoutManager = LinearLayoutManager(context)
            binding.sideRecycler.itemAnimator = null
        }
        divider =
            GroupedRowDivider(
                recycler.context,
                isGroupedRow = { it is OrderAdapter.ItemHolder },
                isRowInset = { false },
                maskGapWithBackground = false,
            ).also(recycler::addItemDecoration)
        scrollViewWith(
            recycler,
            padBottom = true,
            customPadding = true,
            afterInsets = {
                insets = it
                val toolbar = toolbarHeight?.takeIf { height -> height > 0 } ?: activityBinding?.appBar?.attrToolbarHeight ?: 0
                setTopHeight(toolbar + it.getInsets(systemBars()).top)
                updateBottom()
            },
            liftOnScroll = {
                // Beside the issues, the page reaches up behind it
                isToolbarColored = it && !isWide
                showToolbar()
            },
            onBottomNavUpdate = { updateBottom() },
        )
        recycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(
                    recyclerView: RecyclerView,
                    dx: Int,
                    dy: Int,
                ) {
                    val backdrop = (recyclerView.findViewHolderForAdapterPosition(0) as? OrderPageHolder)?.backdrop
                    backdrop?.translationY =
                        if (recyclerView.canScrollVertically(-1)) max(0f, backdrop.translationY + dy * 0.25f) else 0f
                    updateFab()
                    showToolbarTitle()
                }
            },
        )
    }

    private fun showToolbar() {
        val context = binding.root.context
        val colors = adapter?.colors
        val color = colors?.toolbar ?: context.getResourceColor(R.attr.colorSurfaceContainer)
        val statusColor = colors?.background ?: context.getResourceColor(R.attr.background)
        activityBinding?.appBar?.setBackgroundColor(if (isToolbarColored) color else Color.TRANSPARENT)
        activityBinding?.statusBar?.gradientBackgroundColor = if (isToolbarColored) statusColor else Color.TRANSPARENT
        showToolbarTitle()
    }

    /** The name is on the page already, until that is scrolled away */
    private fun showToolbarTitle() {
        if (!isControllerVisible) return
        val manager = binding.recycler.layoutManager as LinearLayoutManager
        val alpha =
            when {
                isWide -> 0
                manager.itemCount == 0 || manager.findFirstCompletelyVisibleItemPosition() == 0 -> 0
                manager.findFirstVisibleItemPosition() > 0 -> 255
                else -> (binding.recycler.computeVerticalScrollOffset() - 20.dpToPx).coerceIn(0, 255)
            }
        activityBinding?.toolbar?.toolbarTitle?.setTextColorAlpha(alpha)
    }

    override fun onChangeStarted(
        handler: ControllerChangeHandler,
        type: ControllerChangeType,
    ) {
        super.onChangeStarted(handler, type)
        if (type.isEnter) {
            activityBinding?.appBar?.y = 0f
            activityBinding?.appBar?.updateAppBarAfterY(binding.recycler)
            showToolbar()
            return
        }
        val next = router.backstack.lastOrNull()?.controller ?: return
        if (next is DialogController || next is SeeThroughToolbarInterface) return
        val surface = activity?.getResourceColor(R.attr.colorSurface) ?: Color.BLACK
        if (next !is FloatingSearchInterface) activityBinding?.appBar?.setBackgroundColor(surface)
        activityBinding?.statusBar?.gradientBackgroundColor = activity?.getColor(R.color.status_bar) ?: surface
    }

    override fun onItemMenu(id: String) {
        val activity = activity ?: return
        val issue = find(id) ?: return
        val key = issue.entry.issueKey
        val before =
            details
                ?.issues
                .orEmpty()
                .take(issue.position)
                .filter { !it.isRead }
        val actions =
            listOfNotNull(
                (R.string.mark_as_read to { mark(listOf(issue), true) }).takeIf { !issue.isRead },
                (R.string.mark_as_unread to { mark(listOf(issue), false) }).takeIf { issue.isRead },
                (R.string.order_mark_before to { askToMark(before) }).takeIf { before.isNotEmpty() },
                (R.string.order_skip to { skip(key, true) }).takeIf { !issue.isRead && !issue.record.isSkipped },
                (R.string.order_unskip to { skip(key, false) }).takeIf { issue.record.isSkipped },
                R.string.order_choose_other to { choose(issue) },
                issue.manga?.let { manga ->
                    R.string.order_open_comic to { openComic(manga) }
                },
            )
        activity
            .materialAlertDialog()
            .setTitle(issue.entry.title)
            .setItems(actions.map { activity.getString(it.first) }.toTypedArray()) { _, index -> actions[index].second() }
            .show()
    }

    private fun mark(
        issues: List<OrderIssue>,
        isRead: Boolean,
    ) {
        // Goes on when the page is closed
        val library = library
        launchIO { library.mark(issues, isRead) }
    }

    private fun skip(
        key: String,
        isSkipped: Boolean,
    ) = library.store.changeIssues(listOf(key)) { it.copy(isSkipped = isSkipped) }

    private fun askToMark(issues: List<OrderIssue>) {
        val activity = activity ?: return
        val isSent = Injekt.get<TrackManager>().batCave.isLogged
        val info = if (isSent) R.string.order_mark_before_info_account else R.string.order_mark_before_info
        activity
            .materialAlertDialog()
            .setTitle(R.string.order_mark_before)
            .setMessage(activity.getString(info, issues.size))
            .setPositiveButton(R.string.mark_as_read) { _, _ -> mark(issues, true) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Null when none of its comics can be added */
    private fun libraryState(details: OrderDetails): LibraryState? {
        if (library.isSourceMissing) return null
        val comics = details.issues.mapNotNull { it.manga }.distinctBy { it.id }
        return when {
            comics.any { !it.favorite } -> LibraryState.CAN_ADD
            comics.isNotEmpty() && details.order.plainSeries() != null -> LibraryState.ADDED
            else -> null
        }
    }

    private fun addToLibrary() {
        val details = details ?: return
        val comics = details.issues.mapNotNull { it.manga }.distinctBy { it.id }
        val missing = comics.filter { !it.favorite }
        val isPlain = details.order.plainSeries() != null
        when {
            missing.isEmpty() -> comics.firstOrNull()?.let(::openComic)
            isPlain -> addToLibrary(missing.take(1), isPlain = true)
            else -> chooseForLibrary(missing)
        }
    }

    /** A list can have dozens of series, and the user seldom wants to follow them all */
    private fun chooseForLibrary(comics: List<Manga>) {
        val activity = activity ?: return
        val chosen = BooleanArray(comics.size)
        activity
            .materialAlertDialog()
            .setTitle(R.string.order_library_choose)
            .setMultiChoiceItems(comics.map { it.title }.toTypedArray(), chosen) { _, index, isChecked -> chosen[index] = isChecked }
            .setPositiveButton(R.string.add) { _, _ -> addToLibrary(comics.filterIndexed { index, _ -> chosen[index] }) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addToLibrary(
        comics: List<Manga>,
        isPlain: Boolean = false,
    ) {
        val activity = activity ?: return
        val view = view ?: return
        var isAsked = false
        addToLibrary(comics, view, activity, this) {
            if (!isBindingInitialized || this.view == null) return@addToLibrary
            viewScope.launch { load() }
            if (isPlain && !isAsked && comics.all { it.favorite }) {
                isAsked = true
                askToReplace()
            }
        }
    }

    /** With its only series in the library, the list has nothing to add to it */
    private fun askToReplace() {
        val order = details?.order ?: return
        activity
            ?.materialAlertDialog()
            ?.setTitle(R.string.added_to_library)
            ?.setMessage(activity?.getString(R.string.order_library_replace, order.name))
            ?.setPositiveButton(R.string.order_remove) { _, _ -> library.store.remove(order.id) }
            ?.setNegativeButton(R.string.order_keep, null)
            ?.show()
    }

    private fun askToRemove() {
        val order = details?.order ?: return
        activity
            ?.materialAlertDialog()
            ?.setTitle(R.string.order_remove)
            ?.setMessage(activity?.getString(R.string.order_remove_info, order.name))
            // The screen closes when it notices
            ?.setPositiveButton(R.string.remove) { _, _ -> library.store.remove(order.id) }
            ?.setNegativeButton(android.R.string.cancel, null)
            ?.show()
    }

    /** Without waiting for the days it normally takes until a comic is looked for again */
    private fun lookUpMissing(context: Context) {
        val missing =
            details
                ?.issues
                .orEmpty()
                .filter { it.state == IssueState.NO_COMIC || it.state == IssueState.NO_ISSUE }
                .map { it.entry.seriesKey }
        library.store.setOutdated(missing)
        OrderLookupJob.start(context, orderId, isAsked = true)
    }

    companion object {
        internal const val KEY_ORDER = "order"
        private const val ID_PAGE = ":page"
        private const val ID_COUNT = ":count"
        private const val MAX_FIRST = 3
        private const val INFO_SEPARATOR = " · "
        private const val MENU_HIDE_READ = 1
        private const val MENU_GO_TO_NEXT = 2
        private const val MAX_LOOK_UPS = 4
    }
}
