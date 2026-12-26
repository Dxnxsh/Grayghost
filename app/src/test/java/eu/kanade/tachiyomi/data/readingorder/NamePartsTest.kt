package eu.kanade.tachiyomi.data.readingorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding a series by the parts of its name */
class NamePartsTest {
    private val chapters = listOf("The Tick", "Secret Wars", "Free Comic Book Day 2015", "The All-New, All-Different Avengers")

    private fun series(
        name: String,
        year: Int? = 2015,
        vararg numbers: String = arrayOf("0"),
    ) = OrderSeries("key", name, year, numbers.toSet(), year)

    @Test
    fun `a name is split at brackets, colons and dashes`() {
        assertEquals(listOf("Free Comic Book Day 2015", "Secret Wars"), OrderMatching.parts("Free Comic Book Day 2015 (Secret Wars)"))
        assertEquals(listOf("House of M", "Avengers"), OrderMatching.parts("House of M: Avengers"))
        assertEquals(listOf("Batman", "The Cult"), OrderMatching.parts("Batman - The Cult (1988)"))
        // Hyphens within words and years are no separate names
        assertEquals(listOf("Spider-Man"), OrderMatching.parts("Spider-Man (2016)"))
        assertEquals(listOf("Avengers"), OrderMatching.parts("Avengers: 2099"))
    }

    @Test
    fun `an issue of an anthology is the chapter with its name`() {
        fun find(series: OrderSeries) = OrderMatching.chapterOf(series, "Free Comic Book Day 2015", "Free Comic Book Day 2015", chapters)
        assertEquals(1, find(series("Free Comic Book Day 2015 (Secret Wars)")))
        assertEquals(1, find(series("Free Comic Book Day 2015: Secret Wars")))
        // Close isn't enough
        assertNull(find(series("Free Comic Book Day 2015 (Avengers)")))
        // One chapter can't be several issues
        assertNull(find(series("Free Comic Book Day 2015 (Secret Wars)", 2015, "0", "1")))
        // Something in the name would be left out
        assertNull(find(series("Free Comic Book Day 2015: Secret Wars - Prelude")))
    }

    @Test
    fun `it works for any comic, but never without a year or with two that fit`() {
        val series = series("Anthology: Batman", 2020)
        val names = listOf("Superman", "Batman", "Robin")
        assertEquals(1, OrderMatching.chapterOf(series, "Anthology", "Anthology (2020)", names))
        assertNull(OrderMatching.chapterOf(series, "Anthology", "Anthology", names))
        assertNull(OrderMatching.chapterOf(series, "Anthology", "Anthology (2020)", names + "Batman"))
    }

    @Test
    fun `a series with only part of the name is for the user to decide`() {
        val wanted = series("Free Comic Book Day 2015 (Secret Wars)")
        val secretWars = SeriesOption("/secret-wars", "Secret Wars (2015-2016)", setOf("0", "1", "2"))
        assertNull(OrderMatching.chapterOf(wanted, "Secret Wars", secretWars.title, listOf("Issue #0", "Issue #1", "Issue #2")))
        assertTrue(OrderMatching.mayHave(wanted, secretWars))
        assertFalse(OrderMatching.mayHave(wanted, secretWars.copy(numbers = setOf("1", "2"))))
        assertFalse(OrderMatching.mayHave(wanted, secretWars.copy(title = "Secret Wars")))
        assertFalse(OrderMatching.mayHave(series(wanted.name, null), secretWars))
        // The one from the eighties isn't even considered
        val old = SeriesOption("/old", "Secret Wars (1985-1986)")
        assertEquals(listOf(secretWars), OrderMatching.plausible(wanted.copy(name = "Secret Wars"), listOf(old, secretWars)))
    }
}
