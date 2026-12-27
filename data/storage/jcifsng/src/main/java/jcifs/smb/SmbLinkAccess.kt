// The functions to open a link itself are package-private in JCIFS-ng, so this must be in the same package.
@file:Suppress("PackageDirectoryMismatch")

package jcifs.smb

import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.getReparseTag
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.isLinkReparseTag
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.isPathWithoutLink
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.isSymlinkReparseData
import jcifs.SmbConstants
import jcifs.internal.fscc.FileRenameInformation2
import jcifs.internal.smb2.ServerMessageBlock2Request
import jcifs.internal.smb2.ServerMessageBlock2Response
import jcifs.internal.smb2.Smb2Constants
import jcifs.internal.smb2.create.Smb2CloseRequest
import jcifs.internal.smb2.create.Smb2CreateRequest
import jcifs.internal.smb2.info.Smb2SetInfoRequest
import jcifs.internal.smb2.ioctl.Smb2IoctlRequest

/**
 * Access to links (symbolic links and junctions) themselves. SmbFile accesses the target of the link.
 */
internal object SmbLinkAccess {
    private const val ATTR_SPARSE_FILE = 0x200
    private const val ATTR_REPARSE_POINT = 0x400
    private const val ATTR_OFFLINE = 0x1000
    private const val FSCTL_GET_REPARSE_POINT = 0x000900A8
    private const val MAX_REPARSE_DATA_SIZE = 16 * 1024

    /** The server does not support the query. */
    private val unsupportedStatus = setOf(
        0xC0000002.toInt(), // STATUS_NOT_IMPLEMENTED
        0xC0000003.toInt(), // STATUS_INVALID_INFO_CLASS
        0xC000000D.toInt(), // STATUS_INVALID_PARAMETER
        0xC00000BB.toInt(), // STATUS_NOT_SUPPORTED
        0xC0000148.toInt(), // STATUS_INVALID_LEVEL
    )

    /** True if the server is connected by SMB1. The server follows links, so links themselves cannot be changed safely. */
    fun isSmb1(file: SmbFile): Boolean = file.ensureTreeConnected().use { !it.isSMB2 }

    /**
     * True if the file is a link.
     */
    fun isLink(file: SmbFile): Boolean {
        return file.ensureTreeConnected().use { tree ->
            if (tree.isSMB2) {
                getReparseData(file, tree)?.let { isLinkReparseTag(getReparseTag(it)) } ?: false
            } else {
                isSmb1Link(getSmb1Attributes(file))
            }
        }
    }

    /**
     * True if the file got from the list is a link.
     * NOTE: Samba lists a symbolic link as its target, so the file itself must be checked.
     * @param realFolderPath Real path of the listed folder (getSmb1RealPath)
     */
    fun isListedLink(file: SmbFile, realFolderPath: String?): Boolean {
        return if (isSmb1(file)) {
            isSmb1Link(file.attributes) || isSmb1Linked(file, realFolderPath, file.name)
        } else {
            isLink(file)
        }
    }

    /**
     * True if a link is included between the folder and the file, on SMB1.
     * @param path Path of the file from the folder
     */
    fun isSmb1LinkIncluded(folder: SmbFile, file: SmbFile, path: String): Boolean {
        return isSmb1Linked(file, getSmb1RealPath(folder), path) || isLink(file)
    }

    private fun isSmb1Linked(file: SmbFile, realFolderPath: String?, path: String): Boolean {
        val realPath = getSmb1RealPath(file)
        return realFolderPath != null && realPath != null && !isPathWithoutLink(realFolderPath, path, realPath)
    }

    /**
     * Get the real path (links are resolved) in the share. Null if not supported, or not on SMB1.
     */
    fun getSmb1RealPath(file: SmbFile): String? {
        return file.ensureTreeConnected().use { tree ->
            when {
                tree.isSMB2 -> null
                file.uncPath.trim('\\').isEmpty() -> "" // Share root
                else -> try {
                    val response = Smb1PathNameQuery.Response(tree.config)
                    tree.send(Smb1PathNameQuery(tree.config, file.uncPath), response)
                    response.pathName
                } catch (e: SmbException) {
                    if (e.ntStatus in unsupportedStatus) null else throw e
                }
            }
        }
    }

    /**
     * Get the reparse data of a symbolic link. Null if the file is not a symbolic link, or on SMB1 (the server follows it).
     */
    fun getSymlinkData(file: SmbFile): ByteArray? {
        return file.ensureTreeConnected().use { tree ->
            if (tree.isSMB2) getReparseData(file, tree)?.takeIf { isSymlinkReparseData(it) } else null
        }
    }

