package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR
import java.io.IOException

/** Limit of the folder depth, in case the folders are endless. */
private const val MAX_FOLDER_DEPTH = 100

/** Limit of the links followed in a path, in case a cycle cannot be detected. */
private const val MAX_LINK_DEPTH = 10

/**
 * Target of a link
 */
data class LinkTarget(
    /** Path to access the target. This may be the path of the link, if the server follows it. */
    val path: String,
    val isFolder: Boolean,
)

/**
 * Source of copying a folder
 */
interface FolderCopySource {
    suspend fun getEntries(path: String): List<FolderEntry>

    /** Get the target of the link. Null if it does not exist. */
    suspend fun resolveLink(path: String): LinkTarget?

    /** Get the ID of the real folder (links are resolved) to detect cyclic links. Null if unknown. */
    suspend fun getFolderId(path: String): Any?
}

/** Folder being copied */
private class CopyingFolder(
    val source: FolderCopySource,
    val path: String,
    val parent: CopyingFolder?,
    val depth: Int = 0,
    /** Count of the followed links to this folder */
    val linkDepth: Int = 0,
) {
    private var isIdLoaded = false
    private var id: Any? = null

    suspend fun getId(): Any? {
        if (!isIdLoaded) {
            id = source.getFolderId(path)
            isIdLoaded = true
        }
        return id
    }

    /** True if this is the same folder as one of the parents */
    suspend fun isCyclic(): Boolean {
        val currentId = getId() ?: return false
        var folder = parent
        while (folder != null) {
            if (folder.getId() == currentId) return true
            folder = folder.parent
        }
        return false
    }
}

/**
 * Copy a folder and all its contents. Stops at the first error.
 * If the source folder itself is a link, its contents are always copied.
 * @param targetPath Target folder. Must not exist.
 * @param followLinks True to copy the contents of the links in the folder, except broken and cyclic ones. False to skip the links.
 * @param getTargetFolderId Get the ID of the target folder after it is created. Null if it is not on the same server as the source.
 */
suspend fun copyFolderRecursively(
    source: FolderCopySource,
    sourcePath: String,
    targetPath: String,
    followLinks: Boolean,
    createFolder: suspend (path: String) -> Unit,
    copyFile: suspend (sourcePath: String, targetPath: String) -> Unit,
    getTargetFolderId: suspend (path: String) -> Any? = { null },
) {
    val targetRoot = targetPath.trimEnd(URI_SEPARATOR)
    var targetRootId: Any? = null

    suspend fun copy(folder: CopyingFolder, target: String) {
        if (folder.depth > MAX_FOLDER_DEPTH) throw IOException("Too deep folder: ${folder.path}")
        if (folder.linkDepth > MAX_LINK_DEPTH) throw IOException("Too many links: ${folder.path}")

        createFolder(target)
        if (followLinks && target == targetRoot) targetRootId = getTargetFolderId(target)

        source.getEntries(folder.path).filter { !it.name.isInvalidFileName }.forEach { entry ->
            if (entry.name.isEmpty() || entry.name.contains(URI_SEPARATOR)) throw IOException("Invalid file name: ${entry.name}")
            val entryPath = folder.path + URI_SEPARATOR + entry.name
            val entryTarget = target + URI_SEPARATOR + entry.name

            val link = if (entry.isLink) {
                if (!followLinks) {
                    logW("Link skipped: $entryPath")
                    return@forEach
                }
                source.resolveLink(entryPath) ?: run {
                    logW("Broken link skipped: $entryPath")
                    return@forEach
                }
            } else {
                null
            }

            if (link?.isFolder ?: entry.isFolder) {
                val child = CopyingFolder(
                    source = source,
                    path = (link?.path ?: entryPath).trimEnd(URI_SEPARATOR),
                    parent = folder,
                    depth = folder.depth + 1,
                    linkDepth = folder.linkDepth + if (link != null) 1 else 0,
                )
                // The folders outside the source are reached only by links, and they may include the source or the target.
                if (child.linkDepth > 0 && (child.isCyclic() || (targetRootId != null && child.getId() == targetRootId))) {
                    logW("Cyclic link skipped: $entryPath")
                    return@forEach
                }
                copy(child, entryTarget)
            } else {
                copyFile(link?.path ?: entryPath, entryTarget)
            }
        }
    }

    copy(CopyingFolder(source, sourcePath.trimEnd(URI_SEPARATOR), null), targetRoot)
}
