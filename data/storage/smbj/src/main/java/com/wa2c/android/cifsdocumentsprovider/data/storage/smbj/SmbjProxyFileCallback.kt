package com.wa2c.android.cifsdocumentsprovider.data.storage.smbj

import android.os.ProxyFileDescriptorCallback
import android.system.ErrnoException
import com.hierynomus.smbj.share.File
import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.utils.logE
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.BackgroundBufferReader
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.BackgroundBufferWriter
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.BufferedFileAccess
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.checkAccessMode
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.processFileIo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/**
 * Proxy File Callback for SMBJ (Buffering IO)
 */
class SmbjProxyFileCallback(
    private val file: File,
    private val accessMode: AccessMode,
    private val onFileRelease: suspend () -> Unit,
) : ProxyFileDescriptorCallback(), CoroutineScope {

    override val coroutineContext: CoroutineContext = Dispatchers.IO + Job()

    private val access = BufferedFileAccess(
        getInitialSize = { file.fileInformation.standardInformation.endOfFile },
        createReader = { fileSize ->
            // A buffer is read by one request. Several requests for a buffer make the reading after seeking slow.
            BackgroundBufferReader(fileSize, SmbjClient.READ_BUFFER_SIZE) { start, array, off, len ->
                file.read(array, start, off, len)
            }
        },
        createWriter = {
            BackgroundBufferWriter { start, array, off, len ->
                val size = file.write(array, start, off, len)
                if (size != len.toLong()) throw IOException("Incomplete writing: $size / $len")
            }
        },
    )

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
        // Write the buffered data, and report the writing error if any.
        processFileIo(coroutineContext) { access.flush() }
    }

    override fun onRelease() {
        logD("onRelease: ${file.uncPath}")
        try {
            processFileIo(coroutineContext) {
                try {
                    access.close()
                } finally {
                    onFileRelease()
                }
            }
        } catch (e: Exception) {
            logE(e) // The caller cannot receive the error of release.
        }
    }

}
