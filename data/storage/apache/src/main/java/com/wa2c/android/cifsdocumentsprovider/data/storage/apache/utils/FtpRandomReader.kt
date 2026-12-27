package com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils

import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import org.apache.commons.vfs2.provider.ftp.FtpClient
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min

/**
 * Random access reader for FTP.
 * RandomAccessContent of VFS disconnects and logs in again for each seek, so it is very slow.
 * This keeps the connection and restarts only the transfer.
 */
internal class FtpRandomReader(
    /** File path on the server */
    private val path: String,
    private val fileSize: Long,
    private val getClient: () -> FtpClient,
    /** Return the client after use */
    private val putClient: (FtpClient) -> Unit,
    private val transferLimiter: TransferLimiter,
) : RandomReader {

    /**
     * Keeps only one unfinished transfer for each server, except for readers in use at the same time.
     * Some servers do not send data if there are several transfers whose data is not received.
     */
    class TransferLimiter {
        private var current: FtpRandomReader? = null

        /** Finish the transfer of the other reader. */
        fun start(reader: FtpRandomReader) {
            val previous = synchronized(this) { current.also { current = reader } }
            if (previous !== reader) previous?.pause()
        }

        fun remove(reader: FtpRandomReader) {
            synchronized(this) { if (current === reader) current = null }
        }
    }

    private val lock = ReentrantLock()

    private var client: FtpClient? = null
    private var stream: InputStream? = null
    private var streamPosition = 0L

    /** Recently used blocks */
    private val blocks = object : LinkedHashMap<Long, ByteArray>(MAX_BLOCKS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean = size > MAX_BLOCKS
    }

    /**
     * Finish the transfer. It is restarted on the next reading.
     * If this is in use, do nothing: two readers must not wait for each other.
     */
    private fun pause() {
        if (!lock.tryLock()) return
        try {
            finishTransfer()
        } finally {
            lock.unlock()
        }
    }

    override fun read(position: Long, data: ByteArray, size: Int) = lock.withLock {
        var offset = 0
        while (offset < size) {
            val current = position + offset
            val block = getBlock(current / BLOCK_SIZE)
            val blockOffset = (current % BLOCK_SIZE).toInt()
            val length = min(size - offset, block.size - blockOffset)
            if (length <= 0) throw EOFException("End of file: $current")
            block.copyInto(data, offset, blockOffset, blockOffset + length)
            offset += length
        }
    }

    private fun getBlock(index: Long): ByteArray {
        blocks[index]?.let { return it }
        val start = index * BLOCK_SIZE
        val length = min(BLOCK_SIZE.toLong(), fileSize - start).toInt()
        if (length <= 0) throw EOFException("End of file: $start")
        return try {
            readBlock(start, length)
        } catch (e: IOException) {
            // The server may have closed the connection, e.g. reading was paused for a long time.
            logW(e)
            disconnect()
            readBlock(start, length)
        }.also { blocks[index] = it }
    }

    private fun readBlock(start: Long, length: Int): ByteArray {
        val input = openStream(start)
        val block = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val size = input.read(block, offset, length - offset)
            if (size < 0) throw EOFException("Unexpected end of file: $streamPosition")
            offset += size
            streamPosition += size
        }
        return block
    }

    /**
     * Get the stream at the position.
     */
    private fun openStream(position: Long): InputStream {
        stream?.let {
            if (position in streamPosition..(streamPosition + MAX_SKIP_SIZE) && skip(it, position)) return it
            finishTransfer()
        }
        transferLimiter.start(this)
        val c = client ?: getClient().also { client = it }
        return (c.retrieveFileStream(path, position) ?: throw IOException("Failed to read: ${c.replyString}")).also {
            logD("Transfer started: position=$position")
            stream = it
            streamPosition = position
        }
    }

    /**
     * Read and discard the data to the position. It is faster than restarting the transfer if near.
     */
    private fun skip(input: InputStream, position: Long): Boolean {
        val buffer = ByteArray(SKIP_BUFFER_SIZE)
        while (streamPosition < position) {
            val size = input.read(buffer, 0, min(buffer.size.toLong(), position - streamPosition).toInt())
            if (size < 0) return false
            streamPosition += size
        }
        return true
    }

    /**
     * Finish the transfer and keep the connection.
     */
    private fun finishTransfer() {
        val input = stream ?: return
        stream = null
        try {
            // Closing the data connection aborts the transfer. The server returns only one reply (e.g. 426 or 226),
            // which must be received before the next command. The result does not matter.
            input.close()
            client?.completePendingCommand()
        } catch (e: IOException) {
            logW(e)
            disconnect()
        }
    }

    /**
     * Discard the connection. A new connection is created on the next reading.
     */
    private fun disconnect() {
        try { stream?.close() } catch (e: IOException) { logW(e) }
        stream = null
        client?.let {
            client = null
            try { if (it.isConnected) it.disconnect() } catch (e: IOException) { logW(e) }
        }
    }

    override fun close() = lock.withLock {
        transferLimiter.remove(this)
        blocks.clear()
        finishTransfer()
        client?.also {
            client = null
            putClient(it)
        }
        Unit
    }

    companion object {
        /** The same size as the maximum reading size of the system */
        const val BLOCK_SIZE = 128 * 1024
        /** 2MB for each file */
        const val MAX_BLOCKS = 16
        const val MAX_SKIP_SIZE = 256 * 1024
        private const val SKIP_BUFFER_SIZE = 32 * 1024
    }
}
