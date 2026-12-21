package com.wa2c.android.cifsdocumentsprovider.data.storage.apache

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.values.CONNECTION_TIMEOUT
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageConnection
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.FolderEntry
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.deleteFolderRecursively
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.apache.commons.vfs2.FileObject
import org.apache.commons.vfs2.FileSystemOptions
import org.apache.commons.vfs2.provider.sftp.BytesIdentityInfo
import org.apache.commons.vfs2.provider.sftp.SftpClientFactory
import org.apache.commons.vfs2.provider.sftp.SftpFileSystemConfigBuilder
import java.io.File
import java.time.Duration

class ApacheSftpClient(
    private val knownHostPath: String,
    private val onKeyRead: (String) -> ByteArray,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): ApacheVfsClient(dispatcher) {

    override fun applyOptions(options: FileSystemOptions, storageConnection: StorageConnection) {
        val sftpConnection = storageConnection as StorageConnection.Sftp

        SftpFileSystemConfigBuilder.getInstance().also { builder ->
            builder.setConnectTimeout(options, Duration.ofMillis(CONNECTION_TIMEOUT.toLong()))
            builder.setSessionTimeout(options, Duration.ofMillis(CONNECTION_TIMEOUT.toLong()))
            builder.setPreferredAuthentications(options, "publickey,password")
            builder.setFileNameEncoding(options, sftpConnection.encoding)
            builder.setUserDirIsRoot(options, false) // true occurs path mismatch
            // Known hosts
            if (storageConnection.ignoreKnownHosts) {
                builder.setStrictHostKeyChecking(options, "no")
            } else {
                builder.setStrictHostKeyChecking(options, "ask")
                builder.setKnownHosts(options, File(knownHostPath))
            }
            // Key
            (sftpConnection.keyData?.encodeToByteArray() ?: sftpConnection.keyFileUri?.let { uri ->
                try { onKeyRead(uri) } catch (e: Exception) { null }
            })?.let { keyBinary ->
                val identity = BytesIdentityInfo(normalizePrivateKey(keyBinary), sftpConnection.keyPassphrase?.encodeToByteArray())
                builder.setIdentityProvider(options, identity)
            }
        }
    }

    override fun readHomePath(
        host: String,
        port: Int,
        user: String?,
        password: String?,
        options: FileSystemOptions,
    ): String? {
        val session = SftpClientFactory.createConnection(host, port, user?.toCharArray(), password?.toCharArray(), options)
        return try {
            val channel = session.openChannel("sftp") as ChannelSftp
            channel.connect(CONNECTION_TIMEOUT)
            try {
                SftpFileSystemConfigBuilder.getInstance().getFileNameEncoding(options)?.let {
                    channel.setFilenameEncoding(it)
                }
                channel.home
            } catch (e: SftpException) {
                logW(e)
                null
            }
        } finally {
            session.disconnect() // channels are also closed
        }
    }

    /** JSch handles * and ? as wildcards and VFS does not escape them, so VFS cannot find the file with such a name. */
    override fun isDirectDeletionRequired(file: FileObject): Boolean {
        return file.name.pathDecoded.let { it != it.escapeWildcard() } || super.isDirectDeletionRequired(file)
    }

    override fun deleteDirectly(
        path: String,
        host: String,
        port: Int,
        user: String?,
        password: String?,
        options: FileSystemOptions,
    ) {
        val session = SftpClientFactory.createConnection(host, port, user?.toCharArray(), password?.toCharArray(), options)
        try {
            val channel = session.openChannel("sftp") as ChannelSftp
            channel.connect(CONNECTION_TIMEOUT)
            SftpFileSystemConfigBuilder.getInstance().getFileNameEncoding(options)?.let {
                channel.setFilenameEncoding(it)
            }
            // The attributes of lstat and ls are of the link itself, so isDir is false for a link.
            if (channel.lstat(path.escapeWildcard()).isDir) {
                deleteFolderRecursively(
                    path = path,
                    getEntries = { folder ->
                        channel.ls(folder.escapeWildcard()).map {
                            val entry = it as ChannelSftp.LsEntry
                            FolderEntry(entry.filename, entry.attrs.isDir)
                        }
                    },
                    deleteFile = { channel.rm(it.escapeWildcard()) },
                    deleteFolder = { channel.rmdir(it.escapeWildcard()) },
                )
            } else {
                channel.rm(path.escapeWildcard())
            }
        } finally {
            session.disconnect() // channels are also closed
        }
    }

    private fun String.escapeWildcard(): String = replace(Regex("""[\\*?]""")) { "\\" + it.value }

}
