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
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageClient
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageConnection
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageFile
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageRequest
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.getCause
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.SharedCreator
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.rename
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.context.CIFSContextWrapper
import jcifs.smb.NtStatus
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbAuthException
import jcifs.smb.SmbException
import jcifs.smb.SmbFile
import jcifs.smb.SmbUnsupportedOperationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
        return SmbFile(request.uri, context).apply {
            connectTimeout = CONNECTION_TIMEOUT
            readTimeout = READ_TIMEOUT
        }.also {
            if (existsRequired && !it.exists()) throw StorageException.File.NotFound()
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
            getSmbFile(sourceRequest, existsRequired = true).use { source ->
                getSmbFile(targetRequest).use { target ->
                    source.copyTo(target)
                    target.toStorageFile()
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
            getSmbFile(request, existsRequired = true).use { source ->
                val targetUri = request.uri.rename(newName)
                getSmbFile(request.replacePathByUri(targetUri)).use { target ->
                    source.renameTo(target)
                    target.toStorageFile()
                }
            }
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
                getSmbFile(sourceRequest, existsRequired = true).use { source ->
                    getSmbFile(targetRequest).use { target ->
                        source.renameTo(target)
                        target.toStorageFile()
                    }
                }
            } else {
                // Different connection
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
                getSmbFile(request, existsRequired = true).use {
                    it.delete()
                }
                true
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
    }

}
