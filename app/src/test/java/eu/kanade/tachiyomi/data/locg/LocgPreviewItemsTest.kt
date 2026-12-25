package eu.kanade.tachiyomi.data.locg

import eu.kanade.tachiyomi.ui.setting.locg.LocgPreviewItem
import eu.kanade.tachiyomi.ui.setting.locg.LocgSection
import eu.kanade.tachiyomi.ui.setting.locg.previewItems
import org.junit.Assert.assertEquals
import org.junit.Test

class LocgPreviewItemsTest {
    private val row = LocgRow("", "New", "New #1", "2025-05-07")
    private val entries =
        listOf(
            LocgEntry("1", "New (2025-)", "New #1", 0, row),
            LocgEntry("2", "New (2025-)", "New 2025 Annual #1", 0, row),
            LocgEntry("3", "New (2025-)", "New #3", 0),
        )

    @Test
    fun `issues are grouped by section and comic, and shown when expanded`() {
        val closed = previewItems(entries, unticked = setOf("2"), expanded = emptySet()) { _, _ -> "" }
        assertEquals(listOf("READY", "READY|comic|New (2025-)", "WAITING", "WAITING|comic|New (2025-)"), closed.map { it.id })
        val comic = closed[1] as LocgPreviewItem.Comic
        assertEquals("#1, 2025 Annual #1", comic.labels)
        assertEquals(1, comic.ticked)
        val expanded = setOf(LocgPreviewItem.comicId(LocgSection.READY, "New (2025-)"))
        val open = previewItems(entries, unticked = setOf("2"), expanded = expanded) { _, _ -> "" }
        assertEquals(listOf(true, false), open.filterIsInstance<LocgPreviewItem.Issue>().map { it.isTicked })
    }
}
