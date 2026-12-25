package eu.kanade.tachiyomi.data.readingorder

import eu.kanade.tachiyomi.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class FeaturedOrdersTest {
    private fun names(
        row: Int,
        today: LocalDate,
    ) = FeaturedOrders
        .rowsOn(today)
        .first { it.first == row }
        .second
        .map { it.release?.name }

    @Test
    fun `films go from one row to the next when they come out`() {
        val name = "Invincible season 5"
        val before = LocalDate.of(2027, 2, 16)
        assertTrue(name in names(R.string.order_featured_coming, before))
        assertFalse(name in names(R.string.order_featured_screen, before))
        val after = LocalDate.of(2027, 2, 17)
        assertFalse(name in names(R.string.order_featured_coming, after))
        assertEquals(name, names(R.string.order_featured_screen, after).first())
        assertFalse(name in names(R.string.order_featured_screen, LocalDate.of(2027, 12, 1)))
    }

    @Test
    fun `a list is only in one row`() {
        val paths = FeaturedOrders.rowsOn(LocalDate.of(2026, 12, 25)).flatMap { it.second }.map { it.path }
        assertEquals(paths.distinct(), paths)
    }
}
