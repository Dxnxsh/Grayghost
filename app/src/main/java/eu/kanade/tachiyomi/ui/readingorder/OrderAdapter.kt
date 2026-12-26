package eu.kanade.tachiyomi.ui.readingorder

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.drawable.RippleDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.DrawableRes
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePaddingRelative
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.google.android.material.chip.Chip
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.databinding.ChapterHeaderItemBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderChipsBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderFeaturedBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderHeaderBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderItemBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderPageHeaderBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderPairBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderResultBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderSectionBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderSourceBinding
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.getResourceColor
import eu.kanade.tachiyomi.util.system.hueShiftedTo

/** A cover, compared by its address */
data class OrderCover(
    val comicUrl: String,
    val title: String,
    val coverUrl: String,
    val sourceId: Long,
)

/** To load it like any other cover of the app */
fun OrderCover.toManga(): Manga = Manga.create(comicUrl, title, sourceId).also { it.thumbnail_url = coverUrl }

/** How far something is */
data class OrderBar(
    val done: Int,
    val total: Int,
)

sealed interface OrderRow {
    val id: String

    data class Header(
        override val id: String,
        val title: String,
        val description: String = "",
        val bar: OrderBar? = null,
        val status: String = "",
        val statusBar: OrderBar? = null,
        /** Text of the button */
        val action: String? = null,
    ) : OrderRow

    /** Top of the page of a reading order, which looks like that of a comic */
    data class Page(
        override val id: String,
        val title: String,
        val author: String,
        val info: String,
        val progress: String,
        val bar: OrderBar,
        val cover: OrderCover?,
        val summary: String?,
        val isSummaryLong: Boolean,
        val about: String,
        /** Text of the button for what the user has to do */
        val action: String?,
        /** Null when there is nothing for the library */
        val library: LibraryState?,
        val canFindMissing: Boolean,
        /** Some of it is only looked up when the user gets closer */
        val canFindRest: Boolean,
        /** What goes on after the user asked to find more. The button for that tells it, as nobody has to wait for it. */
        val search: SearchState?,
        val start: String,
        val canStart: Boolean,
        val count: String,
        val filter: String,
        /** There is a list beside it instead of below it */
        val isBeside: Boolean,
    ) : OrderRow

    /** Top of the issues when they are beside the page */
    data class Count(
        override val id: String,
        val count: String,
        val filter: String,
    ) : OrderRow

    data class Chips(
        override val id: String,
        val names: List<String>,
        val selected: Int,
    ) : OrderRow

    /** Who made the lists below it. Tapping it shows all of them. */
    data class Source(
        override val id: String,
        val title: String,
        /** Null when all of them are below it already */
        val more: String?,
    ) : OrderRow

    /** A list that can be added. Those that belong together form one card. */
    data class Result(
        override val id: String,
        val title: String,
        val details: String,
        val isAdded: Boolean,
        val isFirst: Boolean,
        val isLast: Boolean,
    ) : OrderRow

    /** Starts a part of the screen */
    data class Section(
        override val id: String,
        val title: String,
        val description: String,
        /** Text of the button */
        val action: String,
    ) : OrderRow

    /** Lists beside each other */
    data class Featured(
        override val id: String,
        val title: String,
        val cards: List<FeaturedCard>,
        /** Of the wide cards, in dp */
        val cardWidth: Int = 0,
        val lines: Int = 1,
    ) : OrderRow

    /** Two rows beside each other */
    data class Pair(
        override val id: String,
        val first: Featured,
        val second: Featured,
        /** In dp */
        val firstWidth: Int,
    ) : OrderRow

    data class Item(
        override val id: String,
        val title: String,
        val description: String,
        val cover: OrderCover? = null,
        val hasCover: Boolean = true,
        val bar: OrderBar? = null,
        @param:DrawableRes val mark: Int = 0,
        val isDimmed: Boolean = false,
        val hasMenu: Boolean = false,
        /** Holding it does something, without a button for that */
        val canHold: Boolean = false,
    ) : OrderRow
}

/** What can be tapped at the top of a reading order */
enum class LibraryState { CAN_ADD, ADDED }

/** @param isMoving whether something is being looked up, and not waited for */
data class SearchState(
    val text: String,
    /** For a button */
    val short: String,
    val isMoving: Boolean,
)

enum class PageAction { COVER, START, ADDED, LIBRARY, MISSING, SUMMARY, SOURCE, PROBLEM, FILTER }

