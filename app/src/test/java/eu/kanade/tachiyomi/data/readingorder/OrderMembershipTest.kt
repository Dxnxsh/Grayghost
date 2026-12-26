package eu.kanade.tachiyomi.data.readingorder

import org.junit.Assert.assertEquals
import org.junit.Test

class OrderMembershipTest {
    private val batman = OrderEntry("Batman", "1", 2024)
    private val superman = OrderEntry("Superman", "1", 2024)
    private val both = ReadingOrder("both", "Both", "", listOf(batman, superman))
    private val single = ReadingOrder("single", "Single", "", listOf(superman))
    private val orders = listOf(both, single)
    private val series =
        mapOf(
            batman.seriesKey to SeriesRecord(OrderComic("/batman", "Batman")),
            superman.seriesKey to SeriesRecord(OrderComic("/superman", "Superman")),
        )

    private fun find(
        url: String,
        series: Map<String, SeriesRecord> = this.series,
        issues: Map<String, IssueRecord> = emptyMap(),
        source: Long? = null,
    ) = OrderMembership.holding(orders, ComicPlace(source, url), series, issues).map { it.id }

    @Test
    fun `finds every list with the comic`() {
        assertEquals(listOf("both"), find("/batman"))
        assertEquals(listOf("both", "single"), find("/superman"))
        assertEquals(emptyList<String>(), find("/spider-man"))
    }

    @Test
    fun `a comic chosen for one issue takes the place of the series`() {
        val issues = mapOf(superman.issueKey to IssueRecord(comicUrl = "/special"))
        assertEquals(listOf("both", "single"), find("/special", issues = issues))
        assertEquals(emptyList<String>(), find("/superman", issues = issues))
    }

    @Test
    fun `comics to choose from or not looked up don't count`() {
        val options = mapOf(batman.seriesKey to SeriesRecord(options = listOf(OrderComic("/batman", "Batman"))))
        assertEquals(emptyList<String>(), find("/batman", series = options))
        assertEquals(emptyList<String>(), find("/batman", series = emptyMap()))
    }

    @Test
    fun `the same address at another source is another comic`() {
        val elsewhere = mapOf(batman.seriesKey to SeriesRecord(OrderComic("/batman", "Batman", source = 9)))
        assertEquals(listOf("both"), find("/batman", series = elsewhere, source = 9))
        assertEquals(emptyList<String>(), find("/batman", series = elsewhere))
        assertEquals(emptyList<String>(), find("/batman", source = 9))
    }
}
