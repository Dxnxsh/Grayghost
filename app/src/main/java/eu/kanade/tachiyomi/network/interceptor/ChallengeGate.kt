package eu.kanade.tachiyomi.network.interceptor

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Lets one request at a time deal with a site's check, while the others that ran into the same
 * check wait for how it went. Without it each of them opens a WebView of its own.
 */
class ChallengeGate(
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Site {
        val lock = ReentrantLock()
        var solvedAt = Long.MIN_VALUE
        var failedAt = Long.MIN_VALUE
        var failure: Exception? = null
    }

    private val sites = ConcurrentHashMap<String, Site>()

    /**
     * Returns once [host] can be tried again, after running [solve] unless another request already
     * did since this one was sent at [sentAt]. Throws what that other request ran into if it failed.
     */
    fun pass(
        host: String,
        sentAt: Long,
        isCanceled: () -> Boolean,
        solve: () -> Unit,
    ) {
        val site = sites.getOrPut(host) { Site() }
        site.lock.withLock {
            if (isCanceled()) throw IOException("Canceled")
            if (site.solvedAt >= sentAt) return
            site.failure?.let { if (site.failedAt >= sentAt) throw it }
            try {
                solve()
                site.solvedAt = now()
                site.failure = null
            } catch (e: Exception) {
                site.failedAt = now()
                site.failure = e
                throw e
            }
        }
    }
}
