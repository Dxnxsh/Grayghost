package eu.kanade.tachiyomi.data.locg

import eu.kanade.tachiyomi.data.comics.CatalogueSeries
import eu.kanade.tachiyomi.data.comics.HttpStatusException
import eu.kanade.tachiyomi.data.comics.NotKeptException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipInputStream

class LocgTest {
    private val List<LocgEntry>.rows get() = mapNotNull { it.row }
    private val List<LocgEntry>.leftOut get() = filter { it.reason != null }.map { it.label to it.reason }

    /** Knows one series, one annual and one collected edition */
    private class Dates : ReleaseDates {
        var asked = 0

        override suspend fun findSeries(title: String): CatalogueSeries? {
            asked++
            return when (title) {
                "Batman: Damned (2018)" -> CatalogueSeries(1, title, 2018, "DC")
                "New 2023 Annual (2023)" -> CatalogueSeries(2, title, 2023, "Marvel")
                else -> null
            }
        }

        override suspend fun releaseDate(
            series: CatalogueSeries,
            number: String,
        ) = if (number == "1") "2018-09-19" else null

        override suspend fun findEdition(
            title: String,
            volume: String?,
        ) = when {
            title == "X of Swords" && volume == "2" -> Edition("Marvel", "2022-01-12", false)
            title == "X of Swords Deluxe Edition" && volume == null -> Edition("Marvel", "2023-01-12", true)
            else -> null
        }
    }

    private val dates = Dates()

