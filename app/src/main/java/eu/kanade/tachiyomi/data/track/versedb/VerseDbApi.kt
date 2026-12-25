package eu.kanade.tachiyomi.data.track.versedb

import eu.kanade.tachiyomi.data.comics.CatalogueSeries
import eu.kanade.tachiyomi.data.comics.ComicTitles
import eu.kanade.tachiyomi.data.comics.matchSeries
import eu.kanade.tachiyomi.data.comics.requestText
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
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
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.LocalDate
import java.util.UUID

/** VerseDB's public API: https://versedb.com/api/docs */
class VerseDbApi(
    private val client: OkHttpClient,
    private val getToken: () -> String,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Name of the account [token] belongs to */
    suspend fun getAccount(token: String): String {
        val user = json.decodeFromString<UserReply>(client.requestText(NAME, GET("$API/user", headers(token), NO_CACHE)))
        return (user.data ?: user.asUser()).let { it.username ?: it.name } ?: NAME
    }

    suspend fun findSeries(title: String): CatalogueSeries? {
        val name = ComicTitles.query(title)
        if (name.isEmpty() || ComicTitles.year(title) == null) return null
        val found =
            getAll<SeriesDto>("series", "q" to name, "limit" to "50")
                .filter { (it.language ?: "en") == "en" }
                .map { CatalogueSeries(it.id, it.name.orEmpty(), it.startYear, it.publisher.orEmpty(), it.slug.orEmpty()) }
        return matchSeries(title, found) { series -> getIssues(series.id).find { it.key == "1" }?.releaseDate }
    }

    suspend fun getIssues(seriesId: Long): List<VerseDbIssue> = getAll("issues", "series_id" to seriesId.toString(), "limit" to "100")

    /** Dates it [day], or leaves it undated. Does nothing to an issue that was already read. */
    suspend fun markRead(
        issueId: Long,
        day: LocalDate?,
    ) {
        val body = buildJsonObject { day?.let { put("read_at", it.toString()) } }
        client.requestText(NAME, POST("$API/issues/$issueId/read-status", headers(getToken()), body.toString().toRequestBody(JSON)))
    }

    suspend fun isInCollection(issueId: Long): Boolean {
        val text = client.requestText(NAME, GET("$API/issues/$issueId/collection/check", headers(getToken()), NO_CACHE))
        return json.decodeFromString<CollectionReply>(text).let { it.print || it.digital }
    }

    suspend fun addToCollection(issueId: Long) {
        // The same key each time, so that repeating it doesn't add a second copy
        val key = UUID.nameUUIDFromBytes("j2k-batcave-$issueId".toByteArray()).toString()
        val headers = headers(getToken()).newBuilder().add("Idempotency-Key", key).build()
        client.requestText(NAME, POST("$API/issues/$issueId/collection", headers, """{"format":"digital"}""".toRequestBody(JSON)))
    }

    private suspend inline fun <reified T> getAll(
        path: String,
        vararg query: Pair<String, String>,
    ): List<T> {
        val items = mutableListOf<T>()
        var page = 1
        do {
            val url =
                "$API/$path"
                    .toHttpUrl()
                    .newBuilder()
                    .apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }
                    .addQueryParameter("page", page.toString())
                    .build()
            val reply = json.decodeFromString<PageReply<T>>(client.requestText(NAME, GET(url, headers(getToken()), NO_CACHE)))
            items += reply.data
            val last = reply.meta?.lastPage ?: 1
        } while (page++ < minOf(last, MAX_PAGES))
        return items
    }

    private fun headers(token: String) =
        Headers.headersOf(
            "Accept",
            "application/json",
            "Authorization",
            "Bearer $token",
            "User-Agent",
            "Grayghost",
        )

    companion object {
        const val NAME = "VerseDB"
        const val TOKEN_URL = "https://versedb.com/my/apps/custom/create"
        private const val API = "https://versedb.com/api/v1"
        private const val MAX_PAGES = 10
        private val NO_CACHE = CacheControl.FORCE_NETWORK
        private val JSON = "application/json".toMediaType()
    }
}

@Serializable
private class PageReply<T>(
    val data: List<T>,
    val meta: Meta? = null,
) {
    @Serializable
    class Meta(
        @SerialName("last_page") val lastPage: Int? = null,
    )
}

/** The account, on its own or within "data" */
@Serializable
private class UserReply(
    val data: User? = null,
    val username: String? = null,
    val name: String? = null,
) {
    fun asUser() = User(username, name)

    @Serializable
    class User(
        val username: String? = null,
        val name: String? = null,
    )
}

@Serializable
private class CollectionReply(
    @SerialName("in_collection") val print: Boolean = false,
    @SerialName("in_digital_collection") val digital: Boolean = false,
)

@Serializable
private class SeriesDto(
    val id: Long,
    val name: String? = null,
    val slug: String? = null,
    @SerialName("start_year") val startYear: Int? = null,
    val language: String? = null,
    @SerialName("publisher_name") val publisher: String? = null,
)

@Serializable
class VerseDbIssue(
    val id: Long,
    @SerialName("issue_number") val number: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("is_reprint") val isReprint: Boolean = false,
) {
    val key: String get() = ComicTitles.number(number.orEmpty().removePrefix("#"))
}

/** The only issue with this [number], or null. An original goes before its reprints. */
fun List<VerseDbIssue>.findNumber(number: String): VerseDbIssue? {
    val found = filter { it.key == number }
    return found.singleOrNull() ?: found.filterNot { it.isReprint }.singleOrNull()
}
