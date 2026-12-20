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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.math.min

/**
 * BackgroundBufferReader
 */
class BackgroundBufferReader(
    /** Whole data Size */
    private val streamSize: Long,
    /** Buffer unit size */
    private val bufferSize: Int = DEFAULT_BUFFER_SIZE,
    /** Buffer queue capacity  */
    private val queueCapacity: Int = DEFAULT_CAPACITY,
    /** Coroutine context (SupervisorJob: a failed read must not stop the reading cycle) */
    override val coroutineContext: CoroutineContext = Dispatchers.IO + SupervisorJob(),
    /** Background reading */
    private val readBackgroundAsync: CoroutineScope.(start: Long, array: ByteArray, off: Int, len: Int) -> Int
): Closeable, CoroutineScope {

    /** Data buffer queue */
    private val dataBufferQueue = ArrayBlockingQueue<QueueItem>(queueCapacity)
    /** Current data buffer */
    private var currentDataBuffer: DataBuffer? = null

    /**
     * Reset request.
     * The generation is compared instead of the position, so that a reset to the same position is not ignored.
     */
    @Volatile
    private var resetRequest = ResetRequest(generation = 0, position = 0)
    /**
     * Reading cycle task
     */
    private val readingCycleTask = launch {
        logD("[CYCLE] Begin: streamSize=$streamSize, bufferSize=$bufferSize")
        var generation = 0L
        var currentCyclePosition = 0L

        while (isActive) {
            try {
                // Check reset request
                val request = resetRequest
                if (request.generation != generation) {
                    logD("[CYCLE] Reset: generation=${request.generation}, position=${request.position}")
                    resetQueue()
                    generation = request.generation
                    currentCyclePosition = request.position
                }

                // Check size
                val remainStreamSize = streamSize - currentCyclePosition
                if (remainStreamSize <= 0) {
                    dataBufferQueue.put(QueueItem(generation, null))
                    continue
                }

                // Read buffer
                val readSize = min(remainStreamSize, bufferSize.toLong()).toInt()
                logD("[CYCLE] Read: generation=$generation, currentPosition=$currentCyclePosition, readSize=$readSize")
                val task = readAsync(currentCyclePosition, readSize)
                currentCyclePosition += readSize
                dataBufferQueue.put(QueueItem(generation, task))
            } catch (e: Exception) {
                logE(e)
            }
        }

        logD("[CYCLE] End: generation=$generation, currentCyclePosition=$currentCyclePosition")
    }

    /**
     * Read from the storage.
     * @param streamPosition Absolute data position.
     * @param readSize Read data size.
     */
    private fun readAsync(streamPosition: Long, readSize: Int): Deferred<DataBuffer> {
        return async {
            val data = ByteArray(readSize)
            var length = 0
            // Read until the buffer is filled or the end of file.
            while (length < readSize) {
                val size = readBackgroundAsync(streamPosition + length, data, length, readSize - length)
                if (size <= 0) break
                length += size
            }
            DataBuffer(streamPosition, length, readSize, data)
        }
    }
    /**
     * Read buffer.
     * @param readPosition Absolute data position.
     * @param readSize Required read data size.
     * @param readData For saving reading data.
     * @return Read size. Less than readSize at the end of file.
     * @throws IOException if reading failed.
     */
    fun readBuffer(readPosition: Long, readSize: Int, readData: ByteArray): Int {
        if (readData.isEmpty() || readSize <= 0 || readPosition >= streamSize) return 0
        // NOTE: readSize may be larger than the file size
        val maxSize = min(min(readSize, readData.size).toLong(), streamSize - readPosition).toInt()

        var readOffset = 0
        while (readOffset < maxSize) {
            val streamPosition = readPosition + readOffset
            val c = getNextDataBuffer() ?: break // End of stream

            if (streamPosition < c.streamPosition || streamPosition > c.endStreamPosition) {
                // Not in the buffer (seek)
                logD("[READ] Reset: streamPosition=$streamPosition, bufferPosition=${c.streamPosition}")
                resetCycle(streamPosition)
                continue
            }

            if (streamPosition == c.endStreamPosition) {
                // End of the buffer
                if (c.length < c.requestedSize) break // Short read: end of file
                currentDataBuffer = null
                continue
            }

            val bufferOffset = (streamPosition - c.streamPosition).toInt()
            val size = min(c.length - bufferOffset, maxSize - readOffset)
            c.data.copyInto(readData, readOffset, bufferOffset, bufferOffset + size)
            readOffset += size
        }
        return readOffset
    }

    /**
     * Get the next data buffer of the current generation.
     * @return Data buffer, or null if the end of the stream.
     * @throws IOException if reading failed.
     */
    private fun getNextDataBuffer(): DataBuffer? {
        currentDataBuffer?.let { return it }

        val generation = resetRequest.generation
        while (true) {
            val item = dataBufferQueue.poll(QUEUE_POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (item == null) {
                // Avoid waiting forever if the reading cycle is stopped.
                if (!readingCycleTask.isActive) throw IOException("Reader is closed.")
                continue
            }
            if (item.generation != generation) {
                // Old item before the reset
                item.task?.cancel()
                continue
            }
            val task = item.task ?: return null // End of stream

            val buffer = try {
                runBlocking { task.await() }
            } catch (e: IOException) {
                throw e
            } catch (e: CancellationException) {
                throw IOException("Reading is cancelled.", e)
            } catch (e: Exception) {
                throw IOException(e)
            }
            logD("Next buffer: startPosition=${buffer.streamPosition}, length=${buffer.length}")
            currentDataBuffer = buffer
            return buffer
        }
    }
    /**
     * Reset cycle position
     */
    private fun resetCycle(position: Long) {
        resetRequest = ResetRequest(resetRequest.generation + 1, position)
        currentDataBuffer = null
    }

    /**
     * Reset queue
     */
    private fun resetQueue() {
        dataBufferQueue.forEach { it.task?.cancel() }
        dataBufferQueue.clear()
    }

    /**
     * Close
     */
    override fun close() {
        logD("close")
        readingCycleTask.cancel()
        resetQueue() // Release the cycle task waiting for the queue
        currentDataBuffer = null
        cancel() // Cancel all remaining read tasks
    }

    /** Reset request */
    private class ResetRequest(
        val generation: Long,
        val position: Long,
    )

    /** Queue item */
    private class QueueItem(
        /** Generation of the reset request */
        val generation: Long,
        /** Read task, or null if the end of the stream */
        val task: Deferred<DataBuffer>?,
    )
    /** Data buffer */
    private class DataBuffer(
        /** Data absolute start position */
        val streamPosition: Long,
        /** Data length */
        val length: Int,
        /** Requested data length */
        val requestedSize: Int,
        /** Data buffer */
        val data: ByteArray,
    ) {
        /** Data absolute end position */
        val endStreamPosition: Long = streamPosition + length
    }

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 1024 * 1024
        private const val DEFAULT_CAPACITY = 5
        private const val QUEUE_POLL_TIMEOUT_MS = 500L

        /** Buffer unit size for thumbnails (mostly only the file header is read) */
        private const val THUMBNAIL_BUFFER_SIZE = 128 * 1024
        /** Buffer queue capacity for thumbnails */
        private const val THUMBNAIL_CAPACITY = 2

        /**
         * Create a reader.
         * @param isThumbnail True to use small buffers for thumbnail loading.
         */
        fun create(
            streamSize: Long,
            isThumbnail: Boolean,
            readBackgroundAsync: CoroutineScope.(start: Long, array: ByteArray, off: Int, len: Int) -> Int,
        ): BackgroundBufferReader {
            return if (isThumbnail) {
                BackgroundBufferReader(
                    streamSize = streamSize,
                    bufferSize = THUMBNAIL_BUFFER_SIZE,
                    queueCapacity = THUMBNAIL_CAPACITY,
                    readBackgroundAsync = readBackgroundAsync,
                )
            } else {
                BackgroundBufferReader(streamSize = streamSize, readBackgroundAsync = readBackgroundAsync)
            }
        }
    }
}