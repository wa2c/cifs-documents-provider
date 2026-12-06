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
    /** Write */
    W("rw", "w", isWritable = true, isTruncate = false),
    /** Write (truncate existing content) */
    WT("rw", "wt", isWritable = true, isTruncate = true);

    companion object {
        /**
         * Get access mode from SAF mode.
         * Follows ParcelFileDescriptor.parseMode: "w", "wt" and "rwt" truncate, "wa" and "rw" do not.
         */
        fun fromSafMode(mode: String): AccessMode {
            val m = mode.lowercase()
            return when {
                !m.contains('w') -> R
                m == "w" || m.contains('t') -> WT
                else -> W
            }
        }
    }
}
