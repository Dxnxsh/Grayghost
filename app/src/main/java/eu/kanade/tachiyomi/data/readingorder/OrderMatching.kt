package eu.kanade.tachiyomi.data.readingorder

import eu.kanade.tachiyomi.data.comics.ComicTitles

/** A comic on BatCave that may be the wanted series */
data class SeriesOption(
    val url: String,
    val title: String,
    /** Numbers of its single issues */
    val numbers: Set<String> = emptySet(),
)

sealed interface SeriesDecision {
    data class Found(
        val option: SeriesOption,
    ) : SeriesDecision

    /** Any of [options] could be it, so the user has to say */
    data class Unsure(
        val options: List<SeriesOption>,
    ) : SeriesDecision
}

/**
 * Decides which BatCave comic a series of a reading list is. BatCave has no number that other sites know,
 * so this goes by the name, the years and the issues. It never guesses between two that fit.
 */
object OrderMatching {
    private val yearsRegex = Regex("""\((\d{4})\s*(?:-\s*(\d{4})?)?[^)]*\)\s*$""")

    private val partsRegex = Regex("""[():]| [-–—] """)

    /** Start and end year in "Thors (2015-2016)"; "(2015)" and "(2015-)" have no end */
    private fun years(title: String): Pair<Int?, Int?> {
        val found = yearsRegex.find(title) ?: return null to null
        return found.groupValues[1].toInt() to found.groupValues[2].toIntOrNull()
    }

    private fun key(name: String) = ComicTitles.normalise(ComicTitles.name(name.replace("&", " and ")))

    /** The ones among [options] with the name of [series] whose years allow it. Their issues aren't needed yet. */
    fun plausible(
        series: OrderSeries,
        options: List<SeriesOption>,
    ): List<SeriesOption> {
        val wanted = key(series.name)
        return options.distinctBy { it.url }.filter { option ->
            val (start, end) = years(option.title)
            key(option.title) == wanted &&
                // Sites disagree by a year about when a series started: on sale in December, dated January
                (start == null || series.volume == null || start in series.volume - 1..series.volume + 1) &&
                (start == null || series.firstYear == null || start <= series.firstYear + 1) &&
                (end == null || series.firstYear == null || series.firstYear <= end + 1)
        }
    }

    /**
     * The one among the comics the app already has that can only be [series], so that BatCave needn't be
     * asked. Without having seen the others there it has to fit exactly.
     */
    fun certain(
        series: OrderSeries,
        saved: List<SeriesOption>,
    ): SeriesOption? =
        plausible(series, saved).singleOrNull { option ->
            series.volume != null && years(option.title).first == series.volume && option.numbers.containsAll(series.numbers)
        }

    /**
     * The names within the [name] of a series, when it has more than one: an anthology and what is in it, or a
     * series and one of its stories. They stand in brackets, or behind a colon or a dash.
     */
    fun parts(name: String): List<String> =
        ComicTitles
            .name(name)
            .split(partsRegex)
            .map { it.trim() }
            .filter { part -> ComicTitles.normalise(part).any { !it.isDigit() && it != ' ' } }
            .distinctBy { ComicTitles.normalise(it) }

    /**
     * Which of [chapters] is all of [series], when [comic] is called like [part] of its name and that chapter
     * like the only other part. Null unless exactly one is, and the year of the comic is known to fit.
     */
    fun chapterOf(
        series: OrderSeries,
        part: String,
        comic: String,
        chapters: List<String>,
    ): Int? {
        val other = parts(series.name).filter { it != part }.singleOrNull() ?: return null
        if (series.numbers.size != 1) return null
        // As with whole names, the name alone isn't enough
        val words = ComicTitles.normalise(part).split(" ")
        val isYearKnown = years(comic).first != null || listOfNotNull(series.volume, series.firstYear).any { it.toString() in words }
        if (!isYearKnown) return null
        val wanted = ComicTitles.normalise(other)
        return IssueSuggestion
            .labels(chapters)
            .withIndex()
            .filter { (index, label) -> ComicTitles.normalise(label) == wanted || ComicTitles.normalise(chapters[index]) == wanted }
            .map { it.index }
            .singleOrNull()
    }

    /**
     * Whether [comic], which is only called like a part of the name of [series], may have its issue. It can as
     * well be another series with that number, so the user has to say.
     */
    fun mayHave(
        series: OrderSeries,
        comic: SeriesOption,
    ): Boolean =
        years(comic.title).first != null &&
            (series.volume != null || series.firstYear != null) &&
            comic.numbers.containsAll(series.numbers)

    /** Null when there are no [options] */
    fun decide(
        series: OrderSeries,
        options: List<SeriesOption>,
    ): SeriesDecision? {
        if (options.isEmpty()) return null
        val complete = options.filter { it.numbers.containsAll(series.numbers) }
        val sameYear = options.filter { series.volume != null && years(it.title).first == series.volume }
        val found =
            when {
                // Only some issues may be on BatCave
                complete.isEmpty() -> options.singleOrNull()?.takeIf { it.numbers.any(series.numbers::contains) }
                complete.size == 1 -> complete.single().takeIf { sameYear.isEmpty() || it in sameYear }
                else -> complete.filter { it in sameYear }.singleOrNull()
            }
        // Without a year on BatCave, the name alone isn't enough
        if (found != null && years(found.title).first != null) return SeriesDecision.Found(found)
        return SeriesDecision.Unsure(complete.ifEmpty { options })
    }
}
