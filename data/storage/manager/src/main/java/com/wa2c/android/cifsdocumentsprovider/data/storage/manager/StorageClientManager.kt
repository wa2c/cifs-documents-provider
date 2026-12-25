package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import android.icu.number.IntegerWidth
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.util.Size
import com.wa2c.android.cifsdocumentsprovider.common.exception.StorageException
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.common.values.StorageType
import com.wa2c.android.cifsdocumentsprovider.common.values.ThumbnailType
import com.wa2c.android.cifsdocumentsprovider.data.storage.apache.ApacheFtpClient
import com.wa2c.android.cifsdocumentsprovider.data.storage.apache.ApacheSftpClient
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageClient
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageFile
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageRequest
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils.moveFileByCopy
import com.wa2c.android.cifsdocumentsprovider.data.storage.jcifsng.JCifsNgClient
import com.wa2c.android.cifsdocumentsprovider.data.storage.smbj.SmbjClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Storage Client Manager
 */
@Singleton
class StorageClientManager @Inject constructor(
    private val documentFileManager: DocumentFileManager,
    private val fileDescriptorManager: FileDescriptorManager,
    private val sshKeyManager: SshKeyManager,
) {

    /** Files opened for writing */
    private val writingFiles = WritingFiles()

    /** jCIFS NG (SMB2,3) client */
    private val jCifsNgClient = lazy {
        JCifsNgClient(isSmb1 = false)
    }

    /** SMBJ (SMB2,3) client */
    private val smbjClient = lazy {
        SmbjClient()
    }

    /** jCIFS NG (SMB1) client */
    private val jCifsNgLegacyClient = lazy {
        JCifsNgClient(isSmb1 = true)
    }

    /** Apache FTP client */
    private val apacheFtpClient = lazy {
        ApacheFtpClient(isFtps = false)
    }

    /** Apache FTPS client */
    private val apacheFtpsClient = lazy {
        ApacheFtpClient(isFtps = true)
    }

    /** Apache SFTP client */
    private val apacheSftpClient = lazy {
        ApacheSftpClient(
            knownHostPath = sshKeyManager.knownHostPath,
            onKeyRead = documentFileManager::loadFile
        )
    }

    /** Client map */
    private val clientMap = mapOf(
        StorageType.JCIFS to jCifsNgClient,
        StorageType.SMBJ to smbjClient,
        StorageType.JCIFS_LEGACY to jCifsNgLegacyClient,
        StorageType.APACHE_FTP to apacheFtpClient,
        StorageType.APACHE_FTPS to apacheFtpsClient,
        StorageType.APACHE_SFTP to apacheSftpClient,
    )

    /**
     * Get client
     */
    private fun getClient(type: StorageType): StorageClient {
        return clientMap.getValue(type).value
    }

    /**
     * Close clients
     */
    suspend fun closeClient() {
        clientMap.values.forEach {
            if (it.isInitialized()) it.value.close()
        }
        fileDescriptorManager.close()
    }

    suspend fun getFile(request: StorageRequest, ignoreCache: Boolean = false): StorageFile {
        writingFiles.awaitReleased(request.uri, openTimeout = WritingFiles.INFO_OPEN_TIMEOUT)
        return getClient(request.connection.storage).getFile(request, ignoreCache)
    }

    suspend fun getChildren(request: StorageRequest, ignoreCache: Boolean = false): List<StorageFile> {
        writingFiles.awaitChildrenReleased(request.uri)
        return getClient(request.connection.storage).getChildren(request, ignoreCache)
    }

    suspend fun getHomePath(request: StorageRequest): String? {
        return getClient(request.connection.storage).getHomePath(request)
    }

    suspend fun exists(request: StorageRequest): Boolean {
        return getClient(request.connection.storage).exists(request)
    }

    suspend fun createDirectory(request: StorageRequest): StorageFile {
        return getClient(request.connection.storage).createDirectory(request)
    }

    suspend fun createFile(request: StorageRequest): StorageFile {
        return getClient(request.connection.storage).createFile(request)
    }

    suspend fun copyFile(sourceRequest: StorageRequest, targetRequest: StorageRequest): StorageFile {
        writingFiles.awaitReleased(sourceRequest.uri)
        return getClient(sourceRequest.connection.storage).copyFile(sourceRequest, targetRequest)
    }

    suspend fun renameFile(request: StorageRequest, newName: String): StorageFile {
        writingFiles.awaitReleased(request.uri)
        return getClient(request.connection.storage).renameFile(request, newName)
    }

    /**
     * Move file.
     * @param targetRequest Target. Must not exist.
     */
    suspend fun moveFile(sourceRequest: StorageRequest, targetRequest: StorageRequest): StorageFile {
        writingFiles.awaitReleased(sourceRequest.uri)
        val source = sourceRequest.connection
        val target = targetRequest.connection
        return when {
            source.id == target.id -> getClient(source.storage).moveFile(sourceRequest, targetRequest)
            source.storage == target.storage -> getClient(source.storage).moveFileByCopy(sourceRequest, targetRequest)
            else -> throw StorageException.Operation.Unsupported(
                UnsupportedOperationException("Moving between different storage types is not supported.")
            )
        }
    }

    suspend fun deleteFile(request: StorageRequest): Boolean {
        writingFiles.awaitReleased(request.uri)
        return getClient(request.connection.storage).deleteFile(request)
    }

    suspend fun removeCache(request: StorageRequest): Boolean {
        return getClient(request.connection.storage).removeCache(request)
    }

    /**
     * Get file descriptor.
     * @param counter Counter of the transferred bytes. Null if not counted.
     */
    suspend fun getFileDescriptor(
        request: StorageRequest,
        mode: AccessMode,
        counter: TransferCounter? = null,
        onFileRelease: suspend () -> Unit,
    ): ParcelFileDescriptor {
        writingFiles.awaitReleased(request.uri)
        val client = getClient(request.connection.storage)
        val getCallback: suspend () -> ProxyFileDescriptorCallback = {
            client.getProxyFileDescriptorCallback(request, mode, onFileRelease).let { counter?.wrap(it) ?: it }
        }
        if (!mode.isWritable) {
            return fileDescriptorManager.getFileDescriptor(
                accessMode = mode,
                callback = getCallback()
            )
        }

        val entry = writingFiles.add(request.uri)
        return try {
            fileDescriptorManager.getFileDescriptor(
                accessMode = mode,
                callback = writingFiles.createCallback(entry, getCallback())
            )
        } catch (e: Throwable) {
            writingFiles.remove(entry)
            throw e
        }
    }

    /**
     * Get thumbnail descriptor.
     * @param counter Counter of the bytes transferred to make the thumbnail. Null if not counted.
     */
    suspend fun getThumbnailDescriptor(
        request: StorageRequest,
        width: Int?,
        height: Int?,
        counter: TransferCounter? = null,
        onFileRelease: suspend () -> Unit
    ): ParcelFileDescriptor? {
        val sizeHint = if (width == null || height == null) {
            null
        } else {
            Size(width, height)
        }
        val useExifThumbnail = request.connection.exifThumbnail
        val extractVideoFrame = request.thumbnailType == ThumbnailType.VIDEO && request.connection.videoFrameThumbnail
        // The file size and the last modified time identify the file, so that a changed file has a new thumbnail.
        val getCacheKey: suspend () -> ThumbnailCache.Keys? = {
            try {
                val file = getFile(request)
                // The thumbnail differs with the settings.
                val variant = when {
                    request.thumbnailType == ThumbnailType.IMAGE && useExifThumbnail -> VARIANT_EXIF
                    extractVideoFrame -> VARIANT_VIDEO_FRAME
                    else -> ""
                }
                ThumbnailCache.getKeys(request.uri, file.size, file.lastModified, sizeHint?.width ?: 0, sizeHint?.height ?: 0, variant)
            } catch (e: Exception) {
                logW(e)
                null
            }
        }
        return when (request.thumbnailType) {

            ThumbnailType.IMAGE -> {
                if (sizeHint != null && ThumbnailDecoder.isValidSizeHint(sizeHint)) {
                    fileDescriptorManager.getImageThumbnailDescriptor(
                        sizeHint = sizeHint,
                        useExifThumbnail = useExifThumbnail,
                        getCacheKey = getCacheKey,
                        getFileDescriptor = { getFileDescriptor(request, AccessMode.R, counter) {} },
                        onFileRelease = onFileRelease
                    )
                } else {
                    // Original image
                    getFileDescriptor(
                        request = request,
                        mode = AccessMode.R,
                        counter = counter,
                        onFileRelease = onFileRelease
                    )
                }
            }
            ThumbnailType.AUDIO,
            ThumbnailType.VIDEO, -> {
                fileDescriptorManager.getMediaThumbnailDescriptor(
                    sizeHint = sizeHint,
                    extractFrame = extractVideoFrame,
                    getCacheKey = getCacheKey,
                    getFileDescriptor = { getFileDescriptor(request, AccessMode.R, counter) {} },
                    onFileRelease = onFileRelease
                )
            }
            ThumbnailType.PDF -> {
                fileDescriptorManager.getPdfThumbnailDescriptor(
                    sizeHint = sizeHint,
                    getCacheKey = getCacheKey,
                    getFileDescriptor = { getFileDescriptor(request, AccessMode.R, counter) {} },
                    onFileRelease = onFileRelease
                )
            }
            else -> null
        }
    }

    fun cancelThumbnailLoading() {
        fileDescriptorManager.cancelThumbnailLoading()
    }

    companion object {
        /** Cache variant of the thumbnail using EXIF */
        private const val VARIANT_EXIF = "exif"
        /** Cache variant of the thumbnail extracting the video frame */
        private const val VARIANT_VIDEO_FRAME = "frame"
    }
}
