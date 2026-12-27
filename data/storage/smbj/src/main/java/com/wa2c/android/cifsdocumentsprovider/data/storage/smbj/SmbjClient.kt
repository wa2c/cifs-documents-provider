package com.wa2c.android.cifsdocumentsprovider.data.storage.smbj

import android.os.ProxyFileDescriptorCallback
import android.util.LruCache
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.msfscc.fileinformation.FileBasicInformation
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.commons.EnumWithValue
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskEntry
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import com.wa2c.android.cifsdocumentsprovider.common.exception.StorageException
import com.wa2c.android.cifsdocumentsprovider.common.utils.appendChild
import com.wa2c.android.cifsdocumentsprovider.common.utils.appendSeparator
import com.wa2c.android.cifsdocumentsprovider.common.utils.fileName
import com.wa2c.android.cifsdocumentsprovider.common.utils.isDirectoryUri
import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.utils.logE
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.utils.throwStorageCommonException
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.common.values.OPEN_FILE_LIMIT_DEFAULT
import com.wa2c.android.cifsdocumentsprovider.common.values.OPEN_FILE_LIMIT_MAX
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageClient
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageConnection
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageFile
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageRequest
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.FolderEntry
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.SharedCreator
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.FolderCopySource
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.LinkTarget
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.copyFolderRecursively
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.deleteFolderRecursively
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.isLinkReparseTag
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.getCause
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.isInvalidFileName
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.rename
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.toUncSeparator
import com.wa2c.android.cifsdocumentsprovider.data.storage.smbj.utils.SmbjSecurityProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

/**
 * SMBJ Client
 */
