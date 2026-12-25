package eu.kanade.tachiyomi.data.track.batcave

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import uy.kohesive.injekt.injectLazy
import java.io.IOException

/**
 * BatCave has no public API: these are the requests its own pages make. The account is the one
 * signed in to in the app's WebView, whose cookies [client] shares.
 */
class BatCaveApi(
    private val client: OkHttpClient,
) {
    private val json: Json by injectLazy()

    /** Name of the signed in account, or null */
    suspend fun getAccount(): String? = BatCaveParser.account(load(get("/")))

    /** Title and progress of the comic at [url], a path on the site */
    suspend fun getComic(url: String): Pair<String, BatCaveProgress> {
        val html = load(get(url))
        if (BatCaveParser.account(html) == null) throw IOException(SIGNED_OUT)
        val document = Jsoup.parse(html)
        val script =
            document.selectFirst("script:containsData(window.__DATA__)")?.data()
                ?: throw IOException("BatCave's page has no chapter list")
        return document.selectFirst("h1")?.text().orEmpty() to BatCaveParser.progress(script)
    }

    suspend fun markRead(
        comicId: String,
        chapterId: String,
    ) {
        val body =
            FormBody
                .Builder()
                .add("news_id", comicId)
                .add("id", chapterId)
                .build()
        post(MARK_READ, body, "mark chapter $chapterId as read")
    }

    /** Saves [page], counted from 1, as the place to continue the chapter at */
    suspend fun setBookmark(
        comicId: String,
        chapterId: String,
        page: Int,
    ) {
        val body = """{"news_id":$comicId,"id":$chapterId,"page":$page}"""
        post(SET_BOOKMARK, body.toRequestBody("application/json".toMediaType()), "save page $page of chapter $chapterId")
    }

    private suspend fun post(
        action: String,
        body: RequestBody,
        what: String,
    ) {
        val (code, text) = send(POST("$BASE_URL$API_PATH$action", headers, body))
        // The answer says more than the status, which isn't always a success when it is refused
        val reply =
            try {
                json.decodeFromString<BatCaveReplyDto>(text)
            } catch (e: SerializationException) {
                throw IOException("Could not $what (HTTP $code)", e)
            }
        if (!reply.success) throw IOException("Could not $what: ${reply.error ?: "HTTP $code"}")
    }

    private fun get(path: String) = GET("$BASE_URL$path", headers, CacheControl.FORCE_NETWORK)

    /** The page at [request], which has to exist */
    private suspend fun load(request: Request): String {
        val (code, text) = send(request)
        if (code !in 200..299) throw IOException("Could not open ${request.url.encodedPath} (HTTP $code)")
        return text
    }

    /** Status and text of the answer, unless the site asks for its check, which has to be passed by hand */
    private suspend fun send(request: Request): Pair<Int, String> =
        withIOContext {
            client.newCall(request).await().use { response ->
                val text = response.body.string()
                val page =
                    response.request.url.pathSegments
                        .firstOrNull()
                if (BatCaveParser.isCheck(page, text)) throw IOException(CHECK_NEEDED)
                response.code to text
            }
        }

    companion object {
        const val BASE_URL = "https://batcave.biz"

        /** Full address of [url], a path on the site or already an address */
        fun webUrl(url: String): String = if (url.startsWith("http")) url else "$BASE_URL/${url.removePrefix("/")}"

        private const val API_PATH = "/engine/ajax/controller.php?mod=api&action="
        private const val MARK_READ = "readed/markReaded"
        private const val SET_BOOKMARK = "bookmark/set"
        private const val SIGNED_OUT = "Not signed in to BatCave. Sign in from Settings > Tracking"
        private const val CHECK_NEEDED = "BatCave asks for its check. Open it in WebView"
        private val headers = Headers.headersOf("Origin", BASE_URL, "Referer", BASE_URL, "Accept-Language", "en-US,en;q=0.5")
    }
}
