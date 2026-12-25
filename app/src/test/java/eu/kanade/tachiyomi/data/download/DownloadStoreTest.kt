package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.data.download.DownloadStore.DownloadObject
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class DownloadStoreTest {
    @Test
    fun `a queue saved before reading ahead existed is still read`() {
        val saved = """{"mangaId":1,"chapterId":2,"order":3}"""
        assertEquals(DownloadObject(1, 2, 3, isReadAhead = false), Json.decodeFromString(saved))
    }

    @Test
    fun `reading ahead is remembered`() {
        val download = DownloadObject(1, 2, 3, isReadAhead = true)
        assertEquals(download, Json.decodeFromString(Json.encodeToString(download)))
    }
}
