package eu.kanade.tachiyomi.data.locg

import eu.kanade.tachiyomi.data.comics.HttpStatusException
import eu.kanade.tachiyomi.data.comics.TextCache
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** With answers GCD gave on 2026-12-25 */
class GcdApiTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val requests = mutableListOf<HttpUrl>()
    private var code = 200

    private val searches =
        mapOf(
            "Batman: Damned" to "damned",
            "Ultimates 2" to "ultimates2",
            "Avengers: Time Runs Out" to "timerunsout",
            "Year One" to "yearone",
            "X-Men / Fantastic Four" to "xmenff",
            "Deadpool" to "deadpool",
        )

    private fun api(): GcdApi {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val url = chain.request().url.also { requests += it }
                    val name = url.queryParameter("series")?.let { "issues-$it" } ?: searches[url.queryParameter("search")]
                    val body =
                        name?.let { javaClass.getResource("/gcd/$it.json") }?.readText() ?: """{"next":null,"results":[]}"""
                    Response
                        .Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("")
                        .header("Retry-After", "3475")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }.build()
        return GcdApi(client, TextCache(folder.root))
    }

    @Test
    fun `Batman Damned has its dates and its books don't get in the way`() =
        runBlocking {
            val api = api()
            val series = api.findSeries("Batman: Damned (2018-)")!!
            assertEquals(129789L, series.id)
            assertEquals(listOf("2018-09-19", "2018-12-12", "2019-06-26"), listOf("1", "2", "3").map { api.releaseDate(series, it) })
            assertEquals(2, requests.size)
        }

    @Test
    fun `an issue with a second number is found by its first`() =
        runBlocking {
            val api = api()
            val series = api.findSeries("Deadpool (2019-)")!!
            assertEquals(152889L, series.id)
            assertEquals("2020-01-08", api.releaseDate(series, "2"))
        }

    @Test
    fun `a slash is written GCD's way`() =
        runBlocking {
            assertEquals(155698L, api().findSeries("X-Men/Fantastic Four (2020)")?.id)
        }

    @Test
    fun `the paperback is taken and the volume's date`() =
        runBlocking {
            val edition = api().findEdition("Avengers: Time Runs Out (2015)", "3")
            assertEquals("2016-01-13", edition?.releaseDate)
            assertEquals(false, edition?.isHardcover)
        }

    @Test
    fun `other punctuation is found by the longest part`() {
        assertEquals(listOf("Batman: Year One: The Deluxe Edition", "Year One"), gcdQueries("Batman: Year One: The Deluxe Edition"))
        assertEquals(listOf("Batman"), gcdQueries("Batman (2025-)"))
        assertEquals(listOf("Ultimates"), gcdQueries("The Ultimates (2024)"))
    }

    @Test
    fun `answers are kept for the next time`() =
        runBlocking {
            repeat(2) { api().findSeries("Batman: Damned (2018-)") }
            assertEquals(1, requests.size)
        }

    @Test
    fun `a full hour is reported with the time to wait and isn't kept`() =
        runBlocking {
            code = 429
            val error = runCatching { api().findSeries("Batman: Damned (2018-)") }.exceptionOrNull() as HttpStatusException
            assertEquals(3475L, error.retryAfter)
            code = 200
            assertEquals(129789L, api().findSeries("Batman: Damned (2018-)")?.id)
        }

    @Test
    fun `an unknown comic is not guessed`() =
        runBlocking {
            assertNull(api().findSeries("Batman: Damned (2011)"))
            assertNull(api().findEdition("Nothing", "1"))
        }
}
