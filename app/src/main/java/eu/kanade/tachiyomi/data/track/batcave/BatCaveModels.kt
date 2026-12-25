package eu.kanade.tachiyomi.data.track.batcave

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What a BatCave account has read of one comic */
class BatCaveProgress(
    val comicId: String,
    /** Number in BatCave's list by chapter id */
    val chapters: Map<String, Float>,
    val readIds: Set<String>,
    /** Number of pages by chapter id */
    val pageCounts: Map<String, Int> = emptyMap(),
    /** Bookmarked page by chapter id, counted from 1 */
    val bookmarks: Map<String, Int> = emptyMap(),
) {
    /** The last chapter before the first unread one, or 0 */
    val lastContinuousRead: Float
        get() =
            chapters.entries
                .sortedBy { it.value }
                .takeWhile { it.key in readIds }
                .lastOrNull()
                ?.value ?: 0f

    val isAllRead: Boolean
        get() = chapters.isNotEmpty() && readIds.containsAll(chapters.keys)

    /** Ids of the chapters at [urls] that BatCave has in this comic but not as read, in reading order */
    fun unsent(urls: List<String>): List<String> =
        urls
            .mapNotNull(BatCaveParser::chapterId)
            .filter { it in chapters && it !in readIds }
            .distinct()
            .sortedBy { chapters[it] }

    fun withRead(chapterId: String) = BatCaveProgress(comicId, chapters, readIds + chapterId, pageCounts, bookmarks)

    fun withBookmark(
        chapterId: String,
        page: Int,
    ) = BatCaveProgress(comicId, chapters, readIds, pageCounts, bookmarks + (chapterId to page))
}

/**
 * The page to continue at when the app is at [local] and BatCave at [remote], both counted from 1
 * and 0 when not started. [synced] is the page both had the last time: the side that moved since
 * then wins, and the furthest page when that can't be told.
 */
fun mergePage(
    local: Int,
    remote: Int,
    synced: Int?,
): Int =
    when {
        remote <= 0 -> local
        local <= 0 -> remote
        local == synced -> remote
        remote == synced -> local
        else -> maxOf(local, remote)
    }

@Serializable
private class BatCavePageDto(
    @SerialName("news_id") val comicId: Int,
    val chapters: List<BatCaveChapterDto> = emptyList(),
    /** Chapter id to whether it was read; an empty list when nothing was */
    val readed: JsonElement = JsonNull,
)

@Serializable
private class BatCaveChapterDto(
    val id: Int,
    @SerialName("posi") val number: Float,
    val pages: JsonElement = JsonNull,
    /** Only there for an account that has one */
    val bookmark: JsonElement = JsonNull,
)

@Serializable
class BatCaveReplyDto(
    val success: Boolean = false,
    val error: String? = null,
)

object BatCaveParser {
    /** The group BatCave puts visitors in who are not signed in */
    private const val GUEST_GROUP = "5"

    private val json = Json { ignoreUnknownKeys = true }
    private val groupRegex = Regex("""var\s+dle_group\s*=\s*'?(\d+)""")
    private val nameRegex = Regex("""var\s+dle_name\s*=\s*'([^']*)'""")
    private val chapterRegex = Regex("""/reader/(\d+)/(\d+)""")

    /** The account name in a page, or null when it was served to a visitor. */
    fun account(html: String): String? {
        val group = groupRegex.find(html)?.groupValues?.get(1)
        if (group == null || group == GUEST_GROUP) return null
        return nameRegex
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.takeIf { it.isNotEmpty() } ?: "BatCave"
    }

    fun progress(script: String): BatCaveProgress {
        val data = script.substringAfter("window.__DATA__ = ").substringBeforeLast(";").trim()
        val page = json.decodeFromString<BatCavePageDto>(data)
        return BatCaveProgress(
            comicId = page.comicId.toString(),
            chapters = page.chapters.associate { it.id.toString() to it.number },
            readIds = (page.readed as? JsonObject).orEmpty().filterValues(::isTrue).keys,
            pageCounts = page.chapters.associate { it.id.toString() to toCount(it.pages) },
            bookmarks = page.chapters.associate { it.id.toString() to toCount(it.bookmark) }.filterValues { it > 0 },
        )
    }

    /** Whether the site answered with its visitor check, by its address or its contents */
    fun isCheck(
        page: String?,
        text: String,
    ): Boolean = page == "_c" || ("pow_nonce" in text && "pow_hash" in text)

    fun chapterId(url: String): String? = ids(url)?.second

    /** Comic and chapter id in a chapter's [url] */
    fun ids(url: String): Pair<String, String>? = chapterRegex.find(url)?.destructured?.let { (comic, chapter) -> comic to chapter }

    private fun toCount(value: JsonElement): Int = (value as? JsonPrimitive)?.content?.toIntOrNull() ?: 0

    private fun isTrue(value: JsonElement): Boolean = value !is JsonNull && (value as? JsonPrimitive)?.content !in setOf("", "0", "false")
}
