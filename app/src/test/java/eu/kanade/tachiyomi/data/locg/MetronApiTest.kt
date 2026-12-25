package eu.kanade.tachiyomi.data.locg

import eu.kanade.tachiyomi.data.comics.HttpStatusException
import eu.kanade.tachiyomi.data.comics.TextCache
import eu.kanade.tachiyomi.data.track.IssueRead
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** All tests together must stay below 18 requests, or they wait a minute like the app does */
class MetronApiTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val requests = mutableListOf<Request>()

    /** Answers each request with [reply], without the network */
    private fun api(reply: (Request) -> Pair<Int, String>) =
        MetronApi(
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request().also { requests += it }
                    val (code, body) = reply(request)
                    Response
                        .Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }.build(),
            "secret",
            TextCache(folder.root),
        )

    private val scrobbles
        get() =
            requests.filter { it.method == "POST" }.map { request ->
                assertEquals("https://metron.cloud/api/collection/scrobble/", request.url.toString())
                assertEquals("Bearer secret", request.header("Authorization"))
                Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            }

    private fun read(vararg ids: Int) =
        ids.joinToString(",", """{"next":null,"results":[""", "]}") { """{"id":9,"issue":{"id":$it,"number":"1"},"is_read":true}""" }

    @Test
    fun `an issue that was read already is not sent again`() =
        runBlocking {
            val sent = mutableListOf<Long>()
            val time = Instant.parse("2026-12-20T10:00:00Z").toEpochMilli()
            api { 200 to if (it.method == "GET") read(1) else "{}" }
                .sendReads(7, listOf(IssueRead(1, time), IssueRead(2, time))) { sent += it.issueId }
            assertEquals(listOf("""{"issue_id":2,"date_read":"2026-12-20T10:00:00Z"}"""), scrobbles)
            assertEquals(listOf(1L, 2L), sent)
            assertEquals("7", requests.first().url.queryParameter("issue__series"))
        }

    @Test
    fun `reads on later pages count too`() =
        runBlocking {
            api { request ->
                200 to if (request.url.queryParameter("page") == "1") read(1).replace("null", "\"more\"") else read(2)
            }.sendReads(7, listOf(IssueRead(1, 1), IssueRead(2, 1))) {}
            assertTrue(scrobbles.isEmpty())
            assertEquals(2, requests.size)
        }

    @Test
    fun `a read without a time gets the current one`() =
        runBlocking {
            val before = System.currentTimeMillis()
            api { 200 to if (it.method == "GET") read() else "{}" }.sendReads(7, listOf(IssueRead(2, null))) {}
            val time = Instant.parse(scrobbles.single().substringAfter("date_read\":\"").substringBefore('"')).toEpochMilli()
            assertTrue(time in before..System.currentTimeMillis())
        }

    @Test
    fun `nothing is sent when it is not known what was read`() {
        val sent = mutableListOf<IssueRead>()
        val error =
            runCatching {
                runBlocking { api { 500 to "" }.sendReads(7, listOf(IssueRead(1, 1))) { sent += it } }
            }.exceptionOrNull()
        assertEquals(500, (error as HttpStatusException).code)
        assertTrue(scrobbles.isEmpty() && sent.isEmpty())
    }

    @Test
    fun `issues are what was sent before it stopped`() {
        val sent = mutableListOf<Long>()
        runCatching {
            runBlocking {
                api { request ->
                    when {
                        request.method == "GET" -> 200 to read()
                        scrobbles.size > 1 -> 429 to ""
                        else -> 201 to "{}"
                    }
                }.sendReads(7, listOf(IssueRead(1, 1), IssueRead(2, 1), IssueRead(3, 1))) { sent += it.issueId }
            }
        }
        assertEquals(listOf(1L), sent)
        assertEquals(2, scrobbles.size)
    }

    @Test
    fun `only issues of the series with a number of their own can be marked`() =
        runBlocking {
            fun issue(
                id: Int,
                number: String,
                series: Int = 7,
            ) = """{"id":$id,"number":"$number","series":{"id":$series}}"""
            val list = listOf(issue(1, "1"), issue(2, "2"), issue(3, "2"), issue(4, "3", series = 8), issue(5, "04"))
            val issues = api { 200 to """{"next":null,"results":$list}""" }.getSeriesIssues(7)
            assertEquals(mapOf("1" to 1L, "4" to 5L), issues.idByNumber)
            assertEquals(4, issues.count)
        }

    @Test
    fun `a refused token says so`() {
        val error = runCatching { runBlocking { api { 401 to "" }.checkToken() } }.exceptionOrNull()
        assertEquals("Metron did not accept the token", error?.message)
    }
}
