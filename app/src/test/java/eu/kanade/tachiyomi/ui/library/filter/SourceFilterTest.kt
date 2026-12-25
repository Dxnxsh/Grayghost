package eu.kanade.tachiyomi.ui.library.filter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourceFilterTest {
    private val two = mapOf(1L to 3, 2L to 40)
    private val seven = (1L..7L).associateWith { it.toInt() }

    @Test
    fun `most used sources come first and the rest share a button`() {
        assertEquals(listOf("2", "1"), SourceFilter.choices(two))
        assertEquals(listOf("7", "6", "5", "4", SourceFilter.OTHER), SourceFilter.choices(seven))
        assertEquals(5, SourceFilter.choices(seven - 1L - 2L).size)
        assertEquals(emptyList(), SourceFilter.choices(mapOf(1L to 3)))
    }

    @Test
    fun `shows the chosen source only`() {
        val filter = SourceFilter("1", two)
        assertTrue(filter.matches(1))
        assertFalse(filter.matches(2))
    }

    @Test
    fun `other sources are the ones without a button`() {
        val filter = SourceFilter(SourceFilter.OTHER, seven)
        assertEquals(listOf(1L, 2L, 3L), seven.keys.filter(filter::matches))
    }

    @Test
    fun `is off without a button to turn it off with`() {
        assertTrue(SourceFilter("", two).isOff)
        assertTrue(SourceFilter("9", two).isOff)
        assertTrue(SourceFilter(SourceFilter.OTHER, two).isOff)
        assertTrue(SourceFilter("1", mapOf(1L to 3)).isOff)
        assertTrue(SourceFilter("9", two).matches(2))
    }
}