/** Rows of all reading order screens */
class OrderAdapter(
    private val listener: Listener,
) : ListAdapter<OrderRow, RecyclerView.ViewHolder>(Diff) {
    interface Listener {
        fun onItemClick(id: String)

        fun onItemMenu(id: String) = Unit

        fun onHeaderAction(id: String) = Unit

        fun onPageAction(
            action: PageAction,
            view: View,
        ) = Unit

        /** The cover of the page was loaded */
        fun onPageCover(cover: Bitmap) = Unit

        fun onChip(
            id: String,
            index: Int,
        ) = Unit
    }

    /** Of the cover, when the page goes by that */
    var colors: OrderColors? = null
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, itemCount, value)
        }

    /** Space for the toolbar and what is above it */
    var topHeight = 0
        set(value) {
            if (field == value) return
            field = value
            if (itemCount > 0) notifyItemChanged(0, value)
        }

    override fun getItemViewType(position: Int) =
        when (getItem(position)) {
            is OrderRow.Header -> HEADER
            is OrderRow.Page -> PAGE
            is OrderRow.Count -> COUNT
            is OrderRow.Chips -> CHIPS
            is OrderRow.Source -> SOURCE
            is OrderRow.Result -> RESULT
            is OrderRow.Section -> SECTION
            is OrderRow.Pair -> PAIR
            is OrderRow.Featured -> FEATURED
            is OrderRow.Item -> ITEM
        }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            HEADER -> HeaderHolder(ReadingOrderHeaderBinding.inflate(inflater, parent, false))
            PAGE -> OrderPageHolder(ReadingOrderPageHeaderBinding.inflate(inflater, parent, false), listener)
            COUNT -> CountHolder(ChapterHeaderItemBinding.inflate(inflater, parent, false))
            CHIPS -> ChipsHolder(ReadingOrderChipsBinding.inflate(inflater, parent, false))
            SOURCE -> SourceHolder(ReadingOrderSourceBinding.inflate(inflater, parent, false))
            RESULT -> ResultHolder(ReadingOrderResultBinding.inflate(inflater, parent, false))
            SECTION -> SectionHolder(ReadingOrderSectionBinding.inflate(inflater, parent, false))
            PAIR -> PairHolder(ReadingOrderPairBinding.inflate(inflater, parent, false))
            FEATURED -> FeaturedHolder(ReadingOrderFeaturedBinding.inflate(inflater, parent, false), listener)
            else -> ItemHolder(ReadingOrderItemBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
    ) {
        when (val row = getItem(position)) {
            is OrderRow.Header -> (holder as HeaderHolder).bind(row)
            is OrderRow.Page -> (holder as OrderPageHolder).bind(row, colors, topHeight)
            is OrderRow.Count -> (holder as CountHolder).bind(row)
            is OrderRow.Chips -> (holder as ChipsHolder).bind(row)
            is OrderRow.Source -> (holder as SourceHolder).bind(row)
            is OrderRow.Result -> (holder as ResultHolder).bind(row)
            is OrderRow.Section -> (holder as SectionHolder).bind(row)
            is OrderRow.Pair -> (holder as PairHolder).bind(row)
            is OrderRow.Featured -> (holder as FeaturedHolder).bind(row)
            is OrderRow.Item -> (holder as ItemHolder).bind(row)
        }
    }

    private inner class HeaderHolder(
        private val binding: ReadingOrderHeaderBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: OrderRow.Header) {
            binding.title.text = row.title
            binding.description.text = row.description
            binding.description.isVisible = row.description.isNotEmpty()
            binding.bar.show(row.bar)
            binding.status.text = row.status
            binding.status.isVisible = row.status.isNotEmpty()
            binding.statusBar.show(row.statusBar)
            binding.action.text = row.action
            binding.action.isVisible = row.action != null
            binding.action.setOnClickListener { listener.onHeaderAction(row.id) }
        }
    }

    private inner class PairHolder(
        private val binding: ReadingOrderPairBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        private val first = FeaturedHolder(binding.first, listener)
        private val second = FeaturedHolder(binding.second, listener)

        fun bind(row: OrderRow.Pair) {
            binding.first.root.updateLayoutParams { width = row.firstWidth.dpToPx }
            first.bind(row.first)
            second.bind(row.second)
        }
    }

    private inner class SectionHolder(
        private val binding: ReadingOrderSectionBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: OrderRow.Section) {
            binding.title.text = row.title
            binding.description.text = row.description
            binding.action.text = row.action
            binding.action.setOnClickListener { listener.onHeaderAction(row.id) }
        }
    }

    private inner class CountHolder(
        private val binding: ChapterHeaderItemBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        private val titleColor = binding.chaptersTitle.currentTextColor
        private val filterColor = binding.filtersText.currentTextColor

        fun bind(row: OrderRow.Count) {
            val accent = colors?.accent
            binding.chaptersTitle.text = row.count
            binding.chaptersTitle.setTextColor(titleColor.hueShiftedTo(accent))
            binding.filtersText.text = row.filter
            binding.filtersText.setTextColor(filterColor.hueShiftedTo(accent))
            binding.filterButton.imageTintList = ColorStateList.valueOf(accent ?: itemView.context.getResourceColor(R.attr.colorPrimary))
            itemView.setOnClickListener { listener.onPageAction(PageAction.FILTER, binding.filterButton) }
        }
    }

    private inner class ChipsHolder(
        private val binding: ReadingOrderChipsBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: OrderRow.Chips) {
            binding.chips.setOnCheckedStateChangeListener(null)
            binding.chips.removeAllViews()
            row.names.forEachIndexed { index, name ->
                val chip = Chip(itemView.context, null, com.google.android.material.R.attr.chipStyle)
                chip.id = View.generateViewId()
                chip.text = name
                chip.isCheckable = true
                chip.isChecked = index == row.selected
                chip.setOnClickListener { listener.onChip(row.id, index) }
                binding.chips.addView(chip)
            }
        }
    }

    private inner class SourceHolder(
        private val binding: ReadingOrderSourceBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: OrderRow.Source) {
            binding.title.text = row.title
            binding.more.text = row.more
            binding.more.isVisible = row.more != null
            itemView.setOnClickListener { listener.onHeaderAction(row.id) }
            itemView.isClickable = row.more != null
        }
    }

    private inner class ResultHolder(
        private val binding: ReadingOrderResultBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        private val card = MaterialShapeDrawable()

        init {
            val context = itemView.context
            card.fillColor = ColorStateList.valueOf(context.getResourceColor(R.attr.colorSurfaceContainerHigh))
            val ripple = ColorStateList.valueOf(context.getResourceColor(R.attr.colorControlHighlight))
            itemView.background = RippleDrawable(ripple, card, null)
        }

        fun bind(row: OrderRow.Result) {
            val outer = 16.dpToPx.toFloat()
            val inner = 4.dpToPx.toFloat()
            val top = if (row.isFirst) outer else inner
            val bottom = if (row.isLast) outer else inner
            card.shapeAppearanceModel =
                ShapeAppearanceModel
                    .builder()
                    .setTopLeftCornerSize(top)
                    .setTopRightCornerSize(top)
                    .setBottomLeftCornerSize(bottom)
                    .setBottomRightCornerSize(bottom)
                    .build()
            binding.title.text = row.title
            binding.details.text = row.details
            binding.added.isVisible = row.isAdded
            itemView.setOnClickListener { listener.onItemClick(row.id) }
        }
    }

    inner class ItemHolder(
        private val binding: ReadingOrderItemBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        private val titleColor = binding.title.currentTextColor
        private val descriptionColor = binding.description.currentTextColor

        fun bind(row: OrderRow.Item) {
            binding.title.text = row.title
            binding.description.text = row.description
            binding.description.isVisible = row.description.isNotEmpty()
            binding.bar.show(row.bar)
            binding.cover.isVisible = row.hasCover
            binding.cover.show(row.cover)
            binding.mark.isVisible = row.mark != 0
            if (row.mark != 0) binding.mark.setImageResource(row.mark)
            binding.more.isVisible = row.hasMenu
            itemView.updatePaddingRelative(end = if (row.hasMenu) 4.dpToPx else 16.dpToPx)
            binding.more.setOnClickListener { listener.onItemMenu(row.id) }
            val alpha = if (row.isDimmed) DIMMED else 1f
            binding.title.alpha = alpha
            binding.cover.alpha = alpha
            val accent = colors?.accent
            binding.title.setTextColor(titleColor.hueShiftedTo(accent))
            binding.description.setTextColor(descriptionColor.hueShiftedTo(accent))
            binding.mark.imageTintList = ColorStateList.valueOf(accent ?: itemView.context.getResourceColor(R.attr.colorPrimary))
            itemView.setOnClickListener { listener.onItemClick(row.id) }
            itemView.setOnLongClickListener {
                val canHold = row.hasMenu || row.canHold
                if (canHold) listener.onItemMenu(row.id)
                canHold
            }
        }
    }

    private fun LinearProgressIndicator.show(bar: OrderBar?) {
        isVisible = bar != null
        if (bar == null) return
        max = bar.total.coerceAtLeast(1)
        progress = bar.done
    }

    private fun ImageView.show(cover: OrderCover?) {
        if (cover == null) {
            dispose()
            setImageDrawable(null)
            return
        }
        // Kept by its address, as the comic may not be saved yet
        load(cover.toManga())
    }

    private object Diff : DiffUtil.ItemCallback<OrderRow>() {
        override fun areItemsTheSame(
            oldItem: OrderRow,
            newItem: OrderRow,
        ) = oldItem.id == newItem.id && oldItem::class == newItem::class

        override fun areContentsTheSame(
            oldItem: OrderRow,
            newItem: OrderRow,
        ) = oldItem == newItem

        /** Rows of covers are changed where they are, so only what is new in them is drawn again */
        override fun getChangePayload(
            oldItem: OrderRow,
            newItem: OrderRow,
        ): Any? = if (newItem is OrderRow.Featured || newItem is OrderRow.Pair) Unit else null
    }

    private companion object {
        const val HEADER = 0
        const val CHIPS = 1
        const val ITEM = 2
        const val PAGE = 3
        const val COUNT = 4
        const val SOURCE = 5
        const val RESULT = 6
        const val FEATURED = 7
        const val SECTION = 8
        const val PAIR = 9
        const val DIMMED = 0.5f
    }
}
