package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * Runs only one creation for each key at the same time.
 * The other callers wait for it and receive the same result or the same error.
 */
class SharedCreator<K : Any, V> {

    private val tasks = ConcurrentHashMap<K, FutureTask<V>>()

    fun get(key: K, create: () -> V): V {
        val newTask = FutureTask(create)
        val runningTask = tasks.putIfAbsent(key, newTask)
        if (runningTask == null) {
            try {
                newTask.run()
            } finally {
                tasks.remove(key, newTask)
            }
        }
        return try {
            (runningTask ?: newTask).get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }
}
