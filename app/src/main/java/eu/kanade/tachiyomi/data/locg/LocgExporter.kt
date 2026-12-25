package eu.kanade.tachiyomi.data.locg

import eu.kanade.tachiyomi.data.comics.CatalogueSeries
import eu.kanade.tachiyomi.data.comics.CollectedEdition
import eu.kanade.tachiyomi.data.comics.ComicTitles
import java.io.IOException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A comic with its chapters, read or not */
class ReadComic(
    val title: String,
    /** What BatCave says in the description, or empty */
    val publisher: String,
    val chapters: List<ReadChapter>,
)

class ReadChapter(
    val name: String,
    /** When BatCave says it came out, or 0 */
    val uploaded: Long,
    /** When it was last read here, or 0 */
    val lastRead: Long,
    val isRead: Boolean = true,
)

/** Why something can't be exported */
enum class LeftOutReason { SPECIAL_EDITION, UNREAD_PARTS, NO_DATE, NO_EDITION }

/** Something that was read. It has a [row], or a [reason] why not, or neither while a date is being looked up. */
class LocgEntry(
    /** What it is, to recognise it the next time */
    val key: String,
    /** The comic on BatCave */
    val comic: String,
    val label: String,
    val lastRead: Long,
    val row: LocgRow? = null,
    val reason: LeftOutReason? = null,
) {
    val isWaiting get() = row == null && reason == null
}

/**
 * Turns what was read into rows League of Comic Geeks can import, leaving out what is on it already.
 *
 * @param sources asked in this order for dates BatCave doesn't have
 */
