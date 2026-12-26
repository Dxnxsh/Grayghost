package eu.kanade.tachiyomi.data.comics

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComicTitlesTest {
    @Test
    fun `the same series is recognised in every spelling`() {
        val key = ComicTitles.series("Batman (Vol. 4) (2025 - Present)")
        assertEquals(key, ComicTitles.series("Batman (2025-)"))
        assertEquals(ComicTitles.series("The Ultimates (2024)"), ComicTitles.series("Ultimates (2024 - 2026)"))
        assertEquals("its jeff", ComicTitles.series("It’s Jeff! (2023)").name)
        assertEquals(null, ComicTitles.series("X of Swords").year)
    }

    @Test
    fun `an issue number comes from the title and collected editions have none`() {
        assertEquals("5", ComicTitles.issue("Batman: Dark Patterns (2024-2025) #5"))
        assertEquals("1", ComicTitles.issue("Absolute Batman #001"))
        assertEquals("12.1", ComicTitles.issue("Amazing #12.1"))
        assertEquals("½", ComicTitles.issue("Wizard #½"))
        assertNull(ComicTitles.issue("Annual #1"))
        assertNull(ComicTitles.issue("Avengers _TPB 1 (Part 1)"))
        assertNull(ComicTitles.issue("The Boys Omnibus #1"))
    }

    @Test
    fun `a series is matched only when there is no doubt`() =
        runBlocking {
            val none: suspend (CatalogueSeries) -> String? = { null }
            val a = CatalogueSeries(1, "Batman (2025)", 2025)
            val b = CatalogueSeries(2, "Batman (2016)", 2016)
            val c = CatalogueSeries(3, "Batman Beyond (2025)", 2025)
            assertEquals(a, matchSeries("Batman (2025-)", listOf(a, b, c), firstIssueDate = none))
            assertNull(matchSeries("Batman (2025-)", listOf(a, a.copy(id = 9)), firstIssueDate = none))
            assertNull(matchSeries("Batman", listOf(a), firstIssueDate = none))
            assertNull(matchSeries("Batman (2011)", listOf(a, b, c), firstIssueDate = none))
        }

    @Test
    fun `a series dated a year later counts when its first issue came out in the year`() =
        runBlocking {
            val series = CatalogueSeries(9508, "Batman: Dark Patterns (2025)", 2025)
            val title = "Batman: Dark Patterns (2024-2025)"
            assertEquals(series, matchSeries(title, listOf(series)) { "2024-12-11" })
            assertNull(matchSeries(title, listOf(series)) { "2025-01-08" })
            assertNull(matchSeries(title, listOf(series)) { null })
        }

    @Test
    fun `of two series the one that went on sale in the year is taken`() =
        runBlocking {
            val first = CatalogueSeries(2966, "Timeless (2022)", 2022)
            val second = CatalogueSeries(4097, "Timeless (2023)", 2023)
            val dates = mapOf(first to "2021-12-29", second to "2022-12-28")
            assertEquals(second, matchSeries("Timeless (2022-)", listOf(first, second)) { dates[it] })
            assertEquals(first, matchSeries("Timeless (2021)", listOf(first, second)) { dates[it] })
        }

    @Test
    fun `a year later without a date counts only where that is allowed`() =
        runBlocking {
            val series = CatalogueSeries(1711, "Fantastic Four (1998)", 1998)
            assertEquals(series, matchSeries("Fantastic Four (1997 - 2011)", listOf(series), isUndatedFine = true) { null })
            assertNull(matchSeries("Fantastic Four (1997 - 2011)", listOf(series), isUndatedFine = true) { "1998-01-07" })
        }

    @Test
    fun `without a year a series counts only where that is allowed`() =
        runBlocking {
            val series = CatalogueSeries(1, "Dark Reign: Fantastic Four", 2009)
            assertEquals(series, matchSeries("Dark Reign: Fantastic Four", listOf(series), isYearNeeded = false) { null })
            assertNull(matchSeries("Dark Reign: Fantastic Four", listOf(series, series.copy(id = 2)), isYearNeeded = false) { null })
        }

    @Test
    fun `collected editions and annuals are recognised`() {
        assertEquals(CollectedEdition("8"), ComicTitles.edition("TPB 8 (Part 1)"))
        assertEquals(CollectedEdition("14"), ComicTitles.edition("#Vol. 14"))
        assertEquals(CollectedEdition("3"), ComicTitles.edition("Avengers: Time Runs Out TPB 3"))
        assertEquals(CollectedEdition(), ComicTitles.edition("X of Swords TPB (Part 7)"))
        assertEquals(CollectedEdition(suffix = " Deluxe Edition"), ComicTitles.edition("Deluxe Edition (Part 2)"))
        assertNull(ComicTitles.edition("Batman (2025-) #12"))
        assertNull(ComicTitles.edition("#1 Noir Edition"))
        assertEquals(2025, ComicTitles.annualYear("Absolute Batman (2024-) #Annual 2025"))
        assertNull(ComicTitles.annualYear("#12"))
    }

    @Test
    fun `other sites write issue numbers in other ways`() {
        fun number(chapter: String) = ComicTitles.issueOf(chapter, "Batman: Year 100 (2006)")
        assertEquals("3", number("Issue #3"))
        assertEquals("3", number("Batman: Year 100 (2006) Issue 3"))
        assertEquals("3", number("Batman: Year 100 (2006) 3"))
        assertEquals("3", number("Batman: Year 100 #003 (2006)"))
        assertEquals("3", number("#3 - The End"))
        assertEquals("3", number("Chapter 3: The End"))
        assertEquals("3", number("3"))
        assertNull(number("Batman: Year 100"))
        assertNull(number("Annual 3"))
        assertNull(number("TPB 1"))
        assertNull(number("Full"))
    }
}
