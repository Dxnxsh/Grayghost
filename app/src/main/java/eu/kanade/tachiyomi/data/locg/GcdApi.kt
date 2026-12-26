package eu.kanade.tachiyomi.data.locg

import eu.kanade.tachiyomi.data.comics.CatalogueSeries
import eu.kanade.tachiyomi.data.comics.ComicTitles
import eu.kanade.tachiyomi.data.comics.TextCache
import eu.kanade.tachiyomi.data.comics.matchSeries
import eu.kanade.tachiyomi.data.comics.requestText
import eu.kanade.tachiyomi.data.readingorder.IssueHint
import eu.kanade.tachiyomi.network.GET
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/**
 * Looks up release dates on the Grand Comics Database: https://www.comics.org
 *
 * It needs no account, but takes 30 requests an hour without one.
 */
class GcdApi(
    private val client: OkHttpClient,
    private val cache: TextCache,
) : ReleaseDates {
    private val json = Json { ignoreUnknownKeys = true }
    private val issues = HashMap<Pair<Long, Long>, List<GcdIssue>>()

    override suspend fun findSeries(title: String): CatalogueSeries? {
        val found = search(title) { !it.isBook }.map { CatalogueSeries(it.id, it.name, it.yearBegan, it.publisher?.name.orEmpty()) }
        return matchSeries(title, found, isYearNeeded = false, isUndatedFine = true) { releaseDate(it, "1") }
    }

    override suspend fun releaseDate(
        series: CatalogueSeries,
        number: String,
    ): String? =
        getIssues(series.id, TextCache.MONTH_MS).dateOf(number)
            // It may have come out since
            ?: getIssues(series.id, TextCache.DAY_MS).dateOf(number)

    override suspend fun findEdition(
        title: String,
        volume: String?,
    ): Edition? {
        val year = ComicTitles.year(title)
        val books = search(title) { it.isBook && (year == null || it.yearBegan == year) }
        // Most of what BatCave has is the paperback
        val book = books.filterNot { it.isHardcover }.ifEmpty { books }.singleOrNull() ?: return null
        val issues = getIssues(book.id, TextCache.MONTH_MS)
        val date = (if (volume == null) issues.singleOrNull()?.date else issues.dateOf(volume)) ?: return null
        return Edition(book.publisher?.name.orEmpty(), date, book.isHardcover)
    }

    /** Names and years of the series with the name of [title] in theirs, for issues that have a name of their own */
    suspend fun findNames(title: String): List<IssueHint.Name> = searchNames(title).map { IssueHint.Name(it.name, it.yearBegan) }

    /** The stories in issue [number] of the series called [title] that started in [year] */
    suspend fun findStories(
        title: String,
        year: Int?,
        number: String,
    ): List<IssueHint.Story> {
        val name = ComicTitles.series(title).name
        val series =
            searchNames(title)
                .filter { !it.isBook && ComicTitles.normalise(it.name) == name && (year == null || it.yearBegan == year) }
                .singleOrNull() ?: return emptyList()
        val issue = getIssues(series.id, TextCache.MONTH_MS).singleOrNull { it.plainNumber == number && it.id > 0 } ?: return emptyList()
        val url =
            "$API/issues/${issue.id}/"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("format", "json")
                .build()
        val details = json.decodeFromString<GcdIssueDetails>(getText(url, TextCache.MONTH_MS))
        return (details.stories.filter { it.type?.name == "comic story" }.map { it.title } + details.title)
            .filter { it.isNotBlank() }
            .map { IssueHint.Story(it) }
    }

    /** By the longest part of the name, as the name of an issue may stand between the parts */
    private suspend fun searchNames(title: String): List<GcdSeries> {
        val url =
            "$API/series/"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("search", gcdQueries(title).lastOrNull() ?: return emptyList())
                .addQueryParameter("language", "en")
                .build()
        return get(url, TextCache.MONTH_MS)
    }

    private fun List<GcdIssue>.dateOf(number: String) = filter { it.plainNumber == number }.singleOrNull()?.date

    /** The [wanted] ones among the series called like [title] */
    private suspend fun search(
        title: String,
        wanted: (GcdSeries) -> Boolean,
    ): List<GcdSeries> {
        val name = ComicTitles.series(title).name
        gcdQueries(title).forEach { query ->
            val url =
                "$API/series/"
                    .toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("search", query)
                    .addQueryParameter("language", "en")
                    .build()
            val found =
                get<GcdSeries>(url, TextCache.MONTH_MS)
                    .filter { ComicTitles.normalise(it.name) == name && wanted(it) }
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    private suspend fun getIssues(
        seriesId: Long,
        maxAgeMs: Long,
    ): List<GcdIssue> =
        issues.getOrPut(seriesId to maxAgeMs) {
            val url =
                "$API/issues/"
                    .toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("series", seriesId.toString())
                    .addQueryParameter("variant_of", "false")
                    .build()
            get(url, maxAgeMs)
        }

    private suspend inline fun <reified T> get(
        url: HttpUrl,
        maxAgeMs: Long,
    ): List<T> {
        val items = mutableListOf<T>()
        var page = 1
        do {
            val pageUrl =
                url
                    .newBuilder()
                    .addQueryParameter("format", "json")
                    .addQueryParameter("page_size", "200")
                    .addQueryParameter("page", page.toString())
                    .build()
            val reply = json.decodeFromString<GcdPage<T>>(getText(pageUrl, maxAgeMs))
            items += reply.results
            // The best matches of a search come first
        } while (reply.next != null && "search" !in url.queryParameterNames && page++ < MAX_PAGES)
        return items
    }

    private suspend fun getText(
        url: HttpUrl,
        maxAgeMs: Long,
    ): String =
        cache.get(url.toString(), maxAgeMs) {
            delay(PAUSE_MS)
            val headers = Headers.headersOf("Accept", "application/json", "User-Agent", "Grayghost")
            client.requestText(NAME, GET(url, headers, CacheControl.FORCE_NETWORK))
        }

    companion object {
        const val NAME = "Grand Comics Database"
        private const val API = "https://www.comics.org/api/v2"
        private const val MAX_PAGES = 5
        private const val PAUSE_MS = 1000L
    }
}

private val editionWords = Regex("""\b(edition|collection|omnibus)\b""", RegexOption.IGNORE_CASE)

/**
 * What to search GCD for. It finds only names that contain exactly this, and may have other
 * punctuation than BatCave, so the second one is the longest part without any.
 */
internal fun gcdQueries(title: String): List<String> {
    val name =
        ComicTitles
            .name(title)
            .replace('’', '\'')
            .replace(Regex("""\s*/\s*"""), " / ")
            .removePrefix("The ")
    val part =
        name
            .split(Regex("""[:/–—]| - """))
            .map(String::trim)
            .filterNot(editionWords::containsMatchIn)
            .maxByOrNull { it.length }
    return listOfNotNull(name, part?.takeIf { it != name && it.length > 3 }).filter { it.isNotBlank() }
}

@Serializable
private class GcdPage<T>(
    val next: String? = null,
    val results: List<T>,
)

@Serializable
private class GcdSeries(
    val id: Long,
    val name: String,
    @SerialName("year_began") val yearBegan: Int? = null,
    val publisher: Publisher? = null,
    @SerialName("publication_type") val type: String? = null,
    val binding: String? = null,
) {
    val isBook get() = type == "book"
    val isHardcover get() = binding.orEmpty().contains("hardcover", ignoreCase = true)

    @Serializable
    class Publisher(
        val name: String,
    )
}

/** "1 (316)": the second one counts on from earlier series */
private val legacyRegex = Regex("""\s*\(\d+\)$""")

private val dayRegex = Regex("""\d{4}-\d{2}-\d{2}""")

@Serializable
private class GcdIssue(
    val id: Long = 0,
    val number: String = "",
    @SerialName("on_sale_date") private val onSale: String? = null,
) {
    val plainNumber get() = ComicTitles.number(number.replace(legacyRegex, ""))

    /** Only when it is known to the day: GCD writes "2018-11-00" when it isn't */
    val date get() = onSale?.takeIf { dayRegex.matches(it) && !it.endsWith("-00") }
}

@Serializable
private class GcdIssueDetails(
    val title: String = "",
    val stories: List<Story> = emptyList(),
) {
    @Serializable
    class Story(
        val title: String = "",
        val type: Type? = null,
    )

    @Serializable
    class Type(
        val name: String,
    )
}
