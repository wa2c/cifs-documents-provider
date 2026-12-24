/*
 * Copyright 2017 Google Inc.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.wa2c.android.cifsdocumentsprovider.data.storage.jcifsng

import android.os.ProxyFileDescriptorCallback
import android.system.ErrnoException
import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.utils.logE
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.BackgroundBufferReader
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.BackgroundBufferWriter
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.BufferedFileAccess
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.checkAccessMode
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.processFileIo
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile
import jcifs.smb.SmbTreeHandleInternal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext

/**
 * Proxy File Callback for jCIFS-ng (Buffering IO)
 */
internal class JCifsNgProxyFileCallback(
    private val smbFile: SmbFile,
    private val accessMode: AccessMode,
    private val onFileRelease: suspend () -> Unit,
) : ProxyFileDescriptorCallback(), CoroutineScope {

    override val coroutineContext: CoroutineContext = Dispatchers.IO + Job()

    /**
     * Handles for reading. They are reused, because opening a file for each buffer is slow.
     * Each one is used by one reading at a time, because it has the file pointer.
     */
    private val readHandles = ConcurrentLinkedQueue<SmbRandomAccessFile>()

    /**
     * Handles for writing. A buffer is written by several requests in parallel, because a request waits for the response.
     * Each one is used by one writing at a time, as the reading ones.
     */
    private val writeHandles = ConcurrentLinkedQueue<SmbRandomAccessFile>()

    /** Limit of the parallel writing requests */
    private val writeLimit = Semaphore(WRITE_PARALLEL_COUNT)

    @Volatile
    private var isReleased = false

    /**
     * Allow all the other handles, as the default of JCIFS-ng.
     * A writable file has separate handles for reading and writing, and a file may be read while it is written in this app.
     */
    private val sharing = SmbFile.FILE_SHARE_READ or SmbFile.FILE_SHARE_WRITE or SmbFile.FILE_SHARE_DELETE

    private val access = BufferedFileAccess(
        // SmbFile caches the attributes got on open, so the length may be old if the previous writing was not completed then.
        getInitialSize = { if (accessMode.isTruncate) 0L else SmbFile(smbFile.locator.url, smbFile.context).use { it.length() } },
        createReader = { fileSize ->
            // A small buffer makes the reading after seeking fast. (A large one is read by many requests one after another.)
            BackgroundBufferReader(fileSize, getReadBufferSize()) { start, array, off, len ->
                useHandle(readHandles, AccessMode.R.smbMode) { access ->
                    access.seek(start)
                    access.read(array, off, len)
                }
            }
        },
        createWriter = {
            BackgroundBufferWriter { start, array, off, len ->
                // If one fails, the others are cancelled and the error is thrown.
                coroutineScope {
                    for (partOffset in 0 until len step WRITE_PART_SIZE) {
                        launch {
                            writeLimit.withPermit {
                                useHandle(writeHandles, accessMode.smbMode) { access ->
                                    access.seek(start + partOffset)
                                    access.write(array, off + partOffset, minOf(WRITE_PART_SIZE, len - partOffset))
                                }
                            }
                        }
                    }
                }
            }
        },
        onWriterClosed = {
            closeHandles(writeHandles)
        },
    )

    /**
     * Get the reading buffer size, a multiple of the reading request size of JCIFS-ng.
     * JCIFS-ng reads a buffer by requests of the size one after another, so the remainder costs a request for a small data.
     * (e.g. 128 KB is read by 3 requests: 2 of about 64 KB and 1 of about 1 KB)
     */
    private fun getReadBufferSize(): Int {
        val requestSize = try {
            // SmbRandomAccessFile reads by this size. (SMB 2 or later)
            (smbFile.treeHandle as? SmbTreeHandleInternal)?.use { it.receiveBufferSize - READ_REQUEST_OVERHEAD }
        } catch (e: Exception) {
            logE(e)
            null
        }
        if (requestSize == null || requestSize <= 0) return READ_BUFFER_SIZE
        return maxOf(READ_BUFFER_SIZE / requestSize, 1) * requestSize
    }

    /**
     * Use a handle in the handles, or a new one if none. It is returned to the handles after use.
     */
    private fun <T> useHandle(handles: ConcurrentLinkedQueue<SmbRandomAccessFile>, mode: String, process: (SmbRandomAccessFile) -> T): T {
        val handle = handles.poll() ?: smbFile.openRandomAccess(mode, sharing)
        val result = try {
            process(handle)
        } catch (e: Exception) {
            // It may be broken.
            closeHandle(handle)
            throw e
        }
        handles.add(handle)
        if (isReleased) closeHandles(handles) // Released while using
        return result
    }

    private fun closeHandles(handles: ConcurrentLinkedQueue<SmbRandomAccessFile>) {
        while (true) {
            closeHandle(handles.poll() ?: break)
        }
    }

    private fun closeHandle(handle: SmbRandomAccessFile) {
        try {
            handle.close()
        } catch (e: Exception) {
            logE(e)
        }
    }

    @Throws(ErrnoException::class)
    override fun onGetSize(): Long {
        return processFileIo(coroutineContext) { access.size }
    }

    @Throws(ErrnoException::class)
    override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
        return processFileIo(coroutineContext) {
            access.read(offset, size, data)
        }
    }

    @Throws(ErrnoException::class)
    override fun onWrite(offset: Long, size: Int, data: ByteArray): Int {
        return processFileIo(coroutineContext) {
            checkAccessMode(accessMode)
            access.write(accessMode.getWritePosition(offset, access.size), size, data)
        }
    }

    @Throws(ErrnoException::class)
    override fun onFsync() {
        processFileIo(coroutineContext) { access.flush() }
    }

    override fun onRelease() {
        logD("onRelease")
        try {
            processFileIo(coroutineContext) {
                try {
                    access.close()
                } finally {
                    isReleased = true
                    closeHandles(readHandles)
                    closeHandles(writeHandles)
                    onFileRelease()
                }
            }
        } catch (e: Exception) {
            logE(e) // The caller cannot receive the error of release.
        }
    }

    companion object {
        /** Buffer size for reading (Adjusted to a multiple of the reading request size) */
        private const val READ_BUFFER_SIZE = 128 * 1024
        /** Difference between the receive buffer size and the reading request size in SmbRandomAccessFile of JCIFS-ng */
        private const val READ_REQUEST_OVERHEAD = 70
        /** Size of a writing request. A little smaller than the request size limit (64 KB) of JCIFS-ng, not to be split. */
        private const val WRITE_PART_SIZE = 60 * 1024
        /** Count of the parallel writing requests */
        private const val WRITE_PARALLEL_COUNT = 8
    }

}
