package com.wa2c.android.cifsdocumentsprovider.domain.repository

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Queue of the files in use, which limits the count of them.
 * The items used together (e.g. the source and the target of copying) are added at once,
 * so that they do not wait for each other. (Adding them one by one stops when the queue is full.)
 * The waiting additions proceed in order, so that one of many items is not passed by the others.
 */
internal class OpenFileQueue<T>(
    initialLimit: Int,
) {
    /** Items used together. Compared by identity. */
    class Entry<T> internal constructor(
        val items: List<T>,
    ) {
        /** Count in the queue. Decided when added. */
        internal var count: Int = 0
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    /**
     * Maximum count of the items in use. (At least 1)
     * The change applies to the following additions. The items in use are not removed even if over the new limit.
     */
    var limit: Int = initialLimit.coerceAtLeast(1)
        get() = lock.withLock { field }
        set(value) {
            lock.withLock {
                field = value.coerceAtLeast(1)
                changed.signalAll() // The waiting ones may proceed.
            }
        }

    /** Entries in use */
    private val entries = mutableListOf<Entry<T>>()
    /** Count of the items in use */
    private var usedCount = 0
    /** Waiting additions in order */
    private val waitings = ArrayDeque<Any>()

    /** Items in use */
    val items: List<T>
        get() = lock.withLock { entries.flatMap { it.items } }

    /**
     * Add the items used together. Wait until there is room for them.
     * The items over the limit are counted as the limit, so that they can be added to the empty queue.
     */
    fun add(items: List<T>): Entry<T> {
        return checkNotNull(tryAdd(items, Long.MAX_VALUE))
    }

    /**
     * Add the items used together. Wait until there is room for them, or the timeout.
     * @param timeoutMillis Time to wait for the room (ms)
     * @return The entry, or null if timed out.
     */
    fun tryAdd(items: List<T>, timeoutMillis: Long): Entry<T>? {
        val entry = Entry(items)
        lock.withLock {
            val ticket = Any()
            waitings.addLast(ticket)
            try {
                // The count is checked with the current limit, which may be changed while waiting.
                var remainNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
                while (waitings.first() !== ticket || usedCount + countOf(items) > limit) {
                    if (remainNanos <= 0) return null // Timeout
                    remainNanos = changed.awaitNanos(remainNanos)
                }
            } finally {
                waitings.remove(ticket)
                changed.signalAll() // The next one may proceed.
            }
            entry.count = countOf(items)
            entries.add(entry)
            usedCount += entry.count
        }
        return entry
    }

    /** Count of the items in the queue. Counted as the limit if over it. (Call with the lock) */
    private fun countOf(items: List<T>): Int = items.size.coerceIn(1, limit)

    /**
     * Remove the entry. Nothing is done if it is already removed (e.g. by clear).
     */
    fun remove(entry: Entry<T>) {
        lock.withLock {
            if (entries.removeIf { it === entry }) {
                usedCount -= entry.count
                changed.signalAll()
            }
        }
    }

    /**
     * Remove all the entries.
     */
    fun clear() {
        lock.withLock {
            entries.clear()
            usedCount = 0
            changed.signalAll()
        }
    }

}
