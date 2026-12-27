package com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils

import java.io.Closeable
import java.io.IOException

/**
 * Random access reader
 */
internal interface RandomReader : Closeable {
    /**
     * Read data from the position to fill the size.
     * @throws IOException if the size cannot be read.
     */
    @Throws(IOException::class)
    fun read(position: Long, data: ByteArray, size: Int)
}
