package eu.kanade.tachiyomi.data.readingorder

import eu.kanade.tachiyomi.data.comics.ComicTitles
import kotlinx.serialization.Serializable
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/** Comics of any number of series, in the order to read them */
@Serializable
data class ReadingOrder(
    val id: String,
    val name: String,
    /** Where it comes from, to show under the name */
    val info: String,
    val entries: List<OrderEntry>,
    val added: Long = 0,
    /** Made by the user, who can change it */
    val isOwn: Boolean = false,
) {
    /** The series, when the list is only that from its first issue on, so that it says nothing the series doesn't */
    fun plainSeries(): OrderSeries? {
        // The user has a reason for it
        if (isOwn) return null
        val series = series().singleOrNull() ?: return null
        val numbers = entries.map { it.number.toDoubleOrNull() ?: return null }
        val isInOrder = numbers.zipWithNext().all { (number, next) -> number < next }
        return series.takeIf { isInOrder && numbers.first() <= 1 }
    }

    /** The series in the order they are first needed, going by the issues from [first] on, then the ones before it */
    fun series(first: Int = 0): List<OrderSeries> =
        (entries.drop(first) + entries.take(first)).map { it.seriesKey }.distinct().let { keys ->
            val bySeries = entries.groupBy { it.seriesKey }
            keys.map { key ->
                val issues = bySeries.getValue(key)
                OrderSeries(
                    key = key,
                    name = issues.first().series,
                    volume = issues.firstNotNullOfOrNull { it.volume },
                    numbers = issues.mapTo(LinkedHashSet()) { it.number },
                    firstYear = issues.mapNotNull { it.year }.minOrNull(),
                    isOwn = issues.first().own != null,
                )
            }
        }
}

@Serializable
data class OrderEntry(
    val series: String,
    val number: String,
    /** Year the series started */
    val volume: Int? = null,
    /** Year of the issue */
    val year: Int? = null,
    /** Comic Vine's numbers for them. They tell the same comic in two lists apart from another with its name. */
    val seriesId: String? = null,
    val issueId: String? = null,
    /** Picked by the user, so that the rest is only there to be shown */
    val own: OwnIssue? = null,
) {
    val seriesKey: String
        get() =
            own?.let { "own:${it.source ?: ""}|${it.comicUrl}" } ?: seriesId?.let { "cv:$it" }
                ?: "${ComicTitles.normalise(series)}|${volume ?: ""}"

    val issueKey: String
        get() = own?.let { "$seriesKey|${it.chapterUrl}" } ?: issueId?.let { "cv:$it" } ?: "$seriesKey|$number"

    val title: String
        get() =
            when {
                number.isNotEmpty() -> "$series #$number"
                own == null || own.name.startsWith(series, ignoreCase = true) -> own?.name ?: series
                else -> "$series · ${own.name}"
            }
}

/** What a list needs of a series */
data class OrderSeries(
    val key: String,
    val name: String,
    val volume: Int?,
    val numbers: Set<String>,
    val firstYear: Int?,
    /** Its issues were picked by the user, so there is nothing to find */
    val isOwn: Boolean = false,
) {
    /** With the year it started, to tell it from others with its name */
    val title: String get() = if (volume != null) "$name ($volume)" else name
}

/** Reads the .cbl files that ComicRack, Kavita and Komga use for reading lists. */
object CblFile {
    fun parse(
        text: String,
        id: String,
        name: String? = null,
        info: String = "",
    ): ReadingOrder {
        val document = Jsoup.parse(text.removePrefix("\uFEFF"), "", Parser.xmlParser())
        val entries =
            document.select("Book").mapNotNull { book ->
                val series = book.attr("Series").trim().ifEmpty { return@mapNotNull null }
                val comicVine = book.select("Database").firstOrNull { it.attr("Name").equals("cv", ignoreCase = true) }
                OrderEntry(
                    series = series,
                    number = ComicTitles.number(book.attr("Number")),
                    volume = year(book.attr("Volume")),
                    year = year(book.attr("Year")),
                    seriesId = comicVine?.attr("Series")?.ifBlank { null },
                    issueId = comicVine?.attr("Issue")?.ifBlank { null },
                )
            }
        require(entries.isNotEmpty()) { "This file has no reading list" }
        val ownName = document.selectFirst("ReadingList > Name")?.text().orEmpty()
        return ReadingOrder(id, name ?: ownName.ifBlank { "Reading list" }, info, entries)
    }

    private fun year(text: String) = text.trim().toIntOrNull()?.takeIf { it in 1900..2100 }
}

