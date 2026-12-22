package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import android.os.ProxyFileDescriptorCallback
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Files opened for writing.
 * The system releases a file asynchronously after an app closed it, and the remaining data is written on release.
 * Therefore the following access to the same file must wait for it, so as not to handle an incomplete file.
 */
internal class WritingFiles {

    class Entry(uri: String) {
        val path = uri.trimEnd(URI_SEPARATOR)
        private val releasing = CompletableDeferred<Unit>()
        private val released = CompletableDeferred<Unit>()

        fun startRelease() { releasing.complete(Unit) }

        fun finishRelease() {
            releasing.complete(Unit)
            released.complete(Unit)
        }

        suspend fun awaitReleased(openTimeout: Long, releaseTimeout: Long) {
            // Whether an app closed the file is unknown until the release starts, so do not wait long.
            withTimeoutOrNull(openTimeout) { releasing.await() } ?: return
            withTimeoutOrNull(releaseTimeout) { released.await() } ?: logW("Writing is not completed: $path")
        }
    }

    private val entries: MutableSet<Entry> = ConcurrentHashMap.newKeySet()

    fun add(uri: String): Entry = Entry(uri).also { entries.add(it) }

    fun remove(entry: Entry) {
        entries.remove(entry)
        entry.finishRelease()
    }

    /**
     * Wait until the file, or the files in the folder, are released.
     * @param openTimeout Time to wait for a file which is not closed yet (ms)
     */
    suspend fun awaitReleased(uri: String, openTimeout: Long = OPEN_TIMEOUT, releaseTimeout: Long = RELEASE_TIMEOUT) {
        val path = uri.trimEnd(URI_SEPARATOR)
        entries.filter { it.path == path || it.path.startsWith(path + URI_SEPARATOR) }.forEach {
            it.awaitReleased(openTimeout, releaseTimeout)
        }
    }

    /**
     * Wait until the files just in the folder are released.
     * A server may return the old size of a file in the list until the file is closed.
     */
    suspend fun awaitChildrenReleased(
        folderUri: String,
        openTimeout: Long = INFO_OPEN_TIMEOUT,
        releaseTimeout: Long = LIST_RELEASE_TIMEOUT,
    ) {
        val prefix = folderUri.trimEnd(URI_SEPARATOR) + URI_SEPARATOR
        val targets = entries.filter { it.path.startsWith(prefix) && !it.path.substring(prefix.length).contains(URI_SEPARATOR) }
        if (targets.isEmpty()) return
        // Wait at the same time, so that the waiting time does not increase with the number of the files.
        coroutineScope {
            targets.forEach { launch { it.awaitReleased(openTimeout, releaseTimeout) } }
        }
    }

    /**
     * Create the callback which removes the entry on release.
     */
    fun createCallback(entry: Entry, callback: ProxyFileDescriptorCallback): ProxyFileDescriptorCallback {
        return object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = callback.onGetSize()
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int = callback.onRead(offset, size, data)
            override fun onWrite(offset: Long, size: Int, data: ByteArray): Int = callback.onWrite(offset, size, data)
            override fun onFsync() = callback.onFsync()
            override fun onRelease() {
                entry.startRelease()
                try {
                    callback.onRelease()
                } finally {
                    remove(entry)
                }
            }
        }
    }

    companion object {
        private const val OPEN_TIMEOUT = 2_000L
        private const val RELEASE_TIMEOUT = 30_000L
        /** For getting the file information, because an app may get it repeatedly while writing. */
        const val INFO_OPEN_TIMEOUT = 300L
        /** For listing, so as not to stop showing the list for long. */
        const val LIST_RELEASE_TIMEOUT = 5_000L
    }
}
