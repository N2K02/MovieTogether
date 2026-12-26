package com.movietogether.app.watch

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerOutboxTest {
    private val waiting = ArrayDeque<Runnable>()
    private val later = Executor { waiting.add(it) }
    private fun runAll() { while (waiting.isNotEmpty()) waiting.removeFirst().run() }

    @Test fun nothingIsWrittenOnTheCallersThread() {
        // Android refuses network writes on the screen's thread, and the viewer used to be dropped for it.
        val pool = Executors.newSingleThreadExecutor()
        val done = CountDownLatch(1)
        var writer: Thread? = null
        ViewerOutbox(pool, { writer = Thread.currentThread(); done.countDown() }, {}).postPlayback("p")
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertNotEquals(Thread.currentThread(), writer)
        pool.shutdown()
    }

    @Test fun onlyTheNewestPositionIsSentButEveryMessage() {
        val sent = mutableListOf<String>()
        val box = ViewerOutbox(later, sent::add, {})
        box.postPlayback("1"); box.postMessage("a"); box.postPlayback("2"); box.postMessage("b"); box.postPlayback("3")
        runAll()
        assertEquals(listOf("a", "b", "3"), sent)
        box.postPlayback("4"); runAll()
        assertEquals("4", sent.last())
    }

    @Test fun aBrokenConnectionIsReportedOnceAndStaysClosed() {
        var failures = 0
        var writes = 0
        val box = ViewerOutbox(later, { writes++; throw IOException("gone") }, { failures++ })
        box.postMessage("a"); box.postMessage("b"); runAll()
        box.postMessage("c"); box.postPlayback("d"); runAll()
        assertEquals(1, failures)
        assertEquals(1, writes)
    }

    @Test fun aViewerWhoNeverReadsIsDroppedInsteadOfFillingMemory() {
        var failures = 0
        val box = ViewerOutbox(later, {}, { failures++ })
        repeat(1_000) { box.postMessage("$it") }
        assertEquals(1, failures)
    }

    @Test fun oneStuckViewerDoesNotHoldBackAnother() {
        val pool = Executors.newCachedThreadPool()
        val release = CountDownLatch(1)
        val arrived = CountDownLatch(1)
        ViewerOutbox(pool, { release.await() }, {}).postPlayback("x")
        ViewerOutbox(pool, { arrived.countDown() }, {}).postPlayback("x")
        assertTrue(arrived.await(5, TimeUnit.SECONDS))
        release.countDown(); pool.shutdown()
    }

    @Test fun messagesPostedDuringAWriteAreStillSent() {
        val sent = mutableListOf<String>()
        lateinit var box: ViewerOutbox
        box = ViewerOutbox(later, { sent += it; if (it == "a") box.postMessage("b") }, {})
        box.postMessage("a"); runAll()
        assertEquals(listOf("a", "b"), sent)
    }
}
