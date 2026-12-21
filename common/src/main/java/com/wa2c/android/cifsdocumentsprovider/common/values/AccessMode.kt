package com.wa2c.android.cifsdocumentsprovider.common.values

/**
 * Access Mode
 */
enum class AccessMode(
    val smbMode: String,
    val safMode: String,
    /** True if writable */
    val isWritable: Boolean,
    /** True if the file is truncated on open */
    val isTruncate: Boolean,
) {
    /** Read */
    R("r", "r", isWritable = false, isTruncate = false),
    /** Read and write */
    RW("rw", "rw", isWritable = true, isTruncate = false),
    /** Read and write (truncate existing content) */
    RWT("rw", "rwt", isWritable = true, isTruncate = true),
    /** Write (truncate existing content) */
    WT("rw", "wt", isWritable = true, isTruncate = true),
    /** Write (append to existing content) */
    WA("rw", "wa", isWritable = true, isTruncate = false);

    /**
     * Get the position to write.
     * The system does not pass the append flag to the file descriptor of ProxyFileDescriptorCallback,
     * so the offset starts from 0 in append mode. Data must always be written to the end of the file.
     */
    fun getWritePosition(offset: Long, fileSize: Long): Long {
        return if (this == WA) fileSize else offset
    }

    companion object {
        /**
         * Get access mode from SAF mode.
         * Follows ParcelFileDescriptor.parseMode: "w", "wt" and "rwt" truncate, "wa" and "rw" do not.
         */
        fun fromSafMode(mode: String): AccessMode {
            val m = mode.lowercase()
            return when {
                !m.contains('w') -> R
                m.contains('a') -> WA
                m.contains('r') -> if (m.contains('t')) RWT else RW
                else -> WT
            }
        }
    }
}
