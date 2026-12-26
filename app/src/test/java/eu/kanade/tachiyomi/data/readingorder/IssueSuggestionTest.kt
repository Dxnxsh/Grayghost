package eu.kanade.tachiyomi.data.readingorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IssueSuggestionTest {
    private val names = listOf("Special Madness", "Special Ghosts", "Special Choices")
    private val entry = OrderEntry("Special", "2", 1993, 1994)

    @Test
    fun `only what differs is shown`() {
        assertEquals(listOf("Madness", "Ghosts", "Choices"), IssueSuggestion.labels(names))
        assertEquals(listOf("Red", "Dark Blue"), IssueSuggestion.labels(listOf("The Red Book", "The Dark Blue Book")))
        // Nothing would be left of the first one
        assertEquals(listOf("Special", "Special Two"), IssueSuggestion.labels(listOf("Special", "Special Two")))
        assertEquals(listOf("Special"), IssueSuggestion.labels(listOf("Special")))
        assertEquals(emptyList<String>(), IssueSuggestion.labels(emptyList()))
    }

    @Test
    fun `a name of another year or of two chapters suggests nothing`() {
        fun suggest(vararg hints: IssueHint.Name) = IssueSuggestion.byName(entry, names, emptySet(), hints.toList())
        assertEquals(0, suggest(IssueHint.Name("Madness: A Special", 1994))?.index)
        assertNull(suggest(IssueHint.Name("Madness: A Special", 2025)))
        assertNull(suggest(IssueHint.Name("Madness", 1994)))
        assertNull(suggest(IssueHint.Name("Special Madness", 1994), IssueHint.Name("Special Ghosts", 1994)))
        assertNull(IssueSuggestion.byName(entry.copy(year = null), names, emptySet(), listOf(IssueHint.Name("Special Madness", 1994))))
    }

    @Test
    fun `what is used for another issue is not suggested`() {
        val stories = listOf(IssueHint.Story("Choices"))
        assertEquals(2, IssueSuggestion.byStory(names, emptySet(), stories)?.index)
        assertNull(IssueSuggestion.byStory(names, setOf(2), stories))
    }

    @Test
    fun `the last one left is only suggested when the comic has as many as are needed`() {
        assertEquals(Suggestion(1, SuggestionReason.OnlyOneLeft), IssueSuggestion.byElimination(names, setOf(0, 2), 3))
        assertNull(IssueSuggestion.byElimination(names, setOf(0, 2), 2))
        assertNull(IssueSuggestion.byElimination(names, setOf(0), 3))
        assertNull(IssueSuggestion.byElimination(listOf("Special"), emptySet(), 1))
    }

    @Test
    fun `the name in the list can have that of the chapter`() {
        // Names from BatCave, where one is called like the comic itself
        val chapters = listOf("The Tick", "Secret Wars", "Free Comic Book Day 2015", "The All-New, All-Different Avengers", "Avengers")

        fun suggest(
            series: String,
            used: Set<Int> = emptySet(),
        ) = IssueSuggestion.byList(OrderEntry(series, "0", 2015, 2015), "Free Comic Book Day 2015", chapters, used)
        val wanted = Suggestion(1, SuggestionReason.Listed("Secret Wars"))
        assertEquals(wanted, suggest("Free Comic Book Day 2015 (Secret Wars)"))
        assertEquals(wanted, suggest("Free Comic Book Day 2015: Secret Wars"))
        assertEquals(4, suggest("Free Comic Book Day 2015 (Avengers)")?.index)
        assertNull(suggest("Free Comic Book Day 2015 (Secret Wars)", used = setOf(1)))
        assertNull(suggest("Free Comic Book Day 2015 (Inhumans)"))
        assertNull(suggest("Free Comic Book Day 2015"))
    }

    @Test
    fun `a number is no name`() {
        assertNull(IssueSuggestion.byStory(listOf("Book 1", "Book 2"), emptySet(), listOf(IssueHint.Story("2"))))
    }
}
