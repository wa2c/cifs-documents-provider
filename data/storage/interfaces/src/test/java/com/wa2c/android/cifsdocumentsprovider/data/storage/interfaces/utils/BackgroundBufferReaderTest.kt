package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

class BackgroundBufferReaderTest {

    private val source = Random(1).nextBytes(10_000)

    private fun createReader(
        streamSize: Long = source.size.toLong(),
        read: (start: Long, array: ByteArray, off: Int, len: Int) -> Int = ::readSource,
    ) = BackgroundBufferReader(
        streamSize = streamSize,
        bufferSize = 1024,
        queueCapacity = 2,
        readBackgroundAsync = { start, array, off, len -> read(start, array, off, len) },
    )

    private fun readSource(start: Long, array: ByteArray, off: Int, len: Int): Int {
        if (start >= source.size) return -1
        val size = minOf(len.toLong(), source.size - start).toInt()
        source.copyInto(array, off, start.toInt(), start.toInt() + size)
        return size
    }

    private fun BackgroundBufferReader.readAt(position: Long, size: Int): ByteArray {
        val data = ByteArray(size)
        val length = readBuffer(position, size, data)
        return data.copyOf(length)
    }

    private fun expected(position: Int, size: Int): ByteArray {
        return source.copyOfRange(position, minOf(position + size, source.size))
    }

    @Test(timeout = 10_000)
    fun readSequential() {
        createReader().use { reader ->
            var position = 0
            while (position < source.size) {
                assertArrayEquals(expected(position, 300), reader.readAt(position.toLong(), 300))
                position += 300
            }
            assertEquals(0, reader.readAt(source.size.toLong(), 300).size)
        }
    }

    @Test(timeout = 10_000)
    fun readRandom() {
        createReader().use { reader ->
            listOf(5000, 100, 9_900, 0, 3_000, 2_999).forEach { position ->
                assertArrayEquals(expected(position, 500), reader.readAt(position.toLong(), 500))
            }
        }
    }

    /** Seek back to the start position of the cycle after reading beyond the first buffer. */
    @Test(timeout = 10_000)
    fun readSeekToCycleStart() {
        createReader().use { reader ->
            assertArrayEquals(expected(0, 3_000), reader.readAt(0, 3_000))
            assertArrayEquals(expected(0, 500), reader.readAt(0, 500))
        }
    }
    /** A failed read is reported, and the following reads work. */
    @Test(timeout = 10_000)
    fun readErrorRecovery() {
        val failed = AtomicBoolean(false)
        createReader { start, array, off, len ->
            if (start == 2048L && failed.compareAndSet(false, true)) throw IOException("test")
            readSource(start, array, off, len)
        }.use { reader ->
            assertArrayEquals(expected(0, 2048), reader.readAt(0, 2048))
            try {
                reader.readAt(2048, 100)
                fail("IOException expected")
            } catch (e: IOException) {
                // Expected
            }
            assertArrayEquals(expected(2048, 100), reader.readAt(2048, 100))
        }
    }

    /** The actual file is shorter than the stream size. */
    @Test(timeout = 10_000)
    fun readShortFile() {
        createReader(streamSize = 12_000).use { reader ->
            assertArrayEquals(expected(9_500, 1000), reader.readAt(9_500, 1000))
            assertEquals(0, reader.readAt(10_500, 1000).size)
        }
    }

    @Test(timeout = 10_000)
    fun readAfterClose() {
        val reader = createReader()
        reader.close()
        try {
            reader.readAt(0, 100)
            fail("IOException expected")
        } catch (e: IOException) {
            // Expected
        }
    }
}