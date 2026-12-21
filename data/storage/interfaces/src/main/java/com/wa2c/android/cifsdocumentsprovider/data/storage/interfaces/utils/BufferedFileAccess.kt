package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import java.io.IOException

/**
 * Buffered reading and writing for a file.
 * Keeps the file size and the read buffer consistent when reading and writing are mixed.
 * NOTE: Not thread safe. Must be called from the callback thread of the file.
 */
class BufferedFileAccess(
    /** Get the file size on open */
    private val getInitialSize: () -> Long,
    /** Create a reader for the file size */
    private val createReader: (fileSize: Long) -> BackgroundBufferReader,
    /** Create a writer */
    private val createWriter: () -> BackgroundBufferWriter,
    /** Called after the writer is closed */
    private val onWriterClosed: () -> Unit = {},
) {
    private var reader: BackgroundBufferReader? = null
    private var writer: BackgroundBufferWriter? = null
    private var currentSize: Long? = null

    /** The first writing error. All the following operations fail, because the written data is incomplete. */
    private var writeError: Exception? = null

    /** File size including the written data */
    val size: Long
        get() = currentSize ?: getInitialSize().also { currentSize = it }

    /**
     * Read data. The written data is flushed before reading.
     */
    fun read(position: Long, readSize: Int, data: ByteArray): Int {
        throwIfError()
        closeWriter()
        val r = reader ?: createReader(size).also {
            reader = it
            logD("Reader created")
        }
        return r.readBuffer(position, readSize, data)
    }

    /**
     * Write data. The read buffer is discarded, because it becomes old.
     */
    fun write(position: Long, writeSize: Int, data: ByteArray): Int {
        throwIfError()
        val fileSize = size
        closeReader()
        val w = writer ?: createWriter().also {
            writer = it
            logD("Writer created")
        }
        val length = checkError { w.writeBuffer(position, writeSize, data) }
        currentSize = maxOf(fileSize, position + length)
        return length
    }

    /**
     * Wait until all the data is written.
     * @throws IOException if writing failed.
     */
    fun flush() {
        throwIfError()
        writer?.let { checkError { it.flush() } }
    }

    /**
     * Write the remaining data and close.
     * @throws IOException if writing failed.
     */
    fun close() {
        try {
            closeReader()
        } finally {
            closeWriter()
        }
    }

    private fun closeReader() {
        reader?.let {
            reader = null
            it.close()
            logD("Reader released")
        }
    }

    private fun closeWriter() {
        writer?.let {
            writer = null
            checkError {
                try {
                    it.close()
                } finally {
                    onWriterClosed()
                    logD("Writer released")
                }
            }
        }
    }

    private fun <T> checkError(process: () -> T): T {
        return try {
            process()
        } catch (e: Exception) {
            if (writeError == null) writeError = e
            throw e
        }
    }

    private fun throwIfError() {
        writeError?.let { throw IOException(it.message, it) }
    }

}
