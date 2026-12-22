package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SharedCreatorTest {

    private val creator = SharedCreator<String, Int>()
    private val count = AtomicInteger()

    /** Call from several threads while the first creation is running. */
    private fun callInParallel(create: () -> Int): List<Result<Int>> {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val results = ConcurrentLinkedQueue<Result<Int>>()
        fun call() = thread {
            results.add(runCatching { creator.get("a") { started.countDown(); finish.await(); create() } })
        }
        val first = call()
        started.await()
        val others = List(4) { call() }
        while (others.any { it.state != Thread.State.WAITING }) Thread.sleep(1)
        finish.countDown()
        (others + first).forEach { it.join() }
        return results.toList()
    }

    @Test(timeout = 10_000)
    fun parallelCalls_shareResult() {
        val results = callInParallel { count.incrementAndGet() }
        assertEquals(List(5) { 1 }, results.map { it.getOrThrow() })
        assertEquals(1, count.get())
    }

    @Test(timeout = 10_000)
    fun parallelCalls_shareError() {
        val results = callInParallel { count.incrementAndGet(); throw IOException("error") }
        assertEquals(List(5) { "error" }, results.map { (it.exceptionOrNull() as IOException).message })
        assertEquals(1, count.get())
    }

    @Test
    fun laterCall_createsAgain() {
        assertThrows(IOException::class.java) { creator.get("a") { throw IOException() } }
        assertEquals(1, creator.get("a") { 1 })
        assertEquals(2, creator.get("a") { 2 })
    }

    @Test(timeout = 10_000)
    fun otherKey_isNotBlocked() {
        assertEquals(2, creator.get("a") { creator.get("b") { 2 } })
    }
}
