package com.wa2c.android.cifsdocumentsprovider.data.storage.jcifsng

import android.os.ProxyFileDescriptorCallback
import android.util.LruCache
import com.wa2c.android.cifsdocumentsprovider.common.exception.StorageException
import com.wa2c.android.cifsdocumentsprovider.common.utils.appendSeparator
import com.wa2c.android.cifsdocumentsprovider.common.utils.isDirectoryUri
import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.utils.logE
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.utils.throwStorageCommonException
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.common.values.CACHE_TIMEOUT
import com.wa2c.android.cifsdocumentsprovider.common.values.CONNECTION_TIMEOUT
import com.wa2c.android.cifsdocumentsprovider.common.values.OPEN_FILE_LIMIT_MAX
import com.wa2c.android.cifsdocumentsprovider.common.values.READ_TIMEOUT
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageClient
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageConnection
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageFile
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageRequest
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.FolderCopySource
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.FolderEntry
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.LinkTarget
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.copyFolderRecursively
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.deleteFolderRecursively
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.getCause
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.getRelativeSymlinkTarget
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.resolveLinkPath
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.SharedCreator
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.rename
import com.wa2c.android.cifsdocumentsprovider.data.storage.jcifsng.utils.JCifsNgCryptoProvider
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.context.CIFSContextWrapper
import jcifs.smb.NtStatus
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbAuthException
import jcifs.smb.SmbException
import jcifs.smb.SmbFile
import jcifs.smb.SmbLinkAccess
import jcifs.smb.SmbUnsupportedOperationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Properties


/**
 * JCIFS-ng Client
 */
