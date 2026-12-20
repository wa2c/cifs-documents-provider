/*
 * MIT License
 *
 * Copyright (c) 2021 wa2c
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.utils.logE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import kotlin.coroutines.CoroutineContext

/**
 * BackgroundBufferWriter
 */
class BackgroundBufferWriter(
    /** Buffer unit size */
    private val bufferSize: Int = DEFAULT_BUFFER_SIZE,
    /** Buffer queue capacity  */
    queueCapacity: Int = DEFAULT_CAPACITY,
    /** Coroutine context */
    override val coroutineContext: CoroutineContext = Dispatchers.IO + SupervisorJob(),
    /** Background writing */
    private val writeBackground: suspend CoroutineScope.(start: Long, array: ByteArray, off: Int, len: Int) -> Unit
): CoroutineScope, Closeable {
    /** Data buffer queue */
    private val dataBufferQueue = ArrayBlockingQueue<WriteDataBuffer>(queueCapacity)
    /** Current data buffer */
    private var currentBuffer: WriteDataBuffer? = null

    /** The first error in background writing. Reported by the following write, flush or close. */
    @Volatile
    private var writeError: Throwable? = null
    /**
     * Writing cycle task
     */
    private val writingCycleTask = launch {
        logD("[CYCLE] Begin: bufferSize=$bufferSize")
        while (isActive) {
            val dataBuffer = dataBufferQueue.take()
            val flushSignal = dataBuffer.flushSignal
            when {
                dataBuffer.isEndOfData -> break
                flushSignal != null -> flushSignal.complete(Unit)
                writeError != null -> {
                    // Skip writing after an error (keep taking so as not to block the producer)
                }
                else -> {
                    try {
                        logD("[CYCLE] Write: position=${dataBuffer.position}, length=${dataBuffer.length}")
                        writeBackground(dataBuffer.position, dataBuffer.data.array(), 0, dataBuffer.length)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logE(e)
                        writeError = e
                    }
                }
            }
        }
        logD("[CYCLE] End")
    }

    /**
     * Write buffer
     * @param writePosition Absolute data position.
     * @param writeSize Write data size.
     * @param writeData Data to write. Copied, because the caller reuses it after return.
     * @throws IOException if a previous background writing failed.
     */
    fun writeBuffer(writePosition: Long, writeSize: Int, writeData: ByteArray): Int {
        throwIfError()

        // Queue the current buffer if not continuous or not enough space
        currentBuffer?.let {
            if (it.endPosition != writePosition || it.data.remaining() < writeSize) {
                dataBufferQueue.put(it)
                currentBuffer = null
            }
        }

        if (writeSize > bufferSize) {
            // Larger than the buffer size
            val data = ByteBuffer.allocate(writeSize).put(writeData, 0, writeSize)
            dataBufferQueue.put(WriteDataBuffer(writePosition, data))
        } else {
            val buffer = currentBuffer
                ?: WriteDataBuffer(writePosition, ByteBuffer.allocate(bufferSize)).also { currentBuffer = it }
            buffer.data.put(writeData, 0, writeSize)
        }

        return writeSize
    }
    /**
     * Wait until all buffered data is written.
     * @throws IOException if background writing failed.
     */
    fun flush() {
        throwIfError()
        if (!writingCycleTask.isActive) return
        currentBuffer?.let {
            currentBuffer = null
            dataBufferQueue.put(it)
        }
        val signal = CompletableDeferred<Unit>()
        dataBufferQueue.put(WriteDataBuffer.flush(signal))
        runBlocking { signal.await() }
        throwIfError()
    }

    /**
     * Close (write all buffered data)
     * @throws IOException if background writing failed.
     */
    override fun close() {
        logD("close")
        if (writingCycleTask.isActive) {
            currentBuffer?.let {
                // Put current buffer to queue
                currentBuffer = null
                dataBufferQueue.put(it)
            }
            // Put end flag to queue
            dataBufferQueue.put(WriteDataBuffer.endOfData)
            runBlocking { writingCycleTask.join() }
            logD("writingCycleTask completed")
        }
        cancel()
        throwIfError()
    }

    private fun throwIfError() {
        writeError?.let { throw it as? IOException ?: IOException(it) }
    }

    /**
     * Data buffer
     */
    class WriteDataBuffer(
        /** Data absolute start position */
        val position: Long,
        /** Data buffer */
        val data: ByteBuffer,
        /** Signal for flush */
        val flushSignal: CompletableDeferred<Unit>? = null,
    ) {
        /** Data length */
        val length: Int
            get() = data.position()

        /** End position */
        val endPosition: Long
            get() = position + length

        /** True if this is end of data. */
        val isEndOfData: Boolean
            get() = position == END_OF_DATA_POSITION

        companion object {
            private const val END_OF_DATA_POSITION = -1L
            private const val FLUSH_POSITION = -2L

            /** End flag data */
            val endOfData = WriteDataBuffer(END_OF_DATA_POSITION, ByteBuffer.allocate(0))

            /** Flush request data */
            fun flush(signal: CompletableDeferred<Unit>) = WriteDataBuffer(FLUSH_POSITION, ByteBuffer.allocate(0), signal)
        }
    }

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 1024 * 1024
        private const val DEFAULT_CAPACITY = 5
    }

}