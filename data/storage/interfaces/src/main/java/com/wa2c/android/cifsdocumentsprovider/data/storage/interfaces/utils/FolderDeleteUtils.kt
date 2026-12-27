package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR
import java.io.IOException

/**
 * Entry in a folder to delete or copy
 */
data class FolderEntry(
    val name: String,
    /** True if this is a real folder. Must be false for a link, so as not to process the files outside the folder. */
    val isFolder: Boolean,
    /** True if this is a link (symbolic link or junction) */
    val isLink: Boolean = false,
)

/**
 * Delete a folder and all its contents. Stops at the first error.
 * Links are not followed. (Only the link itself is deleted)
 */
fun deleteFolderRecursively(
    path: String,
    getEntries: (path: String) -> List<FolderEntry>,
    deleteFile: (path: String) -> Unit,
    deleteFolder: (path: String) -> Unit,
) {
    val folderPath = path.trimEnd(URI_SEPARATOR)
    if (folderPath.isEmpty()) throw IOException("The root folder cannot be deleted.")
    getEntries(folderPath).filter { !it.name.isInvalidFileName }.forEach { entry ->
        if (entry.name.isEmpty() || entry.name.contains(URI_SEPARATOR)) throw IOException("Invalid file name: ${entry.name}")
        val entryPath = folderPath + URI_SEPARATOR + entry.name
        if (entry.isFolder) {
            deleteFolderRecursively(entryPath, getEntries, deleteFile, deleteFolder)
        } else {
            deleteFile(entryPath)
        }
    }
    deleteFolder(folderPath)
}
