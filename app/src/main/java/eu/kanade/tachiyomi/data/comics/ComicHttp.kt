package eu.kanade.tachiyomi.data.comics

import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.util.system.withIOContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

const val TOO_MANY_REQUESTS = 429

/** The answer had this [code], which isn't a success */
class HttpStatusException(
    val code: Int,
    message: String,
    /** Seconds until the service takes requests again, when it says so */
    val retryAfter: Long? = null,
) : IOException(message)

/** For services with a token: keeps the browser's cookies and its Cloudflare check out of it */
fun NetworkHelper.tokenClient(): OkHttpClient =
    client
        .newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        // The token must not follow a redirect to somewhere else
        .followRedirects(false)
        .apply { interceptors().removeAll { it is CloudflareInterceptor } }
        .build()

/** Text of the answer to [request] by the service called [name] */
suspend fun OkHttpClient.requestText(
    name: String,
    request: Request,
): String =
    withIOContext {
        newCall(request).await().use { response ->
            if (!response.isSuccessful) {
                val reason =
                    when (response.code) {
                        401 -> "did not accept the token"
                        403 -> "says the token isn't allowed to do this"
                        TOO_MANY_REQUESTS -> "has had enough requests for now, try again in an hour"
                        else -> "answered with an error (HTTP ${response.code})"
                    }
                throw HttpStatusException(response.code, "$name $reason", response.header("Retry-After")?.toLongOrNull())
            }
            response.body.string()
        }
    }
