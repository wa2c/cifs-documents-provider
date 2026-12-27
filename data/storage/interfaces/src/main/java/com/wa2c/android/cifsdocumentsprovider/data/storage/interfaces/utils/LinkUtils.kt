package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import com.wa2c.android.cifsdocumentsprovider.common.values.UNC_SEPARATOR
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/** Bit of the reparse tags which represent another file or folder (name surrogate) */
private const val REPARSE_TAG_NAME_SURROGATE = 0x20000000L
private const val REPARSE_TAG_SYMLINK = 0xA000000CL
private const val SYMLINK_FLAG_RELATIVE = 1
private const val SYMLINK_PATH_OFFSET = 20

/** Characters which cannot be used in a file name on Windows */
private const val INVALID_WINDOWS_CHARACTERS = "\\/:*?\"<>|"

/**
 * True if the reparse tag is of a link (symbolic link, junction, etc.).
 * The other reparse points are normal files, e.g. deduplicated files and online files of OneDrive.
 */
fun isLinkReparseTag(tag: Long): Boolean = tag and REPARSE_TAG_NAME_SURROGATE != 0L

/** Get the tag of the reparse data (REPARSE_DATA_BUFFER) */
fun getReparseTag(reparseData: ByteArray): Long {
    return ByteBuffer.wrap(reparseData).order(ByteOrder.LITTLE_ENDIAN).getInt(0).toLong() and 0xFFFFFFFFL
}

/** True if the reparse data is of a symbolic link. (The client must resolve it, unlike a junction) */
fun isSymlinkReparseData(reparseData: ByteArray): Boolean = getReparseTag(reparseData) == REPARSE_TAG_SYMLINK

/**
 * Get the target path of the symbolic link from the reparse data (REPARSE_DATA_BUFFER).
 * @return Relative path. Null if it is absolute, because it is a path in the server.
 */
fun getRelativeSymlinkTarget(reparseData: ByteArray): String? {
    if (!isSymlinkReparseData(reparseData)) return null
    val buffer = ByteBuffer.wrap(reparseData).order(ByteOrder.LITTLE_ENDIAN)
    if (buffer.getInt(16) and SYMLINK_FLAG_RELATIVE == 0) return null
    val offset = buffer.getShort(8).toInt() and 0xFFFF
    val length = buffer.getShort(10).toInt() and 0xFFFF
    if (SYMLINK_PATH_OFFSET + offset + length > reparseData.size) return null
    return String(reparseData, SYMLINK_PATH_OFFSET + offset, length, Charsets.UTF_16LE)
}

/**
 * True if the real path is of the file itself. False if a link is included between the folder and the file.
 * @param realFolderPath Real path of the folder
 * @param path Path of the file from the folder, by the listed names
 * @param realPath Real path of the file
 */
fun isPathWithoutLink(realFolderPath: String, path: String, realPath: String): Boolean {
    fun String.toNames() = replace(UNC_SEPARATOR, URI_SEPARATOR.toString()).split(URI_SEPARATOR).filter { it.isNotEmpty() }
    val folderNames = realFolderPath.toNames()
    val names = path.toNames()
    val realNames = realPath.toNames()
    return realNames.size == folderNames.size + names.size
        && folderNames.indices.all { folderNames[it].equals(realNames[it], ignoreCase = true) }
        && names.indices.all { isSameFileName(names[it], realNames[folderNames.size + it]) }
}

/**
 * True if the names are of the same file.
 * Samba lists a name which cannot be used on Windows as a short name with "~".
 */
private fun isSameFileName(name: String, realName: String): Boolean {
    if (Normalizer.normalize(name, Normalizer.Form.NFC).equals(Normalizer.normalize(realName, Normalizer.Form.NFC), ignoreCase = true)) return true
    return name.contains('~')
        && (realName.any { it in INVALID_WINDOWS_CHARACTERS || it < ' ' } || realName.endsWith(' ') || realName.endsWith('.'))
}

/**
 * Resolve the relative target of a link.
 * @param linkPath Path of the link from the root (share)
 * @return Path from the root. Null if it is out of the root.
 */
fun resolveLinkPath(linkPath: String, target: String): String? {
    val names = linkPath.split(URI_SEPARATOR).filter { it.isNotEmpty() }.dropLast(1).toMutableList()
    target.replace(UNC_SEPARATOR, URI_SEPARATOR.toString()).split(URI_SEPARATOR).forEach {
        when (it) {
            "", "." -> {}
            ".." -> names.removeLastOrNull() ?: return null
            else -> names.add(it)
        }
    }
    return names.joinToString(URI_SEPARATOR.toString())
}
