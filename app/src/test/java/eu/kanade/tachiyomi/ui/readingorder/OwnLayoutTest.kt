package eu.kanade.tachiyomi.ui.readingorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnLayoutTest {
    @Test
    fun `a narrow screen has them below each other and the cards fill it`() {
        val layout = OwnLayout.of(width = 700, reading = 2, waiting = 5)
        assertFalse(layout.isBeside)
        assertEquals(1, layout.lines)
        assertEquals(680, 2 * (layout.cardWidth + 12))
    }

    @Test
    fun `a wide screen has them beside each other and is filled`() {
        val layout = OwnLayout.of(width = 1000, reading = 2, waiting = 5)
        assertTrue(layout.isBeside)
        assertEquals(400, layout.readingWidth)
        assertEquals(2, layout.lines)
        assertEquals(380, layout.cardWidth + 12)
    }

    @Test
    fun `few lists that wait leave more for what is being read`() {
        val layout = OwnLayout.of(width = 1000, reading = 2, waiting = 1)
        assertEquals(1000 - 152, layout.readingWidth)
        assertEquals(1, layout.lines)
        assertEquals(828, 2 * (layout.cardWidth + 12))
    }

    @Test
    fun `cards that do not fit are scrolled to`() {
        val layout = OwnLayout.of(width = 400, reading = 3, waiting = 0)
        assertEquals(320, layout.cardWidth)
        assertFalse(layout.isBeside)
    }

    @Test
    fun `rows are beside each other when both fill their half`() {
        assertTrue(OwnLayout.isPair(1040, listOf(6, 5)))
        assertFalse(OwnLayout.isPair(1040, listOf(6, 2)))
        assertFalse(OwnLayout.isPair(700, listOf(6, 5)))
    }

    @Test
    fun `nothing being read is fine`() {
        assertFalse(OwnLayout.of(width = 1000, reading = 0, waiting = 3).isBeside)
    }
}
