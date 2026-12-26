package eu.kanade.tachiyomi.ui.readingorder

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.view.View
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.google.android.material.progressindicator.CircularProgressIndicatorSpec
import com.google.android.material.progressindicator.IndeterminateDrawable
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.databinding.ReadingOrderPageHeaderBinding
import eu.kanade.tachiyomi.util.system.getResourceColor
import eu.kanade.tachiyomi.util.system.hueShiftedTo

/** The top of a reading order: made like that of a comic, with how far the user is beside the cover */
class OrderPageHolder(
    private val binding: ReadingOrderPageHeaderBinding,
    private val listener: OrderAdapter.Listener,
) : RecyclerView.ViewHolder(binding.root) {
    val backdrop: View get() = binding.backdrop
    private val context = binding.root.context
    private var shownCover: OrderCover? = null
    private val searchIcon = binding.missingButton.icon
    private val waitIcon by lazy { AppCompatResources.getDrawable(context, R.drawable.ic_progress_clock_24dp) }
    private val spinner by lazy {
        val style = com.google.android.material.R.style.Widget_Material3_CircularProgressIndicator_ExtraSmall
        IndeterminateDrawable.createCircularDrawable(context, CircularProgressIndicatorSpec(context, null, 0, style))
    }

    /** The colors of the theme, whose hue then goes by the cover */
    private val textColors: Map<TextView, Int> =
        with(binding) {
            listOf(title, author, info, progress, aboutLabel, summary, about, issuesTitle, filtersText)
                .associateWith { it.currentTextColor }
        }

    init {
        with(binding) {
            coverCard.setOnClickListener { listener.onPageAction(PageAction.COVER, it) }
            startButton.setOnClickListener { listener.onPageAction(PageAction.START, it) }
            addedButton.setOnClickListener {
                // It only leaves the app after a question
                addedButton.isChecked = true
                listener.onPageAction(PageAction.ADDED, it)
            }
            libraryButton.setOnClickListener { listener.onPageAction(PageAction.LIBRARY, it) }
            missingButton.setOnClickListener { listener.onPageAction(PageAction.MISSING, it) }
            summary.setOnClickListener { listener.onPageAction(PageAction.SUMMARY, it) }
            moreButton.setOnClickListener { listener.onPageAction(PageAction.SUMMARY, it) }
            sourceButton.setOnClickListener { listener.onPageAction(PageAction.SOURCE, it) }
            action.setOnClickListener { listener.onPageAction(PageAction.PROBLEM, it) }
            issuesLayout.setOnClickListener { listener.onPageAction(PageAction.FILTER, filterButton) }
        }
    }

    fun bind(
        row: OrderRow.Page,
        colors: OrderColors?,
        topHeight: Int,
    ) = with(binding) {
        if (topHeight > 0) topView.updateLayoutParams<ConstraintLayout.LayoutParams> { height = topHeight }
        title.text = row.title
        author.show(row.author)
        info.show(row.info)
        progress.text = row.progress
        progress.isVisible = row.bar.total > 0
        bar.isVisible = row.bar.total > 0
        bar.max = row.bar.total.coerceAtLeast(1)
        bar.progress = row.bar.done
        addedButton.isCheckable = true
        addedButton.isChecked = true
        missingButton.isVisible = row.canFindMissing || row.canFindRest || row.search != null
        missingButton.text =
            row.search?.short ?: context.getString(if (row.canFindRest) R.string.order_find_rest else R.string.order_find_missing)
        missingButton.contentDescription = row.search?.text
        val icon =
            when (row.search?.isMoving) {
                true -> spinner
                false -> waitIcon
                null -> searchIcon
            }
        if (missingButton.icon !== icon) missingButton.icon = icon
        libraryButton.isVisible = row.library != null
        row.library?.let { state ->
            libraryButton.setText(if (state == LibraryState.ADDED) R.string.in_library else R.string.add_to_library)
            libraryButton.setIconResource(if (state == LibraryState.ADDED) R.drawable.ic_heart_24dp else R.drawable.ic_heart_outline_24dp)
        }
        summary.show(row.summary.orEmpty())
        summary.maxLines = if (row.isSummaryLong || row.isBeside) Int.MAX_VALUE else SHORT_LINES
        sourceButton.isVisible = row.summary != null
        moreButton.isVisible = row.summary != null && !row.isBeside
        moreButton.setText(if (row.isSummaryLong) R.string.less else R.string.more)
        about.show(row.about)
        action.text = row.action
        action.isVisible = row.action != null
        startButton.text = row.start
        startButton.isEnabled = row.canStart
        issuesLayout.isVisible = !row.isBeside
        placeStartButton(row.isBeside)
        issuesTitle.text = row.count
        filtersText.text = row.filter
        show(row.cover)
        show(colors)
    }

    /** Above the text when beside the issues, as for a comic, so a long text does not push it out of sight */
    private fun placeStartButton(isAboveText: Boolean) {
        with(binding) {
            buttonLayout.updateLayoutParams<ConstraintLayout.LayoutParams> {
                bottomToTop = if (isAboveText) startButton.id else aboutLabel.id
            }
            startButton.updateLayoutParams<ConstraintLayout.LayoutParams> {
                topToBottom = if (isAboveText) buttonLayout.id else action.id
            }
            aboutLabel.updateLayoutParams<ConstraintLayout.LayoutParams> {
                topToBottom = if (isAboveText) startButton.id else buttonLayout.id
            }
            issuesLayout.updateLayoutParams<ConstraintLayout.LayoutParams> {
                topToBottom = if (isAboveText) action.id else startButton.id
            }
        }
    }

    private fun TextView.show(text: String) {
        this.text = text
        isVisible = text.isNotEmpty()
    }

    private fun show(cover: OrderCover?) {
        if (cover == shownCover) return
        shownCover = cover
        if (cover == null) {
            binding.cover.dispose()
            binding.cover.setImageDrawable(null)
            binding.backdrop.setImageDrawable(null)
            return
        }
        binding.cover.load(cover.toManga()) {
            // Its colors have to be read
            allowHardware(false)
            listener(
                onSuccess = { _, result ->
                    val bitmap = (result.drawable as? BitmapDrawable)?.bitmap ?: return@listener
                    if (shownCover != cover) return@listener
                    showBackdrop(bitmap)
                    listener.onPageCover(bitmap)
                },
            )
        }
    }

    private fun showBackdrop(cover: Bitmap) {
        val height = (cover.height * BACKDROP_PART).toInt().coerceAtLeast(1)
        binding.backdrop.setImageDrawable(Bitmap.createBitmap(cover, 0, 0, cover.width, height).toDrawable(context.resources))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        binding.backdrop.alpha = 0.2f
        binding.backdrop.setRenderEffect(RenderEffect.createBlurEffect(20f, 20f, Shader.TileMode.MIRROR))
    }

    private fun show(colors: OrderColors?) {
        val accent = colors?.accent ?: context.getResourceColor(R.attr.colorPrimary)
        val background = colors?.background ?: context.getResourceColor(R.attr.background)
        textColors.forEach { (view, color) -> view.setTextColor(color.hueShiftedTo(colors?.accent)) }
        with(binding) {
            trueBackdrop.setBackgroundColor(background)
            backdropGradient.backgroundTintList = ColorStateList.valueOf(background)
            backdropFill.setBackgroundColor(background)
            filterButton.imageTintList = ColorStateList.valueOf(accent)
            bar.setIndicatorColor(accent)
            bar.trackColor = ColorUtils.setAlphaComponent(accent, TRACK_ALPHA)
            listOf(moreButton, sourceButton, missingButton, libraryButton, action).forEach { it.setTextColor(accent) }
            missingButton.iconTint = ColorStateList.valueOf(accent)
            libraryButton.iconTint = ColorStateList.valueOf(accent)
            // Checked, like "In library"
            val checked = ColorUtils.blendARGB(accent, background, 0.706f)
            addedButton.backgroundTintList = ColorStateList.valueOf(checked)
            addedButton.setTextColor(contrastTo(checked))
            addedButton.iconTint = ColorStateList.valueOf(contrastTo(checked))
            addedButton.strokeColor = ColorStateList.valueOf(Color.TRANSPARENT)
            val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
            val disabled = ColorUtils.setAlphaComponent(context.getResourceColor(R.attr.colorOnSurface), DISABLED_ALPHA)
            startButton.backgroundTintList = ColorStateList(states, intArrayOf(ColorUtils.setAlphaComponent(disabled, TRACK_ALPHA), accent))
            startButton.setTextColor(ColorStateList(states, intArrayOf(disabled, contrastTo(accent))))
        }
    }

    private companion object {
        const val SHORT_LINES = 3

        /** The upper part, where faces usually are */
        const val BACKDROP_PART = 0.835f
        const val TRACK_ALPHA = 43
        const val DISABLED_ALPHA = 97
    }
}
