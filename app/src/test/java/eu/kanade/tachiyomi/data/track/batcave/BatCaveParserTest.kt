package eu.kanade.tachiyomi.data.track.batcave

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BatCaveParserTest {
    private fun page(readed: String) =
        BatCaveParser.progress(
            """
            window.__DATA__ = {"news_id":1,"chapters":[
              {"id":13,"posi":3,"title":"C; c"},{"id":12,"posi":2},{"id":11,"posi":1}
            ],"xhash":"","readed":$readed};
            """,
        )

    @Test
    fun `nothing read is an empty list`() {
        val progress = page("[]")
        assertEquals("1", progress.comicId)
        assertEquals(setOf("11", "12", "13"), progress.chapters.keys)
        assertEquals(emptySet(), progress.readIds)
        assertEquals(0f, progress.lastContinuousRead)
    }

    @Test
    fun `a skipped chapter stays unread`() {
        val progress = page("""{"11":true,"13":true}""")
        assertEquals(setOf("11", "13"), progress.readIds)
        assertEquals(1f, progress.lastContinuousRead)
    }

    @Test
    fun `chapters marked unread again do not count`() {
        val progress = page("""{"11":1,"12":false,"13":0}""")
        assertEquals(setOf("11"), progress.readIds)
    }

    @Test
    fun `only a signed in page has an account`() {
        assertNull(BatCaveParser.account("var dle_group = 5; var dle_name = '';"))
        assertNull(BatCaveParser.account("<html></html>"))
        assertEquals("reader", BatCaveParser.account("var dle_group = 4; var dle_name = 'reader';"))
    }

    @Test
    fun `chapter ids come from the extension's links`() {
        assertEquals("192840", BatCaveParser.chapterId("/reader/27655/192840"))
        assertEquals("192840", BatCaveParser.chapterId("/reader/27655/192840?h=99"))
        assertNull(BatCaveParser.chapterId("/something/else"))
    }

    @Test
    fun `only chapters BatCave lacks are sent, in reading order`() {
        val progress = page("""{"11":true}""")
        val read = listOf("/reader/1/13?h=9", "/reader/1/12", "/reader/1/11", "/reader/1/99", "/reader/1/12")
        assertEquals(listOf("12", "13"), progress.unsent(read))
        assertEquals(listOf("13"), progress.withRead("12").unsent(read))
        assertEquals(2f, progress.withRead("12").lastContinuousRead)
    }

    @Test
    fun `a comic is complete once every chapter is read`() {
        assertEquals(false, page("""{"11":true,"12":true}""").isAllRead)
        assertEquals(true, page("""{"11":true,"12":true,"13":true}""").isAllRead)
    }

    @Test
    fun `the site's check is recognised by address or contents`() {
        assertEquals(true, BatCaveParser.isCheck("_c", ""))
        assertEquals(true, BatCaveParser.isCheck("33051-comic.html", "<input name='pow_nonce'><input name='pow_hash'>"))
        assertEquals(false, BatCaveParser.isCheck("engine", """{"success":true}"""))
    }

    @Test
    fun `bookmarks and page counts are read, whatever their type`() {
        val progress =
            BatCaveParser.progress(
                """window.__DATA__ = {"news_id":1,"readed":[],"chapters":[
                {"id":11,"posi":1,"pages":36,"bookmark":12},{"id":12,"posi":2,"pages":"20","bookmark":"7"},
                {"id":13,"posi":3,"pages":22,"bookmark":0},{"id":14,"posi":4,"pages":22,"bookmark":null},
                {"id":15,"posi":5}]};""",
            )
        assertEquals(mapOf("11" to 12, "12" to 7), progress.bookmarks)
        assertEquals(36, progress.pageCounts["11"])
        assertEquals(20, progress.pageCounts["12"])
        assertEquals(9, progress.withBookmark("13", 9).bookmarks["13"])
        assertEquals(mapOf("11" to 12, "12" to 7), progress.withRead("11").bookmarks)
    }

    @Test
    fun `the side that moved since the last sync decides the page`() {
        assertEquals(20, mergePage(local = 10, remote = 20, synced = 10))
        assertEquals(5, mergePage(local = 10, remote = 5, synced = 10))
        assertEquals(15, mergePage(local = 15, remote = 10, synced = 10))
        assertEquals(4, mergePage(local = 4, remote = 10, synced = 10))
    }

    @Test
    fun `the furthest page wins when both moved or never synced`() {
        assertEquals(20, mergePage(local = 15, remote = 20, synced = 10))
        assertEquals(15, mergePage(local = 15, remote = 12, synced = 10))
        assertEquals(12, mergePage(local = 8, remote = 12, synced = null))
    }

    @Test
    fun `a side without a page never erases the other`() {
        assertEquals(10, mergePage(local = 10, remote = 0, synced = 10))
        assertEquals(12, mergePage(local = 0, remote = 12, synced = null))
        assertEquals(0, mergePage(local = 0, remote = 0, synced = null))
    }

    @Test
    fun `comic and chapter ids come from a chapter's link`() {
        assertEquals("27655" to "192840", BatCaveParser.ids("/reader/27655/192840?h=99"))
        assertNull(BatCaveParser.ids("/27655-the-boys.html"))
    }

    @Test
    fun `a comic's path opens as a full address`() {
        val address = "https://batcave.biz/33214-batman-dark-patterns-2024.html"
        assertEquals(address, BatCaveApi.webUrl("/33214-batman-dark-patterns-2024.html"))
        assertEquals(address, BatCaveApi.webUrl(address))
    }
}
