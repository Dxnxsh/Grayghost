package eu.kanade.tachiyomi.ui.readingorder

import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import eu.kanade.tachiyomi.data.readingorder.FeaturedOrders
import eu.kanade.tachiyomi.databinding.ReadingOrderFeaturedBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderFeaturedCardBinding
import eu.kanade.tachiyomi.databinding.ReadingOrderReadingCardBinding
import eu.kanade.tachiyomi.util.system.dpToPx

data class FeaturedCard(
    val id: String,
    val title: String,
    val details: String,
    /** Address of a cover from Wikipedia */
    val cover: String? = null,
    /** The film or series it goes with */
    val release: String? = null,
    /** Cover of a comic on BatCave */
    val comic: OrderCover? = null,
    val isAdded: Boolean = false,
    /** Only for what is being read, which has a wide card */
    val bar: OrderBar? = null,
    val progress: String = "",
    val hasMenu: Boolean = false,
)

/** A row of lists with their covers, which scrolls sideways */
class FeaturedHolder(
    private val binding: ReadingOrderFeaturedBinding,
    private val listener: OrderAdapter.Listener,
) : RecyclerView.ViewHolder(binding.root) {
    private val adapter = CardAdapter()
    private val layoutManager = GridLayoutManager(itemView.context, 1, RecyclerView.HORIZONTAL, false)
    private var cardWidth = 0
    private var shownRow: String? = null

    init {
        binding.recycler.layoutManager = layoutManager
        binding.recycler.adapter = adapter
        // A changed card would fade out and in again
        binding.recycler.itemAnimator = null
    }

    fun bind(row: OrderRow.Featured) {
        binding.title.text = row.title
        layoutManager.spanCount = row.lines
        binding.recycler.updateLayoutParams {
            height = if (row.lines > 1) (row.lines * OwnLayout.CARD_HEIGHT).dpToPx else ViewGroup.LayoutParams.WRAP_CONTENT
        }
        if (cardWidth != row.cardWidth) {
            cardWidth = row.cardWidth
            adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }
        val isOther = shownRow != row.id
        shownRow = row.id
        adapter.submitList(row.cards) {
            // This was showing another row, which may have been scrolled
            if (isOther && shownRow == row.id) binding.recycler.scrollToPosition(0)
        }
    }

    private inner class CardAdapter : ListAdapter<FeaturedCard, CardHolder>(Diff) {
        override fun getItemViewType(position: Int) = if (getItem(position).bar != null) READING else COVER

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ): CardHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == READING) {
                ReadingHolder(ReadingOrderReadingCardBinding.inflate(inflater, parent, false))
            } else {
                CoverHolder(ReadingOrderFeaturedCardBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(
            holder: CardHolder,
            position: Int,
        ) {
            val card = getItem(position)
            holder.itemView.setOnClickListener { listener.onItemClick(card.id) }
            holder.itemView.setOnLongClickListener {
                if (card.hasMenu) listener.onItemMenu(card.id)
                card.hasMenu
            }
            if (card.bar != null && cardWidth > 0) holder.itemView.updateLayoutParams { width = cardWidth.dpToPx }
            holder.bind(card)
        }
    }

    private abstract class CardHolder(
        view: View,
    ) : RecyclerView.ViewHolder(view) {
        private var shownCover: Any? = null

        abstract fun bind(card: FeaturedCard)

        /** The well-known cover, or else that of a comic. One that is there already stays as it is. */
        protected fun ImageView.show(
            card: FeaturedCard,
            placeholder: View? = null,
        ) {
            val cover = card.cover ?: card.comic
            if (cover != null && cover == shownCover) return
            shownCover = cover
            dispose()
            setImageDrawable(null)
            placeholder?.isVisible = true
            if (cover == null) return
            load(card.cover ?: card.comic?.toManga()) {
                crossfade(true)
                if (card.cover != null) setHeader("User-Agent", FeaturedOrders.USER_AGENT)
                listener(
                    onSuccess = { _, _ -> if (shownCover == cover) placeholder?.isVisible = false },
                    // It is tried again the next time
                    onError = { _, _ -> if (shownCover == cover) shownCover = null },
                )
            }
        }
    }

    private class ReadingHolder(
        private val binding: ReadingOrderReadingCardBinding,
    ) : CardHolder(binding.root) {
        override fun bind(card: FeaturedCard) {
            binding.title.text = card.title
            binding.details.text = card.details
            binding.progress.text = card.progress
            binding.bar.max = card.bar?.total?.coerceAtLeast(1) ?: 1
            binding.bar.progress = card.bar?.done ?: 0
            binding.cover.show(card)
        }
    }

    private class CoverHolder(
        private val binding: ReadingOrderFeaturedCardBinding,
    ) : CardHolder(binding.root) {
        override fun bind(card: FeaturedCard) {
            binding.title.text = card.title
            binding.details.text = card.details
            binding.details.isVisible = card.release == null
            binding.release.text = card.release
            binding.release.isVisible = card.release != null
            binding.added.isVisible = card.isAdded
            // As high as with the longest text, so the row keeps its height while it scrolls
            val lines = if (card.release != null) RELEASE_TEXT_SP else TEXT_SP
            val text = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, lines, itemView.resources.displayMetrics)
            itemView.minimumHeight = COVER_DP.dpToPx + text.toInt()
            binding.cover.show(card, binding.placeholder)
        }
    }

    private companion object {
        const val COVER = 0
        const val READING = 1

        /** The cover and the space around it */
        const val COVER_DP = 198
        const val TEXT_SP = 56f
        const val RELEASE_TEXT_SP = 88f
    }

    private object Diff : DiffUtil.ItemCallback<FeaturedCard>() {
        override fun areItemsTheSame(
            oldItem: FeaturedCard,
            newItem: FeaturedCard,
        ) = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: FeaturedCard,
            newItem: FeaturedCard,
        ) = oldItem == newItem
    }
}
