package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BufferedFileAccessTest {

    /** Remote file */
    private val file = StringBuffer("0123456789")
    private var isFailed = false
    private var writerClosedCount = 0

    private val access = BufferedFileAccess(
        getInitialSize = { file.length.toLong() },
        createReader = { size ->
            BackgroundBufferReader(size) { start, array, off, len ->
                val data = file.substring(start.toInt(), minOf(start.toInt() + len, file.length)).toByteArray()
                data.copyInto(array, off)
                data.size
            }
        },
        createWriter = {
            BackgroundBufferWriter { start, array, off, len ->
                if (isFailed) throw IllegalStateException("disk full")
                val end = start.toInt() + len
                if (file.length < end) file.setLength(end)
                file.replace(start.toInt(), end, String(array, off, len))
            }
        },
        onWriterClosed = { writerClosedCount++ },
    )

    private fun read(position: Long, size: Int): String {
        val buffer = ByteArray(size)
        return String(buffer, 0, access.read(position, size, buffer))
    }

    private fun write(position: Long, text: String) = access.write(position, text.length, text.toByteArray())

    @Test
    fun readWrittenData() {
        assertEquals("0123456789", read(0, 100))
        write(2, "ab")
        assertEquals("01ab456789", read(0, 100))
        write(10, "cde")
        assertEquals(13L, access.size)
        assertEquals("01ab456789cde", read(0, 100))
        assertEquals(2, writerClosedCount)
        access.close()
    }

    @Test
    fun closeWritesData() {
        write(0, "abc")
        access.close()
        assertEquals("abc3456789", file.toString())
        assertEquals(1, writerClosedCount)
    }

    @Test
    fun errorIsReportedAndKept() {
        isFailed = true
        write(0, "abc")
        assertThrows(IOException::class.java) { access.flush() }
        isFailed = false
        assertThrows(IOException::class.java) { read(0, 1) }
        assertThrows(IOException::class.java) { write(3, "def") }
        assertThrows(IOException::class.java) { access.flush() }
        assertThrows(IOException::class.java) { access.close() }
        assertTrue(writerClosedCount > 0)
    }

    @Test
    fun errorIsReportedOnRead() {
        isFailed = true
        write(0, "abc")
        assertThrows(IOException::class.java) { read(0, 1) }
        isFailed = false
        assertThrows(IOException::class.java) { access.flush() }
    }
}
