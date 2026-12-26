package eu.kanade.tachiyomi.ui.readingorder

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.google.android.material.snackbar.Snackbar
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.readingorder.OrderIssue
import eu.kanade.tachiyomi.data.readingorder.OrderStore
import eu.kanade.tachiyomi.data.readingorder.OwnList
import eu.kanade.tachiyomi.databinding.ReadingOrderItemBinding
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.getResourceColor
import eu.kanade.tachiyomi.util.system.getResourceDrawable
import eu.kanade.tachiyomi.util.system.materialAlertDialog
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.view.snack
import eu.kanade.tachiyomi.util.view.withFadeTransaction
import kotlinx.coroutines.launch

/** Changes the order of a list of the user's own, and what is in it. Every change is saved at once. */
class OrderEditController(
    bundle: Bundle,
) : BaseOrderController(bundle) {
    constructor(orderId: String) : this(bundleOf(KEY_ORDER to orderId))

    private val orderId = bundle.getString(KEY_ORDER).orEmpty()
    private val issues = mutableListOf<OrderIssue>()
    private val rows = Rows()
    private val touchHelper = ItemTouchHelper(Dragging())
    private var isMoving = false

    override fun getTitle(): String? = activity?.getString(R.string.order_edit)

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        binding.recycler.adapter = rows
        touchHelper.attachToRecyclerView(binding.recycler)
        showFab(view.context.getString(R.string.order_add_issues), R.drawable.ic_add_24dp) {
            router.pushController(OrderAddController(orderId).withFadeTransaction())
        }
        viewScope.launch { OrderStore.changes.collect { if (!isMoving) load() } }
    }

    override fun onDestroyView(view: View) {
        touchHelper.attachToRecyclerView(null)
        super.onDestroyView(view)
    }

    @SuppressLint("NotifyDataSetChanged")
    private suspend fun load() {
        val order = withIOContext { library.store.get(orderId) }
        if (order == null) {
            if (isAttached) router.popController(this)
            return
        }
        val loaded = library.load(order).issues
        // Dragging can have started meanwhile, which saves what is on the screen
        if (isMoving) return
        binding.progress.isVisible = false
        if (loaded.isEmpty()) {
            binding.emptyView.show(R.drawable.ic_format_list_numbered_24dp, R.string.order_empty)
        } else {
            binding.emptyView.hide()
        }
        // What was changed here is shown already
        val isShown = loaded.map { it.entry.issueKey } == issues.map { it.entry.issueKey }
        issues.clear()
        issues += loaded
        if (!isShown) rows.notifyDataSetChanged()
    }

    private fun save() {
        val keys = issues.map { it.entry.issueKey }
        library.store.edit(orderId) { OwnList.arrange(it, keys) }
    }

    private fun move(
        from: Int,
        to: Int,
    ) {
        issues.add(to, issues.removeAt(from))
        rows.notifyItemMoved(from, to)
        rows.notifyItemRangeChanged(minOf(from, to), kotlin.math.abs(from - to) + 1, Unit)
    }

    private fun remove(position: Int) {
        val issue = issues.getOrNull(position) ?: return
        issues.removeAt(position)
        rows.notifyItemRemoved(position)
        rows.notifyItemRangeChanged(position, issues.size - position, Unit)
        library.store.edit(orderId) { OwnList.remove(it, issue.entry.issueKey) }
        val store = library.store
        val text = binding.root.context.getString(R.string.order_removed_issue, issue.entry.title)
        view?.snack(text, Snackbar.LENGTH_LONG) {
            setAction(R.string.undo) { store.edit(orderId) { OwnList.insert(it, issue.entry, position) } }
        }
    }

    /** For long lists, where dragging takes a while */
    private fun askToMove(position: Int) {
        val activity = activity ?: return
        val issue = issues.getOrNull(position) ?: return
        val names = listOf(R.string.move_to_top, R.string.move_to_bottom, R.string.remove).map(activity::getString)
        activity
            .materialAlertDialog()
            .setTitle(issue.entry.title)
            .setItems(names.toTypedArray()) { _, index ->
                val current = issues.indexOfFirst { it.entry.issueKey == issue.entry.issueKey }
                if (current < 0 || !isBindingInitialized) return@setItems
                if (index == 2) return@setItems remove(current)
                move(current, if (index == 0) 0 else issues.lastIndex)
                save()
            }.show()
    }

    override fun onItemClick(id: String) = Unit

    private inner class Dragging : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from !in issues.indices || to !in issues.indices) return false
            move(from, to)
            return true
        }

        override fun onSwiped(
            viewHolder: RecyclerView.ViewHolder,
            direction: Int,
        ) = Unit

        override fun onSelectedChanged(
            viewHolder: RecyclerView.ViewHolder?,
            actionState: Int,
        ) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState != ItemTouchHelper.ACTION_STATE_DRAG) return
            isMoving = true
            viewHolder?.itemView?.let { it.setBackgroundColor(it.context.getResourceColor(R.attr.colorSurfaceContainerHigh)) }
        }

        override fun clearView(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
        ) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.setBackgroundResource(R.drawable.list_item_selector)
            if (!isMoving) return
            isMoving = false
            save()
        }
    }

    private inner class Rows : RecyclerView.Adapter<RowHolder>() {
        override fun getItemCount() = issues.size

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ) = RowHolder(ReadingOrderItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(
            holder: RowHolder,
            position: Int,
        ) = holder.bind(issues[position], position)
    }

    @SuppressLint("ClickableViewAccessibility")
    private inner class RowHolder(
        private val binding: ReadingOrderItemBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        init {
            val context = itemView.context
            binding.bar.isVisible = false
            binding.mark.apply {
                updateLayoutParams {
                    width = 48.dpToPx
                    height = 48.dpToPx
                }
                setPadding(12.dpToPx, 12.dpToPx, 12.dpToPx, 12.dpToPx)
                setImageResource(R.drawable.ic_close_24dp)
                background = context.getResourceDrawable(R.attr.selectableItemBackgroundBorderless)
                contentDescription = context.getString(R.string.remove)
                setOnClickListener { remove(bindingAdapterPosition) }
            }
            binding.more.apply {
                setImageResource(R.drawable.ic_drag_handle_24dp)
                contentDescription = context.getString(R.string.order_move)
                setOnClickListener { askToMove(bindingAdapterPosition) }
                setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(this@RowHolder)
                    false
                }
            }
            itemView.setOnClickListener { askToMove(bindingAdapterPosition) }
        }

        fun bind(
            issue: OrderIssue,
            position: Int,
        ) {
            binding.title.text = issue.entry.title
            binding.description.text = (position + 1).toString()
            val cover = coverOf(issue)
            if (cover == null) {
                binding.cover.dispose()
                binding.cover.setImageDrawable(null)
            } else {
                binding.cover.load(cover.toManga())
            }
        }
    }

    private companion object {
        const val KEY_ORDER = "order"
    }
}
