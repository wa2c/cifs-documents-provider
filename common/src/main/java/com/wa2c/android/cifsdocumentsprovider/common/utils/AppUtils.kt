package com.wa2c.android.cifsdocumentsprovider.common.utils

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.webkit.MimeTypeMap
import com.wa2c.android.cifsdocumentsprovider.common.exception.StorageException
import com.wa2c.android.cifsdocumentsprovider.common.values.DEFAULT_FTPS_IMPLICIT_PORT
import com.wa2c.android.cifsdocumentsprovider.common.values.ProtocolType
import com.wa2c.android.cifsdocumentsprovider.common.values.StorageType
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_START
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Paths
import java.util.UUID
import java.util.concurrent.TimeoutException

/**
 * Renew collection elements.
 */
fun <E, T : MutableCollection<E>> T.renew(v: Collection<E>): T {
    this.clear()
    this.addAll(v)
    return this
}

/**
 * Renew map elements.
 */
fun <K, V, T : MutableMap<K, V>> T.renew(m: Map<K, V>): T {
    this.clear()
    this.putAll(m)
    return this
}

/**
 * Get mime type
 */
val String?.mimeType: String
    get() = run {
        val extension = this?.substringAfterLast('.', "") ?: "*/*"
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        return if (mimeType.isNullOrEmpty()) "*/*" else mimeType
    }

/**
 * Get URI text
 */
fun getUriText(type: StorageType, host: String?, port: String?, folder: String?, isDirectory: Boolean): String? {
    if (host.isNullOrBlank()) return null
    val portInt = port?.toIntOrNull()
    val authority = host + if (portInt == null || portInt <= 0) "" else ":$port"
    val uri = Paths.get( authority, folder ?: "").toString() + if (isDirectory) "/" else ""
    return "${type.protocol.schema}${URI_START}$uri"
}

/**
 * Get port
 */
fun getPort(port: String?, type: StorageType, isFtpsImplicit: Boolean): String? {
    if (!port.isNullOrEmpty()) return port
    return if (type.protocol == ProtocolType.FTPS && isFtpsImplicit) "$DEFAULT_FTPS_IMPLICIT_PORT"
    else null
}


/**
 * Get last path
 */
private val String.lastPath: String
    get() = run {
        val path = trimEnd(':').trimEnd('\\').trimEnd(URI_SEPARATOR)
        path.substringAfterLast(':').substringAfterLast('\\').substringAfterLast(URI_SEPARATOR)
    }

/**
 * Get file name (last segment)
 */
val String.fileName: String
    get() = Uri.decode(this).substringAfterLast(":").lastPath

/**
 * Get file name
 */
fun Uri.getFileName(context: Context): String {
    if (this.scheme == ContentResolver.SCHEME_CONTENT) {
        context.contentResolver.query(this, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let {
                    return c.getString(it)
                }
            }
        }
    }
    return this.path?.lastPath ?: ""
}

/** True if directory URI */
val String.isDirectoryUri: Boolean
    get() = this.endsWith(URI_SEPARATOR)

/** Append separator(/) */
fun String.appendSeparator(): String {
    return if (this.isDirectoryUri) this else this + URI_SEPARATOR
}

/** Append child entry */
fun String.appendChild(childName: String, isDirectory: Boolean): String {
    val name = if (isDirectory) childName.appendSeparator() else childName
    return this.appendSeparator() + name.trimStart(URI_SEPARATOR)
}

/**
 * Append a number to the last path segment. (e.g. "dir/a.txt" -> "dir/a (1).txt")
 */
fun String.appendNumber(number: Int, isDirectory: Boolean): String {
    val path = trimEnd(URI_SEPARATOR)
    val separator = substring(path.length)
    val nameIndex = path.lastIndexOf(URI_SEPARATOR) + 1
    val extIndex = path.lastIndexOf('.').takeIf { !isDirectory && it > nameIndex } ?: path.length
    return "${path.substring(0, extIndex)} ($number)${path.substring(extIndex)}$separator"
}

/**
 * Generate UUID
 */
fun generateUUID(): String {
    return UUID.randomUUID().toString()
}

/**
 * Throw storage common exception
 */
fun Throwable.throwStorageCommonException() {
    when (this) {
        is SocketTimeoutException,
        is TimeoutException -> {
            throw StorageException.Transaction.Timeout(this)
        }
        is UnknownHostException -> {
            throw StorageException.Transaction.HostNotFound(this)
        }
        is SocketException,
        is ErrnoException -> {
            throw StorageException.Transaction.Network(this)
        }
        is StorageException -> {
            throw this
        }
    }
}
