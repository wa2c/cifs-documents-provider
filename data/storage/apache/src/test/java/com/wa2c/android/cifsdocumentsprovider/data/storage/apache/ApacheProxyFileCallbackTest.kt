package com.wa2c.android.cifsdocumentsprovider.data.storage.apache

import android.system.ErrnoException
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import org.apache.commons.vfs2.VFS
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Test for ApacheProxyFileCallback with local files
 */
class ApacheProxyFileCallbackTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun createCallback(file: File, mode: AccessMode, onRelease: () -> Unit = {}): ApacheProxyFileCallback {
        val fileObject = VFS.getManager().resolveFile(file.toURI())
        return ApacheProxyFileCallback(fileObject, mode) {
            fileObject.refresh()
            onRelease()
        }
    }

    private fun createData(size: Int) = ByteArray(size) { (it % 251).toByte() }

    private fun ApacheProxyFileCallback.writeAll(data: ByteArray, start: Long = 0) {
        data.toList().chunked(CHUNK_SIZE).fold(start) { offset, chunk ->
            offset + onWrite(offset, chunk.size, chunk.toByteArray())
        }
    }

    @Test
    fun write_isCompletedOnRelease() {
        for (size in listOf(10, CHUNK_SIZE, CHUNK_SIZE * 5, CHUNK_SIZE * 20 + 7)) {
            repeat(5) {
                val file = folder.newFile()
                val data = createData(size)
                createCallback(file, AccessMode.WT).run {
                    writeAll(data)
                    assertEquals(size.toLong(), onGetSize())
                    onRelease()
                }
                assertArrayEquals(data, file.readBytes())
            }
        }
    }

    @Test
    fun write_notSequential_keepsContent() {
        val original = createData(1000)
        for (offset in listOf(0L, 500L, 1001L)) {
            val file = folder.newFile().apply { writeBytes(original) }
            createCallback(file, AccessMode.RW).run {
                assertThrows(ErrnoException::class.java) { onWrite(offset, 3, createData(3)) }
                onRelease()
            }
            assertArrayEquals(original, file.readBytes())
        }
    }

    @Test
    fun write_rewind_keepsWrittenData() {
        val file = folder.newFile()
        createCallback(file, AccessMode.WT).run {
            onWrite(0, 3, "abc".toByteArray())
            assertThrows(ErrnoException::class.java) { onWrite(0, 1, "x".toByteArray()) }
            onWrite(3, 3, "def".toByteArray())
            onRelease()
        }
        assertEquals("abcdef", file.readText())
    }

    @Test
    fun write_append() {
        val file = folder.newFile().apply { writeText("abc") }
        createCallback(file, AccessMode.WA).run {
            // The offset starts from 0, because the system drops the append flag.
            onWrite(0, 3, "def".toByteArray())
            onWrite(3, 3, "ghi".toByteArray())
            onRelease()
        }
        assertEquals("abcdefghi", file.readText())
    }

    @Test
    fun readAndWrite() {
        val file = folder.newFile().apply { writeText("abc") }
        createCallback(file, AccessMode.RW).run {
            val buffer = ByteArray(10)
            assertEquals(3, onRead(0, 10, buffer))
            onWrite(3, 3, "def".toByteArray())
            assertEquals(6, onRead(0, 10, buffer))
            assertEquals("abcdef", String(buffer, 0, 6))
            onWrite(6, 3, "ghi".toByteArray())
            assertEquals(0, onRead(9, 10, buffer))
            onRelease()
        }
        assertEquals("abcdefghi", file.readText())
    }

    @Test
    fun release_doesNotAffectOtherAccessToSameFile() {
        val file = folder.newFile()
        val writer = createCallback(file, AccessMode.WT)
        writer.onWrite(0, 3, "abc".toByteArray())
        createCallback(file, AccessMode.R).run {
            onRead(0, 1, ByteArray(1))
            onRelease()
        }
        writer.onWrite(3, 3, "def".toByteArray())
        writer.onRelease()
        assertEquals("abcdef", file.readText())
    }

    @Test
    fun fsync_writesData() {
        val file = folder.newFile()
        var isReleased = false
        val callback = createCallback(file, AccessMode.WT) { isReleased = true }
        callback.onWrite(0, 3, "abc".toByteArray())
        callback.onFsync()
        assertEquals("abc", file.readText())
        callback.onRelease()
        assertTrue(isReleased)
    }

    companion object {
        private const val CHUNK_SIZE = 128 * 1024
    }
}
