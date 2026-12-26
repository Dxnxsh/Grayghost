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

    /** Nothing when its extension is missing */
    suspend fun find(manga: Manga): List<OrderProgress> =
        withIOContext {
            val source = manga.source.takeIf { it != library.sourceId }
            if (library.getSource(source) == null) return@withIOContext emptyList()
            val orders = library.store.getAll().ifEmpty { return@withIOContext emptyList() }
            val holding = holding(orders, ComicPlace(source, manga.url), library.store.series, library.store.issues)
            if (holding.isEmpty()) return@withIOContext emptyList()
            library.load(holding).map { OrderProgress(it.order.id, it.order.name, it.read, it.issues.size) }
        }

    companion object {
        /** The ones among [orders] with an issue that is read from the comic at [place] */
        fun holding(
            orders: List<ReadingOrder>,
            place: ComicPlace,
            series: Map<String, SeriesRecord>,
            issues: Map<String, IssueRecord>,
        ): List<ReadingOrder> =
            orders.filter { order ->
                order.entries.any { ComicPlace.of(it, issues, series) == place }
            }
    }
}
