package com.wa2c.android.cifsdocumentsprovider.data.storage.apache

import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.values.CONNECTION_TIMEOUT
import com.wa2c.android.cifsdocumentsprovider.common.values.READ_TIMEOUT
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageConnection
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.FolderEntry
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.deleteFolderRecursively
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.vfs2.FileObject
import org.apache.commons.vfs2.FileSystemOptions
import org.apache.commons.vfs2.provider.GenericFileName
import org.apache.commons.vfs2.provider.UriParser
import org.apache.commons.vfs2.provider.ftp.FtpClientFactory
import org.apache.commons.vfs2.provider.ftp.FtpFileSystem
import org.apache.commons.vfs2.provider.ftp.FtpFileSystemConfigBuilder
import org.apache.commons.vfs2.provider.ftp.FtpFileType
import org.apache.commons.vfs2.provider.ftps.FtpsClientFactory
import org.apache.commons.vfs2.provider.ftps.FtpsDataChannelProtectionLevel
import org.apache.commons.vfs2.provider.ftps.FtpsFileSystemConfigBuilder
import org.apache.commons.vfs2.provider.ftps.FtpsMode
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

class ApacheFtpClient(
    private val isFtps: Boolean,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): ApacheVfsClient(dispatcher, isParentCacheRequired = true) {

    /** Transfer limiter for each host */
    private val transferLimiters = ConcurrentHashMap<String, FtpRandomReader.TransferLimiter>()

    override fun applyOptions(options: FileSystemOptions, storageConnection: StorageConnection) {
        val ftpConnection = storageConnection as StorageConnection.Ftp

        // FTP settings
        FtpFileSystemConfigBuilder.getInstance().also { builder ->
            builder.setPassiveMode(options, !ftpConnection.isActiveMode)
            builder.setSoTimeout(options, Duration.ofMillis(CONNECTION_TIMEOUT.toLong()))
            builder.setConnectTimeout(options, Duration.ofMillis(CONNECTION_TIMEOUT.toLong()))
            builder.setDataTimeout(options, Duration.ofMillis(READ_TIMEOUT.toLong()))
            builder.setFileType(options, FtpFileType.BINARY)
            builder.setControlEncoding(options, ftpConnection.encoding)
            builder.setUserDirIsRoot(options, false) // true occurs path mismatch
        }
        if (isFtps) {
            FtpsFileSystemConfigBuilder.getInstance().also { builder ->
                builder.setFtpsMode(options, if (ftpConnection.isImplicitMode) FtpsMode.IMPLICIT else FtpsMode.EXPLICIT)
                builder.setDataChannelProtectionLevel(options, FtpsDataChannelProtectionLevel.P)
            }
        }
    }

    override fun getRandomReaderCreator(file: FileObject): ((fileSize: Long) -> RandomReader)? {
        val fileSystem = file.fileSystem as? FtpFileSystem ?: return null
        // The same path as FtpFileObject
        val path = UriParser.decode(fileSystem.rootName.getRelativeName(file.name))
        val limiter = transferLimiters.getOrPut((file.name as GenericFileName).hostName.lowercase()) { FtpRandomReader.TransferLimiter() }
        return { fileSize -> FtpRandomReader(path, fileSize, fileSystem::getClient, fileSystem::putClient, limiter) }
    }

    /**
     * Connect and login. Working directory is not specified, so it stays at the initial directory after login.
     */
    private fun createClient(host: String, port: Int, user: String?, password: String?, options: FileSystemOptions): FTPClient {
        return if (isFtps) {
            FtpsClientFactory.createConnection(host, port, user?.toCharArray(), password?.toCharArray(), null, options)
        } else {
            FtpClientFactory.createConnection(host, port, user?.toCharArray(), password?.toCharArray(), null, options)
        }
    }

    override fun deleteDirectly(
        path: String,
        host: String,
        port: Int,
        user: String?,
        password: String?,
        options: FileSystemOptions,
    ) {
        val client = createClient(host, port, user, password, options)
        try {
            // The server rejects this for a folder. If this is a link, only the link is deleted.
            if (client.deleteFile(path)) return
            deleteFolderRecursively(
                path = path,
                getEntries = { folder ->
                    // Move to the folder, because some servers do not accept LIST with a path including spaces.
                    if (!client.changeWorkingDirectory(folder)) throw IOException(client.replyString)
                    val files = client.listFiles()
                    if (!FTPReply.isPositiveCompletion(client.replyCode)) throw IOException(client.replyString)
                    // isDirectory is false for a link.
                    files.filterNotNull().map { FolderEntry(it.name, it.isDirectory) }
                },
                deleteFile = { if (!client.deleteFile(it)) throw IOException(client.replyString) },
                deleteFolder = {
                    client.changeWorkingDirectory(URI_SEPARATOR.toString()) // The current folder may not be deleted
                    if (!client.removeDirectory(it)) throw IOException(client.replyString)
                },
            )
        } finally {
            try { client.disconnect() } catch (e: IOException) { logW(e) }
        }
    }

    override fun readHomePath(
        host: String,
        port: Int,
        user: String?,
        password: String?,
        options: FileSystemOptions,
    ): String? {
        val client = createClient(host, port, user, password, options)
        return try {
            client.printWorkingDirectory()
        } catch (e: IOException) {
            logW(e)
            null
        } finally {
            try { client.disconnect() } catch (e: IOException) { logW(e) }
        }
    }

}