class LocgExporter(
    private val sources: List<ReleaseDates>,
    private val onLocg: Set<String>,
    /** Asked before [sources], and given what they find */
    private val kept: KeptDates? = null,
) {
    /** Series by source and title; null when it isn't there */
    private val found = HashMap<Pair<ReleaseDates, String>, CatalogueSeries?>()

    /** @param wanted keys of what to look at, or null for everything */
    suspend fun export(
        comics: List<ReadComic>,
        wanted: Set<String>? = null,
        onEach: suspend (LocgEntry) -> Unit = {},
    ): List<LocgEntry> {
        val entries = LinkedHashMap<String, LocgEntry>()

        suspend fun add(
            key: String,
            load: suspend () -> LocgEntry,
        ) {
            if (key in onLocg || (wanted != null && key !in wanted) || entries[key]?.row != null) return
            val entry = load()
            if (entry.row != null || key !in entries) entries[key] = entry
            onEach(entry)
        }
        comics.forEach { comic ->
            comic.chapters.filter { it.isRead }.forEach { chapter ->
                val number = ComicTitles.issue(chapter.name)
                val annual = ComicTitles.annualYear(chapter.name)
                when {
                    number != null -> {
                        val key = issueKey(comic.title, number)
                        add(key) { getIssue(key, comic, chapter, comic.title, number) }
                    }
                    annual != null -> {
                        val title = "${ComicTitles.name(comic.title)} $annual Annual"
                        val key = issueKey(title, "1")
                        add(key) { getIssue(key, comic, chapter, "$title ($annual)", "1") }
                    }
                    ComicTitles.edition(chapter.name) == null -> {
                        val key = "${comic.title}|${chapter.name}"
                        add(key) {
                            LocgEntry(key, comic.title, chapter.name, chapter.lastRead, reason = LeftOutReason.SPECIAL_EDITION)
                        }
                    }
                }
            }
            getEditions(comic).forEach { (edition, parts) ->
                val key = volumeKey(ComicTitles.name(comic.title) + edition.suffix, edition.volume)
                add(key) { getEdition(key, comic, edition, parts) }
            }
        }
        return entries.values.toList()
    }

    private suspend fun getIssue(
        key: String,
        comic: ReadComic,
        chapter: ReadChapter,
        title: String,
        number: String,
    ): LocgEntry {
        val fullTitle = "${ComicTitles.name(title)} #$number"
        val own = batCaveDate(title, chapter)
        val found =
            if (own != null && own.dayOfWeek in releaseDays) {
                null
            } else {
                try {
                    find(key) { source ->
                        findSeries(source, title)?.let { series ->
                            source.releaseDate(series, number)?.let { Edition(series.publisher, it, isHardcover = false) }
                        }
                    }
                } catch (e: IOException) {
                    return LocgEntry(key, comic.title, fullTitle, chapter.lastRead)
                }
            }
        val date = found?.releaseDate ?: own?.toString()
        if (date == null) return LocgEntry(key, comic.title, fullTitle, chapter.lastRead, reason = LeftOutReason.NO_DATE)
        val publisher = comic.publisher.ifEmpty { found?.publisher.orEmpty() }
        return entry(key, comic, publisher, ComicTitles.name(comic.title), fullTitle, date, chapter.lastRead)
    }

    private suspend fun find(
        key: String,
        ask: suspend (ReleaseDates) -> Edition?,
    ): Edition? = kept?.get(key) ?: firstAnswer(ask)?.also { kept?.set(key, it) }

    /**
     * The first answer that isn't null.
     *
     * @throws IOException when there is none, but a source couldn't be asked
     */
    private suspend fun <T> firstAnswer(ask: suspend (ReleaseDates) -> T?): T? {
        var error: IOException? = null
        sources.forEach { source ->
            try {
                ask(source)?.let { return it }
            } catch (e: IOException) {
                error = e
            }
        }
        error?.let { throw it }
        return null
    }

    private suspend fun findSeries(
        source: ReleaseDates,
        title: String,
    ): CatalogueSeries? {
        val key = source to title
        return if (key in found) found[key] else source.findSeries(title).also { found[key] = it }
    }

    /** Collected editions, which BatCave often has in parts, with at least one of them read */
    private fun getEditions(comic: ReadComic): Map<CollectedEdition, List<ReadChapter>> =
        comic.chapters
            .mapNotNull { chapter -> ComicTitles.edition(chapter.name)?.let { it to chapter } }
            .groupBy({ it.first }, { it.second })
            .filterValues { parts -> parts.any { it.isRead } }

    private suspend fun getEdition(
        key: String,
        comic: ReadComic,
        edition: CollectedEdition,
        parts: List<ReadChapter>,
    ): LocgEntry {
        val name = ComicTitles.name(comic.title) + edition.suffix
        val label = name + edition.volume?.let { " Vol. $it" }.orEmpty()
        val lastRead = parts.maxOf { it.lastRead }
        if (parts.any { !it.isRead }) return LocgEntry(key, comic.title, label, lastRead, reason = LeftOutReason.UNREAD_PARTS)
        val title = ComicTitles.year(comic.title)?.let { "$name ($it)" } ?: name
        val found =
            try {
                find(key) { it.findEdition(title, edition.volume) }
            } catch (e: IOException) {
                return LocgEntry(key, comic.title, label, lastRead)
            } ?: return LocgEntry(key, comic.title, label, lastRead, reason = LeftOutReason.NO_EDITION)
        val format = if (found.isHardcover) "HC" else "TP"
        return entry(key, comic, comic.publisher.ifEmpty { found.publisher }, name, "$label $format", found.releaseDate, lastRead)
    }

    private fun entry(
        key: String,
        comic: ReadComic,
        publisher: String,
        series: String,
        title: String,
        date: String,
        lastRead: Long,
    ): LocgEntry {
        val row =
            LocgRow(
                publisher = PUBLISHERS[publisher] ?: publisher,
                series = series,
                title = title,
                releaseDate = date,
                inCollection = true,
                isRead = true,
                notes = note(lastRead),
            )
        return LocgEntry(key, comic.title, title, lastRead, row)
    }

    /**
     * BatCave's date is within a day of the real one for comics it added as they came out. For older
     * ones it is the day they were added, which can be years later.
     */
    private fun batCaveDate(
        title: String,
        chapter: ReadChapter,
    ): LocalDate? {
        val year = ComicTitles.year(title) ?: return null
        if (year < FIRST_YEAR || chapter.uploaded <= 0) return null
        return ComicTitles.day(chapter.uploaded).takeIf { it >= FIRST_DAY }
    }

    companion object {
        private const val FIRST_YEAR = 2024
        private val FIRST_DAY = LocalDate.of(2024, 10, 1)

        /** Comics come out on Wednesdays, and BatCave is sometimes a day late. Other days are looked up. */
        private val releaseDays = setOf(DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY)
        private val PUBLISHERS =
            mapOf(
                "Marvel" to "Marvel Comics",
                "DC" to "DC Comics",
                "Image" to "Image Comics",
                "Dark Horse" to "Dark Horse Comics",
            )
        private val noteFormat = DateTimeFormatter.ofPattern("'Last read' yyyy-MM-dd HH:mm")
        private val annualRegex = Regex("""\d{4} Annual #1\b""")
        private val publisherRegex = Regex("""^(.{2,40}?)(?: — \d{4}.*|(?<=Comics|Studios|Press|Entertainment|Publishing))$""")

        fun issueKey(
            title: String,
            number: String,
        ) = ComicTitles.series(title).let { "${it.name}|${it.year}|#$number" }

        /** Without the year, which BatCave often leaves out for these */
        fun volumeKey(
            title: String,
            volume: String?,
        ) = "${ComicTitles.series(title).name}|vol ${volume.orEmpty()}"

        /** What League of Comic Geeks has as read, from its own export. Variants are ignored. */
        fun keysOf(rows: List<LocgRow>): Set<String> =
            rows
                .filter { it.isRead }
                .mapNotNull { row ->
                    val volume = ComicTitles.volume(row.title)
                    val number = ComicTitles.issue(row.title)
                    val book = row.title.replace(Regex("""\s(TP|HC)\b.*$"""), "")
                    when {
                        volume != null -> volumeKey(row.series, volume)
                        book != row.title -> volumeKey(book, null)
                        annualRegex.containsMatchIn(row.title) -> issueKey(row.title.substringBefore(" #"), "1")
                        number == null -> null
                        ComicTitles.normalise(row.title.substringBeforeLast('#')) != ComicTitles.series(row.series).name -> null
                        else -> issueKey(row.series, number)
                    }
                }.toSet()

        /** BatCave starts a description with "DC Comics — 2024" or "Marvel Comics" on its own line */
        fun publisherOf(description: String): String =
            publisherRegex
                .find(description.lineSequence().first().trim())
                ?.groupValues
                ?.get(1)
                .orEmpty()

        private fun note(lastRead: Long) =
            if (lastRead > 0) noteFormat.format(Instant.ofEpochMilli(lastRead).atZone(ZoneId.systemDefault())) else ""
    }
}
