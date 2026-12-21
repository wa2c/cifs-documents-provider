package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import com.wa2c.android.cifsdocumentsprovider.common.values.UNC_SEPARATOR
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR

/**
 * Rename the last segment of the URI or path. (The trailing separator is removed)
 */
fun String.rename(newName: String): String {
    val path = trimEnd(URI_SEPARATOR)
    return path.substring(0, path.lastIndexOf(URI_SEPARATOR) + 1) + newName
}

/**
 * Convert path separator to UNC
 */
fun String.toUncSeparator(): String {
    return this.replace(URI_SEPARATOR.toString(), UNC_SEPARATOR)
}

/** True if invalid file name */
val String.isInvalidFileName: Boolean
    get() = this == "." || this == ".."
