package eu.kanade.tachiyomi.data.readingorder

import android.content.Context
import eu.kanade.tachiyomi.data.comics.ComicTitles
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

/** What a reading order is about, and the page it is from */
data class OrderAbout(
    val text: String,
    val url: String,
)

/** Looks up what an event is about on Wikipedia, which needs no account. Answers are kept, also when there is nothing. */
class OrderAboutFinder(
    context: Context,
) {
    private val client by lazy { Injekt.get<NetworkHelper>().tokenClient() }
    private val cache = TextCache(File(context.cacheDir, "reading_order_about"))

    /** Null when no page is certain to be about [order] */
    suspend fun find(order: ReadingOrder): OrderAbout? =
        withIOContext {
            val name = AboutMatching.nameOf(order.name)
            if (name.isEmpty()) return@withIOContext null
            val words = name.split(" ")
            // "Superman House of Brainiac" is called "House of Brainiac" there
            val queries = listOfNotNull(name, words.drop(1).joinToString(" ").takeIf { words.size > 2 })
            queries.firstNotNullOfOrNull { query -> AboutMatching.choose(order, search(order, query)) }
        }

    private suspend fun search(
        order: ReadingOrder,
        name: String,
    ): List<WikiPage> {
        val publisher =
            order.info
                .substringBefore(" · ")
                .takeIf { it in PUBLISHERS }
                .orEmpty()
        val query = "intitle:\"$name\" $publisher comics ${AboutMatching.yearsOf(order)?.last ?: ""}"
        val url =
            API_URL
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("action", "query")
                .addQueryParameter("format", "json")
                .addQueryParameter("formatversion", "2")
                .addQueryParameter("generator", "search")
                .addQueryParameter("gsrsearch", query)
                .addQueryParameter("gsrlimit", "10")
                .addQueryParameter("prop", "extracts|description|info")
                .addQueryParameter("inprop", "url")
                .addQueryParameter("exintro", "1")
                .addQueryParameter("explaintext", "1")
                .addQueryParameter("exlimit", "10")
                .build()
                .toString()
        val text = cache.get(url, TextCache.MONTH_MS) { client.requestText("Wikipedia", GET(url, headers)) }
        return json
            .decodeFromString<Answer>(text)
            .query
            ?.pages
            .orEmpty()
            .sortedBy { it.index }
    }

    @Serializable
    private class Answer(
        val query: Query? = null,
    )

    @Serializable
    private class Query(
        val pages: List<WikiPage> = emptyList(),
    )

    private companion object {
        const val API_URL = "https://en.wikipedia.org/w/api.php"
        val PUBLISHERS = setOf("Marvel", "DC")
        val headers = Headers.headersOf("User-Agent", "Grayghost")
        val json = Json { ignoreUnknownKeys = true }
    }
}

@Serializable
class WikiPage(
    val title: String,
    val index: Int = 0,
    val description: String = "",
    val extract: String = "",
    val fullurl: String = "",
)

/** Chooses the page about an event. There are films, games and older events with the same names, so it never guesses. */
object AboutMatching {
    private val bracketRegex = Regex("""\([^)]*\)|\[[^]]*]""")
    private val numberRegex = Regex("""^\s*\d+\s*-\s+""")
    private val yearRegex = Regex("""\b(?:19|20)\d\d\b""")
    private val otherRegex = Regex("""\b(film|movie|television|TV|game|album|soundtrack)\b""", RegexOption.IGNORE_CASE)

    /** The page starts with what it is about. Years further on can be of anything. */
    private const val START_LENGTH = 700

    fun nameOf(title: String): String = ComicTitles.normalise(title.replace(bracketRegex, " ").replace(numberRegex, "")).trim()

    fun yearsOf(order: ReadingOrder): IntRange? {
        val years = order.entries.mapNotNull { it.year }
        return if (years.isEmpty()) null else years.min()..years.max()
    }

    fun choose(
        order: ReadingOrder,
        pages: List<WikiPage>,
    ): OrderAbout? {
        val name = nameOf(order.name)
        val years = yearsOf(order) ?: return null
        val page =
            pages.firstOrNull { page ->
                val title = nameOf(page.title)
                val start = page.description + " " + page.extract.take(START_LENGTH)
                val isNamed = title == name || (" " in title && name.endsWith(" $title"))
                // Issues are dated up to a year after they came out
                val isOfTime = yearRegex.findAll(start).any { it.value.toInt() in years.first - 1..years.last }
                isNamed && isOfTime && "comic" in start.lowercase() && !otherRegex.containsMatchIn(page.description)
            } ?: return null
        return OrderAbout(page.extract.trim(), page.fullurl)
    }
}
