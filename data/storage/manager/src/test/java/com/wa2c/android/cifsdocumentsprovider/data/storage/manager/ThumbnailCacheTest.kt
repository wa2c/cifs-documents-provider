package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
    fun clear() {
        val cache = ThumbnailCache(directory)
        cache.put(key("a"), byteArrayOf(1))
        cache.clear()
        assertNull(cache.get(key("a")))
    }

}
