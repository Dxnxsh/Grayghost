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
