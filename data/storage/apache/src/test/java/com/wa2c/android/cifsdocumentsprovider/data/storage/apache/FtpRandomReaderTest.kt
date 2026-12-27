package com.wa2c.android.cifsdocumentsprovider.data.storage.apache

import com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils.FtpRandomReader
import com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils.FtpRandomReader.Companion.BLOCK_SIZE
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.vfs2.provider.ftp.FtpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.random.Random

class FtpRandomReaderTest {

    private val file = Random(1).nextBytes(BLOCK_SIZE * 40 + 123)
    private var connectCount = 0
    private var returnCount = 0
    private val transfers: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    /** Number of failures of the following readings */
    private var failureCount = 0
    /** File size on the server */
    private var serverSize = file.size

    private val openTransfers: MutableSet<FtpClient> = ConcurrentHashMap.newKeySet()
    private var onTransfer: () -> Unit = { assertEquals(1, openTransfers.size) }

    private inner class FakeClient : FtpClient {
        private var connected = true
        private var pending = false

        override fun retrieveFileStream(relPath: String, restartOffset: Long): InputStream {
            check(connected && !pending) { "The previous transfer is not completed." }
            pending = true
            openTransfers.add(this)
            onTransfer()
            transfers.add(restartOffset)
            var position = restartOffset.toInt()
            return object : InputStream() {
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (failureCount > 0) { failureCount--; throw IOException("closed") }
                    if (position >= serverSize) return -1
                    val size = minOf(len, serverSize - position, 5000) // short read
                    file.copyInto(b, off, position, position + size)
                    position += size
                    return size
                }
            }
        }

        override fun completePendingCommand(): Boolean {
            check(pending)
            pending = false
            openTransfers.remove(this)
            return false // 426
        }

        override fun isConnected() = connected
        override fun disconnect() { connected = false; openTransfers.remove(this) }
        override fun getReplyString() = ""
        override fun abort() = throw UnsupportedOperationException()
        override fun appendFileStream(relPath: String): OutputStream = throw UnsupportedOperationException()
        override fun deleteFile(relPath: String) = throw UnsupportedOperationException()
        override fun hasFeature(feature: String) = throw UnsupportedOperationException()
        override fun listFiles(relPath: String): Array<FTPFile> = throw UnsupportedOperationException()
        override fun makeDirectory(relPath: String) = throw UnsupportedOperationException()
        override fun removeDirectory(relPath: String) = throw UnsupportedOperationException()
        override fun rename(from: String, to: String) = throw UnsupportedOperationException()
        override fun retrieveFileStream(relPath: String): InputStream = throw UnsupportedOperationException()
        override fun storeFileStream(relPath: String): OutputStream = throw UnsupportedOperationException()
    }

    private val limiter = FtpRandomReader.TransferLimiter()

    private fun createReader() = FtpRandomReader(
        path = "/file",
        fileSize = file.size.toLong(),
        getClient = { connectCount++; FakeClient() },
        putClient = { returnCount++; openTransfers.remove(it) },
        transferLimiter = limiter,
    )

    private val reader = createReader()

    private fun assertRead(position: Int, size: Int, reader: FtpRandomReader = this.reader) {
        val data = ByteArray(size)
        reader.read(position.toLong(), data, size)
        assertArrayEquals(file.copyOfRange(position, position + size), data)
    }

    @Test
    fun sequential_isOneTransfer() {
        for (position in file.indices step 100_000) assertRead(position, minOf(100_000, file.size - position))
        assertEquals(listOf(0L), transfers)
        reader.close()
        assertEquals(1, returnCount)
    }

    @Test
    fun random_keepsConnection() {
        val random = Random(2)
        repeat(200) {
            val position = random.nextInt(file.size)
            assertRead(position, minOf(random.nextInt(1, 300_000), file.size - position))
        }
        assertEquals(1, connectCount)
    }

    @Test
    fun nearForwardAndRecentBlocks_doNotRestart() {
        assertRead(0, 10)
        assertRead(BLOCK_SIZE * 3, 10) // skip
        assertRead(5, 10) // recent
        assertRead(BLOCK_SIZE * 4, 10)
        assertEquals(listOf(0L), transfers)
        assertRead(BLOCK_SIZE * 20, 10)
        assertEquals(listOf(0L, BLOCK_SIZE * 20L), transfers)
    }

    @Test
    fun disconnected_isRetriedOnce() {
        assertRead(0, 10)
        failureCount = 1
        assertRead(BLOCK_SIZE, BLOCK_SIZE)
        assertEquals(2, connectCount)
        failureCount = 2
        assertThrows(IOException::class.java) { assertRead(BLOCK_SIZE * 2, 10) }
        assertRead(BLOCK_SIZE * 2, 10)
    }

    @Test
    fun severalFiles_haveOneTransfer() {
        val readers = List(5) { createReader() }
        for (block in 0 until 20) readers.forEach { assertRead(block * BLOCK_SIZE, 1000, it) }
        assertEquals(5, connectCount)
        readers.forEach { it.close() }
        assertEquals(5, returnCount)
    }

    @Test(timeout = 20_000)
    fun parallelReaders_doNotDeadlock() {
        onTransfer = { }
        val errors = ConcurrentLinkedQueue<Throwable>()
        List(4) { n ->
            thread {
                try {
                    val reader = createReader()
                    val random = Random(n)
                    repeat(300) { assertRead(random.nextInt(file.size - 100), 100, reader) }
                    reader.close()
                } catch (e: Throwable) {
                    errors.add(e)
                }
            }
        }.forEach { it.join() }
        assertEquals(emptyList<Throwable>(), errors.toList())
        assertEquals(0, openTransfers.size)
    }

    @Test
    fun shrunkFile_isError() {
        serverSize = 1000
        assertThrows(IOException::class.java) { assertRead(0, 2000) }
    }
}
