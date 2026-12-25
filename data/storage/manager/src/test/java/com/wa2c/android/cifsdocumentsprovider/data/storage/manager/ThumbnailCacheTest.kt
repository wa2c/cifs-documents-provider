package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ThumbnailCacheTest {

    private lateinit var directory: File

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("thumbnail").toFile()
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun key(name: String) = checkNotNull(ThumbnailCache.getKey("smb://host/share/$name", 100, 1000, 256, 256))

    @Test
    fun getKey_identifiesFile() {
        val base = ThumbnailCache.getKey("smb://host/share/a.jpg", 100, 1000, 256, 256)
        assertNotNull(base)
        assertEquals(base, ThumbnailCache.getKey("smb://host/share/a.jpg", 100, 1000, 256, 256))
        // A changed file, another file or another size has another key.
        assertNotEquals(base, ThumbnailCache.getKey("smb://host/share/a.jpg", 101, 1000, 256, 256))
        assertNotEquals(base, ThumbnailCache.getKey("smb://host/share/a.jpg", 100, 1001, 256, 256))
        assertNotEquals(base, ThumbnailCache.getKey("smb://host/share/b.jpg", 100, 1000, 256, 256))
        assertNotEquals(base, ThumbnailCache.getKey("smb://host/share/a.jpg", 100, 1000, 512, 512))
        assertNotEquals(base, ThumbnailCache.getKey("smb://host/share/a.jpg", 100, 1000, 256, 256, "exif"))
        // Usable as a file name
        assertTrue(base!!.matches(Regex("[0-9a-f]{64}")))
    }

    @Test
    fun getKey_unknownLastModified() {
        // A changed file cannot be detected.
        assertNull(ThumbnailCache.getKey("smb://host/share/a.jpg", 100, 0, 256, 256))
    }

    @Test
    fun putAndGet() {
        val cache = ThumbnailCache(directory)
        assertNull(cache.get(key("a")))
        cache.put(key("a"), byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), cache.get(key("a")))
        // Overwrite
        cache.put(key("a"), byteArrayOf(4))
        assertArrayEquals(byteArrayOf(4), cache.get(key("a")))
        // No temporary file is left.
        assertEquals(listOf(key("a")), directory.list()!!.toList())
    }

    @Test
    fun put_tooLarge() {
        val cache = ThumbnailCache(directory, maxEntrySize = 10)
        cache.put(key("a"), ByteArray(11))
        cache.put(key("b"), ByteArray(0))
        assertNull(cache.get(key("a")))
        assertNull(cache.get(key("b")))
    }

    @Test
    fun put_removesLeastRecentlyUsed() {
        val cache = ThumbnailCache(directory, maxTotalSize = 300)
        listOf("a", "b", "c").forEachIndexed { i, name ->
            cache.put(key(name), ByteArray(100))
            File(directory, key(name)).setLastModified(1_000_000L + i * 1000) // a is the oldest
        }
        // Use "a", so that "b" is the least recently used.
        assertNotNull(cache.get(key("a")))

        cache.put(key("d"), ByteArray(100)) // 400 > 300: removed to 240 (80%)
        assertNull(cache.get(key("b")))
        assertNull(cache.get(key("c")))
        assertNotNull(cache.get(key("a")))
        assertNotNull(cache.get(key("d")))
    }

    @Test
    fun put_countsExistingFiles() {
        // The files stored before (e.g. by the previous process) are counted.
        ThumbnailCache(directory).put(key("a"), ByteArray(200))
        File(directory, key("a")).setLastModified(1_000_000L)
        val cache = ThumbnailCache(directory, maxTotalSize = 300)
        cache.put(key("b"), ByteArray(200))
        assertNull(cache.get(key("a")))
        assertNotNull(cache.get(key("b")))
    }

    @Test
    fun get_removedBySystem() {
        val cache = ThumbnailCache(directory)
        cache.put(key("a"), byteArrayOf(1))
        directory.listFiles()!!.forEach { it.delete() } // The system may clear the cache directory.
        assertNull(cache.get(key("a")))
        cache.put(key("a"), byteArrayOf(2))
        assertArrayEquals(byteArrayOf(2), cache.get(key("a")))
    }

    @Test
    fun getKeys() {
        val keys = checkNotNull(ThumbnailCache.getKeys("smb://host/share/a.jpg", 100, 1000, 256, 256, "exif"))
        assertEquals(ThumbnailCache.getKey("smb://host/share/a.jpg", 100, 1000, 256, 256, "exif"), keys.thumbnail)
        assertNotEquals(keys.thumbnail, keys.failure)
        // The failure is common to all the sizes, but differs with the variant. (e.g. the EXIF thumbnail may be usable)
        assertEquals(keys.failure, ThumbnailCache.getKeys("smb://host/share/a.jpg", 100, 1000, 512, 512, "exif")?.failure)
        assertNotEquals(keys.failure, ThumbnailCache.getKeys("smb://host/share/a.jpg", 100, 1000, 256, 256)?.failure)
        // A changed file has another failure key.
        assertNotEquals(keys.failure, ThumbnailCache.getKeys("smb://host/share/a.jpg", 101, 1000, 256, 256)?.failure)
        assertNotEquals(keys.failure, ThumbnailCache.getKeys("smb://host/share/a.jpg", 100, 1001, 256, 256)?.failure)
        assertNull(ThumbnailCache.getKeys("smb://host/share/a.jpg", 100, 0, 256, 256))
    }

    @Test
    fun failure() {
        val cache = ThumbnailCache(directory)
        assertFalse(cache.isFailed(key("a")))
        cache.putFailure(key("a"))
        assertTrue(cache.isFailed(key("a")))
        // Not a thumbnail
        assertNull(cache.get(key("a")))
        // A thumbnail is not a failure.
        cache.put(key("b"), byteArrayOf(1))
        assertFalse(cache.isFailed(key("b")))
    }

    @Test
    fun failure_expired() {
        val cache = ThumbnailCache(directory, failureExpiry = 60_000)
        cache.putFailure(key("a"))
        val file = File(directory, key("a"))
        file.setLastModified(System.currentTimeMillis() - 59_000)
        assertTrue(cache.isFailed(key("a")))
        file.setLastModified(System.currentTimeMillis() - 61_000)
        assertFalse(cache.isFailed(key("a")))
        assertFalse(file.exists()) // Removed
    }

    @Test
    fun failure_removesOldest() {
        val cache = ThumbnailCache(directory, maxFailureCount = 5)
        cache.put(key("thumbnail"), byteArrayOf(1))
        val now = System.currentTimeMillis()
        (0 until 5).forEach { i ->
            cache.putFailure(key("f$i"))
            File(directory, key("f$i")).setLastModified(now - (10 - i) * 1000L)
        }
        assertTrue((0 until 5).all { cache.isFailed(key("f$it")) })
        // Over the limit: removed to 80% (4), from the oldest.
        cache.putFailure(key("f5"))
        assertEquals(listOf(false, false, true, true, true, true), (0..5).map { cache.isFailed(key("f$it")) })
        // Thumbnails are not removed.
        assertArrayEquals(byteArrayOf(1), cache.get(key("thumbnail")))
    }

    @Test
    fun clear() {
        val cache = ThumbnailCache(directory)
        cache.put(key("a"), byteArrayOf(1))
        cache.clear()
        assertNull(cache.get(key("a")))
    }

}
