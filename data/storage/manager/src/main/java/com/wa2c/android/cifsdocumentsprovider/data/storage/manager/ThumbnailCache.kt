package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Disk cache of thumbnails.
 *
 * A thumbnail is stored by the key of the file and the size, which includes the file size and the last modified time,
 * so that a changed file is not given the old thumbnail. (The old one is removed when the cache is full.)
 * The least recently used ones are removed when the total size is over the limit.
 *
 * A failure to make a thumbnail is also stored (as an empty file) for a while, not to retry it every time.
 */
internal class ThumbnailCache(
    /** Cache directory */
    private val directory: File,
    /** Maximum total size (bytes) */
    private val maxTotalSize: Long = MAX_TOTAL_SIZE,
    /** Maximum size of a thumbnail (bytes). Larger ones are not stored. */
    private val maxEntrySize: Int = MAX_ENTRY_SIZE,
    /** Time to keep a failure (milliseconds). Retried after this, in case it was caused by a temporary error. */
    private val failureExpiry: Long = FAILURE_EXPIRY,
    /** Maximum number of the failures */
    private val maxFailureCount: Int = MAX_FAILURE_COUNT,
) {
    /** Total size of the stored files. Calculated when used first. (-1: not calculated) */
    private var totalSize = -1L

    /**
     * Get the stored thumbnail.
     * @return Thumbnail data, or null if not stored.
     */
    fun get(key: String): ByteArray? {
        val file = File(directory, key)
        return try {
            file.readBytes().takeIf { it.isNotEmpty() }?.also {
                file.setLastModified(System.currentTimeMillis()) // Recently used
            }
        } catch (e: Exception) {
            null // Not stored, or removed by the system
        }
    }

    /**
     * Store the thumbnail. The least recently used ones are removed if the total size is over the limit.
     */
    fun put(key: String, data: ByteArray) {
        if (data.isEmpty() || data.size > maxEntrySize) return
        try {
            directory.mkdirs()
            // Write to a temporary file and rename, so that a broken file is never read.
            val temp = File.createTempFile(key, TEMP_SUFFIX, directory)
            try {
                temp.writeBytes(data)
                synchronized(this) {
                    val file = File(directory, key)
                    val oldSize = if (file.exists()) file.length() else 0L
                    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    if (totalSize >= 0) totalSize += data.size - oldSize
                    trim()
                }
            } finally {
                temp.delete()
            }
        } catch (e: Exception) {
            logW(e)
        }
    }

    /**
     * True if the failure is stored and not expired.
     */
    fun isFailed(key: String): Boolean {
        val file = File(directory, key)
        return try {
            if (!file.exists() || file.length() != 0L) return false
            val elapsed = System.currentTimeMillis() - file.lastModified()
            if (elapsed in 0 until failureExpiry) return true
            file.delete() // Expired
            false
        } catch (e: Exception) {
            logW(e)
            false
        }
    }

    /**
     * Store the failure. The oldest ones are removed if the number is over the limit.
     */
    fun putFailure(key: String) {
        try {
            directory.mkdirs()
            synchronized(this) {
                val file = File(directory, key)
                file.writeBytes(ByteArray(0))
                file.setLastModified(System.currentTimeMillis())
                trimFailures()
            }
        } catch (e: Exception) {
            logW(e)
        }
    }

    /**
     * Remove all the thumbnails.
     */
    @Synchronized
    fun clear() {
        directory.listFiles()?.forEach { it.delete() }
        totalSize = 0
    }

    /**
     * Remove the least recently used ones until the total size is under the limit. (Call with the lock)
     */
    private fun trim() {
        if (totalSize < 0) {
            totalSize = directory.listFiles()?.filter { !it.name.endsWith(TEMP_SUFFIX) }?.sumOf { it.length() } ?: 0
        }
        if (totalSize <= maxTotalSize) return

        // Remove to 80% of the limit, not to trim at every store.
        val target = maxTotalSize * TRIM_RATIO_PERCENT / 100
        val files = directory.listFiles()?.filter { !it.name.endsWith(TEMP_SUFFIX) }?.sortedBy { it.lastModified() } ?: return
        var size = files.sumOf { it.length() }
        for (file in files) {
            if (size <= target) break
            val length = file.length()
            if (file.delete()) size -= length
        }
        totalSize = size
    }

    /**
     * Remove the oldest failures until the number is under the limit. (Call with the lock)
     */
    private fun trimFailures() {
        val failures = directory.listFiles()?.filter { it.length() == 0L && !it.name.endsWith(TEMP_SUFFIX) } ?: return
        if (failures.size <= maxFailureCount) return
        // Remove to 80% of the limit, not to trim at every store.
        val target = maxFailureCount * TRIM_RATIO_PERCENT / 100
        failures.sortedBy { it.lastModified() }.take(failures.size - target).forEach { it.delete() }
    }

    /** Keys of the thumbnail and the failure */
    data class Keys(
        /** Key of the thumbnail */
        val thumbnail: String,
        /** Key of the failure, common to all the sizes and the variants */
        val failure: String,
    )

    companion object {
        /** Maximum total size (About 1,000 thumbnails of 256 px) */
        private const val MAX_TOTAL_SIZE = 50L * 1024 * 1024
        /** Maximum size of a thumbnail */
        private const val MAX_ENTRY_SIZE = 1024 * 1024
        /** Total size after removing (%) */
        private const val TRIM_RATIO_PERCENT = 80
        private const val TEMP_SUFFIX = ".tmp"
        /** Time to keep a failure (1 day) */
        private const val FAILURE_EXPIRY = 24L * 60 * 60 * 1000
        /** Maximum number of the failures */
        private const val MAX_FAILURE_COUNT = 1000
        /** Variant of the failure key */
        private const val VARIANT_FAILURE = "failure"

        /**
         * Get the keys of the thumbnail and the failure.
         * @return Keys, or null if the file cannot be identified. (The last modified time is unknown)
         */
        fun getKeys(uri: String, fileSize: Long, lastModified: Long, width: Int, height: Int, variant: String = ""): Keys? {
            return Keys(
                thumbnail = getKey(uri, fileSize, lastModified, width, height, variant) ?: return null,
                failure = getKey(uri, fileSize, lastModified, 0, 0, VARIANT_FAILURE) ?: return null,
            )
        }

        /**
         * Get the key of the thumbnail.
         * @param variant Variant of the thumbnail (e.g. decoding options).
         * @return Key, or null if the file cannot be identified. (The last modified time is unknown)
         */
        fun getKey(uri: String, fileSize: Long, lastModified: Long, width: Int, height: Int, variant: String = ""): String? {
            if (lastModified <= 0) return null
            val text = listOf(uri, fileSize, lastModified, width, height, variant).joinToString("\n")
            return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }
}
