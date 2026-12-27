package com.wa2c.android.cifsdocumentsprovider.domain.repository

import android.net.Uri
import android.os.ParcelFileDescriptor
import com.wa2c.android.cifsdocumentsprovider.common.exception.StorageException
import com.wa2c.android.cifsdocumentsprovider.common.utils.appendNumber
import com.wa2c.android.cifsdocumentsprovider.common.utils.appendSeparator
import com.wa2c.android.cifsdocumentsprovider.common.utils.fileName
import com.wa2c.android.cifsdocumentsprovider.common.utils.isDirectoryUri
import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.utils.logE
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.common.values.ProtocolType
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_SEPARATOR
import com.wa2c.android.cifsdocumentsprovider.data.db.ConnectionSettingDao
import com.wa2c.android.cifsdocumentsprovider.data.preference.AppPreferencesDataStore
import com.wa2c.android.cifsdocumentsprovider.data.preference.AppPreferencesDataStore.Companion.getFirst
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageRequest
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.isInvalidFileName
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.rename
import com.wa2c.android.cifsdocumentsprovider.data.storage.manager.StorageClientManager
import com.wa2c.android.cifsdocumentsprovider.data.storage.manager.TransferCounter
import com.wa2c.android.cifsdocumentsprovider.domain.IoDispatcher
import com.wa2c.android.cifsdocumentsprovider.domain.utils.DomainMapper.addExtension
import com.wa2c.android.cifsdocumentsprovider.domain.utils.DomainMapper.toDataModel
import com.wa2c.android.cifsdocumentsprovider.domain.utils.DomainMapper.toItem
import com.wa2c.android.cifsdocumentsprovider.domain.utils.DomainMapper.toModel
import com.wa2c.android.cifsdocumentsprovider.domain.utils.DomainMapper.toStorageRequest
import com.wa2c.android.cifsdocumentsprovider.domain.model.CallingPackageContext
import com.wa2c.android.cifsdocumentsprovider.domain.model.DocumentId
import com.wa2c.android.cifsdocumentsprovider.domain.model.OpenFile
import com.wa2c.android.cifsdocumentsprovider.domain.model.RemoteFile
import com.wa2c.android.cifsdocumentsprovider.domain.model.TransferSpeed
import com.wa2c.android.cifsdocumentsprovider.domain.utils.OpenFileQueue
import com.wa2c.android.cifsdocumentsprovider.domain.utils.TransferCounters
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Storage Repository
 */
