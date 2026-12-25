package eu.kanade.tachiyomi.data.readingorder

import android.content.Context
import eu.kanade.tachiyomi.data.comics.TextCache
import eu.kanade.tachiyomi.data.comics.requestText
import eu.kanade.tachiyomi.data.comics.tokenClient
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.IOException

/**
 * The reading lists of the CBL-ReadingLists project on GitHub, which needs no account. Only the names
 * are loaded at first, and a list when it is chosen. None of them are part of the app.
 */
class OrderCatalogue(
    context: Context,
) {
    private val client by lazy { Injekt.get<NetworkHelper>().tokenClient() }
    private val cache = TextCache(File(context.cacheDir, "reading_order_index"))
    private val json = Json { ignoreUnknownKeys = true }

    /** @param isFresh asks again, even when the names were loaded today */
    suspend fun getItems(isFresh: Boolean = false): List<CatalogueItem> =
        withIOContext {
            val text =
                try {
                    loadIndex(if (isFresh) 0 else TextCache.DAY_MS)
                } catch (e: IOException) {
                    // An old index is better than none
                    runCatching { loadIndex(Long.MAX_VALUE) }.getOrNull() ?: throw e
                }
            json
                .decodeFromString<Tree>(text)
                .tree
                .filter { it.type == "blob" && it.path.endsWith(".cbl") && "/" in it.path }
                .map { CatalogueItem.of(it.path, it.size) }
                .sortedBy { it.sortName }
        }

    private suspend fun loadIndex(maxAgeMs: Long): String =
        cache.get("tree", maxAgeMs) {
            // HEAD is the newest version, whatever the project calls its branch
            client.requestText(NAME, GET("$API_URL/git/trees/HEAD?recursive=1", headers))
        }

    suspend fun load(item: CatalogueItem): ReadingOrder =
        withIOContext {
            val url =
                RAW_URL
                    .toHttpUrl()
                    .newBuilder()
                    .apply { item.path.split("/").forEach { addPathSegment(it) } }
                    .build()
            val text = client.requestText(NAME, GET(url.toString(), headers))
            CblFile.parse(text, idOf(item), item.title, item.info)
        }

    @Serializable
    private class Tree(
        val tree: List<Node>,
    )

    @Serializable
    private class Node(
        val path: String,
        val type: String,
        val size: Int? = null,
    )

    companion object {
        private const val NAME = "GitHub"
        private const val API_URL = "https://api.github.com/repos/DieselTech/CBL-ReadingLists"
        private const val RAW_URL = "https://raw.githubusercontent.com/DieselTech/CBL-ReadingLists/HEAD"
        const val WEB_URL = "https://github.com/DieselTech/CBL-ReadingLists"
        private val headers = Headers.headersOf("User-Agent", "Grayghost")

        fun idOf(item: CatalogueItem): String = OrderStore.idOf("DieselTech/${item.path}")
    }
}