class SmbjClient(
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
): StorageClient {

    /** Session cache */
    private val sessionCache = object : LruCache<StorageConnection, Session>(OPEN_FILE_LIMIT_MAX) {
        override fun entryRemoved(evicted: Boolean, key: StorageConnection?, oldValue: Session?, newValue: Session?) {
            try {
                if (oldValue?.connection?.isConnected == true) {
                    oldValue.close()
                    logD("Session Disconnected: ${key?.name}")
                }
            } catch (e: Exception) {
                logE(e)
            }
            super.entryRemoved(evicted, key, oldValue, newValue)
            logD("Session Removed: ${key?.name}")
        }
    }

    /** DiskShare cache */
    private val diskShareCache = object : LruCache<StorageConnection, DiskShare>(OPEN_FILE_LIMIT_DEFAULT) {
        override fun entryRemoved(evicted: Boolean, key: StorageConnection?, oldValue: DiskShare?, newValue: DiskShare?) {
            try {
                if (oldValue?.isConnected == true) {
                    oldValue.close()
                    logD("DiskShare Disconnected: ${key?.name}")
                }
            } catch (e: Exception) {
                logE(e)
            }
            super.entryRemoved(evicted, key, oldValue, newValue)
            logD("DiskShare Removed: ${key?.name}")
        }
    }

    /** Creating sessions and disk shares. If several are created at the same time, caching one closes the others in use. */
    private val sessionCreator = SharedCreator<StorageConnection, Session>()
    private val diskShareCreator = SharedCreator<StorageConnection, DiskShare>()

    private fun getCachedSession(connection: StorageConnection): Session? {
        return sessionCache[connection]?.takeIf { it.connection.isConnected }
    }

    private fun getCachedDiskShare(key: StorageConnection): DiskShare? {
        return diskShareCache[key]?.takeIf { it.isConnected && it.treeConnect.session.connection.isConnected }
    }

    /**
     * Get session
     */
    private fun getSession(connection: StorageConnection.Cifs): Session {
        getCachedSession(connection)?.let { return it }
        return sessionCreator.get(connection) {
            // It may have been created just before.
            getCachedSession(connection) ?: createSession(connection).also { sessionCache.put(connection, it) }
        }
    }

    /**
     * Use a session.
     * @param temporary True to use a new session, which is closed after use. The sessions in use are not affected.
     */
    private fun <T> useSession(connection: StorageConnection.Cifs, temporary: Boolean, process: (Session) -> T): T {
        if (!temporary) return process(getSession(connection))
        val session = createSession(connection)
        try {
            return process(session)
        } finally {
            try {
                session.connection.close() // Log off and disconnect
            } catch (e: Exception) {
                logW(e)
            }
        }
    }

    /**
     * Create a session
     */
    private fun createSession(connection: StorageConnection.Cifs): Session {
        val config = SmbConfig.builder()
            .withDfsEnabled(connection.enableDfs)
            .withEncryptData(connection.enableEncryption)
            // The directory cache conflicts with changes in the folder. (listing fails with STATUS_FILE_CLOSED)
            .withDirectoryLeasingEnabled(false)
            // The default BouncyCastle MAC is too slow to sign SMB 3 messages.
            .withSecurityProvider(SmbjSecurityProvider())
            // Large reads (default 1 MB) in the connection make the other requests wait long, e.g. listing while reading a file.
            .withReadBufferSize(READ_BUFFER_SIZE)
            .build()
        val client = SMBClient(config)
        val port = connection.port?.toIntOrNull()

        val context = when {
            connection.isAnonymous -> AuthenticationContext.anonymous() // Anonymous
            connection.isGuest -> AuthenticationContext.guest() // Guest if empty username
            else -> AuthenticationContext(
                connection.user,
                (connection.password ?: "").toCharArray(),
                connection.domain
            )
        }

        return (port?.let { client.connect(connection.host, it) } ?: client.connect(connection.host))
            .authenticate(context)
    }

    /**
     * Check file exists
     */
    private fun DiskShare.exists(path: String): Boolean {
        return try {
            if (path.isEmpty()) true
            else if (path.isDirectoryUri) folderExists(path)
            else fileExists(path)
        } catch (_: Exception) {
            false
        }
    }

    private fun throwDifferentShare(): Nothing {
        throw StorageException.Operation.Unsupported(
            UnsupportedOperationException("Moving between different shares is not supported.")
        )
    }

    /**
     * Get DiskShare
     */
    private fun <T> useDiskShare(request: StorageRequest, ignoreCache: Boolean = false, process: (DiskShare) -> T): T {
        val connection = request.connection as StorageConnection.Cifs
        if (ignoreCache) {
            // The share is closed with the session.
            return useSession(connection, temporary = true) { process(it.connectShare(request.shareName) as DiskShare) }
        }
        val key = connection.copy(folder = request.shareName)
        val diskShare = getCachedDiskShare(key) ?: diskShareCreator.get(key) {
            // It may have been created just before.
            getCachedDiskShare(key)?.let { return@get it }

            (getSession(connection).connectShare(request.shareName) as DiskShare).also {
                // Putting the same instance closes it.
                if (diskShareCache[key] !== it) diskShareCache.put(key, it)
            }
        }
        return process(diskShare)
    }


    /**
     * Open File
     * @param existsRequired True not to create the file. Checking it before opening is not used, because each request may wait long while a large file is read.
     */
    private fun openDiskFile(diskShare: DiskShare, sharePath: String, isRead: Boolean, existsRequired: Boolean = false, isTruncate: Boolean = false): File {
        return try {
            if (isRead) {
                diskShare.openFile(
                    sharePath.ifEmpty { "/" },
                    setOf(AccessMask.GENERIC_READ),
                    setOf(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    // Allow the other handles, e.g. writing the same file in this app, as JCIFS-ng does.
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    null,
                )
            } else {
                diskShare.openFile(
                    sharePath,
                    setOf(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE, AccessMask.DELETE),
                    setOf(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    when {
                        existsRequired && isTruncate -> SMB2CreateDisposition.FILE_OVERWRITE
                        existsRequired -> SMB2CreateDisposition.FILE_OPEN
                        isTruncate -> SMB2CreateDisposition.FILE_OVERWRITE_IF
                        else -> SMB2CreateDisposition.FILE_OPEN_IF
                    },
                    null,
                )
            }
        } catch (e: SMBApiException) {
            if (existsRequired && e.status in notFoundStatus) throw StorageException.File.NotFound(e)
            throw e
        }
    }

    private fun FileAllInformation.toStorageFile(uriText: String): StorageFile {
        return StorageFile(
            name = uriText.fileName,
            uri = uriText,
            size = standardInformation.endOfFile,
            lastModified = basicInformation.changeTime.toEpochMillis(),
            isDirectory = standardInformation.isDirectory
        )
    }

    /**
     * Rename or move a file or a folder. If it is a link, the link itself is renamed.
     */
    private fun renameEntry(diskShare: DiskShare, sharePath: String, targetSharePath: String, targetUri: String): StorageFile {
        // NOTE: Samba refuses to open a symbolic link itself for reading the data.
        return diskShare.openEntry(sharePath.trimEnd(URI_SEPARATOR), AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES).use { diskEntry ->
            diskEntry.rename(targetSharePath.trimEnd(URI_SEPARATOR).toUncSeparator())
            val info = diskEntry.fileInformation
            info.toStorageFile(if (info.standardInformation.isDirectory) targetUri.appendSeparator() else targetUri)
        }
    }

    private fun Long.has(attribute: FileAttributes) = EnumWithValue.EnumUtils.isSet(this, attribute)

    /** Open the entry itself, even if it is a link. */
    private fun DiskShare.openEntry(path: String, vararg accessMask: AccessMask): DiskEntry = open(
        path, accessMask.toSet(), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN,
        setOf(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT),
    )

    private val DiskEntry.attributes: Long
        get() = getFileInformation(FileBasicInformation::class.java).fileAttributes

    /**
     * True if the listed entry is a link.
     * @param isReparsePoint True if the entry itself is a reparse point.
     */
    private fun FileIdBothDirectoryInformation.isLink(isReparsePoint: () -> Boolean): Boolean {
        return if (fileAttributes.has(FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT)) {
            isLinkReparseTag(eaSize) // In the list, the EA size of a reparse point is its tag.
        } else {
            isReparsePoint() // Samba lists a symbolic link as its target.
        }
    }

    private fun DiskShare.getFolderEntries(path: String): List<FolderEntry> = list(path).filter { !it.fileName.isInvalidFileName }.map { info ->
        val isLink = info.isLink {
            openEntry(path.appendChild(info.fileName, false), AccessMask.FILE_READ_ATTRIBUTES)
                .use { it.attributes.has(FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT) }
        }
        FolderEntry(
            name = info.fileName,
            isFolder = info.fileAttributes.has(FileAttributes.FILE_ATTRIBUTE_DIRECTORY) && !isLink,
            isLink = isLink,
        )
    }

    /**
     * Delete a file, or a folder with its contents. Links are not followed. (Only the link itself is deleted)
     */
    private fun deleteEntry(diskShare: DiskShare, sharePath: String) {
        fun open(path: String) = diskShare.openEntry(path, AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES)

        // For a reparse point
        fun isLink(path: String): Boolean {
            val name = path.substringAfterLast(URI_SEPARATOR)
            return diskShare.list(path.substringBeforeLast(URI_SEPARATOR, ""), name)
                .first { it.fileName.equals(name, ignoreCase = true) }.isLink { true }
        }

        val isDeleted = open(sharePath).use {
            val attributes = it.attributes
            val isFolder = attributes.has(FileAttributes.FILE_ATTRIBUTE_DIRECTORY)
                    && !(attributes.has(FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT) && isLink(sharePath))
            if (!isFolder) it.deleteOnClose()
            !isFolder
        }
        if (isDeleted) return

        deleteFolderRecursively(
            path = sharePath,
            getEntries = { diskShare.getFolderEntries(it) },
            deleteFile = { path ->
                try {
                    open(path).use { it.deleteOnClose() }
                } catch (e: SMBApiException) {
                    if (e.status != NtStatus.STATUS_DELETE_PENDING) throw e // Already deleted
                }
            },
            deleteFolder = { diskShare.rmdir(it, false) },
        )
    }

    /**
     * Copy a file. The contents are copied if the source is a link.
     */
    private fun copyFile(sourceShare: DiskShare, sourcePath: String, targetShare: DiskShare, targetPath: String): FileAllInformation {
        return openDiskFile(sourceShare, sourcePath, isRead = true, existsRequired = true).use { sourceEntry ->
            openDiskFile(targetShare, targetPath, isRead = false).use { targetEntry ->
                if (sourceShare === targetShare) {
                    sourceEntry.remoteCopyTo(targetEntry)
                } else {
                    // The server cannot copy between different shares.
                    sourceEntry.inputStream.use { input ->
                        targetEntry.outputStream.use { output -> input.copyTo(output, READ_BUFFER_SIZE) }
                    }
                }
                targetEntry.fileInformation
            }
        }
    }

    /**
     * Copy a folder and its contents.
     */
    private suspend fun CoroutineScope.copyFolder(sourceRequest: StorageRequest, targetRequest: StorageRequest) {
        val isSameHost = sourceRequest.connection.host.equals(targetRequest.connection.host, ignoreCase = true)
        // The index number is unique in the volume. The name is of the real file, even if it is opened with a link.
        fun DiskShare.getId(path: String): Any = getFileInformation(path).let { it.internalInformation.indexNumber to it.nameInformation }

        // NOTE: The share is got every time, because it may be disconnected while copying.
        copyFolderRecursively(
            source = object : FolderCopySource {
                override suspend fun getEntries(path: String) = retryInUse { useDiskShare(sourceRequest) { it.getFolderEntries(path) } }
                override suspend fun getFolderId(path: String): Any = useDiskShare(sourceRequest) { it.getId(path) }
                override suspend fun resolveLink(path: String): LinkTarget? = try {
                    val info = useDiskShare(sourceRequest) { it.getFileInformation(path) }
                    LinkTarget(path, info.standardInformation.isDirectory)
                } catch (e: SMBApiException) {
                    if (e.status in brokenLinkStatus) null else throw e
                } catch (_: StackOverflowError) {
                    null // SMBJ follows the links pointing to each other endlessly.
                }
            },
            sourcePath = sourceRequest.sharePath,
            targetPath = targetRequest.sharePath,
            followLinks = sourceRequest.connection.copyLinkContents,
            createFolder = { path -> useDiskShare(targetRequest) { it.mkdir(path) } },
            copyFile = { sourcePath, targetPath ->
                ensureActive()
                retryInUse {
                    useDiskShare(sourceRequest) { source ->
                        useDiskShare(targetRequest) { target -> copyFile(source, sourcePath, target, targetPath) }
                    }
                }
            },
            getTargetFolderId = { path -> if (isSameHost) useDiskShare(targetRequest) { it.getId(path) } else null },
        )
    }

    /** The server denies renaming a folder if a file in the folder is in use. */
    private fun isRenameInUse(request: StorageRequest): (Exception) -> Boolean = { e ->
        request.sharePath.isDirectoryUri && (e.getCause() as? SMBApiException)?.status == NtStatus.STATUS_ACCESS_DENIED
    }

    private fun Throwable.isSharingViolation(): Boolean {
        return (getCause() as? SMBApiException)?.status == NtStatus.STATUS_SHARING_VIOLATION
    }

    /**
     * Retry for a while if the file is in use.
     * The system closes a file asynchronously, so the previous handle may remain just after an app closed the file.
     */
    private suspend fun <T> retryInUse(
        isInUse: (Exception) -> Boolean = { it.isSharingViolation() },
        block: suspend () -> T,
    ): T {
        repeat(IN_USE_RETRY_COUNT) {
            try {
                return block()
            } catch (e: Exception) {
                if (!isInUse(e)) throw e
            }
            delay(IN_USE_RETRY_INTERVAL.milliseconds)
        }
        return block()
    }

    private suspend fun <T> runHandling(
        request: StorageRequest,
        isRetryEnabled: Boolean = true,
        block: suspend CoroutineScope.() -> T
    ): T {
        return withContext(dispatcher) {
            try {
                return@withContext if (isRetryEnabled) retryInUse { block() } else block()
            } catch (e: Exception) {
                logE(e)
                val c = e.getCause()
                c.throwStorageCommonException()
                when (c) {
                    is SMBApiException -> {
                        if (c.status == NtStatus.STATUS_ACCESS_DENIED || c.status == NtStatus.STATUS_LOGON_FAILURE) {
                            throw StorageException.Security.Auth(e, request.connection.id)
                        } else if (c.status == NtStatus.STATUS_BAD_NETWORK_NAME || c.status == NtStatus.STATUS_BAD_NETWORK_PATH) {
                            throw StorageException.File.NotFound(e)
                        }
                    }
                }
                throw StorageException.Error(e)
            }
        }
    }

    override suspend fun getFile(request: StorageRequest, ignoreCache: Boolean): StorageFile {
        return runHandling(request) {
            if (request.isRoot || request.isShareRoot) {
                StorageFile(
                    request.connection.name,
                    request.connection.uri,
                    0,
                    0,
                    true,
                )
            } else {
                useDiskShare(request, ignoreCache) { diskShare ->
                    if (!diskShare.exists(request.sharePath)) throw StorageException.File.NotFound()
                    val info = diskShare.getFileInformation(request.sharePath)
                    info.toStorageFile(request.uri)
                }
            }
        }
    }

    override suspend fun getChildren(request: StorageRequest, ignoreCache: Boolean): List<StorageFile> {
        return runHandling(request) {
            if (request.isRoot) {
                // Root
                val connection = request.connection as StorageConnection.Cifs
                useSession(connection, temporary = ignoreCache) { session ->
                    val transport = SMBTransportFactories.SRVSVC.getTransport(session)
                    ServerService(transport).shares0
                }
                    .filter { !it.netName.isInvalidFileName }
                    .map { info ->
                        StorageFile(
                            name = info.netName,
                            uri = request.uri.appendChild(info.netName, true),
                            size = 0,
                            lastModified = 0,
                            isDirectory = true,
                        )
                    }
            } else {
                // Shared folder
                useDiskShare(request, ignoreCache) { diskShare ->
                    if (!diskShare.exists(request.sharePath)) throw StorageException.File.NotFound()
                    diskShare.list(request.sharePath)
                        .filter { !it.fileName.isInvalidFileName }
                        .map { info ->
                            val isDirectory = EnumWithValue.EnumUtils.isSet(
                                info.fileAttributes,
                                FileAttributes.FILE_ATTRIBUTE_DIRECTORY
                            )
                            StorageFile(
                                name = info.fileName,
                                uri = request.uri.appendChild(info.fileName, isDirectory),
                                size = info.endOfFile,
                                lastModified = info.changeTime.toEpochMillis(),
                                isDirectory = isDirectory,
                            )
                        }
                }
            }
        }
    }


    override suspend fun exists(request: StorageRequest): Boolean {
        return runHandling(request) {
            useDiskShare(request) { diskShare ->
                // NOTE: Do not use DiskShare.exists(), it returns false on errors.
                val path = request.sharePath.trimEnd(URI_SEPARATOR)
                path.isEmpty() || diskShare.fileExists(path) || diskShare.folderExists(path)
            }
        }
    }

    override suspend fun createDirectory(
        request: StorageRequest,
    ): StorageFile {
        return runHandling(request) {
            useDiskShare(request) { diskShare ->
                diskShare.mkdir(request.sharePath)
                diskShare.getFileInformation(request.sharePath)
            }.toStorageFile(request.uri)
        }
    }

    override suspend fun createFile(request: StorageRequest): StorageFile {
        return runHandling(request) {
            useDiskShare(request) { diskShare ->
                openDiskFile(diskShare, request.sharePath, isRead = false).use { f ->
                    f.fileInformation
                }
            }.toStorageFile(request.uri)
        }
    }

    override suspend fun copyFile(
        sourceRequest: StorageRequest,
        targetRequest: StorageRequest,
    ): StorageFile {
        if (sourceRequest.sharePath.isDirectoryUri) {
            // Each file is retried instead of the whole.
            return runHandling(sourceRequest, isRetryEnabled = false) {
                copyFolder(sourceRequest, targetRequest)
                useDiskShare(targetRequest) { it.getFileInformation(targetRequest.sharePath) }
                    .toStorageFile(targetRequest.uri.appendSeparator())
            }
        }
        return runHandling(sourceRequest) {
            useDiskShare(sourceRequest) { source ->
                useDiskShare(targetRequest) { target ->
                    copyFile(source, sourceRequest.sharePath, target, targetRequest.sharePath)
                }
            }.toStorageFile(targetRequest.uri)
        }
    }

    override suspend fun renameFile(
        request: StorageRequest,
        newName: String,
    ): StorageFile {
        return runHandling(request) {
            retryInUse(isRenameInUse(request)) { useDiskShare(request) { diskShare ->
                renameEntry(diskShare, request.sharePath, request.sharePath.rename(newName), request.uri.rename(newName))
            } }
        }
    }

    override suspend fun moveFile(
        sourceRequest: StorageRequest,
        targetRequest: StorageRequest,
    ): StorageFile {
        return runHandling(sourceRequest) {
            // Renaming works only in the same share
            if (sourceRequest.connection != targetRequest.connection
                || !sourceRequest.shareName.equals(targetRequest.shareName, ignoreCase = true)
            ) throwDifferentShare()
            retryInUse(isRenameInUse(sourceRequest)) { useDiskShare(sourceRequest) { diskShare ->
                renameEntry(diskShare, sourceRequest.sharePath, targetRequest.sharePath, targetRequest.uri)
            } }
        }
    }

    override suspend fun deleteFile(request: StorageRequest): Boolean {
        return runHandling(request) {
            try {
                useDiskShare(request) { diskShare ->
                    val path = request.sharePath.trimEnd(URI_SEPARATOR)
                    deleteEntry(diskShare, path)
                }
                true
            } catch (e: Exception) {
                if ((e as? SMBApiException)?.status == NtStatus.STATUS_DELETE_PENDING) return@runHandling true // Already deleted
                if (e.isSharingViolation()) throw e // retry
                logW(e)
                false
            }
        }
    }

    override suspend fun getProxyFileDescriptorCallback(
        request: StorageRequest,
        mode: AccessMode,
        onFileRelease: suspend () -> Unit
    ): ProxyFileDescriptorCallback {
        return runHandling(request) {
            val diskFile = useDiskShare(request) {
                openDiskFile(it, request.sharePath, isRead = !mode.isWritable, existsRequired = true, isTruncate = mode.isTruncate)
            }.takeIf { !it.fileInformation.standardInformation.isDirectory } ?: throw StorageException.File.NotFound()
            val release: suspend () -> Unit = {
                diskFile.closeSilently()
                onFileRelease()
            }

            if (request.connection.safeTransfer) {
                SmbjProxyFileCallbackSafe(diskFile, mode, release)
            } else {
                SmbjProxyFileCallback(diskFile, mode, release)
            }
        }
    }

    override suspend fun removeCache(request: StorageRequest?): Boolean {
        return if (request == null) {
            diskShareCache.evictAll()
            sessionCache.evictAll()
            true
        } else {
            diskShareCache.remove(request.connection)
            sessionCache.remove(request.connection) != null
        }
    }

    override suspend fun close() {
        removeCache()
    }

    companion object {
        /** Retry count and interval (ms) if the file is in use */
        private const val IN_USE_RETRY_COUNT = 20
        private const val IN_USE_RETRY_INTERVAL = 100L
        /** SMB read size. Smaller sizes reduce the waiting of the other requests, but too small ones reduce the speed. */
        internal const val READ_BUFFER_SIZE = 128 * 1024

        private val notFoundStatus = setOf(NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND)
        /** Status of opening a link whose target does not exist, or is out of the share (absolute path in the server) */
        private val brokenLinkStatus = notFoundStatus + setOf(NtStatus.STATUS_OBJECT_NAME_INVALID, NtStatus.STATUS_STOPPED_ON_SYMLINK)
    }

}
