package eu.kanade.tachiyomi.data.readingorder

import android.content.Context
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.util.system.withIOContext

/** An added list that has a comic, and how far the user is in the whole list */
data class OrderProgress(
    val id: String,
    val name: String,
    val read: Int,
    val total: Int,
)

/** Finds the added lists a comic is part of. It only looks at what the app has already. */
class OrderMembership(
    context: Context,
) {
    private val library = OrderLibrary(context)

    /** Nothing for other sources, which could use the same addresses, or without the BatCave extension */
    suspend fun find(manga: Manga): List<OrderProgress> =
        withIOContext {
            if (library.findSource()?.id != manga.source) return@withIOContext emptyList()
            val orders = library.store.getAll().ifEmpty { return@withIOContext emptyList() }
            val holding = holding(orders, manga.url, library.store.series, library.store.issues)
            if (holding.isEmpty()) return@withIOContext emptyList()
            library.load(holding).map { OrderProgress(it.order.id, it.order.name, it.read, it.issues.size) }
        }

    companion object {
        /** The ones among [orders] with an issue that is read from the comic at [url] */
        fun holding(
            orders: List<ReadingOrder>,
            url: String,
            series: Map<String, SeriesRecord>,
            issues: Map<String, IssueRecord>,
        ): List<ReadingOrder> =
            orders.filter { order ->
                // What was chosen for a single issue goes before the comic of its series
                order.entries.any { (issues[it.issueKey]?.comicUrl ?: series[it.seriesKey]?.comic?.url) == url }
            }
    }
}
