package eu.kanade.tachiyomi.data.readingorder

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnListTest {
    private val batman = OrderComic("/batman", "Batman")
    private val manga = OrderComic("/one-piece", "One Piece", source = 5)

    private fun issue(number: Int) = OwnList.entry(batman, "/batman/$number", "Batman #$number", "$number")

    private val chapter = OwnList.entry(manga, "/one-piece/1", "Chapter 1", null)
    private val list = OwnList.add(OwnList.create(" Mine "), listOf(issue(1), issue(2), issue(3)))

    private fun ReadingOrder.titles() = entries.map { it.title }

    @Test
    fun `a new list is empty, has its own id and is never called unneeded`() {
        val list = OwnList.create(" Mine ")
        assertEquals("Mine", list.name)
        assertTrue(list.isOwn && list.entries.isEmpty() && OrderStore.isId(list.id))
        assertNotEquals(list.id, OwnList.create("Mine").id)
        assertNull(this.list.plainSeries())
    }

    @Test
    fun `adding puts issues at the end, and each only once`() {
        val added = OwnList.add(list, listOf(issue(2), chapter))
        assertEquals(listOf("Batman #1", "Batman #2", "Batman #3", "One Piece · Chapter 1"), added.titles())
    }

    @Test
    fun `the same address at two sources is not the same issue`() {
        val other = OwnList.entry(batman.copy(source = 5), "/batman/1", "Batman #1", "1")
        assertEquals(4, OwnList.add(list, listOf(other)).entries.size)
    }

    @Test
    fun `arranging keeps what was added meanwhile`() {
        val keys = listOf(issue(3), issue(1), issue(2)).map { it.issueKey }
        val arranged = OwnList.arrange(OwnList.add(list, listOf(chapter)), keys)
        assertEquals(listOf("Batman #3", "Batman #1", "Batman #2", "One Piece · Chapter 1"), arranged.titles())
    }

    @Test
    fun `removing can be undone`() {
        val removed = OwnList.remove(list, issue(2).issueKey)
        assertEquals(listOf("Batman #1", "Batman #3"), removed.titles())
        assertEquals(list, OwnList.insert(removed, issue(2), 1))
        assertEquals(list, OwnList.insert(list, issue(2), 0))
        assertEquals(3, OwnList.insert(removed, issue(2), 99).entries.size)
    }

    @Test
    fun `a copy keeps the issues, so that they are still read and found`() {
        val order = ReadingOrder("a", "Event", "Marvel", listOf(OrderEntry("Thor", "1"), OrderEntry("Hulk", "1"), OrderEntry("Thor", "1")))
        val copy = OwnList.copyOf(order, "Mine")
        assertTrue(copy.isOwn && copy.id != order.id)
        assertEquals(order.entries.distinct().map { it.issueKey }, copy.entries.map { it.issueKey })
        assertFalse(order.isOwn)
    }

    @Test
    fun `numbers are for issues and not for chapters`() {
        assertEquals("5", OwnList.numberOf("Batman #5", "Batman", isBatCave = true))
        assertEquals("5", OwnList.numberOf("Issue #5", "Batman", isBatCave = false))
        assertNull(OwnList.numberOf("Chapter 5", "One Piece", isBatCave = false))
        assertNull(OwnList.numberOf("Vol.1 Ch.5: Start", "One Piece", isBatCave = false))
    }

    @Test
    fun `the comic that was picked is the one it is read in`() {
        val series = mapOf(chapter.seriesKey to SeriesRecord(OrderComic("/other", "Other")))
        assertEquals(ComicPlace(5, "/one-piece"), ComicPlace.of(chapter, emptyMap(), series))
        val lists = listOf(OwnList.add(list, listOf(chapter)))
        assertEquals(lists, OrderMembership.holding(lists, ComicPlace(5, "/one-piece"), emptyMap(), emptyMap()))
    }

    @Test
    fun `a list isn't finished because its extension is missing`() {
        fun details(isRead: Boolean) =
            OrderDetails(list, listOf(OrderIssue(0, chapter, IssueState.CHOICE, isRead, IssueRecord())), emptyMap())
        val left = details(isRead = false)
        assertNull(left.next)
        assertNull(left.firstToChoose)
        assertEquals(true, left.firstUnread?.isExtensionMissing)
        assertNull(details(isRead = true).firstUnread)
    }

    @Test
    fun `saved lists stay the same, also those from before there were own ones`() {
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(list, json.decodeFromString<ReadingOrder>(json.encodeToString(ReadingOrder.serializer(), list)))
        val old = json.decodeFromString<ReadingOrder>("""{"id":"a","name":"A","info":"","entries":[{"series":"Thor","number":"1"}]}""")
        assertFalse(old.isOwn)
        assertNull(old.entries.single().own)
        assertEquals("Thor #1", old.entries.single().title)
    }
}
