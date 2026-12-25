package com.wa2c.android.cifsdocumentsprovider.domain.model

/**
 * Transfer speed of an app.
 */
data class TransferSpeed(
    /** Read bytes per second */
    val readBytesPerSecond: Long,
    /** Written bytes per second */
    val writtenBytesPerSecond: Long,
) {
    companion object {
        val ZERO = TransferSpeed(0, 0)
    }
}
