package eu.kanade.tachiyomi.data.readingorder

import eu.kanade.tachiyomi.data.comics.ComicTitles
import kotlinx.serialization.Serializable
import java.util.UUID

/** Exactly what the user picked for a list of their own, so that nothing has to be searched for */
@Serializable
data class OwnIssue(
    val comicUrl: String,
    val chapterUrl: String,
    /** What its source calls it */
    val name: String,
    /** Null for BatCave */
    val source: Long? = null,
    val cover: String? = null,
) {
    val place get() = ComicPlace(source, comicUrl)
}

/** Lists that the user makes, instead of adding one that others made */
object OwnList {
    fun create(
        name: String,
        now: Long = System.currentTimeMillis(),
    ) = ReadingOrder(newId(), name.trim(), info = "", entries = emptyList(), added = now, isOwn = true)

    /** The same issues in a list that can be changed. What was read of them and where stays the same. */
    fun copyOf(
        order: ReadingOrder,
        name: String,
        now: Long = System.currentTimeMillis(),
    ) = order.copy(
        id = newId(),
        name = name.trim(),
        // Issues that are in it twice couldn't be told apart when one of them is moved
        entries = order.entries.distinctBy { it.issueKey },
        added = now,
        isOwn = true,
    )

    private val chapterRegex = Regex("""\bch(apter|ap)?\b\.?""", RegexOption.IGNORE_CASE)

    private fun newId() = OrderStore.idOf("own/${UUID.randomUUID()}")

    fun entry(
        comic: OrderComic,
        chapterUrl: String,
        name: String,
        number: String?,
    ) = OrderEntry(
        series = comic.title,
        number = number.orEmpty(),
        own = OwnIssue(comic.url, chapterUrl, name, comic.source, comic.cover),
    )

    /**
     * The number of an issue by the [name] its source gives it, or null when it isn't one of a comic.
     * Chapters are only called that, as "#12" isn't what readers of manga expect.
     */
    fun numberOf(
        name: String,
        comic: String,
        isBatCave: Boolean,
    ): String? =
        when {
            chapterRegex.containsMatchIn(name) -> null
            isBatCave -> ComicTitles.issue(name)
            else -> ComicTitles.issueOf(name, comic)
        }

    /** Adds [entries] at the end, but none that is there already */
    fun add(
        order: ReadingOrder,
        entries: List<OrderEntry>,
    ): ReadingOrder = order.copy(entries = (order.entries + entries).distinctBy { it.issueKey })

    /** Puts them in the order of [keys]. What isn't in there, as it was added meanwhile, stays at the end. */
    fun arrange(
        order: ReadingOrder,
        keys: List<String>,
    ): ReadingOrder {
        val places = keys.withIndex().associate { it.value to it.index }
        return order.copy(entries = order.entries.sortedBy { places[it.issueKey] ?: Int.MAX_VALUE })
    }

    /** Puts [entry] back to where it was */
    fun insert(
        order: ReadingOrder,
        entry: OrderEntry,
        position: Int,
    ): ReadingOrder {
        if (order.entries.any { it.issueKey == entry.issueKey }) return order
        val entries = order.entries.toMutableList()
        entries.add(position.coerceIn(0, entries.size), entry)
        return order.copy(entries = entries)
    }

    fun remove(
        order: ReadingOrder,
        key: String,
    ): ReadingOrder = order.copy(entries = order.entries.filter { it.issueKey != key })
}
