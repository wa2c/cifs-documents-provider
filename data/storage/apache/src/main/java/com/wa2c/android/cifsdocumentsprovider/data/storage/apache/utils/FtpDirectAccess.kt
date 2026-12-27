package com.wa2c.android.cifsdocumentsprovider.data.storage.apache.utils

import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.FolderEntry
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.LinkTarget
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.deleteFolderRecursively
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Direct access to FTP / FTPS
 */
internal class FtpDirectAccess(private val client: FTPClient) : DirectAccess {

    override fun delete(path: String) {
        // The server rejects this for a folder. If this is a link, only the link is deleted.
        if (client.deleteFile(path)) return
        deleteFolderRecursively(
            path = path,
            getEntries = ::getEntries,
            deleteFile = { check(client.deleteFile(it)) },
            deleteFolder = {
                client.changeWorkingDirectory(URI_SEPARATOR.toString()) // The current folder may not be deleted
                check(client.removeDirectory(it))
            },
        )
    }

    override fun getEntries(path: String): List<FolderEntry> {
        // Move to the folder, because some servers do not accept LIST with a path including spaces.
        check(client.changeWorkingDirectory(path))
        val files = client.listFiles()
        check(FTPReply.isPositiveCompletion(client.replyCode))
        // isDirectory is false for a link.
        return files.filterNotNull().map { FolderEntry(it.name, it.isDirectory, it.isSymbolicLink) }
    }

    override fun resolveLink(path: String): LinkTarget? {
        if (client.changeWorkingDirectory(path)) return LinkTarget(path, isFolder = true)
        // The server follows the link. If the command is not supported, reading the file reports the error.
        val isMissing = client.getSize(path) == null && client.replyCode == FTPReply.FILE_UNAVAILABLE
        return if (isMissing) null else LinkTarget(path, isFolder = false)
    }

    override fun getRealPath(path: String): String? {
        check(client.changeWorkingDirectory(path))
        return client.printWorkingDirectory()
    }

    override fun createFolder(path: String) = check(client.makeDirectory(path))

    override fun openInput(path: String): InputStream {
        val stream = client.retrieveFileStream(path) ?: throw IOException(client.replyString)
        return object : FilterInputStream(stream) {
            override fun close() {
                super.close()
                check(client.completePendingCommand())
            }
        }
    }

    override fun openOutput(path: String): OutputStream {
        val stream = client.storeFileStream(path) ?: throw IOException(client.replyString)
        return object : FilterOutputStream(stream) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() {
                super.close()
                check(client.completePendingCommand())
            }
        }
    }

    private fun check(isSuccess: Boolean) {
        if (!isSuccess) throw IOException(client.replyString)
    }

    override fun close() {
        try { client.disconnect() } catch (e: IOException) { logW(e) }
    }

}