/** A list in the online collection */
data class CatalogueItem(
    val path: String,
    val title: String,
    val publisher: String,
    /** Events, Characters and so on */
    val kind: String?,
    /** What kind of list it is, whose it is, and the years it covers */
    val info: String,
    /** The site or community that made it, when that is known */
    val source: String? = null,
    /** The same as [info] for people: "2015–2016 · Marvel event" or "Part 12.1 of Marvel NOW!" */
    val details: String = "",
    /** Whether it is only a piece of a longer reading order */
    val isPart: Boolean = false,
    /** Keeps the pieces of a longer one together and in order */
    val sortName: String = title.lowercase(),
    /** About how many issues are in it, by the size of its file */
    val issues: Int? = null,
) {
    /** What it is shown under: who made it, or else what kind of list it is */
    val group: String
        get() =
            source ?: when (kind) {
                "Creator Runs" -> GROUP_RUNS
                "Characters", "Teams" -> GROUP_HISTORIES
                else -> GROUP_OTHER
            }

    // Kept, as there are many lists to go through with each letter that is typed
    private val searchName by lazy { ComicTitles.normalise(title) }
    private val searchText by lazy { ComicTitles.normalise("$title $path ${source.orEmpty()}") }

    /** Whether [query] is about the list itself, and not only about the folder it is in */
    fun isNamed(query: String): Boolean = wordsOf(query).all { it in searchName }

    companion object {
        const val GROUP_RUNS = ":runs"
        const val GROUP_HISTORIES = ":histories"
        const val GROUP_OTHER = ":other"

        /** Those without a known maker, in the order they are shown after the others */
        val GROUPS = listOf(GROUP_RUNS, GROUP_HISTORIES, GROUP_OTHER)

        private fun wordsOf(query: String) = ComicTitles.normalise(query).split(" ")

        /** Those of [items] with all words of [query], the ones that are named so first */
        fun search(
            items: List<CatalogueItem>,
            query: String,
        ): List<CatalogueItem> {
            if (query.isBlank()) return items
            val words = wordsOf(query)
            val name = words.joinToString(" ")
            return items
                .filter { item -> words.all { it in item.searchText } }
                .sortedBy { it.rank(words, name) }
        }

        /** What is called exactly that comes first, and what is only in a folder of that name last */
        private fun CatalogueItem.rank(
            words: List<String>,
            name: String,
        ): Int =
            when {
                !words.all { it in searchName } -> 4
                isPart -> 3
                ComicTitles.normalise(title.replace(endRegex, "")) == name -> 0
                searchName.startsWith(name) -> 1
                else -> 2
            }

        /** The files have little else in them than their issues, which all take about as much */
        private fun issuesOf(size: Int): Int {
            val count = ((size - FILE_BYTES) / ISSUE_BYTES).coerceAtLeast(1)
            val step =
                when {
                    count < 20 -> 1
                    count < 100 -> 5
                    count < 500 -> 10
                    else -> 50
                }
            return (count + step / 2) / step * step
        }

        private const val FILE_BYTES = 250
        private const val ISSUE_BYTES = 130

        /** "1982-1985 - Part 3", "2012-2016 - Marvel NOW!" or "1984-1997 Modern Age Begins" */
        private val eraRegex = Regex("""^(\d{4})-(\d{4})(?:\s+-)?\s+(.+)$""")
        private val partRegex = Regex("""^Part \d+$""")
        private val guidePartRegex = Regex("""^\d{4}-\d{4} Part (\d+\.\d+) (.+)$""")
        private val guideSectionRegex = Regex("""^Part \d+ (.+)$""")
        private val numberRegex = Regex("""^(0\d{1,2}(?:-\d+)?(?= )|\d{2,3}(?= - ))(?: -)? +(.+)$""")
        private val kinds =
            mapOf(
                "Events" to "event",
                "Characters" to "character",
                "Teams" to "team",
                "Creator Runs" to "creator run",
                "Master Reading Order" to "master reading order",
            )

        private val bracketRegex = Regex("""\[([^\]]*)]""")
        private val endRegex = Regex("""\s*\(([^()]*)\)\s*$""")
        private val colonRegex = Regex("""(?<=\S)_ """)
        private val spacesRegex = Regex("""\s+""")
        private val yearsRegex = Regex("""^(\d{4})(?:-\d{1,2})?(?:\s*-\s*(\d{4}))?$""")
        private val credits =
            mapOf(
                "WEB-CBRO" to "Comic Book Reading Orders",
                "CBRO" to "Comic Book Reading Orders",
                "CBH" to "Comic Book Herald",
                "COMIC BOOK HERALD" to "Comic Book Herald",
                "LOCG" to "League of Comic Geeks",
                "WEB-LOCG" to "League of Comic Geeks",
                "MG" to "Marvel Guides",
                "UXRO" to "Ultimate X-Men Reading Order",
                "OFFICIAL" to "Official",
                "CBT" to "Comic Book Treasury",
                "CMRO" to "Complete Marvel Reading Order",
                "HTLC" to "How to Love Comics",
                "REDDIT" to "Reddit",
                "COMMUNITY" to "Community",
                "LOCG COMMUNITY" to "League of Comic Geeks",
            )

        private fun creditOf(text: String): String? =
            text.trim().let { name -> credits[name.uppercase()] ?: credits.values.find { it.equals(name, ignoreCase = true) } }

        /** Such as "CBRO", "CBRO - With Events", "CBH X-Men Reading Order" or "Chronology (reddit)" */
        private fun creditOfFolder(folder: String): String? =
            creditOf(folder)
                ?: creditOf(folder.substringBefore(" "))
                ?: endRegex.find(folder)?.let { creditOf(it.groupValues[1]) }

        fun of(
            path: String,
            size: Int? = null,
        ): CatalogueItem {
            val folders = path.split("/")
            // Files can't have ":" or "/" in their names
            var name =
                folders
                    .last()
                    .removeSuffix(".cbl")
                    .replace(colonRegex, ": ")
                    .replace('_', '/')
            var years: String? = null
            var credit: String? = null
            bracketRegex.findAll(name).forEach { found -> yearsOf(found.groupValues[1])?.let { years = years ?: it } }
            name = name.replace(bracketRegex, " ").trim()
            yearsOf(name.substringBefore(")").substringAfter("(", ""))?.takeIf { name.startsWith("(") }?.let {
                years = years ?: it
                name = name.substringAfter(")").trim()
            }
            while (true) {
                val found = endRegex.find(name) ?: break
                val text = found.groupValues[1].trim()
                val known = creditOf(text)
                val isPublisher = text.removeSuffix(" Comics").equals(folders.first(), ignoreCase = true)
                // Also the tag of a site that isn't known here says nothing about the list
                val isTag = text.startsWith("WEB-")
                if (known == null && !isPublisher && !isTag) break
                credit = credit ?: known
                name = name.removeRange(found.range).trim()
            }
            val kind = folders.drop(1).dropLast(1).firstOrNull()
            // The first folder is the publisher
            credit = credit ?: folders.drop(1).dropLast(1).firstNotNullOfOrNull(::creditOfFolder)
            var group =
                folders
                    .drop(2)
                    .dropLast(1)
                    .lastOrNull()
                    ?.takeIf { creditOf(it) == null && it != "unsorted" }
            var part: String? = null
            var sortName: String? = null

            val era =
                folders
                    .drop(2)
                    .dropLast(1)
                    .firstNotNullOfOrNull(eraRegex::find)
                    ?.groupValues
            val guidePart = guidePartRegex.find(name)?.groupValues
            val number = numberRegex.find(name)?.groupValues
            if (guidePart != null) {
                // "Part 12 Secret Wars/2012-2015 Part 12.1 Last Days"
                val section = group?.let(guideSectionRegex::find)?.groupValues?.get(1)
                name = listOfNotNull(section, guidePart[2]).distinct().joinToString(": ")
                part = "Part ${guidePart[1]}" + era?.let { " of ${it[3]}" }.orEmpty()
                sortName = "${era?.get(0)} " + guidePart[1].split(".").joinToString(".") { it.padStart(2, '0') }
            } else if (number != null) {
                val collection = (group ?: kind)?.replace(endRegex, "")?.replace(spacesRegex, " ")
                name = number[2]
                part = "Part ${number[1].trimStart('0').ifEmpty { "0" }}" + collection?.let { " of $it" }.orEmpty()
                sortName = "$collection ${number[1]}"
            }
            if (era != null) {
                years = years ?: "${era[1]}–${era[2]}"
                group = era[3].takeIf { part == null && !partRegex.matches(it) }
            }
            if (part != null) group = null

            // File names can't have a colon
            val title =
                name
                    .replace("-Part ", ", part ")
                    .replace(Regex("""(?<=\w)- """), ": ")
                    .replace(spacesRegex, " ")
                    .trim()
                    .ifEmpty { folders.last().removeSuffix(".cbl") }
            val publisher = folders.first()
            val type = listOfNotNull(publisher.takeIf { it != "Other" }, kinds[kind] ?: kind?.takeIf { it != "unsorted" })
            val details =
                listOfNotNull(part, years, type.joinToString(" ").ifEmpty { null }, group?.takeIf { it !in title && it != kind })
            return CatalogueItem(
                path = path,
                title = title,
                publisher = publisher,
                kind = kind,
                info = listOfNotNull(publisher, kind, group, part, years, credit).distinct().joinToString(" · "),
                source = credit,
                details = details.joinToString(" · "),
                isPart = part != null,
                sortName = (sortName ?: title).lowercase(),
                issues = size?.let(::issuesOf),
            )
        }

        private fun yearsOf(text: String): String? =
            yearsRegex.find(text.trim())?.let { found ->
                listOf(found.groupValues[1], found.groupValues[2]).filter { it.isNotEmpty() }.joinToString("–")
            }
    }
}
