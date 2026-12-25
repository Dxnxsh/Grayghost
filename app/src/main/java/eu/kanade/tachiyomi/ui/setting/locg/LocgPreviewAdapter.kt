package eu.kanade.tachiyomi.ui.setting.locg

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.locg.LeftOutReason
import eu.kanade.tachiyomi.data.locg.LocgEntry
import eu.kanade.tachiyomi.databinding.LocgPreviewHeaderBinding
import eu.kanade.tachiyomi.databinding.LocgPreviewItemBinding
import java.text.DateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date

class LocgPreviewAdapter(
    private val listener: Listener,
    private val dateFormat: DateFormat,
) : ListAdapter<LocgPreviewItem, RecyclerView.ViewHolder>(Diff) {
    interface Listener {
        val isMarkedRead: Boolean
        val isMarkedOwned: Boolean

        fun onMarksChanged(
            isRead: Boolean,
            isOwned: Boolean,
        )

        fun onExpand(id: String)

        fun onTick(
            keys: Set<String>,
            isTicked: Boolean,
        )
    }

    override fun getItemViewType(position: Int) = if (getItem(position) is LocgPreviewItem.Header) HEADER else ITEM

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == HEADER) {
            HeaderHolder(LocgPreviewHeaderBinding.inflate(inflater, parent, false))
        } else {
            ItemHolder(LocgPreviewItemBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
    ) {
        when (val item = getItem(position)) {
            is LocgPreviewItem.Header -> (holder as HeaderHolder).bind(item)
            is LocgPreviewItem.Comic -> (holder as ItemHolder).bind(item)
            is LocgPreviewItem.Issue -> (holder as ItemHolder).bind(item)
        }
    }

    private inner class HeaderHolder(
        private val binding: LocgPreviewHeaderBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: LocgPreviewItem.Header) {
            val title =
                when (item.section) {
                    LocgSection.READY -> R.string.locg_section_ready
                    LocgSection.WAITING -> R.string.locg_section_waiting
                    LocgSection.LEFT_OUT -> R.string.locg_section_left_out
                }
            binding.title.text = itemView.context.getString(title, item.count)
            binding.description.text = item.description
            binding.description.isVisible = item.description.isNotEmpty()
            binding.marks.isVisible = item.section == LocgSection.READY
            binding.markRead.isChecked = listener.isMarkedRead
            binding.markOwned.isChecked = listener.isMarkedOwned
            val onClick = { listener.onMarksChanged(binding.markRead.isChecked, binding.markOwned.isChecked) }
            binding.markRead.setOnClickListener { onClick() }
            binding.markOwned.setOnClickListener { onClick() }
        }
    }

    private inner class ItemHolder(
        private val binding: LocgPreviewItemBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: LocgPreviewItem.Comic) {
            binding.arrow.isInvisible = false
            binding.arrow.setImageResource(if (item.isExpanded) R.drawable.ic_expand_less_24dp else R.drawable.ic_expand_more_24dp)
            val state =
                when (item.ticked) {
                    0 -> MaterialCheckBox.STATE_UNCHECKED
                    item.keys.size -> MaterialCheckBox.STATE_CHECKED
                    else -> MaterialCheckBox.STATE_INDETERMINATE
                }
            val reason = item.reason?.let { itemView.context.getString(textOf(it)) }
            bind(item.title, listOfNotNull(reason, item.labels).joinToString(" · "), item.section, state) {
                listener.onTick(item.keys, item.ticked < item.keys.size)
            }
            itemView.setOnClickListener { listener.onExpand(item.id) }
        }

        fun bind(item: LocgPreviewItem.Issue) {
            binding.arrow.isInvisible = true
            val state = if (item.isTicked) MaterialCheckBox.STATE_CHECKED else MaterialCheckBox.STATE_UNCHECKED
            val onTick = { listener.onTick(setOf(item.entry.key), !item.isTicked) }
            bind(item.entry.row?.title ?: item.entry.label, describe(item.entry), item.section, state, onTick)
            if (item.section == LocgSection.READY) {
                itemView.setOnClickListener { onTick() }
            } else {
                itemView.setOnClickListener(null)
                itemView.isClickable = false
            }
        }

        private fun bind(
            title: String,
            description: String,
            section: LocgSection,
            state: Int,
            onTick: () -> Unit,
        ) {
            binding.title.text = title
            binding.description.text = description
            binding.description.isVisible = description.isNotEmpty()
            binding.checkbox.isVisible = section == LocgSection.READY
            binding.checkbox.checkedState = state
            binding.checkbox.contentDescription = title
            binding.checkbox.setOnClickListener { onTick() }
        }

        private fun describe(entry: LocgEntry): String {
            val context = itemView.context
            val released =
                entry.row?.let { row ->
                    val day = LocalDate.parse(row.releaseDate).atStartOfDay(ZoneId.systemDefault()).toInstant()
                    context.getString(R.string.locg_released, dateFormat.format(Date.from(day)))
                }
            val reason = entry.reason?.let { context.getString(textOf(it)) }
            val read = if (entry.lastRead > 0) context.getString(R.string.locg_read_on, dateFormat.format(Date(entry.lastRead))) else null
            return listOfNotNull(reason ?: released, read).joinToString(" · ")
        }
    }

    private fun textOf(reason: LeftOutReason) =
        when (reason) {
            LeftOutReason.SPECIAL_EDITION -> R.string.locg_special_edition
            LeftOutReason.UNREAD_PARTS -> R.string.locg_unread_parts
            LeftOutReason.NO_DATE -> R.string.locg_no_date
            LeftOutReason.NO_EDITION -> R.string.locg_no_edition
        }

    private object Diff : DiffUtil.ItemCallback<LocgPreviewItem>() {
        override fun areItemsTheSame(
            oldItem: LocgPreviewItem,
            newItem: LocgPreviewItem,
        ) = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: LocgPreviewItem,
            newItem: LocgPreviewItem,
        ) = oldItem == newItem
    }

    private companion object {
        const val HEADER = 0
        const val ITEM = 1
    }
}