class JCifsNgClient(
    private val isSmb1: Boolean,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
): StorageClient {

    init {
        JCifsNgCryptoProvider.init()
    }

    /** Session cache */
    private val contextCache = object : LruCache<StorageConnection, CIFSContext>(OPEN_FILE_LIMIT_MAX) {
        override fun entryRemoved(evicted: Boolean, key: StorageConnection?, oldValue: CIFSContext?, newValue: CIFSContext?) {
            try {
                oldValue?.close()
                logD("Session Disconnected: ${key?.name}")
            } catch (e: Exception) {
                logE(e)
            }
            super.entryRemoved(evicted, key, oldValue, newValue)
            logD("Session Removed: $key")
        }
    }

    /** Creating contexts. If several are created at the same time, caching one closes the others in use. */
    private val contextCreator = SharedCreator<StorageConnection, CIFSContext>()

    /**
     * Get the cached context.
     */
    private fun getCifsContext(connection: StorageConnection.Cifs): CIFSContext {
        contextCache[connection]?.let { return it }
        return contextCreator.get(connection) {
            // It may have been created just before.
            contextCache[connection] ?: createCifsContext(connection).also { contextCache.put(connection, it) }
        }
    }

    /**
     * Create a context. Anonymous if user and password are empty.
     */
    private fun createCifsContext(connection: StorageConnection.Cifs): CIFSContext {
        val property = Properties().apply {
            if (isSmb1) {
                setProperty("jcifs.smb.client.minVersion", "SMB1")
                setProperty("jcifs.smb.client.maxVersion", "SMB1")
            } else {
                setProperty("jcifs.smb.client.minVersion", "SMB202")
                setProperty("jcifs.smb.client.maxVersion", "SMB311")
            }
            setProperty("jcifs.smb.client.responseTimeout", READ_TIMEOUT.toString())
            setProperty("jcifs.smb.client.connTimeout", CONNECTION_TIMEOUT.toString())
            setProperty("jcifs.smb.client.attrExpirationPeriod", CACHE_TIMEOUT.toString())
            setProperty("jcifs.smb.client.dfs.disabled", (!connection.enableDfs).toString())
            setProperty("jcifs.smb.client.ipcSigningEnforced", (!connection.user.isNullOrEmpty() && connection.user != "guest").toString())
            setProperty("jcifs.smb.client.guestUsername", "cifs-documents-provider")
        }

        val context = BaseContext(PropertyConfiguration(property)).let {
            when {
                connection.isAnonymous -> it.withAnonymousCredentials() // Anonymous
                connection.isGuest -> it.withGuestCrendentials() // Guest if empty username
                else -> it.withCredentials(NtlmPasswordAuthenticator(connection.domain, connection.user, connection.password, null))
            }
        }
        logD("CIFSContext Created: $context")
        return CIFSContextWrapper(context)
    }

    /**
     * Get SMB file
     */
    private fun getSmbFile(
        request: StorageRequest,
        existsRequired: Boolean = false,
        context: CIFSContext = getCifsContext(request.connection as StorageConnection.Cifs),
    ): SmbFile {
        return getSmbFile(request.uri, context).also {
            if (existsRequired && !it.exists()) throw StorageException.File.NotFound()
        }
    }

    private fun getSmbFile(uri: String, context: CIFSContext): SmbFile {
        return SmbFile(uri, context).apply {
            connectTimeout = CONNECTION_TIMEOUT
            readTimeout = READ_TIMEOUT
        }
    }

    private fun StorageRequest.getContext(): CIFSContext = getCifsContext(connection as StorageConnection.Cifs)

    /**
     * Get the entries in a folder.
     * @param onEntry Receives the path, the file, and whether it is a link, of each entry. The file must be closed.
     */
    private fun getFolderEntries(uri: String, context: CIFSContext, onEntry: (String, SmbFile, isLink: Boolean) -> Unit): List<FolderEntry> {
        return getSmbFile(uri.appendSeparator(), context).use { folder ->
            val realFolderPath = SmbLinkAccess.getSmb1RealPath(folder)
            folder.listFiles().map { file ->
                val name = file.name.trimEnd(URI_SEPARATOR)
                val isLink = SmbLinkAccess.isListedLink(file, realFolderPath)
                FolderEntry(name = name, isFolder = file.isDirectory && !isLink, isLink = isLink)
                    .also { onEntry(uri.appendSeparator() + name, file, isLink) }
            }
        }
    }

    /**
     * Get the file which the server can open. Null if it does not exist.
     * @param uri URI without a trailing separator
     */
    private fun resolveLink(uri: String, context: CIFSContext): LinkTarget? {
        // smb://host/share/path
        val shareUri = uri.split(URI_SEPARATOR).take(4).joinToString(URI_SEPARATOR.toString())
        var path = uri.removePrefix(shareUri)
        try {
            repeat(MAX_SYMLINK_COUNT) {
                val current = shareUri + path
                val symlink = if (path.isEmpty()) null else getSmbFile(current, context).use { SmbLinkAccess.getSymlinkData(it) }
                if (symlink == null) {
                    return getSmbFile(current, context).use { if (it.exists()) LinkTarget(current, it.isDirectory) else null }
                }
                // An absolute path is a path in the server.
                val target = getRelativeSymlinkTarget(symlink)?.let { resolveLinkPath(path, it) } ?: return null
                path = if (target.isEmpty()) "" else URI_SEPARATOR + target
            }
        } catch (e: SmbException) {
            if (e.ntStatus !in brokenLinkStatus) throw e
        }
        return null
    }

    /**
     * Copy a folder and its contents.
     */
    private suspend fun CoroutineScope.copyFolder(sourceUri: String, sourceRequest: StorageRequest, targetRequest: StorageRequest) {
        val isSameHost = sourceRequest.connection.host.equals(targetRequest.connection.host, ignoreCase = true)
        // The index is unique in the volume. The real path is used on SMB1, which does not support the index.
        fun getId(uri: String, context: CIFSContext): Any? = getSmbFile(uri.appendSeparator(), context).use { folder ->
            if (SmbLinkAccess.isSmb1(folder)) {
                SmbLinkAccess.getSmb1RealPath(folder)?.let { "${folder.share}$it".lowercase() }
            } else {
                folder.fileIndex().takeIf { it != 0L }
            }
        }

        copyFolderRecursively(
            source = object : FolderCopySource {
                override suspend fun getEntries(path: String) =
                    getFolderEntries(path, sourceRequest.getContext()) { _, file, _ -> file.close() }
                override suspend fun resolveLink(path: String) = resolveLink(path, sourceRequest.getContext())
                override suspend fun getFolderId(path: String) = getId(path, sourceRequest.getContext())
            },
            sourcePath = sourceUri,
            targetPath = targetRequest.uri,
            followLinks = sourceRequest.connection.copyLinkContents,
            createFolder = { path -> getSmbFile(path.appendSeparator(), targetRequest.getContext()).use { it.mkdir() } },
            copyFile = { sourcePath, targetPath ->
                ensureActive()
                getSmbFile(sourcePath, sourceRequest.getContext()).use { source ->
                    getSmbFile(targetPath, targetRequest.getContext()).use { target -> source.copyTo(target) }
                }
            },
            getTargetFolderId = { path -> if (isSameHost) getId(path, targetRequest.getContext()) else null },
        )
    }

    /**
     * Check that no link is changed on SMB1. The server follows links, so the target of the link would be changed instead.
     * The contents of a link are also refused, because the calling app may change them one by one if the link is refused.
     * @param checkContents True to check the contents of the folder too
     */
    private fun checkSmb1Link(request: StorageRequest, checkContents: Boolean) {
        if (!isSmb1) return
        fun throwLink(uri: String): Nothing {
            logW("Link refused: $uri")
            throw StorageException.Operation.Unsupported(UnsupportedOperationException("Links cannot be deleted, renamed or moved on SMB1."))
        }

        val context = request.getContext()
        // The connected folder may be a link.
        val baseRequest = StorageRequest(request.connection).takeIf { it.shareName.isNotEmpty() }
            ?: StorageRequest(request.connection, request.shareName)
        val path = request.sharePath.removePrefix(baseRequest.sharePath.trimEnd(URI_SEPARATOR))
        val isFolder = getSmbFile(baseRequest.uri.appendSeparator(), context).use { base ->
            getSmbFile(request.uri.trimEnd(URI_SEPARATOR), context).use { file ->
                if (SmbLinkAccess.isSmb1LinkIncluded(base, file, path)) throwLink(request.uri)
                file.isDirectory
            }
        }

        fun checkFolder(uri: String) {
            getFolderEntries(uri, context) { _, file, _ -> file.close() }.forEach { entry ->
                val entryUri = uri.appendSeparator() + entry.name
                if (entry.isLink) throwLink(entryUri)
                if (entry.isFolder) checkFolder(entryUri)
            }
        }
        if (checkContents && isFolder) checkFolder(request.uri.trimEnd(URI_SEPARATOR))
    }

    /**
     * Rename or move a file or a folder. If it is a link, the link itself is renamed.
     */
    private fun renameEntry(sourceRequest: StorageRequest, targetRequest: StorageRequest): StorageFile {
        checkSmb1Link(sourceRequest, checkContents = false)
        return getSmbFile(sourceRequest).use { source ->
            getSmbFile(targetRequest).use { target ->
                SmbLinkAccess.rename(source, target)
                target.toStorageFile()
            }
        }
    }

    /**
     * Delete a file, or a folder with its contents. Links are not followed. (Only the link itself is deleted)
     * @param uri URI without a trailing separator
     */
    private fun deleteEntry(uri: String, context: CIFSContext) {
        val isDeleted = getSmbFile(uri, context).use { file ->
            when {
                SmbLinkAccess.isLink(file) -> SmbLinkAccess.deleteLink(file)
                file.isDirectory -> return@use false
                else -> file.delete()
            }
            true
        }
        if (isDeleted) return

        // The listed files are reused, because their attributes are already loaded.
        val files = mutableMapOf<String, SmbFile>()
        val links = mutableSetOf<String>()
        try {
            deleteFolderRecursively(
                path = uri,
                getEntries = { folder ->
                    getFolderEntries(folder, context) { path, file, isLink ->
                        files[path] = file
                        if (isLink) links.add(path)
                    }
                },
                deleteFile = { path ->
                    files.getValue(path).use { if (path in links) SmbLinkAccess.deleteLink(it) else it.delete() }
                    files.remove(path)
                },
                // The contents are already deleted.
                deleteFolder = { path ->
                    (files.remove(path) ?: getSmbFile(path.appendSeparator(), context)).use { it.delete() }
                },
            )
        } finally {
            files.values.forEach { it.close() } // Remaining files on error
        }
    }

    /**
     * Use SMB file.
     * @param ignoreCache True to use a new context, which is closed after use. The contexts in use are not affected.
     */
    private fun <T> useSmbFile(request: StorageRequest, ignoreCache: Boolean, existsRequired: Boolean, process: (SmbFile) -> T): T {
        if (!ignoreCache) return getSmbFile(request, existsRequired).use(process)
        val context = createCifsContext(request.connection as StorageConnection.Cifs)
        try {
            return getSmbFile(request, existsRequired, context).use(process)
        } finally {
            try {
                context.close() // Disconnect
            } catch (e: Exception) {
                logW(e)
            }
        }
    }

    /**
     * Convert SmbFile to StorageFile
     */
    private fun SmbFile.toStorageFile(): StorageFile {
        val urlText = url.toString()
        val isDir = urlText.isDirectoryUri || isDirectory
        return StorageFile(
            name = name.trim('/'),
            uri = if (isDir) urlText.appendSeparator() else urlText,
            size = if (isDir || !isFile) 0 else length(),
            lastModified = lastModified,
            isDirectory = isDir,
        )
    }

    private suspend fun <T> runHandling(
        request: StorageRequest,
        block: suspend CoroutineScope.() -> T
    ): T {
        return withContext(dispatcher) {
            try {
                return@withContext block()
            } catch (e: Exception) {
                logE(e)
                if (e is StorageException.Operation) throw e
                val c = e.getCause()
                c.throwStorageCommonException()
                when (c) {
                    is SmbUnsupportedOperationException -> {
                        throw StorageException.Operation.Unsupported(e)
                    }
                    is SmbAuthException -> {
                        throw StorageException.Security.Auth(e, request.connection.id)
                    }
                    is SmbException -> {
                        if (c.ntStatus in warningStatus) throw StorageException.File.NotFound(e)
                        else throw StorageException.Error(e)
                    }
                }
                throw StorageException.Error(e)
            }
        }
    }

    /**
     * Get file
     */
    override suspend fun getFile(request: StorageRequest, ignoreCache: Boolean): StorageFile {
        return  runHandling(request) {
            useSmbFile(request, ignoreCache = ignoreCache, existsRequired = true) { it.toStorageFile() }
        }
    }

    /**
     * Get children StorageFile list
     */
    override suspend fun getChildren(request: StorageRequest, ignoreCache: Boolean): List<StorageFile> {
        return  runHandling(request) {
            // The URI of a folder must end with a separator. Otherwise the URIs of the children are wrong.
            val folderRequest = if (request.uri.isDirectoryUri) request else request.copy(path = request.path?.appendSeparator())
            useSmbFile(folderRequest, ignoreCache = ignoreCache, existsRequired = false) { parent ->
                parent.listFiles().map { child ->
                    child.use { it.toStorageFile() }
                }
            }
        }
    }

    /**
     * Check file or directory exists
     */
    override suspend fun exists(request: StorageRequest): Boolean {
        return runHandling(request) {
            getSmbFile(request).use { it.exists() }
        }
    }

    /**
     * Create new directory.
     */
    override suspend fun createDirectory(request: StorageRequest): StorageFile {
        return runHandling(request) {
            getSmbFile(request).use {
                it.mkdir()
                it.toStorageFile()
            }
        }
    }

    /**
     * Create new file.
     */
    override suspend fun createFile(request: StorageRequest): StorageFile {
        return runHandling(request) {
            getSmbFile(request).use { file ->
                file.createNewFile()
                file.toStorageFile()
            }
        }
    }

    /**
     * Copy file
     */
    override suspend fun copyFile(
        sourceRequest: StorageRequest,
        targetRequest: StorageRequest,
    ): StorageFile {
        return runHandling(sourceRequest) {
            // JCIFS-ng does not follow symbolic links.
            val link = resolveLink(sourceRequest.uri.trimEnd(URI_SEPARATOR), sourceRequest.getContext())
                ?: throw StorageException.File.NotFound()
            if (link.isFolder) {
                copyFolder(link.path, sourceRequest, targetRequest)
                getSmbFile(targetRequest.uri.appendSeparator(), targetRequest.getContext()).use { it.toStorageFile() }
            } else {
                getSmbFile(link.path, sourceRequest.getContext()).use { source ->
                    getSmbFile(targetRequest).use { target ->
                        source.copyTo(target)
                        target.toStorageFile()
                    }
                }
            }
        }
    }

    /**
     * Rename file
     */
    override suspend fun renameFile(
        request: StorageRequest,
        newName: String,
    ): StorageFile {
        return runHandling(request) {
            renameEntry(request, request.replacePathByUri(request.uri.rename(newName)))
        }
    }

    /**
     * Move file
     */
    override suspend fun moveFile(
        sourceRequest: StorageRequest,
        targetRequest: StorageRequest,
    ): StorageFile {
        return runHandling(sourceRequest) {
            if (sourceRequest.connection == targetRequest.connection) {
                // Same connection
                renameEntry(sourceRequest, targetRequest)
            } else {
                // Different connection
                checkSmb1Link(sourceRequest, checkContents = true) // Before copying
                copyFile(sourceRequest, targetRequest).also {
                    deleteFile(sourceRequest)
                }
            }
        }
    }

    /**
     * Delete file
     */
    override suspend fun deleteFile(
        request: StorageRequest,
    ): Boolean {
        return runHandling(request) {
            try {
                checkSmb1Link(request, checkContents = true) // Before deleting any file
                deleteEntry(request.uri.trimEnd(URI_SEPARATOR), request.getContext())
                true
            } catch (e: StorageException.Operation) {
                throw e
            } catch (e: Exception) {
                logW(e)
                false
            }
        }
    }

    /**
     * Get ProxyFileDescriptorCallback
     */
    override suspend fun getProxyFileDescriptorCallback(
        request: StorageRequest,
        mode: AccessMode,
        onFileRelease: suspend () -> Unit
    ): ProxyFileDescriptorCallback {
        return runHandling(request) {
            val file = getSmbFile(request, existsRequired = true).takeIf { it.isFile } ?: throw StorageException.File.NotFound()
            if (mode.isTruncate) {
                // Default sharing (all): the file may be read at the same time.
                file.openRandomAccess(mode.smbMode).use { it.setLength(0) }
            }
            val release: suspend () -> Unit = {
                try { file.close() } catch (e: Exception) { logE(e) }
                onFileRelease()
            }

            if (request.connection.safeTransfer) {
                JCifsNgProxyFileCallbackSafe(file, mode, release)
            } else {
                JCifsNgProxyFileCallback(file, mode, release)
            }
        }
    }

    override suspend fun removeCache(request: StorageRequest?): Boolean {
        return if (request == null) {
            contextCache.evictAll()
            true
        } else {
            contextCache.remove(request.connection) != null
        }
    }

    override suspend fun close() {
        removeCache()
    }

    companion object {
        /** Warning status */
        private val warningStatus = arrayOf(
            NtStatus.NT_STATUS_BAD_NETWORK_NAME, // No root folder
            NtStatus.NT_STATUS_OBJECT_NAME_NOT_FOUND, // No sub folder
        )

        /** Limit of the symbolic links pointing to another symbolic link */
        private const val MAX_SYMLINK_COUNT = 10

        /** Status of opening a link whose target does not exist, or is on the path of another symbolic link */
        private val brokenLinkStatus = arrayOf(
            NtStatus.NT_STATUS_OBJECT_NAME_NOT_FOUND,
            NtStatus.NT_STATUS_OBJECT_PATH_NOT_FOUND,
            NtStatus.NT_STATUS_OBJECT_NAME_INVALID,
            0x8000002D.toInt(), // STATUS_STOPPED_ON_SYMLINK
        )
    }

}
