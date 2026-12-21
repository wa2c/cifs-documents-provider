package com.wa2c.android.cifsdocumentsprovider.data.storage.smbj

import android.os.ProxyFileDescriptorCallback
import android.system.ErrnoException
import com.hierynomus.smbj.share.File
import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.checkAccessMode
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.processFileIo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlin.coroutines.CoroutineContext

/**
 * Proxy File Callback for SMBJ (Normal IO)
 */
class SmbjProxyFileCallbackSafe(
    private val file: File,
    private val accessMode: AccessMode,
    private val onFileRelease: suspend () -> Unit,
) : ProxyFileDescriptorCallback(), CoroutineScope {

    override val coroutineContext: CoroutineContext = Dispatchers.IO + Job()

    /** File size including the written data */
    private var fileSize: Long? = null

    private fun getSize(): Long {
        return fileSize ?: file.fileInformation.standardInformation.endOfFile.also { fileSize = it }
    }

    @Throws(ErrnoException::class)
    override fun onGetSize(): Long {
        return processFileIo(coroutineContext) { getSize() }
    }

    @Throws(ErrnoException::class)
    override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
        return processFileIo(coroutineContext) {
            // if End-Of-File (-1) then return 0 bytes read
            maxOf(0,file.read(data, offset, 0, size))
        }
    }

    @Throws(ErrnoException::class)
    override fun onWrite(offset: Long, size: Int, data: ByteArray): Int {
        return processFileIo(coroutineContext) {
            checkAccessMode(accessMode)
            val currentSize = getSize()
            val position = accessMode.getWritePosition(offset, currentSize)
            file.write(data, position, 0, size).toInt().also {
                fileSize = maxOf(currentSize, position + it)
            }
        }
    }
    
    @Throws(ErrnoException::class)
    override fun onFsync() {
        // Nothing to do
    }

    @Throws(ErrnoException::class)
    override fun onRelease() {
        logD("onRelease: ${file.uncPath}")
        processFileIo(coroutineContext) {
            logD("release begin")
            onFileRelease()
            logD("release end")
        }
    }
}
