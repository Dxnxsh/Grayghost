package eu.kanade.tachiyomi.data.readingorder

import android.content.Context
import androidx.core.content.edit

/**
 * Remembers which reading order a chapter was last opened from, so that Recents can go on there. It isn't
 * kept with the lists, as chapter ids only mean something on this device.
 */
class OrderHistory(
    context: Context,
) {
    private val preferences = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** The reading order of each chapter by its id, with the one opened last at the end */
    fun getAll(): Map<Long, String> = decode(preferences.getString(KEY, null).orEmpty())

    /** Remembers that a chapter was opened from the list with [orderId], or outside of any when that is null */
    fun set(
        chapterId: Long,
        orderId: String?,
    ) = synchronized(lock) {
        val current = getAll()
        if (orderId == null && chapterId !in current) return@synchronized
        val changed = change(current, chapterId, orderId)
        preferences.edit { putString(KEY, encode(changed)) }
    }

    companion object {
        private const val NAME = "reading_order_history"
        private const val KEY = "chapters"
        private const val MAX_CHAPTERS = 300
        private val lock = Any()

        fun change(
            current: Map<Long, String>,
            chapterId: Long,
            orderId: String?,
            max: Int = MAX_CHAPTERS,
        ): Map<Long, String> {
            val changed = LinkedHashMap(current)
            // Also when it stays in the same list, so that it moves to the end
            changed.remove(chapterId)
            if (orderId != null) changed[chapterId] = orderId
            return changed.entries.drop((changed.size - max).coerceAtLeast(0)).associate { it.key to it.value }
        }

        fun encode(chapters: Map<Long, String>): String = chapters.entries.joinToString("\n") { "${it.key}:${it.value}" }

        fun decode(text: String): Map<Long, String> =
            text
                .lineSequence()
                .mapNotNull { line ->
                    val chapterId = line.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
                    val orderId = line.substringAfter(':', "").ifEmpty { return@mapNotNull null }
                    chapterId to orderId
                }.toMap()

        /** The chapter that was opened last in each list */
        fun newest(chapters: Map<Long, String>): Map<String, Long> = chapters.entries.associate { it.value to it.key }
    }
}

/** What to read after the issue with [chapterId], which may still have to be looked up */
fun OrderDetails.issueAfter(chapterId: Long): OrderIssue? {
    val position = issues.indexOfFirst { it.chapter?.id == chapterId }
    if (position == -1) return null
    return issues.drop(position + 1).firstOrNull { it.isNext }
}
