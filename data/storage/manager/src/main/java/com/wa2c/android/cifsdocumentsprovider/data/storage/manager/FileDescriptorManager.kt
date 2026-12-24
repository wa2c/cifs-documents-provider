package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.Os
import android.system.OsConstants
import android.util.Size
import com.wa2c.android.cifsdocumentsprovider.common.utils.logE
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.common.values.BUFFER_SIZE
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileDescriptor
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FileDescriptorManager @Inject internal constructor(
    @ApplicationContext private val context: Context,
) {

    private val fileHandler = lazy {
        Handler(
            HandlerThread(this.javaClass.simpleName)
                .apply { start() }
                .looper
        )
    }

    private val storageManager: StorageManager by lazy {
        context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
    }


    fun getFileDescriptor(
        accessMode: AccessMode,
        callback: ProxyFileDescriptorCallback
    ): ParcelFileDescriptor {
        return storageManager.openProxyFileDescriptor(
            ParcelFileDescriptor.parseMode(accessMode.safMode),
            callback,
            fileHandler.value
        )
    }

    /** Thumbnail cache */
    private val thumbnailCache by lazy { ThumbnailCache(File(context.cacheDir, THUMBNAIL_CACHE_DIR)) }

    /** Thumbnail jobs (accessed from multiple threads) */
    private val thumbnailJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()

    /**
     * Write a thumbnail to a pipe in background.
     * @return Read side of the pipe.
     */
    private fun writeThumbnailAsync(
        onFileRelease: suspend () -> Unit,
        write: suspend CoroutineScope.(output: OutputStream) -> Unit,
    ): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createReliablePipe()
        CoroutineScope(Dispatchers.IO + Job()).launch(start = CoroutineStart.LAZY) {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
                    write(output)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logE(e)
            } finally {
                thumbnailJobs.remove(this.coroutineContext.job)
                withContext(NonCancellable) { onFileRelease() }
            }
        }.also {
            // Add before starting, so that a finished job is never left in the set.
            thumbnailJobs.add(it)
            it.start()
        }
        return pipe[0]
    }

    /**
     * Write the cached thumbnail.
     * @return True if written.
     */
    private fun writeCache(cacheKey: String?, output: OutputStream): Boolean {
        val data = cacheKey?.let { thumbnailCache.get(it) } ?: return false
        output.write(data)
        return true
    }

    /**
     * Store the thumbnail to the cache and write it.
     */
    private fun writeAndCache(cacheKey: String?, data: ByteArray, output: OutputStream) {
        cacheKey?.let { thumbnailCache.put(it, data) }
        output.write(data)
    }

    /**
     * Get image thumbnail descriptor, scaled to the size hint.
     * @param useExifThumbnail True to use the thumbnail embedded in the image (EXIF) if it has the same aspect ratio.
     * @param getCacheKey Get the key of the thumbnail cache. Null if not cached.
     */
    fun getImageThumbnailDescriptor(
        sizeHint: Size,
        useExifThumbnail: Boolean,
        getCacheKey: suspend () -> String?,
        getFileDescriptor: suspend () -> ParcelFileDescriptor,
        onFileRelease: suspend () -> Unit,
    ): ParcelFileDescriptor {
        return writeThumbnailAsync(onFileRelease) { output ->
            val cacheKey = getCacheKey()
            if (writeCache(cacheKey, output)) return@writeThumbnailAsync
            getFileDescriptor().use { pfd ->
                val bitmap = try {
                    ThumbnailDecoder.decodeImage(pfd.fileDescriptor, sizeHint, useExifThumbnail)
                } catch (e: Exception) {
                    logW(e) // e.g. Format not supported by BitmapFactory
                    null
                }
                if (bitmap != null) {
                    val data = try {
                        ThumbnailDecoder.encodeBitmap(bitmap)
                    } finally {
                        bitmap.recycle()
                    }
                    writeAndCache(cacheKey, data, output)
                } else {
                    // Small enough or not decodable: pass the original file, as when no size hint.
                    copyFile(pfd.fileDescriptor, output)
                }
            }
        }
    }

    /**
     * Get audio/video thumbnail (embedded picture) descriptor, scaled to the size hint if given.
     * @param getCacheKey Get the key of the thumbnail cache. Null if not cached.
     */
    fun getMediaThumbnailDescriptor(
        sizeHint: Size?,
        getCacheKey: suspend () -> String?,
        getFileDescriptor: suspend () -> ParcelFileDescriptor,
        onFileRelease: suspend () -> Unit,
    ): ParcelFileDescriptor {
        return writeThumbnailAsync(onFileRelease) { output ->
            val cacheKey = getCacheKey()
            if (writeCache(cacheKey, output)) return@writeThumbnailAsync
            val picture = getFileDescriptor().use { pfd -> getEmbeddedPicture(pfd.fileDescriptor) }
                ?: return@writeThumbnailAsync
            val bitmap = if (sizeHint != null && ThumbnailDecoder.isValidSizeHint(sizeHint)) {
                try {
                    ThumbnailDecoder.decodeImage(picture, sizeHint)
                } catch (e: Exception) {
                    logW(e)
                    null
                }
            } else {
                null
            }
            val data = if (bitmap != null) {
                try {
                    ThumbnailDecoder.encodeBitmap(bitmap)
                } finally {
                    bitmap.recycle()
                }
            } else {
                picture
            }
            writeAndCache(cacheKey, data, output)
        }
    }

    /**
     * Get the picture embedded in the media file.
     */
    private fun getEmbeddedPicture(fd: FileDescriptor): ByteArray? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaMetadataRetriever().use { mmr ->
                mmr.setDataSource(fd)
                mmr.embeddedPicture
            }
        } else {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(fd)
                mmr.embeddedPicture
            } finally {
                mmr.release()
            }
        }
    }

    /**
     * Copy the whole file to the output.
     */
    private fun CoroutineScope.copyFile(fd: FileDescriptor, output: OutputStream) {
        Os.lseek(fd, 0, OsConstants.SEEK_SET)
        val buffer = ByteArray(BUFFER_SIZE)
        while (isActive) {
            val bytes = Os.read(fd, buffer, 0, buffer.size)
            if (bytes <= 0) break
            output.write(buffer, 0, bytes)
        }
    }

    fun cancelThumbnailLoading() {
        thumbnailJobs.toList().forEach { it.cancel() }
        thumbnailJobs.clear()
    }

    fun close() {
        cancelThumbnailLoading()
        if (fileHandler.isInitialized()) fileHandler.value.looper.quit()
    }

    companion object {
        /** Thumbnail cache directory in the cache directory */
        private const val THUMBNAIL_CACHE_DIR = "thumbnail"
    }
}
