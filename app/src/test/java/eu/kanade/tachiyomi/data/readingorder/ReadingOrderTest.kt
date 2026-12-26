package eu.kanade.tachiyomi.data.readingorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingOrderTest {
    private val file =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <ReadingList>
        <Name>[Marvel] Secret Wars</Name>
        <NumIssues>4</NumIssues>
        <Books>
        <Book Series="Avengers" Number="35" Volume="2012" Year="2014"><Database Name="cv" Series="54321" Issue="1" /></Book>
        <Book Series="Star-Lord &amp; Kitty Pryde" Number="001" Volume="2015" Year="2015"></Book>
        <Book Series="Avengers" Number="36" Volume="2012" Year="2014"><Database Name="cv" Series="54321" Issue="2" /></Book>
        <Book Series="" Number="1" />
        </Books>
        </ReadingList>
        """.trimIndent()

    @Test
    fun `reads a list`() {
        val order = CblFile.parse("\uFEFF$file", "id")
        assertEquals("[Marvel] Secret Wars", order.name)
        assertEquals(listOf("Avengers #35", "Star-Lord & Kitty Pryde #1", "Avengers #36"), order.entries.map { it.title })
        assertEquals(OrderEntry("Avengers", "35", 2012, 2014, "54321", "1"), order.entries[0])
        assertEquals("cv:54321", order.entries[0].seriesKey)
        assertNull(order.entries[1].seriesId)
    }

    @Test
    fun `a file without a list is refused`() {
        assertThrows(IllegalArgumentException::class.java) { CblFile.parse("<html><body>No</body></html>", "id") }
    }

    @Test
    fun `series come in the order they are needed`() {
        val order = CblFile.parse(file, "id")
        assertEquals(listOf("Avengers", "Star-Lord & Kitty Pryde"), order.series().map { it.name })
        assertEquals(listOf("Star-Lord & Kitty Pryde", "Avengers"), order.series(first = 1).map { it.name })
        assertEquals(setOf("35", "36"), order.series(first = 1)[1].numbers)
        assertEquals(2014, order.series()[0].firstYear)
    }

    @Test
    fun `names of files become titles`() {
        fun item(path: String) = CatalogueItem.of(path).let { it.title to it.info }
        assertEquals(
            "Absolute Universe" to "DC · Events · 2024–2026 · Comic Book Herald",
            item("DC/Events/CBH/[DC Comics] [2024-2026] Absolute Universe (CBH).cbl"),
        )
        assertEquals(
            "Dark Nights: Metal" to "DC · Events · DC Rebirth · 2016–2021 · Comic Book Reading Orders",
            item("DC/Events/CBRO/2016-2021 - DC Rebirth/[DC Comics] Dark Nights- Metal (WEB-CBRO).cbl"),
        )
        assertEquals(
            "X of Swords" to "Marvel · Events · 2020–2021 · League of Comic Geeks",
            item("Marvel/Events/LoCG/[2020-2021] X of Swords (Marvel Comics)(LoCG).cbl"),
        )
        assertEquals(
            "Absolute Carnage" to "Marvel · Events · 2019 · Official",
            item("Marvel/Events/Official/[Marvel] (2019-10) Absolute Carnage (Official).cbl"),
        )
        assertEquals("Nightwing 001 (Post Crisis)", item("DC/Characters/unsorted/Nightwing/Nightwing 001 (Post Crisis).cbl").first)
        assertEquals("Invincible Universe", item("Image/Master Reading Order/[Image] Invincible Universe (WEB-KCV).cbl").first)
        assertEquals("Zombie Tales Publication Order" to "Boom", item("Boom/Zombie Tales Publication Order.cbl"))
    }

    @Test
    fun `a list of one series from its start is not needed`() {
        fun plain(vararg issues: Pair<String, String>) =
            ReadingOrder("a", "a", "", issues.map { (series, number) -> OrderEntry(series, number, 2011) }).plainSeries()?.title
        assertEquals("Moon Knight (2011)", plain("Moon Knight" to "1", "Moon Knight" to "2", "Moon Knight" to "3"))
        // Part of a long series, out of order, or more than one
        assertEquals(null, plain("Daredevil" to "158", "Daredevil" to "159"))
        assertEquals(null, plain("Moon Knight" to "1", "Moon Knight" to "3", "Moon Knight" to "2"))
        assertEquals(null, plain("FF" to "1", "Fantastic Four" to "600"))
    }

    @Test
    fun `signs that files can't have in their names are put back`() {
        fun title(path: String) = CatalogueItem.of(path).title
        assertEquals(
            "Supergirl: Woman of Tomorrow by Tom King",
            title("DC/Creator Runs/[DC] [2021-2022] Supergirl_ Woman of Tomorrow by Tom King.cbl"),
        )
        assertEquals(
            "Avengers/Fantastic Four by Walt Simonson",
            title("Marvel/Creator Runs/[Marvel] [1988-1991] Avengers_Fantastic Four by Walt Simonson.cbl"),
        )
    }

    @Test
    fun `lists are described in words`() {
        fun item(path: String) = CatalogueItem.of(path).let { it.title to it.details }
        assertEquals(
            "Secret Wars: Last Days" to "Part 12.1 of Marvel NOW! · 2012–2015 · Marvel master reading order",
            item(
                "Marvel/Master Reading Order/Marvel Guides/2012-2015 Marvel NOW!/Part 12 Secret Wars/" +
                    "[Marvel] 2012-2015 Part 12.1 Last Days (MG).cbl",
            ),
        )
        assertEquals(
            "Secret Wars" to "Part 4 of Spider-Man Complete 616 Chronology · Marvel character",
            item("Marvel/Characters/Spider-Man/Spider-Man Complete 616  Chronology (reddit)/[Spider-Man] 04 - Secret Wars.cbl"),
        )
        assertEquals(
            "Secret Wars II" to "1982–1985 · Marvel event",
            item("Marvel/Events/CBRO/1982-1985 - Part 3/[Marvel] Secret Wars II (WEB-CBRO).cbl"),
        )
        assertEquals(
            "CMRO Main Reading Order, part 29" to "Marvel master reading order",
            item("Marvel/Master Reading Order/CMRO/Main/[Marvel] CMRO Main Reading Order-Part 29.cbl").let {
                it.first to
                    it.second.removeSuffix(" · Main")
            },
        )
    }

    @Test
    fun `lists without a known maker are grouped by what they are`() {
        fun group(path: String) = CatalogueItem.of(path).group
        assertEquals(CatalogueItem.GROUP_RUNS, group("Marvel/Creator Runs/[Marvel] [1983-1987] Thor by Walt Simonson.cbl"))
        assertEquals(CatalogueItem.GROUP_HISTORIES, group("DC/Characters/unsorted/Batman/Batman 005 - Bronze Age.cbl"))
        assertEquals(CatalogueItem.GROUP_HISTORIES, group("Marvel/Teams/unsorted/Avengers/Avengers 005 - Secret Wars.cbl"))
        assertEquals(CatalogueItem.GROUP_OTHER, group("DC/Events/unsorted/Zero Hour.cbl"))
        assertEquals("Reddit", group("DC/Characters/Green Lantern/Reddit/Part 1.cbl"))
    }

    @Test
    fun `the size of a file tells about how many issues it has`() {
        fun issues(size: Int) = CatalogueItem.of("Marvel/Events/a.cbl", size).issues
        assertEquals(60, issues(7904))
        assertEquals(17, issues(2550))
        assertEquals(1000, issues(131417))
        assertEquals(1, issues(100))
    }

    @Test
    fun `lists tell who made them`() {
        fun source(path: String) = CatalogueItem.of(path).source
        assertEquals("Comic Book Herald", source("Marvel/Teams/X-Men/CBH X-Men Reading Order/Part 1.cbl"))
        assertEquals("Comic Book Reading Orders", source("DC/Master Reading Order/CBRO - With Events/Part 1.cbl"))
        assertEquals("Complete Marvel Reading Order", source("Marvel/Master Reading Order/CMRO/Core/Part 1.cbl"))
        assertEquals("League of Comic Geeks", source("Marvel/Events/LoCG/[2020-2021] X of Swords (Marvel Comics)(LoCG).cbl"))
        assertEquals("Marvel Guides", source("Marvel/Master Reading Order/Marvel Guides/2021-2024 Timeless/Part 01/Avengers.cbl"))
        assertEquals("Reddit", source("Marvel/Characters/Spider-Man/Spider-Man Complete 616  Chronology (reddit)/01.cbl"))
        assertEquals(null, source("DC/Characters/unsorted/Nightwing/Nightwing 001 (Post Crisis).cbl"))
        // A name in the file goes before that of the folder
        assertEquals("Official", source("Marvel/Events/CBRO/Absolute Carnage (Official).cbl"))
    }

    @Test
    fun `search needs every word`() {
        val item = CatalogueItem.of("Marvel/Events/CBH/[Marvel] [2015-2016] Secret Wars (Simplified) (CBH).cbl")
        assertEquals("Secret Wars (Simplified)", item.title)
        val other = CatalogueItem.of("Marvel/Events/Secret Wars/Battleworld.cbl")

        fun search(query: String) = CatalogueItem.search(listOf(other, item), query)
        // Its name counts more than its folder
        assertEquals(listOf(item, other), search("wars secret"))
        assertEquals(listOf(item), search("SECRET WARS 2015"))
        assertEquals(listOf(item), search("comic book herald"))
        assertEquals(listOf(other, item), search(" "))
        assertEquals(emptyList<CatalogueItem>(), search("secret wars dc"))
    }

    private fun series(
        name: String,
        volume: Int?,
        firstYear: Int?,
        vararg numbers: Int,
    ) = OrderSeries("key", name, volume, numbers.map { it.toString() }.toSet(), firstYear)

    private fun option(
        title: String,
        numbers: IntRange = 1..5,
    ) = SeriesOption(title, title, numbers.map { it.toString() }.toSet())

    private fun match(
        series: OrderSeries,
        vararg options: SeriesOption,
    ) = OrderMatching.decide(series, OrderMatching.plausible(series, options.toList()))

    private fun found(decision: SeriesDecision?) = (decision as? SeriesDecision.Found)?.option?.title

    @Test
    fun `the year tells series with one name apart`() {
        val siege = series("Siege", 2015, 2015, 1, 2, 3, 4)
        assertEquals("Siege (2015)", found(match(siege, option("Siege (2010)"), option("Siege: Loki (2010-)"), option("Siege (2015)"))))
        val gauntlet = series("The Infinity Gauntlet", 2015, 2015, 1, 5)
        assertEquals(
            "Infinity Gauntlet (2015)",
            found(match(gauntlet, option("Infinity Gauntlet (1991-1992)"), option("Infinity Gauntlet (2015)"))),
        )
        assertNull(match(series("Deadpool", 2023, 2023, 1), option("Deadpool (2019-)")))
    }

    @Test
    fun `a year off is fine when the issues fit`() {
        val avengers = series("Avengers", 2012, 2014, 35, 44)
        val others =
            arrayOf(
                option("Avengers (2018-2023)", 1..66),
                option("Avengers (1998)", 1..84),
                option(
                    "The Avengers (1963-2012)",
                    1..402,
                ),
            )
        assertEquals("Avengers (2013)", found(match(avengers, option("Avengers (2013)", 1..44), *others)))
    }

    @Test
    fun `issues decide between neighbouring years`() {
        val wanted = series("A-Force", 2016, 2016, 6, 10)
        assertEquals("A-Force (2016)", found(match(wanted, option("A-Force (2015)", 1..5), option("A-Force (2016)", 1..10))))
        // The one with the right year lacks an issue and the other has them all: that needs a person
        assertTrue(match(wanted, option("A-Force (2015)", 1..10), option("A-Force (2016)", 1..9)) is SeriesDecision.Unsure)
    }

    @Test
    fun `it never guesses`() {
        val wanted = series("Marvel Zombies", 2015, 2015, 1, 2)
        assertTrue(match(wanted, option("Marvel Zombies")) is SeriesDecision.Unsure)
        assertTrue(match(wanted, option("Marvel Zombies (2014)"), option("Marvel Zombies (2016)")) is SeriesDecision.Unsure)
        assertTrue(match(wanted, option("Marvel Zombies (2015)", 7..9)) is SeriesDecision.Unsure)
        assertNull(match(wanted, option("Marvel Zombies 2 (2015)")))
    }

    @Test
    fun `some missing issues don't matter when only one fits`() {
        assertEquals("Thors (2015-2016)", found(match(series("Thors", 2015, 2015, 1, 2, 3, 4), option("Thors (2015-2016)", 1..3))))
    }

    @Test
    fun `a series that ended before is not it`() {
        assertNull(match(series("New Avengers", null, 2014, 24), option("New Avengers (2010-2012)", 1..34)))
    }

    @Test
    fun `an hour has a limited number of requests`() {
        val now = 10 * RequestPace.HOUR_MS
        val max = RequestPace.MAX_PER_HOUR
        assertEquals(now, RequestPace.freeAt(emptyList(), now))
        assertEquals(now, RequestPace.freeAt(List(max - 1) { now - 1000 }, now))
        assertEquals(now, RequestPace.freeAt(List(max) { now - RequestPace.HOUR_MS }, now))
        val times = List(max) { now - 600_000 + it }
        assertEquals(times.first() + RequestPace.HOUR_MS, RequestPace.freeAt(times, now))
        // More when the user wants a whole list, and then the background waits until it is below its own limit
        val whole = RequestPace.Rate.WHOLE.maxPerHour
        assertEquals(now, RequestPace.freeAt(times, now, whole))
        val many = List(whole) { now - 600_000 + it }
        assertEquals(many.first() + RequestPace.HOUR_MS, RequestPace.freeAt(many, now, whole))
        assertEquals(many[whole - max] + RequestPace.HOUR_MS, RequestPace.freeAt(many, now))
    }

    @Test
    fun `only what is read soon is looked up in a huge list`() {
        val entries = List(2000) { OrderEntry("Series ${it / 5}", "${it % 5 + 1}", 2000, 2000) }
        val order = ReadingOrder("id", "Huge", "", entries)

        fun details(read: Int) =
            OrderDetails(
                order,
                entries.mapIndexed { position, entry ->
                    OrderIssue(position, entry, IssueState.WAITING, isRead = position < read, record = IssueRecord())
                },
                emptyMap(),
            )
        assertEquals((0..9).map { "Series $it" }, details(read = 0).toLookUp().map { it.name })
        assertEquals("Series 200", details(read = 1000).toLookUp().first().name)
        assertEquals(10, details(read = 1000).toLookUp().size)
        assertFalse(details(read = 2000).isWaiting)
        // Unless the user asks for the rest, and then what is read soon still comes first
        assertEquals(390, details(read = 0).rest.size)
        assertEquals((0..399).map { "Series $it" }, details(read = 0).toLookUp(isWhole = true).map { it.name })
        assertEquals("Series 200", details(read = 1000).toLookUp(isWhole = true).first().name)
    }

    @Test
    fun `a comic the app has is only taken when it fits exactly`() {
        val wanted = series("Absolute Batman", 2024, 2024, 1, 2)

        fun certain(vararg options: SeriesOption) = OrderMatching.certain(wanted, options.toList())?.title
        assertEquals("Absolute Batman (2024-)", certain(option("Absolute Batman (2024-)"), option("Batman (2024-)")))
        assertNull(certain(option("Absolute Batman (2025-)")))
        assertNull(certain(option("Absolute Batman (2024-)", 1..1)))
        assertNull(certain(option("Absolute Batman")))
    }
}
