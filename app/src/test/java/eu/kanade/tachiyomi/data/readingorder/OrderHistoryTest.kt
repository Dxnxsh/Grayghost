package eu.kanade.tachiyomi.data.readingorder

import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrderHistoryTest {
    @Test
    fun `keeps what was opened last at the end`() {
        var chapters = OrderHistory.change(emptyMap(), 1, "a")
        chapters = OrderHistory.change(chapters, 2, "a")
        chapters = OrderHistory.change(chapters, 3, "b")
        chapters = OrderHistory.change(chapters, 1, "a")
        assertEquals(listOf(2L, 3L, 1L), chapters.keys.toList())
        assertEquals(mapOf("a" to 1L, "b" to 3L), OrderHistory.newest(chapters))
    }

    @Test
    fun `forgets a chapter opened outside of a list`() {
        val chapters = OrderHistory.change(mapOf(1L to "a", 2L to "a"), 2, null)
        assertEquals(mapOf(1L to "a"), chapters)
    }

    @Test
    fun `drops the oldest when there are too many`() {
        val chapters = OrderHistory.change(mapOf(1L to "a", 2L to "a"), 3, "b", max = 2)
        assertEquals(mapOf(2L to "a", 3L to "b"), chapters)
    }

    @Test
    fun `reads what it wrote and skips what it can't`() {
        val chapters = mapOf(5L to "abc", 1L to "def")
        assertEquals(chapters.toList(), OrderHistory.decode(OrderHistory.encode(chapters)).toList())
        assertEquals(emptyMap<Long, String>(), OrderHistory.decode(""))
        assertEquals(mapOf(5L to "abc"), OrderHistory.decode("x:abc\n5:abc\n6:\n7"))
    }

    @Test
    fun `goes on after the issue`() {
        val details =
            details(
                issue(0, IssueState.READY),
                issue(1, IssueState.READY, isRead = true),
                issue(2, IssueState.READY, isSkipped = true),
                issue(3, IssueState.NO_ISSUE),
                issue(4, IssueState.READY),
            )
        assertEquals(4, details.issueAfter(101)?.position)
        assertNull(details.issueAfter(104))
        assertNull(details.issueAfter(999))
    }

    @Test
    fun `does not go past an issue that is not found yet`() {
        val details = details(issue(0, IssueState.READY, isRead = true), issue(1, IssueState.WAITING), issue(2, IssueState.READY))
        assertEquals(IssueState.WAITING, details.issueAfter(100)?.state)
    }

    private fun details(vararg issues: OrderIssue) =
        OrderDetails(ReadingOrder("id", "List", "", issues.map { it.entry }), issues.toList(), emptyMap())

    private fun issue(
        position: Int,
        state: IssueState,
        isRead: Boolean = false,
        isSkipped: Boolean = false,
    ) = OrderIssue(
        position = position,
        entry = OrderEntry("Series", "$position"),
        state = state,
        isRead = isRead,
        record = IssueRecord(isSkipped = isSkipped),
        chapter = ChapterImpl().apply { id = 100L + position }.takeIf { state == IssueState.READY },
    )
}
