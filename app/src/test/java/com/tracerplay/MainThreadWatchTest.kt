package com.tracerplay

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MainThreadWatchTest {
    private val starts = AtomicInteger(0)
    private var lastExited = CountDownLatch(0)

    @Before fun setup() {
        MainThreadWatch.resetForTest()
        starts.set(0)
        MainThreadWatch.watcherFactory = {
            starts.incrementAndGet()
            val exited = CountDownLatch(1)
            lastExited = exited
            Thread({
                try {
                    while (!Thread.currentThread().isInterrupted) Thread.sleep(500)
                } catch (_: InterruptedException) {
                } finally {
                    exited.countDown()
                }
            }, "test-main-watch").apply { isDaemon = true; start() }
        }
    }

    @After fun teardown() {
        MainThreadWatch.resetForTest()
    }

    @Test fun acquireStartsOnceAndReleaseStopsWhenLastTagReleases() {
        assertFalse(MainThreadWatch.isActive())
        assertTrue(MainThreadWatch.activeTags().isEmpty())

        MainThreadWatch.acquire("dash")
        assertTrue(MainThreadWatch.isActive())
        assertEquals(setOf("dash"), MainThreadWatch.activeTags())
        assertEquals(1, starts.get())

        MainThreadWatch.acquire("carplay")
        MainThreadWatch.acquire("dash")
        assertEquals(setOf("dash", "carplay"), MainThreadWatch.activeTags())
        assertEquals(1, starts.get())

        MainThreadWatch.release("dash")
        assertTrue(MainThreadWatch.isActive())
        assertEquals(setOf("carplay"), MainThreadWatch.activeTags())

        MainThreadWatch.release("carplay")
        assertFalse(MainThreadWatch.isActive())
        assertTrue(MainThreadWatch.activeTags().isEmpty())
        assertTrue("watcher thread stops on last release", lastExited.await(2, TimeUnit.SECONDS))
    }

    @Test fun reacquireAfterLastReleaseStartsANewWatcherThread() {
        MainThreadWatch.acquire("dash")
        MainThreadWatch.release("dash")
        assertTrue(lastExited.await(2, TimeUnit.SECONDS))

        MainThreadWatch.acquire("carplay")
        assertTrue(MainThreadWatch.isActive())
        assertEquals(setOf("carplay"), MainThreadWatch.activeTags())
        assertEquals(2, starts.get())

        MainThreadWatch.release("unknown")
        assertTrue(MainThreadWatch.isActive())
    }
}
