package eu.kanade.tachiyomi.ui.readingorder

import android.content.Context
import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.util.system.contextCompatColor
import eu.kanade.tachiyomi.util.system.getResourceColor
import eu.kanade.tachiyomi.util.system.isInNightMode

/** Colors of a page that go with its cover, the same way as on the page of a comic */
data class OrderColors(
    @param:ColorInt val accent: Int,
    @param:ColorInt val background: Int,
    @param:ColorInt val toolbar: Int,
) {
    companion object {
        fun of(
            context: Context,
            @ColorInt color: Int,
        ) = OrderColors(
            accent = accentOf(context, color),
            background = withHue(context.getResourceColor(R.attr.background), color),
            toolbar = withHue(context.getResourceColor(R.attr.colorSurfaceContainer), color),
        )

        private fun accentOf(
            context: Context,
            @ColorInt color: Int,
        ): Int {
            val luminance = ColorUtils.calculateLuminance(color).toFloat()
            val isDark = context.isInNightMode()
            if (if (isDark) luminance > 0.6f else luminance <= 0.4f) return color
            val contrast = context.contextCompatColor(R.color.colorOnDownloadBadgeDayNight)
            return ColorUtils.blendARGB(color, contrast, if (isDark) (1 - luminance) * 0.33f else luminance * 0.5f)
        }

        private fun withHue(
            @ColorInt base: Int,
            @ColorInt hueOf: Int,
        ): Int {
            val baseHsl = FloatArray(3)
            val hueHsl = FloatArray(3)
            ColorUtils.colorToHSL(base, baseHsl)
            ColorUtils.colorToHSL(hueOf, hueHsl)
            return ColorUtils.HSLToColor(floatArrayOf(hueHsl[0], baseHsl[1], baseHsl[2]))
        }
    }
}

/** Black or white, whichever is easier to read on [background] */
@ColorInt
fun contrastTo(
    @ColorInt background: Int,
): Int {
    val white = ColorUtils.calculateContrast(Color.WHITE, background)
    val black = ColorUtils.calculateContrast(Color.BLACK, background)
    return if (white >= black) Color.WHITE else Color.BLACK
}
