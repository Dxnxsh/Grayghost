package eu.kanade.tachiyomi.data.readingorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrderAboutTest {
    private val older =
        page("Secret Wars", "1984–1985 Marvel Comics limited series", "Marvel Super Heroes Secret Wars is a 12-issue comic from 1984.")
    private val event =
        page("Secret Wars (2015 comic book)", "Storyline by Marvel Comics", "Secret Wars is a 2015 to 2016 comic book storyline.")
    private val film = page("Avengers: Secret Wars", "Upcoming Marvel Studios film", "A 2015 film based on Marvel Comics.")

    @Test
    fun `takes the event of the same time`() {
        val pages = listOf(film, older, event)
        assertEquals(event.extract, find("Secret Wars (Simplified)", 2014..2016, pages))
        assertEquals(older.extract, find("Secret Wars", 1984..1985, pages))
        assertNull(find("Secret Wars", 1995..1996, pages))
    }

    @Test
    fun `takes a name that is only longer in the list`() {
        val page = page("House of Brainiac", "2024 Superman crossover story arc", "A story arc published by DC Comics in April 2024.")
        assertEquals(page.extract, find("Superman House of Brainiac", 2024..2024, listOf(page)))
        assertEquals(page.extract, find("31 - House of Brainiac", 2024..2024, listOf(page)))
        assertNull(find("House of Brainiac Aftermath", 2024..2024, listOf(page)))
        // One word is too little to go by
        assertNull(find("Marvel Zombies", 2015..2015, listOf(page("Zombies", "", "A 2015 comic."))))
    }

    @Test
    fun `leaves out films and other things`() {
        assertNull(find("Civil War", 2006..2007, listOf(page("Civil War", "2006 American film", "Based on the Marvel Comics series."))))
        assertNull(find("Civil War", 2006..2007, listOf(page("Civil War", "", "A war within a country, such as in 2006."))))
    }

    private fun find(
        name: String,
        years: IntRange,
        pages: List<WikiPage>,
    ): String? {
        val entries = listOf(years.first, years.last).map { OrderEntry("Series", "1", null, it) }
        return AboutMatching.choose(ReadingOrder("id", name, "", entries), pages)?.text
    }

    private fun page(
        title: String,
        description: String,
        extract: String,
    ) = WikiPage(title, description = description, extract = extract)
}
