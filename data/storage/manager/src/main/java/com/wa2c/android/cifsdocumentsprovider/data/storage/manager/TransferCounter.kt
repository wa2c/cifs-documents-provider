package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import android.os.ProxyFileDescriptorCallback
import java.util.concurrent.atomic.AtomicLong

/**
 * Counter of the bytes transferred through file descriptors. (Accessed from multiple threads)
 */
class TransferCounter {
    private val _readBytes = AtomicLong()
    private val _writtenBytes = AtomicLong()

    /** Total bytes read */
    val readBytes: Long get() = _readBytes.get()
    /** Total bytes written */
    val writtenBytes: Long get() = _writtenBytes.get()

    fun addRead(bytes: Int) {
        if (bytes > 0) _readBytes.addAndGet(bytes.toLong())
    }

    fun addWritten(bytes: Int) {
        if (bytes > 0) _writtenBytes.addAndGet(bytes.toLong())
    }

    /**
     * Create the callback which counts the transferred bytes.
     */
    internal fun wrap(callback: ProxyFileDescriptorCallback): ProxyFileDescriptorCallback {
        return object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = callback.onGetSize()
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
                callback.onRead(offset, size, data).also { addRead(it) }
            override fun onWrite(offset: Long, size: Int, data: ByteArray): Int =
                callback.onWrite(offset, size, data).also { addWritten(it) }
            override fun onFsync() = callback.onFsync()
            override fun onRelease() = callback.onRelease()
        }
    }
}
