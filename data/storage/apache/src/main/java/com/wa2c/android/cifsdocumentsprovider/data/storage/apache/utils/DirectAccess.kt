package com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils

import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.FolderEntry
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.LinkTarget
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/**
 * Access to the server with a separate connection, without VFS.
 * VFS cannot distinguish links. The paths are absolute and decoded.
 */
interface DirectAccess : Closeable {

    /** Delete a file, or a folder with its contents. Links are not followed. (Only the link itself is deleted) */
    fun delete(path: String)

    fun getEntries(path: String): List<FolderEntry>

    /** Get the target of the link. Null if it does not exist. */
    fun resolveLink(path: String): LinkTarget?

    /** Get the real path of the folder. Null if unknown. */
    fun getRealPath(path: String): String?

    fun createFolder(path: String)

    /** The stream must be closed before the next access. */
    fun openInput(path: String): InputStream

    /** The stream must be closed before the next access. */
    fun openOutput(path: String): OutputStream

}
