package com.wa2c.android.cifsdocumentsprovider.domain

import com.wa2c.android.cifsdocumentsprovider.domain.repository.OpenFileQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OpenFileQueueTest {

    /** Add in another thread. @return Latch counted down when added */
    private fun addAsync(queue: OpenFileQueue<String>, vararg items: String): CountDownLatch {
        val added = CountDownLatch(1)
        Thread {
            queue.add(items.toList())
            added.countDown()
        }.apply { isDaemon = true }.start()
        return added
    }

    private fun CountDownLatch.isDone(timeoutMillis: Long = 1000) = await(timeoutMillis, TimeUnit.MILLISECONDS)

    @Test
    fun add_twoItemsWithLimitOne() {
        // Copying must not stop with the limit 1.
        val queue = OpenFileQueue<String>(1)
        val entry = queue.add(listOf("source", "target"))
        assertEquals(listOf("source", "target"), queue.items)

        // Full
        val added = addAsync(queue, "other")
        assertFalse(added.isDone(200))
        queue.remove(entry)
        assertTrue(added.isDone())
        assertEquals(listOf("other"), queue.items)
    }

    @Test
    fun add_twoItemsWaitForRoom() {
        // Copying waits for the room of 2 items, not adding the source only.
        val queue = OpenFileQueue<String>(2)
        val first = queue.add(listOf("a"))
        val added = addAsync(queue, "source", "target")
        assertFalse(added.isDone(200))
        assertEquals(listOf("a"), queue.items)

        queue.remove(first)
        assertTrue(added.isDone())
        assertEquals(listOf("source", "target"), queue.items)
    }

    @Test
    fun add_copiesWithLimit() {
        // Copies as many as the limit do not stop each other. (Adding one by one stopped)
        val queue = OpenFileQueue<String>(2)
        val copies = (1..4).map { i ->
            Thread {
                repeat(20) {
                    val entry = queue.add(listOf("source$i", "target$i"))
                    Thread.sleep(1)
                    queue.remove(entry)
                }
            }.apply { isDaemon = true; start() }
        }
        copies.forEach { it.join(10000) }
        assertTrue(copies.none { it.isAlive })
        assertEquals(emptyList<String>(), queue.items)
    }

    @Test
    fun add_inOrder() {
        // A waiting copy is not passed by the following single items.
        val queue = OpenFileQueue<String>(2)
        val first = queue.add(listOf("a"))
        val copy = addAsync(queue, "source", "target")
        Thread.sleep(100)
        val single = addAsync(queue, "b")
        assertFalse(single.isDone(200)) // Room for 1, but the copy is first.

        queue.remove(first)
        assertTrue(copy.isDone())
        assertFalse(single.isDone(200))
    }

    @Test
    fun remove_sameItems() {
        // Entries are compared by identity.
        val queue = OpenFileQueue<String>(3)
        val entry1 = queue.add(listOf("a"))
        queue.add(listOf("a"))
        queue.remove(entry1)
        queue.remove(entry1) // Nothing is done.
        assertEquals(listOf("a"), queue.items)
    }

    @Test
    fun limit_raiseReleasesWaiting() {
        // Raising the limit applies to the waiting ones without restarting.
        val queue = OpenFileQueue<String>(1)
        queue.add(listOf("a"))
        val added = addAsync(queue, "b")
        assertFalse(added.isDone(200))

        queue.limit = 2
        assertTrue(added.isDone())
        assertEquals(listOf("a", "b"), queue.items)
    }

    @Test
    fun limit_lowerKeepsInUse() {
        // Lowering the limit does not remove the items in use, and the following ones wait.
        val queue = OpenFileQueue<String>(3)
        val a = queue.add(listOf("a"))
        val b = queue.add(listOf("b"))
        queue.limit = 1
        assertEquals(listOf("a", "b"), queue.items)

        val added = addAsync(queue, "c")
        queue.remove(a)
        assertFalse(added.isDone(200)) // Still 1 in use
        queue.remove(b)
        assertTrue(added.isDone())
    }

    @Test
    fun limit_lowerWhileCopyWaiting() {
        // A waiting copy is counted with the new limit. (Not stopped by the lower limit than 2)
        val queue = OpenFileQueue<String>(2)
        val a = queue.add(listOf("a"))
        val copy = addAsync(queue, "source", "target")
        assertFalse(copy.isDone(200))

        queue.limit = 1
        queue.remove(a)
        assertTrue(copy.isDone())
        assertEquals(listOf("source", "target"), queue.items)
    }

    @Test
    fun limit_atLeastOne() {
        val queue = OpenFileQueue<String>(0)
        assertEquals(1, queue.limit)
        queue.limit = -1
        assertEquals(1, queue.limit)
    }

    @Test
    fun tryAdd_timeout() {
        val queue = OpenFileQueue<String>(1)
        queue.add(listOf("a"))
        val start = System.currentTimeMillis()
        assertEquals(null, queue.tryAdd(listOf("b"), 300))
        assertTrue(System.currentTimeMillis() - start >= 300)
        assertEquals(listOf("a"), queue.items) // Not added
    }

    @Test
    fun tryAdd_timeoutReleasesFollowing() {
        // A timed-out copy does not block the following ones waiting behind it.
        val queue = OpenFileQueue<String>(2)
        val a = queue.add(listOf("a"))
        val timedOut = CountDownLatch(1)
        Thread {
            if (queue.tryAdd(listOf("source", "target"), 300) == null) timedOut.countDown()
        }.apply { isDaemon = true }.start()
        Thread.sleep(100)
        val single = addAsync(queue, "b") // Room for 1, but behind the copy
        assertTrue(timedOut.isDone())
        assertTrue(single.isDone())
        queue.remove(a)
        assertEquals(listOf("b"), queue.items)
    }

    @Test
    fun tryAdd_inTime() {
        val queue = OpenFileQueue<String>(1)
        val a = queue.add(listOf("a"))
        Thread { Thread.sleep(100); queue.remove(a) }.apply { isDaemon = true }.start()
        assertEquals(listOf("b"), queue.tryAdd(listOf("b"), 5000)?.items)
    }

    @Test
    fun clear_releasesWaiting() {
        val queue = OpenFileQueue<String>(1)
        val entry = queue.add(listOf("a"))
        val added = addAsync(queue, "b")
        assertFalse(added.isDone(200))

        queue.clear()
        assertTrue(added.isDone())
        queue.remove(entry) // Already removed by clear: the count must not be broken.
        val next = addAsync(queue, "c")
        assertFalse(next.isDone(200)) // "b" is still in use.
        assertEquals(listOf("b"), queue.items)
    }

}
