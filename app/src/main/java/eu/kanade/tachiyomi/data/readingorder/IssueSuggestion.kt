package eu.kanade.tachiyomi.data.readingorder

import eu.kanade.tachiyomi.data.comics.ComicTitles

/** What another site knows about an issue */
sealed interface IssueHint {
    /** Its own name there, such as "Batman: Ghosts Legends of the Dark Knight Halloween Special" */
    data class Name(
        val name: String,
        val year: Int?,
    ) : IssueHint

    /** The name of a story in it */
    data class Story(
        val title: String,
    ) : IssueHint
}

sealed interface SuggestionReason {
    data class Name(
        val name: String,
        val year: Int,
    ) : SuggestionReason

    data class Story(
        val title: String,
    ) : SuggestionReason

    /** The list itself has the name of the chapter in that of the series */
    data class Listed(
        val name: String,
    ) : SuggestionReason

    /** The others are used for other issues of the list */
    data object OnlyOneLeft : SuggestionReason
}

data class Suggestion(
    val index: Int,
    val reason: SuggestionReason,
)

/** Tells which chapter of a comic is an issue that goes by a name instead of its number there. */
object IssueSuggestion {
    /** [names] without the words that all of them start or end with, as those don't tell them apart */
    fun labels(names: List<String>): List<String> {
        if (names.distinct().size < 2) return names
        val words = names.map { it.trim().split(spaces) }
        val shortest = words.minOf { it.size }
        val start = (0 until shortest).takeWhile { at -> words.all { it[at] == words[0][at] } }.size
        val end = (1..shortest - start).takeWhile { at -> words.all { it[it.size - at] == words[0][words[0].size - at] } }.size
        val labels = words.map { it.subList(start, it.size - end).joinToString(" ") }
        return if (labels.any { it.isBlank() }) names else labels
    }

    /**
     * By a part of the name [entry] has in the list: "Free Comic Book Day 2015 (Secret Wars)" is the chapter
     * "Secret Wars" of the [comic] "Free Comic Book Day 2015"
     */
    fun byList(
        entry: OrderEntry,
        comic: String,
        names: List<String>,
        used: Set<Int>,
    ): Suggestion? {
        // What the comic is called as well doesn't tell its chapters apart
        val known = wordsOf(ComicTitles.name(comic))
        val parts =
            OrderMatching
                .parts(entry.series)
                .map { it to wordsOf(it) }
                .filter { (_, words) -> (words - known).isNotEmpty() }
        return only(names, used) { label ->
            parts.firstOrNull { (_, words) -> words == label }?.let { (name, _) -> SuggestionReason.Listed(name) }
        }
    }

    /** By the name and year of [entry] elsewhere. Null unless exactly one of the [names] not [used] fits. */
    fun byName(
        entry: OrderEntry,
        names: List<String>,
        used: Set<Int>,
        hints: List<IssueHint.Name>,
    ): Suggestion? {
        val year = entry.year ?: return null
        val series = wordsOf(ComicTitles.name(entry.series))
        val fitting =
            hints.filter { it.year == year }.map { it to wordsOf(it.name) }.filter { (_, words) -> words.containsAll(series) }
        return only(names, used) { label ->
            // A word that is in the name of the series anyway says nothing
            val own = label - series
            fitting.firstOrNull { (_, words) -> own.isNotEmpty() && words.containsAll(own) }?.let { (hint, _) ->
                SuggestionReason.Name(hint.name, year)
            }
        }
    }

    /** By the stories in the issue */
    fun byStory(
        names: List<String>,
        used: Set<Int>,
        hints: List<IssueHint.Story>,
    ): Suggestion? =
        only(names, used) { label ->
            hints.firstOrNull { wordsOf(it.title) == label }?.let { SuggestionReason.Story(it.title) }
        }

    /** When the comic has exactly the [wanted] number of issues, and all others are taken */
    fun byElimination(
        names: List<String>,
        used: Set<Int>,
        wanted: Int,
    ): Suggestion? =
        names.indices
            .filter { it !in used }
            .singleOrNull()
            ?.takeIf { names.size == wanted && names.size > 1 }
            ?.let { Suggestion(it, SuggestionReason.OnlyOneLeft) }

    private fun only(
        names: List<String>,
        used: Set<Int>,
        reasonOf: (Set<String>) -> SuggestionReason?,
    ): Suggestion? =
        labels(names)
            .mapIndexedNotNull { index, label ->
                val words = wordsOf(label)
                // A bare number may count something else
                if (index in used || words.all { word -> word.all(Char::isDigit) }) return@mapIndexedNotNull null
                reasonOf(words)?.let { Suggestion(index, it) }
            }.singleOrNull()

    private fun wordsOf(name: String): Set<String> = ComicTitles.normalise(name).split(spaces).filterTo(LinkedHashSet()) { it.isNotEmpty() }

    private val spaces = Regex("""\s+""")
}
