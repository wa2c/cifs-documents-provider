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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

    private var outputAccess: SmbRandomAccessFile? = null

    /**
     * Handles for reading. They are reused, because opening a file for each buffer is slow.
     * Each one is used by one reading at a time, because it has the file pointer.
     */
    private val readHandles = ConcurrentLinkedQueue<SmbRandomAccessFile>()

    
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
            BackgroundBufferReader(fileSize, READ_BUFFER_SIZE) { start, array, off, len ->
                useReadHandle { access ->
                    access.seek(start)
                    access.read(array, off, len)
                }
            }
        },
        createWriter = {
            BackgroundBufferWriter { start, array, off, len ->
                (outputAccess ?: smbFile.openRandomAccess(accessMode.smbMode, sharing).also { outputAccess = it }).let { access ->
                    access.seek(start)
                    access.write(array, off, len)
                }
            }
        },
        onWriterClosed = {
            val output = outputAccess
            outputAccess = null
            output?.close()
        },
    )

    private fun <T> useReadHandle(process: (SmbRandomAccessFile) -> T): T {
        val handle = readHandles.poll() ?: smbFile.openRandomAccess(AccessMode.R.smbMode, sharing)
        val result = try {
            process(handle)
        } catch (e: Exception) {
            // It may be broken.
            closeHandle(handle)
            throw e
        }
        readHandles.add(handle)
        if (isReleased) closeReadHandles() // Released while reading
        return result
    }

    private fun closeReadHandles() {
        while (true) {
            closeHandle(readHandles.poll() ?: break)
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
                    closeReadHandles()
                    onFileRelease()
                }
            }
        } catch (e: Exception) {
            logE(e) // The caller cannot receive the error of release.
        }
    }

    companion object {
        /** Buffer size for reading */
        private const val READ_BUFFER_SIZE = 128 * 1024
    }

}
