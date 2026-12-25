package eu.kanade.tachiyomi.network.interceptor

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChallengeGateTest {
    private val time = AtomicLong(100)
    private val gate = ChallengeGate { time.get() }
    private val solves = AtomicInteger()

    private fun pass(
        host: String = "a",
        sentAt: Long,
        isCanceled: Boolean = false,
        solve: () -> Unit = {},
    ) = gate.pass(host, sentAt, { isCanceled }) {
        solves.incrementAndGet()
        solve()
    }

    @Test
    fun `requests that hit the check together share one solve`() {
        val started = CountDownLatch(1)
        val isAllowedToFinish = CountDownLatch(1)
        val first =
            thread {
                pass(sentAt = 90) {
                    started.countDown()
                    isAllowedToFinish.await()
                }
            }
        started.await()
        val others = List(10) { thread { pass(sentAt = 95) } }
        isAllowedToFinish.countDown()
        (others + first).forEach { it.join() }
        assertEquals(1, solves.get())
    }

    @Test
    fun `those waiting on a failed solve fail with it, later ones try again`() {
        assertFailsWith<IOException> { pass(sentAt = 90) { throw IOException("no") } }
        assertFailsWith<IOException> { pass(sentAt = 95) }
        assertEquals(1, solves.get())
        pass(sentAt = 101)
        assertEquals(2, solves.get())
        // The earlier failure no longer counts
        pass(sentAt = 95)
        assertEquals(2, solves.get())
    }

    @Test
    fun `a check that comes back is solved again, and sites don't share`() {
        pass(sentAt = 90)
        time.set(200)
        pass(sentAt = 150)
        pass(host = "b", sentAt = 90)
        assertEquals(3, solves.get())
    }

    @Test
    fun `a request cancelled while waiting solves nothing`() {
        assertFailsWith<IOException> { pass(sentAt = 90, isCanceled = true) }
        assertEquals(0, solves.get())
    }
}
