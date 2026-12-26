package eu.kanade.tachiyomi.data.readingorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComicChoiceTest {
    private val entries = (1..4).map { OrderEntry("Batman", "$it", 2016) }
    private val old = OrderComic("/batman", "Batman")
    private val new = OrderComic("/comic/batman", "Batman", source = 9)

    private fun issue(
        number: Int,
        state: IssueState,
        isRead: Boolean = false,
        record: IssueRecord = IssueRecord(),
        comic: OrderComic? = old,
    ) = OrderIssue(number - 1, entries[number - 1], state, isRead, record, comic)

    private fun choose(
        wanted: Int,
        numbers: Set<String>,
        vararg issues: OrderIssue,
    ) = ComicChoice.of(issues.toList(), entries[wanted - 1], new, numbers, now = 7)

    private fun key(number: Int) = entries[number - 1].issueKey

    @Test
    fun `a missing issue doesn't take the others away from their comic`() {
        val choice =
            choose(
                3,
                setOf("1", "2", "3", "4"),
                issue(1, IssueState.READY, isRead = true),
                issue(2, IssueState.READY),
                issue(3, IssueState.NO_ISSUE),
                issue(4, IssueState.NO_ISSUE),
            )
        assertNull(choice.series)
        val filled = IssueRecord(comicUrl = "/comic/batman", comicSource = 9)
        assertEquals(mapOf(key(3) to filled, key(4) to filled), choice.issues)
    }

    @Test
    fun `only the missing issues it has are filled, and not what is skipped`() {
        val skipped = IssueRecord(isSkipped = true)
        val choice =
            choose(
                2,
                setOf("2", "4"),
                issue(1, IssueState.READY),
                issue(2, IssueState.NO_ISSUE, record = skipped),
                issue(3, IssueState.NO_ISSUE),
                issue(4, IssueState.NO_ISSUE, record = skipped),
            )
        assertEquals(setOf(key(2)), choice.issues.keys)
        assertEquals(false, choice.issues.getValue(key(2)).isSkipped)
    }

    @Test
    fun `without a comic the whole series gets it`() {
        val choice = choose(1, setOf("1", "2"), issue(1, IssueState.CHOICE, comic = null), issue(2, IssueState.CHOICE, comic = null))
        assertEquals(SeriesRecord(new.copy(issues = 2), isChosen = true, checkedAt = 7), choice.series)
        assertEquals(emptyMap<String, IssueRecord>(), choice.issues)
    }

    @Test
    fun `what was read stays read in another comic`() {
        val single = IssueRecord(comicUrl = "/special")
        val choice =
            choose(
                2,
                setOf("1", "2", "3"),
                issue(1, IssueState.READY, isRead = true),
                issue(2, IssueState.READY),
                // This one stays where it is, and so do its marks
                issue(3, IssueState.READY, isRead = true, record = single),
            )
        assertEquals(new.url, choice.series?.comic?.url)
        assertEquals(mapOf(key(1) to IssueRecord(isTicked = true, isPending = true)), choice.issues)
    }

    @Test
    fun `choosing the same comic again changes no marks`() {
        val choice =
            choose(2, setOf("1", "2"), issue(1, IssueState.READY, true, comic = new), issue(2, IssueState.READY, true, comic = new))
        assertEquals(emptyMap<String, IssueRecord>(), choice.issues)
    }

    @Test
    fun `nothing is looked up without its extension`() {
        val order = ReadingOrder("id", "Batman", "", entries)

        fun lookUp(
            state: IssueState,
            series: Map<String, SeriesRecord>,
            vararg installed: Long?,
        ) = OrderDetails(
            order,
            entries.mapIndexed {
                i,
                _,
                ->
                issue(i + 1, state)
            },
            series,
        ) { it in installed }.toLookUp(now = 1_000_000_000_000).size

        val chosen = mapOf(entries[0].seriesKey to SeriesRecord(new, isChosen = true))
        assertEquals(1, lookUp(IssueState.CHOICE, emptyMap(), null))
        assertEquals(0, lookUp(IssueState.CHOICE, emptyMap(), 9))
        assertEquals(1, lookUp(IssueState.READY, chosen, 9))
        assertEquals(0, lookUp(IssueState.READY, chosen, null))
    }
}
