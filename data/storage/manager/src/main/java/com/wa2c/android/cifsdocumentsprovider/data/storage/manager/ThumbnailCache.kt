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
 */
internal class ThumbnailCache(
    /** Cache directory */
    private val directory: File,
    /** Maximum total size (bytes) */
    private val maxTotalSize: Long = MAX_TOTAL_SIZE,
    /** Maximum size of a thumbnail (bytes). Larger ones are not stored. */
    private val maxEntrySize: Int = MAX_ENTRY_SIZE,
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
            file.readBytes().also {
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

    companion object {
        /** Maximum total size (About 1,000 thumbnails of 256 px) */
        private const val MAX_TOTAL_SIZE = 50L * 1024 * 1024
        /** Maximum size of a thumbnail */
        private const val MAX_ENTRY_SIZE = 1024 * 1024
        /** Total size after removing (%) */
        private const val TRIM_RATIO_PERCENT = 80
        private const val TEMP_SUFFIX = ".tmp"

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
