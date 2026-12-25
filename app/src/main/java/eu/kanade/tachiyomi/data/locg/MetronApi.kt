package eu.kanade.tachiyomi.data.locg

import eu.kanade.tachiyomi.data.comics.CatalogueSeries
import eu.kanade.tachiyomi.data.comics.ComicTitles
import eu.kanade.tachiyomi.data.comics.TextCache
import eu.kanade.tachiyomi.data.comics.matchSeries
import eu.kanade.tachiyomi.data.comics.requestText
import eu.kanade.tachiyomi.data.track.IssueRead
import eu.kanade.tachiyomi.data.track.SeriesIssues
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.CacheControl
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant

/** Looks up comics and their release dates on Metron, and keeps what was read there: https://metron.cloud */
class MetronApi(
    private val client: OkHttpClient,
    private val token: String,
    private val cache: TextCache,
) : ReleaseDates {
    private val json = Json { ignoreUnknownKeys = true }
    private val issues = HashMap<Pair<Long, Long>, List<MetronIssue>>()

    override suspend fun findSeries(title: String): CatalogueSeries? {
        if (ComicTitles.year(title) == null) return null
        val found =
            search(title)
                .filterNot { it.isBook }
                .map { CatalogueSeries(it.id, it.series, it.yearBegan, it.publisher?.name.orEmpty()) }
        return matchSeries(title, found, isUndatedFine = true) { releaseDate(it, "1") }
    }

    override suspend fun findEdition(
        title: String,
        volume: String?,
    ): Edition? {
        val year = ComicTitles.year(title)
        val name = ComicTitles.series(title).name
        val books =
            search(title).filter { series ->
                val bookName = ComicTitles.name(series.series).replace(bookRegex, "")
                series.isBook && ComicTitles.normalise(bookName) == name && (year == null || series.yearBegan == year)
            }
        // Most of what BatCave has is the paperback
        val book = books.filterNot { it.isHardcover }.ifEmpty { books }.singleOrNull() ?: return null
        val date =
            if (volume == null) {
                getIssues(book.id, TextCache.MONTH_MS).singleOrNull()?.storeDate
            } else {
                getDate(book.id, volume, TextCache.MONTH_MS) ?: getDate(book.id, volume, TextCache.DAY_MS)
            }
        return date?.let { Edition(book.publisher?.name.orEmpty(), it, book.isHardcover) }
    }

    private suspend fun search(title: String): List<SeriesDto> {
        val name = ComicTitles.query(title)
        return if (name.isEmpty()) emptyList() else getAll("series", "q" to name, TextCache.MONTH_MS)
    }

    override suspend fun releaseDate(
        series: CatalogueSeries,
        number: String,
    ): String? =
        getDate(series.id, number, TextCache.MONTH_MS)
            // It may have come out since
            ?: getDate(series.id, number, TextCache.DAY_MS)

    private suspend fun getDate(
        seriesId: Long,
        number: String,
        maxAgeMs: Long,
    ): String? =
        getIssues(seriesId, maxAgeMs)
            .filter { ComicTitles.number(it.number) == number }
            .singleOrNull()
            ?.storeDate

    private suspend fun getIssues(
        seriesId: Long,
        maxAgeMs: Long,
    ): List<MetronIssue> = issues.getOrPut(seriesId to maxAgeMs) { getAll("issue", "series_id" to seriesId.toString(), maxAgeMs) }

    /** The issues of a series, as they were at most a day ago */
    suspend fun getSeriesIssues(seriesId: Long): SeriesIssues {
        // A read can't be taken back, so don't rely on Metron having understood the question
        val issues = getIssues(seriesId, TextCache.DAY_MS).filter { it.series.id == seriesId }
        val byNumber = issues.groupBy { ComicTitles.number(it.number) }
        return SeriesIssues(
            issues.size,
            byNumber.mapNotNull { (number, found) -> found.singleOrNull()?.let { number to it.id } }.toMap(),
        )
    }

    /** Throws when Metron doesn't accept the token */
    suspend fun checkToken() {
        send(GET(url("collection/stats"), headers, CacheControl.FORCE_NETWORK))
    }

    /**
     * Marks [reads] of a series as read, except the ones that already are: Metron would count those as
     * read once more. One without a time gets the current one, as Metron doesn't take it without.
     */
    suspend fun sendReads(
        seriesId: Long,
        reads: List<IssueRead>,
        onSent: (IssueRead) -> Unit,
    ) {
        val done = getReadIssues(seriesId)
        reads.forEach { read ->
            if (read.issueId !in done) {
                val body =
                    buildJsonObject {
                        put("issue_id", read.issueId)
                        put("date_read", Instant.ofEpochMilli(read.time ?: System.currentTimeMillis()).toString())
                    }
                send(POST(url("collection/scrobble").toString(), headers, body.toString().toRequestBody(jsonType)))
            }
            onSent(read)
        }
    }

    private suspend fun getReadIssues(seriesId: Long): Set<Long> =
        getPages<ReadItem> { page ->
            val url = url("collection", "issue__series" to seriesId.toString(), "is_read" to "true", "page" to page)
            send(GET(url, headers, CacheControl.FORCE_NETWORK))
        }.filter { it.isRead }.mapTo(HashSet()) { it.issue.id }

    private suspend inline fun <reified T> getAll(
        path: String,
        query: Pair<String, String>,
        maxAgeMs: Long,
    ): List<T> =
        getPages { page ->
            val url = url(path, query, "page" to page)
            cache.get(url.toString(), maxAgeMs) { send(GET(url, headers, CacheControl.FORCE_NETWORK)) }
        }

    private inline fun <reified T> getPages(load: (page: String) -> String): List<T> {
        val items = mutableListOf<T>()
        var page = 1
        do {
            val reply = json.decodeFromString<MetronPage<T>>(load(page.toString()))
            items += reply.results
        } while (reply.next != null && page++ < MAX_PAGES)
        return items
    }

    private fun url(
        path: String,
        vararg query: Pair<String, String>,
    ) = "https://metron.cloud/api/$path/"
        .toHttpUrl()
        .newBuilder()
        .apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }
        .build()

    private val headers =
        Headers.headersOf(
            "Accept",
            "application/json",
            "Authorization",
            "Bearer $token",
            "User-Agent",
            "Grayghost",
        )

    private suspend fun send(request: Request): String {
        waitForTurn()
        return client.requestText("Metron", request)
    }

    companion object {
        const val TOKEN_URL = "https://metron.cloud"
        private const val MAX_PAGES = 20
        private const val MAX_REQUESTS = 18
        private const val WINDOW_MS = 61_000L
        private val jsonType = "application/json".toMediaType()
        private val turn = Mutex()
        private val sentAt = ArrayDeque<Long>()

        /** Metron allows 20 requests a minute, for date lookups and tracking together */
        private suspend fun waitForTurn() =
            turn.withLock {
                val now = System.currentTimeMillis()
                while (sentAt.isNotEmpty() && now - sentAt.first() >= WINDOW_MS) sentAt.removeFirst()
                if (sentAt.size >= MAX_REQUESTS) delay(sentAt.removeFirst() + WINDOW_MS - now)
                sentAt.addLast(System.currentTimeMillis())
            }

        /** "Reign of X TPB" */
        private val bookRegex = Regex("""\s(TPB?|HC)$""")
    }
}

private val bookTypes = listOf("paperback", "omnibus", "graphic")

@Serializable
private class MetronPage<T>(
    val next: String? = null,
    val results: List<T>,
)

@Serializable
private class SeriesDto(
    val id: Long,
    /** With its year: "Absolute Batman (2024)" */
    val series: String,
    @SerialName("year_began") val yearBegan: Int,
    val publisher: Publisher? = null,
    @SerialName("series_type") val type: Type? = null,
) {
    val isHardcover get() = type?.name.orEmpty().contains("hardcover", ignoreCase = true)
    val isBook get() = isHardcover || bookTypes.any { type?.name.orEmpty().contains(it, ignoreCase = true) }

    @Serializable
    class Type(
        val name: String,
    )

    @Serializable
    class Publisher(
        val name: String,
    )
}

@Serializable
private class MetronIssue(
    val id: Long,
    val series: Series,
    val number: String,
    @SerialName("store_date") val storeDate: String? = null,
) {
    @Serializable
    class Series(
        val id: Long,
    )
}

@Serializable
private class ReadItem(
    val issue: Issue,
    @SerialName("is_read") val isRead: Boolean,
) {
    @Serializable
    class Issue(
        val id: Long,
    )
}
