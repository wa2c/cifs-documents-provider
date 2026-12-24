package com.wa2c.android.cifsdocumentsprovider.domain.repository

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Queue of the files in use, which limits the count of them.
 * The items used together (e.g. the source and the target of copying) are added at once,
 * so that they do not wait for each other. (Adding them one by one stops when the queue is full.)
 * The waiting additions proceed in order, so that one of many items is not passed by the others.
 */
internal class OpenFileQueue<T>(
    /** Maximum count of the items in use */
    private val limit: Int,
) {
    /** Items used together. Compared by identity. */
    class Entry<T> internal constructor(
        val items: List<T>,
        internal val count: Int,
    )

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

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
        val entry = Entry(items, items.size.coerceIn(1, limit))
        lock.withLock {
            val ticket = Any()
            waitings.addLast(ticket)
            try {
                while (waitings.first() !== ticket || usedCount + entry.count > limit) {
                    changed.await()
                }
            } finally {
                waitings.remove(ticket)
                changed.signalAll() // The next one may proceed.
            }
            entries.add(entry)
            usedCount += entry.count
        }
        return entry
    }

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
