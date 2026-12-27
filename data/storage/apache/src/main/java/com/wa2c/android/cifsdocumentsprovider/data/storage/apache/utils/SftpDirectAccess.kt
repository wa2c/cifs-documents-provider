package com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.FolderEntry
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.LinkTarget
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.deleteFolderRecursively
import java.io.InputStream
import java.io.OutputStream

/**
 * Direct access to SFTP
 */
internal class SftpDirectAccess(
    private val session: Session,
    private val channel: ChannelSftp,
) : DirectAccess {

    override fun delete(path: String) {
        // The attributes of lstat and ls are of the link itself, so isDir is false for a link.
        if (channel.lstat(path.escapeWildcard()).isDir) {
            deleteFolderRecursively(
                path = path,
                getEntries = ::getEntries,
                deleteFile = { channel.rm(it.escapeWildcard()) },
                deleteFolder = { channel.rmdir(it.escapeWildcard()) },
            )
        } else {
            channel.rm(path.escapeWildcard())
        }
    }

    override fun getEntries(path: String): List<FolderEntry> {
        return channel.ls(path.escapeWildcard()).map {
            val entry = it as ChannelSftp.LsEntry
            FolderEntry(entry.filename, entry.attrs.isDir, entry.attrs.isLink)
        }
    }

    override fun resolveLink(path: String): LinkTarget? {
        return try {
            LinkTarget(path, channel.stat(path.escapeWildcard()).isDir)
        } catch (e: SftpException) {
            // Links pointing to each other are reported as FAILURE.
            val isBroken = e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE || (e.id == ChannelSftp.SSH_FX_FAILURE && e.cause == null)
            if (isBroken) null else throw e
        }
    }

    // NOTE: realpath and mkdir do not handle wildcards.
    override fun getRealPath(path: String): String? = channel.realpath(path)

    override fun createFolder(path: String) = channel.mkdir(path)

    override fun openInput(path: String): InputStream = channel.get(path.escapeWildcard())

    override fun openOutput(path: String): OutputStream = channel.put(path.escapeWildcard())

    override fun close() {
        session.disconnect() // channels are also closed
    }

}

/** JSch handles * and ? as wildcards. */
internal fun String.escapeWildcard(): String = replace(Regex("""[\\*?]""")) { "\\" + it.value }
