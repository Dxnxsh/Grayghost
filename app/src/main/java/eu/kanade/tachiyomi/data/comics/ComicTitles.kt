package eu.kanade.tachiyomi.data.comics

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Name and start year of a series, comparable between BatCave, Metron, VerseDB and League of Comic Geeks */
data class SeriesKey(
    val name: String,
    val year: Int?,
)

/** Works out which comic a BatCave entry and its chapters are, from their titles. */
object ComicTitles {
    private val yearRegex = Regex("""\s*\((\d{4})[^)]*\)\s*$""")
    private val volumeRegex = Regex("""\s*\(Vol\. \d+\)""")
    private val issueRegex = Regex("""#\s*(-?\d+(?:\.\w+)?|½)\s*$""")
    private val anyYearsRegex = Regex("""\(\d{4}[^)]*\)""")
    private val namedIssueRegex = Regex("""(?:#|\b(?:issue|chapter|ch\.|no\.))\s*#?\s*(\d+(?:\.\w+)?)\b""", RegexOption.IGNORE_CASE)
    private val bareIssueRegex = Regex("""[-:]?\s*(\d+(?:\.\d+)?)""")
    private val editionRegex = Regex("""\b(TPB|annual|special|omnibus|HC)\b""", RegexOption.IGNORE_CASE)
    private val collectedRegex = Regex("""\b(?:TPB|Vol\.)\s*(\d+)\b""")

    private val annualRegex = Regex("""#Annual (\d{4})$""")
    private val partRegex = Regex("""\s*\(Part \d+\)\s*$""")
    private val bookRegex = Regex("""(?:\bTPB|\bHC|\bVol\.|\bOmnibus)\s*(\d*)$""")

    /** "Batman (Vol. 4) (2025 - Present)" without the volume and the years */
    fun name(title: String): String = title.replace(yearRegex, "").replace(volumeRegex, "").trim()

    fun year(title: String): Int? =
        yearRegex
            .find(title)
            ?.groupValues
            ?.get(1)
            ?.toInt()

    fun series(title: String) = SeriesKey(normalise(name(title)), year(title))

    /** Number of the single issue a chapter is, or null for collected editions, annuals and the like */
    fun issue(chapter: String): String? {
        if (editionRegex.containsMatchIn(chapter)) return null
        return issueRegex
            .find(chapter)
            ?.groupValues
            ?.get(1)
            ?.let(::number)
    }

    /**
     * Like [issue], for sites that don't write a number the way BatCave does: "Issue 12", "#12 - The Name" or
     * just "Batman (2016) 12" in the comic called [title]
     */
    fun issueOf(
        chapter: String,
        title: String,
    ): String? {
        issue(chapter)?.let { return it }
        if (editionRegex.containsMatchIn(chapter)) return null
        val text = chapter.replace(anyYearsRegex, " ").trim()
        val found = namedIssueRegex.find(text) ?: bareIssueRegex.matchEntire(text.replaceFirst(name(title), "", ignoreCase = true).trim())
        return found?.groupValues?.get(1)?.let(::number)
    }

    /** Year of the annual a chapter called "#Annual 2025" is */
    fun annualYear(chapter: String): Int? =
        annualRegex
            .find(chapter)
            ?.groupValues
            ?.get(1)
            ?.toInt()

    /** The collected edition a chapter is, or is a part of: "TPB 8 (Part 1)", "#Vol. 14", "Deluxe Edition (Part 2)" */
    fun edition(chapter: String): CollectedEdition? {
        val name = chapter.replace(partRegex, "").trim()
        val found = bookRegex.find(name)
        return when {
            found != null -> CollectedEdition(volume = found.groupValues[1].ifEmpty { null })
            name.endsWith("Deluxe Edition") -> CollectedEdition(suffix = " Deluxe Edition")
            else -> null
        }
    }

    /** Number of the collected volume in "TPB 8 (Part 1)", "#Vol. 14" or "Dawn of X Vol. 8 TP" */
    fun volume(title: String): String? = collectedRegex.find(title)?.groupValues?.get(1)

    fun number(number: String): String = number.trim().replace(Regex("""^(-?)0+(?=\d)"""), "$1").uppercase()

    /** Ignores case, accents, punctuation and a leading "The" */
    fun normalise(name: String): String =
        Normalizer
            .normalize(name, Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")
            .lowercase()
            .replace(Regex("""['’]"""), "")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
            .removePrefix("the ")

    /** Words to search a series with */
    fun query(title: String): String =
        name(title)
            .replace("’", "'")
            .replace(Regex("""[^\p{L}\p{N}\s'-]+"""), " ")
            .trim()
            .replace(Regex("""\s+"""), " ")

    fun day(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
}

data class CollectedEdition(
    val volume: String? = null,
    /** What it adds to the comic's name */
    val suffix: String = "",
)

/** A series in some catalogue */
data class CatalogueSeries(
    val id: Long,
    val title: String,
    val year: Int?,
    val publisher: String = "",
    val slug: String = "",
)

/**
 * The only series in [found] that [title] can be, or null.
 *
 * Without a year in [title] there is no telling, unless [isYearNeeded] is off and only one has the name.
 *
 * BatCave goes by the year the first issue went on sale. Some catalogues go by the cover date, which can
 * be a year later, so [firstIssueDate] decides between a series of the wanted year and one a year later.
 * With [isUndatedFine] the later one also counts when nothing else fits and that date isn't known.
 */
suspend fun matchSeries(
    title: String,
    found: List<CatalogueSeries>,
    isYearNeeded: Boolean = true,
    isUndatedFine: Boolean = false,
    firstIssueDate: suspend (CatalogueSeries) -> String?,
): CatalogueSeries? {
    val wanted = ComicTitles.series(title)
    val named = found.distinctBy { it.id }.filter { ComicTitles.series(it.title).name == wanted.name }
    val year = wanted.year ?: return if (isYearNeeded) null else named.singleOrNull()
    val exact = named.filter { it.year == year }
    val later = named.filter { it.year == year + 1 }
    if (later.isEmpty()) return exact.singleOrNull()

    val dates = (exact + later).associateWith { firstIssueDate(it) }
    val onSale = dates.filterValues { it?.startsWith(year.toString()) == true }.keys
    return when {
        onSale.isNotEmpty() -> onSale.singleOrNull()
        exact.isNotEmpty() -> exact.singleOrNull()
        else -> later.singleOrNull()?.takeIf { isUndatedFine && dates[it] == null }
    }
}