    private fun time(
        year: Int,
        month: Int,
        day: Int,
    ) = LocalDateTime
        .of(year, month, day, 8, 32)
        .atZone(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private fun comic(
        title: String,
        vararg chapters: ReadChapter,
    ) = ReadComic(title, "Marvel", chapters.toList())

    @Test
    fun `an issue gets its date, BatCave's publisher, the note and its flags`() =
        runBlocking {
            val comic = comic("Batman: Damned (2018)", ReadChapter("Batman: Damned #1", time(2023, 1, 1), time(2026, 12, 25)))
            val export = LocgExporter(listOf(dates), emptySet()).export(listOf(comic))
            val row =
                LocgRow("Marvel Comics", "Batman: Damned", "Batman: Damned #1", "2018-09-19", true, true, "Last read 2026-12-25 08:32")
            assertEquals(listOf(row), export.rows)
        }

    @Test
    fun `BatCave's date is used only for newer comics`() =
        runBlocking {
            val export =
                LocgExporter(listOf(dates), emptySet()).export(
                    listOf(
                        comic("Batman: Damned (2018)", ReadChapter("#2", time(2025, 1, 1), 0)),
                        comic("New (2025-)", ReadChapter("New #1", time(2025, 5, 7), 0)),
                    ),
                )
            assertEquals(listOf("2025-05-07"), export.rows.map { it.releaseDate })
            assertEquals("Marvel Comics", export.rows.single().publisher)
            assertEquals("", export.rows.single().notes)
            assertEquals(listOf(LeftOutReason.NO_DATE), export.mapNotNull { it.reason })
        }

    @Test
    fun `what LoCG or an earlier export has is skipped`() =
        runBlocking {
            val new = comic("New (2025-)", ReadChapter("New #1", time(2025, 5, 7), 0), ReadChapter("New #2", time(2025, 6, 7), 0))
            val collected = comic("X of Swords", ReadChapter("TPB 1 (Part 1)", 0, 0), ReadChapter("TPB 3", 0, 0))
            val onLocg =
                LocgExporter.keysOf(
                    listOf(
                        LocgRow("Marvel Comics", "New (2025 - Present)", "New #1", "2025-05-07", isRead = true),
                        LocgRow("Marvel Comics", "New (2025 - Present)", "New #2", "2025-06-04", isRead = false),
                        LocgRow("Marvel Comics", "X of Swords (2021)", "X of Swords Vol. 1 TP", "2021-01-01", isRead = true),
                    ),
                )
            val first = LocgExporter(listOf(dates), onLocg).export(listOf(new, collected))
            assertEquals(listOf("New #2"), first.rows.map { it.title })
            assertEquals(listOf("X of Swords Vol. 3" to LeftOutReason.NO_EDITION), first.leftOut)
            assertTrue(LocgExporter(listOf(dates), onLocg + first.map { it.key }).export(listOf(new)).rows.isEmpty())
        }

    @Test
    fun `the file reads back and has numbers for its flags`() {
        val rows = listOf(LocgRow("DC Comics", "A & B", "A & B <\"2\"> #1", "2025-01-01", true, true, "Last read"))
        val bytes = ByteArrayOutputStream().also { LocgFile.write(rows, it) }.toByteArray()
        assertEquals(rows, LocgFile.read(ByteArrayInputStream(bytes)))
        val zip = ZipInputStream(ByteArrayInputStream(bytes))
        var sheet = ""
        generateSequence { zip.nextEntry }.forEach { if (it.name.endsWith("sheet1.xml")) sheet = zip.readBytes().decodeToString() }
        assertTrue("""<c r="F2" t="n"><v>0</v></c>""" in sheet)
        assertTrue("""<c r="G2" t="n"><v>1</v></c>""" in sheet)
        assertTrue("""<c r="H2"/>""" in sheet)
    }

    @Test(expected = IOException::class)
    fun `another file is refused`() {
        LocgFile.read(ByteArrayInputStream("something else".toByteArray()))
    }

    @Test
    fun `the publisher is what the description starts with`() {
        assertEquals("DC Comics", LocgExporter.publisherOf("DC Comics — 2024\n\nIn the stark"))
        assertEquals("Marvel Comics", LocgExporter.publisherOf("Marvel Comics\nThe roster"))
        assertEquals("", LocgExporter.publisherOf("The roster of Earth's Mightiest Heroes has expanded once more"))
    }

    @Test
    fun `a collected edition counts when every part is read`() =
        runBlocking {
            val parts =
                listOf(
                    ReadChapter("TPB 2 (Part 1)", 0, time(2026, 12, 1)),
                    ReadChapter("TPB 2 (Part 2)", 0, time(2026, 12, 3)),
                    ReadChapter("TPB 4 (Part 1)", 0, 0),
                    ReadChapter("TPB 4 (Part 2)", 0, 0, isRead = false),
                    ReadChapter("TPB 5", 0, 0, isRead = false),
                    ReadChapter("Deluxe Edition (Part 1)", 0, 0),
                )
            val export = LocgExporter(listOf(dates), emptySet()).export(listOf(ReadComic("X of Swords", "", parts)))
            assertEquals(listOf("X of Swords Vol. 2 TP", "X of Swords Deluxe Edition HC"), export.rows.map { it.title })
            assertEquals("Last read 2026-12-03 08:32", export.rows.first().notes)
            assertEquals("Marvel Comics", export.rows.first().publisher)
            assertEquals(listOf("X of Swords Vol. 4" to LeftOutReason.UNREAD_PARTS), export.leftOut)
        }

    @Test
    fun `an annual is named like on LoCG and skipped when it is there`() =
        runBlocking {
            val annual = comic("New (2022-)", ReadChapter("New (2022-) #Annual 2023", 0, 0))
            val row = LocgExporter(listOf(dates), emptySet()).export(listOf(annual)).rows.single()
            assertEquals("New 2023 Annual #1", row.title)
            assertEquals("New", row.series)
            val done = LocgExporter.keysOf(listOf(row.copy(series = "New (2022 - Present)")))
            assertTrue(LocgExporter(listOf(dates), done).export(listOf(annual)).rows.isEmpty())
        }

    @Test
    fun `the slow source isn't asked when BatCave's date will do`() =
        runBlocking {
            LocgExporter(listOf(dates), emptySet()).export(listOf(comic("New (2025-)", ReadChapter("New #1", time(2025, 5, 7), 0))))
            assertEquals(0, dates.asked)
        }

    /** Always answers with [error] */
    private class Broken(
        private val error: IOException,
    ) : ReleaseDates {
        var asked = 0

        override suspend fun findSeries(title: String): CatalogueSeries? {
            asked++
            throw error
        }

        override suspend fun releaseDate(
            series: CatalogueSeries,
            number: String,
        ) = null
    }

    @Test
    fun `an unusual day is looked up and used only when nothing else is found`() =
        runBlocking {
            // 2025-05-10 is a Saturday
            val comic = comic("New (2025-)", ReadChapter("New #1", time(2025, 5, 10), 0))
            assertEquals(
                "2025-05-10",
                LocgExporter(listOf(dates), emptySet())
                    .export(listOf(comic))
                    .rows
                    .single()
                    .releaseDate,
            )
            assertEquals(1, dates.asked)
            val waiting = LocgExporter(listOf(Broken(NotKeptException())), emptySet()).export(listOf(comic)).single()
            assertTrue(waiting.isWaiting)
        }

    @Test
    fun `the next source answers for one that can't, and nothing is left out before all were asked`() =
        runBlocking {
            val broken = Broken(IOException())
            val known = comic("Batman: Damned (2018)", ReadChapter("#1", 0, 0))
            val unknown = comic("Unknown (2018)", ReadChapter("#1", 0, 0))
            val entries = LocgExporter(listOf(broken, dates), emptySet()).export(listOf(known, unknown))
            assertEquals("2018-09-19", entries[0].row?.releaseDate)
            assertTrue(entries[1].isWaiting)
        }

    @Test
    fun `only what is wanted is looked up`() =
        runBlocking {
            val comics = listOf(comic("Batman: Damned (2018)", ReadChapter("#1", 0, 0)), comic("Unknown (2018)", ReadChapter("#1", 0, 0)))
            val wanted = setOf(LocgExporter.issueKey("Unknown (2018)", "1"))
            assertEquals(listOf("Unknown (2018)"), LocgExporter(listOf(dates), emptySet()).export(comics, wanted).map { it.comic })
            assertEquals(1, dates.asked)
        }

    @Test
    fun `a full service is left alone until it said`() =
        runBlocking {
            val broken = Broken(HttpStatusException(429, "", 3475))
            val careful = CarefulDates(broken)
            repeat(3) { assertTrue(runCatching { careful.findSeries("A (2018)") }.exceptionOrNull() is UnansweredException) }
            assertEquals(1, broken.asked)
            val wait = (careful.pausedUntil - System.currentTimeMillis()) / 1000
            assertTrue(wait in 3475..3510)
            assertEquals(null, careful.problem)
        }

    @Test
    fun `a refused token is the same as knowing nothing`() =
        runBlocking {
            val careful = CarefulDates(Broken(HttpStatusException(401, "")))
            assertEquals(null, careful.findSeries("A (2018)"))
            assertTrue(careful.isRefused)
        }

    @Test
    fun `an error of a service is reported`() =
        runBlocking {
            val careful = CarefulDates(Broken(HttpStatusException(500, "It is down")))
            assertTrue(runCatching { careful.findSeries("A (2018)") }.isFailure)
            assertEquals("It is down", careful.problem)
            assertTrue(careful.pausedUntil > System.currentTimeMillis())
        }

    private class Kept : KeptDates {
        val texts = HashMap<String, String>()

        override fun get(key: String) = texts[key]?.let(StoredDates::decode)

        override fun set(
            key: String,
            edition: Edition,
        ) {
            texts[key] = StoredDates.encode(edition)
        }
    }

    @Test
    fun `a date that was found is never asked for again`() =
        runBlocking {
            val kept = Kept()
            val comics =
                listOf(
                    ReadComic("Batman: Damned (2018)", "", listOf(ReadChapter("#1", 0, 0))),
                    ReadComic("X of Swords", "", listOf(ReadChapter("Deluxe Edition", 0, 0))),
                )
            val first = LocgExporter(listOf(dates), emptySet(), kept).export(comics).rows
            assertEquals(2, first.size)
            val broken = Broken(IOException())
            assertEquals(first, LocgExporter(listOf(broken), emptySet(), kept).export(comics).rows)
            assertEquals(0, broken.asked)
        }

    @Test
    fun `BatCave's own dates and missing ones are not kept`() =
        runBlocking {
            val kept = Kept()
            val new = comic("New (2025-)", ReadChapter("New #1", time(2025, 5, 7), 0), ReadChapter("New #2", time(2025, 5, 10), 0))
            LocgExporter(listOf(dates), emptySet(), kept).export(listOf(new, comic("Unknown (2018)", ReadChapter("#1", 0, 0))))
            assertTrue(kept.texts.isEmpty())
        }
}
