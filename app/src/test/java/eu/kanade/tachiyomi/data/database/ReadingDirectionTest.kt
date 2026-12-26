package eu.kanade.tachiyomi.data.database

import eu.kanade.tachiyomi.data.database.models.MangaImpl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingDirectionTest {
    private fun isRightToLeft(
        genre: String?,
        source: String,
        lang: String? = "en",
    ) = MangaImpl().apply { this.genre = genre }.isRightToLeft(source, lang)

    @Test
    fun `comics are read from left to right`() {
        assertFalse(isRightToLeft("Superhero, Action", "BatCave"))
        assertFalse(isRightToLeft(null, "ReadComicsOnline"))
        assertFalse(isRightToLeft("Comic", "MangaDex"))
        assertFalse(isRightToLeft(null, "Something"))
    }

    @Test
    fun `manga is still read from right to left`() {
        assertTrue(isRightToLeft("Action, Manga", "Something"))
        assertTrue(isRightToLeft("Japanese, Romance", "Something"))
        assertTrue(isRightToLeft("Action", "MangaDex"))
        assertTrue(isRightToLeft(null, "Something", "ja"))
    }

    @Test
    fun `manhwa and manhua aren't manga`() {
        assertFalse(isRightToLeft("Korean, Long Strip", "MangaDex"))
        assertFalse(isRightToLeft("Manhua", "MangaDex"))
    }

    @Test
    fun `the usual comic sources are known`() {
        listOf("BatCave", "ReadComicsOnline", "ReadComicOnline", "XoxoComics").forEach {
            assertTrue(it, MangaImpl().isComicSource(it))
        }
        assertFalse(MangaImpl().isComicSource("MangaDex"))
    }
}
