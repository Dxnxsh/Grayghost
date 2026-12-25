package eu.kanade.tachiyomi.data.track.versedb

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class VerseDbApiTest {
    private val requests = mutableListOf<Request>()

    /** Answers with [replies] by the end of the address, without the network */
    private fun api(
        vararg replies: Pair<String, String>,
        code: Int = 200,
    ) = VerseDbApi(
        OkHttpClient
            .Builder()
            .addInterceptor { chain ->
                val request = chain.request().also { requests += it }
                val body = replies.first { (path, _) -> request.url.encodedPath.endsWith(path) }.second
                Response
                    .Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build(),
    ) { "secret" }

    private fun body(request: Request) = Buffer().also { request.body!!.writeTo(it) }.readUtf8()

    @Test
    fun `a series is found by its name and year`() =
        runBlocking {
            val series =
                api(
                    "/series" to
                        """{"data":[{"id":7,"name":"Absolute Batman","slug":"absolute-batman","start_year":2024,"publisher_name":"DC"},
                        {"id":8,"name":"Absolute Batman","slug":"x","start_year":2024,"language":"fr"}],"meta":{"last_page":1}}""",
                ).findSeries("Absolute Batman (2024-)")
            assertEquals(7L, series?.id)
            assertEquals("Absolute Batman", requests.single().url.queryParameter("q"))
            assertEquals("Bearer secret", requests.single().header("Authorization"))
        }

    @Test
    fun `an original goes before its reprint`() =
        runBlocking {
            val issues =
                api(
                    "/issues" to
                        """{"data":[{"id":1,"issue_number":"1"},{"id":2,"issue_number":"1","is_reprint":true},
                        {"id":3,"issue_number":"2"},{"id":4,"issue_number":"2"}]}""",
                ).getIssues(7)
            assertEquals(1L, issues.findNumber("1")?.id)
            assertNull(issues.findNumber("2"))
            assertNull(issues.findNumber("3"))
        }

    @Test
    fun `a read is dated only when the day is known`() =
        runBlocking {
            val api = api("/read-status" to "{}")
            api.markRead(5, LocalDate.of(2026, 12, 25))
            api.markRead(5, null)
            assertEquals(listOf("""{"read_at":"2026-12-25"}""", "{}"), requests.map(::body))
        }

    @Test
    fun `adding to the collection again uses the same key`() =
        runBlocking {
            val api = api("/collection" to "{}", "/check" to """{"in_collection":false,"in_digital_collection":true}""")
            repeat(2) { api.addToCollection(5) }
            assertEquals(1, requests.map { it.header("Idempotency-Key") }.distinct().size)
            assertEquals(true, api.isInCollection(5))
        }

    @Test
    fun `the account's name is read with and without data around it`() =
        runBlocking {
            assertEquals("me", api("/user" to """{"data":{"username":"me"}}""").getAccount("t"))
            assertEquals("me", api("/user" to """{"username":"me","name":"x"}""").getAccount("t"))
        }

    @Test
    fun `a refused token says so`() {
        val error = runCatching { runBlocking { api("/user" to "{}", code = 401).getAccount("t") } }.exceptionOrNull()
        assertEquals("VerseDB did not accept the token", error?.message)
    }
}
