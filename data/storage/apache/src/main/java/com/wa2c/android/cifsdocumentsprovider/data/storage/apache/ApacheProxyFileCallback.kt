package com.wa2c.android.cifsdocumentsprovider.data.storage.apache

import android.os.ProxyFileDescriptorCallback
import android.system.ErrnoException
import com.wa2c.android.cifsdocumentsprovider.common.exception.StorageException
import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.utils.logE
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.common.values.BUFFER_SIZE
import com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils.RandomReader
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.checkAccessMode
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.processFileIo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.apache.commons.vfs2.FileObject
import org.apache.commons.vfs2.RandomAccessContent
import org.apache.commons.vfs2.util.RandomAccessMode
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Proxy File Callback for sequential access.
 *
 * NOTE: VFS manages the opened streams by thread, so they must be opened and closed on the same thread.
 * Therefore the processes run on the callback thread without switching the dispatcher.
 */
internal class ApacheProxyFileCallback(
    private val fileObject: FileObject,
    private val accessMode: AccessMode,
    /** Create a reader for the file size. If null, RandomAccessContent of VFS is used. */
    private val createRandomReader: ((fileSize: Long) -> RandomReader)? = null,
    private val onFileRelease: suspend () -> Unit,
) : ProxyFileDescriptorCallback(), CoroutineScope {

    /** For closing readers in background */
    override val coroutineContext: CoroutineContext = Dispatchers.IO + Job()

    /** File size including the written data */
    private var currentSize: Long? = null

    private var reader: RandomAccessContent? = null

    private var randomReader: RandomReader? = null

    private var writer: OutputStream? = null

    /** The first writing error. All the following operations fail, because the written data is incomplete. */
    private var writeError: Exception? = null

    private fun getSize(): Long {
        return currentSize
            ?: (if (accessMode.isTruncate) 0L else fileObject.content.size).also { currentSize = it }
    }

    private fun closeReader() {
        listOfNotNull(reader, randomReader).forEach {
            reader = null
            randomReader = null
            launch {
                // close in background
                try { it.close() } catch (e: Exception) { logE(e) }
                logD("Reader released")
            }
        }
    }

    /**
     * Write the remaining data and close.
     */
    private fun closeWriter() {
        writer?.let {
            writer = null
            checkError { it.close() }
            logD("Writer released")
        }
    }

    private fun getReadAccess(fp: Long): RandomAccessContent {
        reader?.let {
            if (it.filePointer == fp) return it
            closeReader()
        }
        return fileObject.content.getRandomAccessContent(RandomAccessMode.READ).also {
            reader = it
            it.seek(fp)
        }
    }

    private fun getWriteAccess(): OutputStream {
        writer?.let { return it }
        closeReader()
        // Not append: overwrite the empty file
        return fileObject.content.getOutputStream(getSize() > 0, BUFFER_SIZE).also { writer = it }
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

    @Throws(ErrnoException::class)
    override fun onGetSize(): Long {
        return processFileIo(EmptyCoroutineContext) { getSize() }
    }

    @Throws(ErrnoException::class)
    override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
        return processFileIo(EmptyCoroutineContext) {
            throwIfError()
            closeWriter() // Write the remaining data before reading
            val readSize = minOf(size.toLong(), getSize() - offset).toInt()
            if (readSize <= 0) return@processFileIo 0
            if (createRandomReader != null) {
                (randomReader ?: createRandomReader(getSize()).also { randomReader = it }).read(offset, data, readSize)
            } else {
                getReadAccess(offset).readFully(data, 0, readSize)
            }
            readSize
        }
    }

    @Throws(ErrnoException::class)
    override fun onWrite(offset: Long, size: Int, data: ByteArray): Int {
        return processFileIo(EmptyCoroutineContext) {
            checkAccessMode(accessMode)
            throwIfError()
            // Apache VFS does not support random writing. Only writing to the end of the file is allowed.
            // Check before opening the stream, so as not to break the existing content.
            // https://commons.apache.org/proper/commons-vfs/filesystems.html
            val position = accessMode.getWritePosition(offset, getSize())
            if (position != getSize()) throw StorageException.Operation.RandomAccessNotPermitted()
            checkError { getWriteAccess().write(data, 0, size) }
            currentSize = position + size
            size
        }
    }

    @Throws(ErrnoException::class)
    override fun onFsync() {
        processFileIo(EmptyCoroutineContext) {
            throwIfError()
            writer?.let { checkError { it.flush() } }
        }
    }

    override fun onRelease() {
        try {
            processFileIo(EmptyCoroutineContext) {
                try {
                    closeReader()
                    closeWriter()
                } finally {
                    onFileRelease()
                }
            }
        } catch (e: Exception) {
            logE(e) // The caller cannot receive the error of release.
        }
    }

}