    /**
     * Delete a link itself. Not supported on SMB1.
     */
    fun deleteLink(file: SmbFile) {
        file.ensureTreeConnected().use { tree ->
            check(tree.isSMB2) { "A link cannot be deleted on SMB1." }
            val request = Smb2CreateRequest(tree.config, file.uncPath)
            request.setDesiredAccess(SmbConstants.DELETE)
            request.setShareAccess(SmbConstants.DEFAULT_SHARING)
            request.setCreateDisposition(Smb2CreateRequest.FILE_OPEN)
            request.setCreateOptions(Smb2CreateRequest.FILE_DELETE_ON_CLOSE or Smb2CreateRequest.FILE_OPEN_REPARSE_POINT)
            request.chain(Smb2CloseRequest(tree.config, file.uncPath))
            tree.send(request)
        }
        file.clearAttributeCache()
    }

    /**
     * Rename a file or a folder. If it is a link, the link itself is renamed.
     * The attributes of the target are loaded.
     */
    fun rename(source: SmbFile, target: SmbFile) {
        source.ensureTreeConnected().use { sourceTree ->
            target.ensureTreeConnected().use { targetTree ->
                if (!sourceTree.isSMB2 || !sourceTree.isSameTree(targetTree)) {
                    source.renameTo(target)
                    return
                }
                target.exists() // Resolve DFS
                val request = Smb2SetInfoRequest(sourceTree.config)
                request.setFileInformation(FileRenameInformation2(target.uncPath.substring(1), false))
                openEntry(
                    source, sourceTree, request,
                    access = SmbConstants.FILE_WRITE_ATTRIBUTES or SmbConstants.DELETE,
                    sharing = SmbConstants.FILE_SHARE_READ or SmbConstants.FILE_SHARE_WRITE,
                )
                source.clearAttributeCache()
                openEntry(target, targetTree, null)
            }
        }
    }

    /**
     * Open the entry itself, even if it is a link. The attributes of the file are updated.
     */
    private fun openEntry(
        file: SmbFile,
        tree: SmbTreeHandleImpl,
        request: ServerMessageBlock2Request<out ServerMessageBlock2Response>?,
        access: Int = SmbConstants.FILE_READ_ATTRIBUTES,
        sharing: Int = SmbConstants.DEFAULT_SHARING,
    ) {
        file.withOpen<ServerMessageBlock2Response>(
            tree,
            Smb2CreateRequest.FILE_OPEN,
            Smb2CreateRequest.FILE_OPEN_REPARSE_POINT,
            SmbConstants.ATTR_NORMAL,
            access,
            sharing,
            @Suppress("UNCHECKED_CAST") (request as ServerMessageBlock2Request<ServerMessageBlock2Response>?),
        )
    }

    /** Get the reparse data. Null if the file is not a reparse point. */
    private fun getReparseData(file: SmbFile, tree: SmbTreeHandleImpl): ByteArray? {
        openEntry(file, tree, null)
        return if (file.attributes and ATTR_REPARSE_POINT == 0) null else readReparseData(file, tree)
    }

    private fun readReparseData(file: SmbFile, tree: SmbTreeHandleImpl): ByteArray {
        val data = ByteArray(MAX_REPARSE_DATA_SIZE)
        val request = Smb2IoctlRequest(tree.config, FSCTL_GET_REPARSE_POINT, Smb2Constants.UNSPECIFIED_FILEID, data)
        request.setFlags(Smb2IoctlRequest.SMB2_O_IOCTL_IS_FSCTL)
        openEntry(file, tree, request)
        return data
    }

    /** The reparse tag is not available on SMB1. The reparse points other than links (deduplicated or online files) have these attributes. */
    private fun isSmb1Link(attributes: Int): Boolean {
        return attributes and ATTR_REPARSE_POINT != 0 && attributes and (ATTR_SPARSE_FILE or ATTR_OFFLINE) == 0
    }

    /** Get the attributes from the list of the parent, because the attributes of the file may be of the link target. */
    private fun getSmb1Attributes(file: SmbFile): Int {
        val name = file.name.trimEnd('/')
        val searchAttributes = SmbConstants.ATTR_DIRECTORY or SmbConstants.ATTR_HIDDEN or SmbConstants.ATTR_SYSTEM
        return SmbFile(file.parent, file.context).use { parent ->
            SmbEnumerationUtil.doEnum(parent, name, searchAttributes, null, null).use { entries ->
                entries.asSequence().firstOrNull { it.name.trimEnd('/').equals(name, ignoreCase = true) }?.attributes
            }
        } ?: file.attributes
    }
}
