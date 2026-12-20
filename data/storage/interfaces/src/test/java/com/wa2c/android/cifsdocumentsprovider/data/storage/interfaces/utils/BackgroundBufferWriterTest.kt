package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import kotlin.random.Random

class BackgroundBufferWriterTest {

    private fun createWriter(target: ByteArray, onWrite: (start: Long) -> Unit = {}) =
        BackgroundBufferWriter(bufferSize = 1024, queueCapacity = 2) { start, array, off, len ->
            onWrite(start)
            array.copyInto(target, start.toInt(), off, off + len)
        }

    @Test(timeout = 10_000)
    fun writeSequential() {
        val source = Random(2).nextBytes(10_000)
        val target = ByteArray(source.size)
        val writer = createWriter(target)
        val chunk = ByteArray(300) // Reused like the framework does
        var position = 0
        while (position < source.size) {
            val size = minOf(chunk.size, source.size - position)
            source.copyInto(chunk, 0, position, position + size)
            writer.writeBuffer(position.toLong(), size, chunk)
            position += size
        }
        writer.close()
        assertArrayEquals(source, target)
    }

    /** Data larger than the buffer size is copied before the caller reuses the array. */
    @Test(timeout = 10_000)
    fun writeLargerThanBuffer() {
        val source = Random(3).nextBytes(5_000)
        val target = ByteArray(source.size)
        val writer = createWriter(target)
        val data = source.copyOf()
        writer.writeBuffer(0, data.size, data)
        data.fill(0)
        writer.close()
        assertArrayEquals(source, target)
    }
    @Test(timeout = 10_000)
    fun writeFlush() {
        val source = Random(4).nextBytes(500)
        val target = ByteArray(source.size)
        val writer = createWriter(target)
        writer.writeBuffer(0, source.size, source.copyOf())
        writer.flush()
        assertArrayEquals(source, target)
        writer.close()
    }

    /** A writing error is reported by flush and close. */
    @Test(timeout = 10_000)
    fun writeErrorReported() {
        val writer = createWriter(ByteArray(10_000)) { throw IOException("test") }
        writer.writeBuffer(0, 1500, ByteArray(1500))
        try {
            writer.flush()
            fail("IOException expected")
        } catch (e: IOException) {
            // Expected
        }
        try {
            writer.close()
            fail("IOException expected")
        } catch (e: IOException) {
            // Expected
        }
    }
}