@Singleton
class StorageRepository @Inject internal constructor(
    private val storageClientManager: StorageClientManager,
    private val appPreferences: AppPreferencesDataStore,
    private val connectionSettingDao: ConnectionSettingDao,
    @param:IoDispatcher private val dispatcher: CoroutineDispatcher,
) {
    /** Use as local */
    val useAsLocalFlow = appPreferences.useAsLocalFlow

    /** Files being accessed */
    private val _openFileList = MutableStateFlow<List<OpenFile>>(emptyList())
    val openFileList = _openFileList.asStateFlow()

    /** Show notification  */
    val showNotification: Flow<Boolean> = openFileList.map {
        it.isNotEmpty() && appPreferences.useForegroundFlow.first()
    }.distinctUntilChanged()

    /** Transfer counters of the calling apps */
    private val transferCounters = TransferCounters()

    /**
     * Transfer speeds of the calling apps (key: package name. Null if unknown), measured at intervals while collected.
     * Emitted only when changed, so 0 is emitted once after the transfer stopped.
     */
    val transferSpeedFlow: Flow<Map<String?, TransferSpeed>> = flow {
        var previous = transferCounters.snapshot()
        var previousTime = System.nanoTime()
        while (true) {
            delay(TRANSFER_SPEED_INTERVAL)
            val current = transferCounters.snapshot()
            val currentTime = System.nanoTime()
            emit(TransferCounters.calculateSpeeds(previous, current, (currentTime - previousTime) / 1_000_000))
            previous = current
            previousTime = currentTime
        }
    }.distinctUntilChanged()

    /**
     * Get the transfer counter of the calling package of the current coroutine context.
     */
    private suspend fun currentTransferCounter(): TransferCounter {
        return transferCounters.get(currentCoroutineContext()[CallingPackageContext]?.packageName)
    }

    /**
     * File blocking queue entry.
     * Compared by identity, so that removing one access does not remove another access to the same file.
     */
    private class QueueEntry(
        val request: StorageRequest,
        val callingPackage: String?,
    )

    /** File blocking queue */
    private val fileBlockingQueue =
        OpenFileQueue<QueueEntry>(appPreferences.openFileLimitFlow.getFirst())

    init {
        // Apply the setting change without restarting. (This repository lives as long as the process.)
        CoroutineScope(dispatcher + SupervisorJob()).launch {
            appPreferences.openFileLimitFlow.collect {
                fileBlockingQueue.limit = it
                logD("Open file limit: $it")
            }
        }
    }

    /**
     * Add the requests to the queue with the calling package of the current coroutine context.
     * The requests used together (e.g. the source and the target of copying) are added at once, so as not to wait for each other.
     * @throws StorageException.File.OpenFileLimit if the queue is full for long. (The calling app would seem to be frozen)
     */
    private suspend fun addBlockingQueue(vararg requests: StorageRequest): OpenFileQueue.Entry<QueueEntry> {
        val callingPackage = currentCoroutineContext()[CallingPackageContext]?.packageName
        val entry = fileBlockingQueue.tryAdd(requests.map { QueueEntry(it, callingPackage) }, QUEUE_TIMEOUT) ?: run {
            logW("Queue timeout: limit=${fileBlockingQueue.limit}, callingPackage=$callingPackage, request=${requests.map { it.uri }}")
            throw StorageException.File.OpenFileLimit()
        }
        updateOpeningFiles()
        logD("Queue added: size=${fileBlockingQueue.items.size}, callingPackage=$callingPackage")
        return entry
    }
    private suspend fun removeBlockingQueue(entry: OpenFileQueue.Entry<QueueEntry>) {
        fileBlockingQueue.remove(entry)
        updateOpeningFiles()
        logD("Queue removed: size=${fileBlockingQueue.items.size}")
    }

    private suspend fun updateOpeningFiles() {
        _openFileList.emit(fileBlockingQueue.items.map { OpenFile(it.request.uri, it.callingPackage) })
    }

    private suspend fun <T> runFileBlocking(vararg requests: StorageRequest, process: suspend () -> T): T {
        val entry = addBlockingQueue(*requests)
        return try {
            process()
        } finally {
            removeBlockingQueue(entry)
        }
    }

    /**
     * Get storage request from URI
     */
    private suspend fun getStorageRequest(documentId: DocumentId): StorageRequest? {
        return  withContext(dispatcher) {
            val con = connectionSettingDao.getEntity(documentId.connectionId)?.toDataModel() ?: return@withContext null
            con.toStorageRequest(documentId.path)
        }
    }

    /**
     * Get RemoteFile
     */
    suspend fun getFile(documentId: DocumentId): RemoteFile? {
        logD("getFile: documentId=$documentId")
        return withContext(dispatcher) {
            val request = getStorageRequest(documentId) ?: return@withContext null
            runFileBlocking(request) {
                storageClientManager.getFile(request).toModel(documentId)
            }
        }
    }

    /**
     * Get children from uri.
     */
    suspend fun getFileChildren(parentDocumentId: DocumentId): List<RemoteFile> {
        logD("getFileChildren: parentDocumentId=$parentDocumentId")
        return withContext(dispatcher) {
            storageClientManager.cancelThumbnailLoading()
            if (parentDocumentId.isRoot) {
                connectionSettingDao.getList().firstOrNull()?.mapNotNull { entity ->
                    entity.toItem()
                } ?: emptyList()
            } else {
                val request = getStorageRequest(parentDocumentId) ?: return@withContext emptyList()
                runFileBlocking(request) {
                    storageClientManager.getChildren(request).mapNotNull {
                        val documentId = DocumentId.fromConnection(request.connection, it) ?: return@mapNotNull null
                        it.toModel(documentId)
                    }
                }
            }
        }
    }

    /**
     * Get a request whose path does not exist, by appending a number if necessary.
     * Existing files must not be reused, because their content would be overwritten. (#104)
     */
    private suspend fun StorageRequest.toUniqueRequest(isDirectory: Boolean): StorageRequest {
        val basePath = path ?: return this
        for (number in 0..Int.MAX_VALUE) {
            val request = if (number == 0) this else copy(path = basePath.appendNumber(number, isDirectory))
            if (!storageClientManager.exists(request)) return request
        }
        throw StorageException.Error("Failed to create unique file name.")
    }

    /**
     * Create new file. A number is appended to the name if the same name exists.
     */
    suspend fun createFile(parentDocumentId: DocumentId, name: String, mimeType: String?, isDirectory: Boolean): DocumentId? {
        logD("createFile: parentDocumentId=$parentDocumentId, name=$name, mimeType=$mimeType, isDirectory=$isDirectory")
        return withContext(dispatcher) {
            val fileDocumentId = parentDocumentId.appendChild(name, isDirectory) ?: return@withContext null
            val baseRequest = getStorageRequest(fileDocumentId)?.let { r ->
                if (r.connection.extension) {
                    r.copy(path = r.path?.addExtension(mimeType))
                } else {
                    r
                }
            } ?: return@withContext null
            if (baseRequest.connection.readOnly) throw StorageException.Operation.ReadOnly()

            // Avoid duplicate file name
            val request = baseRequest.toUniqueRequest(isDirectory)

            runFileBlocking(request) {
                if (isDirectory) {
                    storageClientManager.createDirectory(request)
                } else {
                    storageClientManager.createFile(request)
                }.let {
                    DocumentId.fromConnection(request.connection, it)
                }
            }
        }
    }

    /**
     * Delete a file, or a folder with its contents.
     */
    suspend fun deleteFile(documentId: DocumentId): Boolean {
        logD("deleteFile: documentId=$documentId")
        return withContext(dispatcher) {
            // Never delete the root folder of the connection
            val names = documentId.path.split(URI_SEPARATOR).filter { it.isNotEmpty() }
            if (documentId.isRoot || names.isEmpty() || names.any { Uri.decode(it).isInvalidFileName }) {
                throw StorageException.Operation.Unsupported(UnsupportedOperationException("This folder cannot be deleted."))
            }

            val request = getStorageRequest(documentId) ?: return@withContext false
            if (request.connection.readOnly) throw StorageException.Operation.ReadOnly()

            runFileBlocking(request) {
                storageClientManager.deleteFile(request)
            }
        }
    }

    /**
     * Rename file. A number is appended to the name if another file with the same name exists.
     */
    suspend fun renameFile(documentId: DocumentId, newName: String): DocumentId? {
        logD("renameFile: documentId:=$documentId:, newName=$newName")
        return withContext(dispatcher) {
            val request = getStorageRequest(documentId) ?: return@withContext null
            if (request.connection.readOnly) throw StorageException.Operation.ReadOnly()

            val currentName = request.uri.fileName
            if (newName == currentName) return@withContext documentId

            // Avoid overwriting the existing file. (VFS deletes it)
            val targetRequest = request.replacePathByUri(request.uri.rename(newName)).let {
                // On SMB, changing only the case points to the same file. (The server rejects overwriting)
                val isCaseChange = request.connection.storage.protocol == ProtocolType.SMB && newName.equals(currentName, ignoreCase = true)
                if (isCaseChange) it else it.toUniqueRequest(request.uri.isDirectoryUri)
            }

            runFileBlocking(request) {
                storageClientManager.renameFile(request, targetRequest.uri.substringAfterLast(URI_SEPARATOR)).let {
                    DocumentId.fromConnection(request.connection, it)
                }
            }
        }
    }

    /**
     * Copy file. A number is appended to the name if the same name exists in the target.
     */
    suspend fun copyFile(sourceDocumentId: DocumentId, targetParentDocumentId: DocumentId): DocumentId? {
        logD("copyFile: sourceDocumentId=$sourceDocumentId, targetParentDocumentId=$targetParentDocumentId")
        return withContext(dispatcher) {
            val sourceRequest = getStorageRequest(sourceDocumentId) ?: return@withContext null
            val targetDocumentId = targetParentDocumentId.appendChild(sourceRequest.uri.fileName) ?: return@withContext null
            val baseTargetRequest = getStorageRequest(targetDocumentId) ?: return@withContext null
            if (baseTargetRequest.connection.readOnly) throw StorageException.Operation.ReadOnly()
            if (baseTargetRequest.uri.startsWith(sourceRequest.uri.appendSeparator())) {
                throw StorageException.Operation.Unsupported(UnsupportedOperationException("A folder cannot be copied into itself."))
            }

            // Avoid duplicate file name
            val targetRequest = baseTargetRequest.toUniqueRequest(sourceRequest.uri.isDirectoryUri)

            runFileBlocking(sourceRequest, targetRequest) {
                try {
                    storageClientManager.copyFile(sourceRequest, targetRequest)
                } catch (e: Exception) {
                    // Remove the incomplete file. The target did not exist before copying.
                    withContext(NonCancellable) {
                        try { storageClientManager.deleteFile(targetRequest) } catch (e2: Exception) { logW(e2) }
                    }
                    throw e
                }.let {
                    DocumentId.fromConnection(targetRequest.connection, it)
                }
            }
        }
    }

    /**
     * Move file. A number is appended to the name if the same name exists in the target.
     * @return Target Document ID
     */
    suspend fun moveFile(sourceDocumentId: DocumentId, targetParentDocumentId: DocumentId): DocumentId? {
        logD("moveFile: sourceDocumentId=$sourceDocumentId, targetParentDocumentId=$targetParentDocumentId")
        return withContext(dispatcher) {
            val sourceRequest = getStorageRequest(sourceDocumentId) ?: return@withContext null
            val targetDocumentId = targetParentDocumentId.appendChild(sourceRequest.uri.fileName) ?: return@withContext null
            val baseTargetRequest = getStorageRequest(targetDocumentId) ?: return@withContext null
            if (sourceRequest.connection.readOnly || baseTargetRequest.connection.readOnly) throw StorageException.Operation.ReadOnly()

            // Moving to the same folder: nothing to do
            if (sourceRequest.connection.id == baseTargetRequest.connection.id
                && sourceRequest.uri.trimEnd(URI_SEPARATOR) == baseTargetRequest.uri.trimEnd(URI_SEPARATOR)
            ) return@withContext sourceDocumentId

            // Avoid overwriting the existing file. (VFS deletes it)
            val targetRequest = baseTargetRequest.toUniqueRequest(sourceRequest.uri.isDirectoryUri)

            runFileBlocking(sourceRequest, targetRequest) {
                storageClientManager.moveFile(sourceRequest, targetRequest).let {
                    DocumentId.fromConnection(targetRequest.connection, it)
                }
            }
        }
    }

    suspend fun getFileDescriptor(documentId: DocumentId, mode: AccessMode, onFileRelease: () -> Unit): ParcelFileDescriptor? {
        logD("getFileDescriptor: documentId=$documentId, mode=$mode")
        if (documentId.isRoot || documentId.isPathRoot) return null

        return withContext(dispatcher) {
            val request = getStorageRequest(documentId) ?: return@withContext null
            if (mode.isWritable && request.connection.readOnly) throw StorageException.Operation.ReadOnly()
            val entry = addBlockingQueue(request)
            try {
                storageClientManager.getFileDescriptor(request, mode, currentTransferCounter()) {
                    logD("release FileDescriptor: request=$request, mode=$mode")
                    onFileRelease()
                    removeBlockingQueue(entry)
                }
            } catch (e: Exception) {
                logE(e)
                removeBlockingQueue(entry)
                throw e
            }
        }
    }

    /**
     * Get thumbnail descriptor.
     * @param sizeHint Requested thumbnail size. Null if not specified.
     */
    suspend fun getThumbnailDescriptor(documentId: DocumentId, width: Int?, height: Int?, onFileRelease: () -> Unit): ParcelFileDescriptor? {
        logD("getThumbnailCallback: documentId=$documentId, width=$width, height=$height")
        if (documentId.isRoot || documentId.isPathRoot) return null

        return withContext(dispatcher) {
            val request = getStorageRequest(documentId) ?: return@withContext null
            if (request.thumbnailType == null) return@withContext null

            val entry = addBlockingQueue(request)
            try {
                storageClientManager.getThumbnailDescriptor(request, width, height, currentTransferCounter()) {
                    logD("release ThumbnailDescriptor : request=$request")
                    onFileRelease()
                    removeBlockingQueue(entry)
                }
            } catch (e: Exception) {
                logE(e)
                removeBlockingQueue(entry)
                throw e
            }
        }
    }

    suspend fun getDocumentId(idText: String?): DocumentId {
        return DocumentId.fromIdText(idText) ?: withContext(dispatcher) {
            if (idText.isNullOrEmpty() || idText == DocumentId.ROOT_DOCUMENT_ID_TEXT) return@withContext DocumentId.ROOT
            // for legacy id format
            val uriText = "smb://${idText}"
            connectionSettingDao.getEntityByUri(uriText)?.let {
                val path = uriText.substringAfter(it.uri)
                DocumentId.fromConnection(it.id, path, idText)
            }
        } ?: throw StorageException.File.DocumentId()
    }

    /**
     * Close all sessions.
     */
    suspend fun closeAllSessions() {
        logD("closeAllSessions")
        withContext(dispatcher) {
            fileBlockingQueue.clear()
            updateOpeningFiles()
            storageClientManager.closeClient()
        }
    }

    companion object {
        /** Time to wait for the room in the file blocking queue (ms) */
        private const val QUEUE_TIMEOUT = 30_000L
        /** Interval to measure the transfer speeds (ms) */
        private const val TRANSFER_SPEED_INTERVAL = 2_000L
    }

}
