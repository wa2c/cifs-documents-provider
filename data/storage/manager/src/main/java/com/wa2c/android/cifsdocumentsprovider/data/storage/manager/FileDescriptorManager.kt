package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Size
import androidx.core.graphics.scale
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
                if (e.isBrokenPipe()) {
                    // The app closed the pipe without reading. (e.g. Cancelled loading) The thumbnail is cached before writing.
                    logW("Thumbnail pipe closed by the app: ${e.message}")
                } else {
                    logE(e)
                }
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
     * True if caused by writing to the pipe closed by the reader. (EPIPE)
     */
    private fun Throwable.isBrokenPipe(): Boolean {
        return generateSequence(this) { it.cause }.take(MAX_CAUSE_DEPTH)
            .any { it is ErrnoException && it.errno == OsConstants.EPIPE }
    }

    /**
     * Write the cached thumbnail.
     * @return True if written, or the last try failed. (Not to try again)
     */
    private fun writeCache(cacheKeys: ThumbnailCache.Keys?, output: OutputStream): Boolean {
        if (cacheKeys == null) return false
        if (thumbnailCache.isFailed(cacheKeys.failure)) return true
        val data = thumbnailCache.get(cacheKeys.thumbnail) ?: return false
        output.write(data)
        return true
    }

    /**
     * Store the thumbnail to the cache and write it.
     */
    private fun writeAndCache(cacheKeys: ThumbnailCache.Keys?, data: ByteArray, output: OutputStream) {
        cacheKeys?.let { thumbnailCache.put(it.thumbnail, data) }
        output.write(data)
    }

    /**
     * Store the failure to make the thumbnail, not to try again for a while.
     * Not stored if cancelled, because the failure may be caused by the cancel.
     */
    private fun CoroutineScope.cacheFailure(cacheKeys: ThumbnailCache.Keys?) {
        if (cacheKeys == null || !isActive) return
        thumbnailCache.putFailure(cacheKeys.failure)
    }

    /**
     * Get image thumbnail descriptor, scaled to the size hint.
     * @param useExifThumbnail True to use the thumbnail embedded in the image (EXIF) if it has the same aspect ratio.
     * @param getCacheKey Get the keys of the thumbnail cache. Null if not cached.
     */
    internal fun getImageThumbnailDescriptor(
        sizeHint: Size,
        useExifThumbnail: Boolean,
        getCacheKey: suspend () -> ThumbnailCache.Keys?,
        getFileDescriptor: suspend () -> ParcelFileDescriptor,
        onFileRelease: suspend () -> Unit,
    ): ParcelFileDescriptor {
        return writeThumbnailAsync(onFileRelease) { output ->
            val cacheKey = getCacheKey()
            if (writeCache(cacheKey, output)) return@writeThumbnailAsync
            getFileDescriptor().use { pfd ->
                val bitmap = try {
                    ThumbnailDecoder.decodeImage(pfd.fileDescriptor, sizeHint, useExifThumbnail)
                } catch (e: UndecodableException) {
                    logW(e) // e.g. Format not supported by BitmapFactory
                    cacheFailure(cacheKey)
                    return@writeThumbnailAsync
                } catch (e: Exception) {
                    logW(e)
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
     * @param extractFrame True to extract a frame of the video if no picture is embedded.
     * @param getCacheKey Get the keys of the thumbnail cache. Null if not cached.
     */
    internal fun getMediaThumbnailDescriptor(
        sizeHint: Size?,
        extractFrame: Boolean,
        getCacheKey: suspend () -> ThumbnailCache.Keys?,
        getFileDescriptor: suspend () -> ParcelFileDescriptor,
        onFileRelease: suspend () -> Unit,
    ): ParcelFileDescriptor {
        return writeThumbnailAsync(onFileRelease) { output ->
            val cacheKey = getCacheKey()
            if (writeCache(cacheKey, output)) return@writeThumbnailAsync
            val validSizeHint = sizeHint?.takeIf { ThumbnailDecoder.isValidSizeHint(it) }
            val (picture, frame) = getFileDescriptor().use { pfd ->
                MediaMetadataRetriever().useRetriever { mmr ->
                    try {
                        mmr.setDataSource(pfd.fileDescriptor)
                    } catch (e: RuntimeException) {
                        logW(e) // e.g. Format not supported
                        return@useRetriever null to null
                    }
                    val picture = mmr.embeddedPicture
                    picture to if (picture == null && extractFrame) getVideoFrame(mmr, validSizeHint) else null
                }
            }
            if (picture == null && frame == null) {
                cacheFailure(cacheKey)
                return@writeThumbnailAsync
            }
            if (frame != null) {
                val data = try {
                    ThumbnailDecoder.encodeBitmap(frame)
                } finally {
                    frame.recycle()
                }
                writeAndCache(cacheKey, data, output)
                return@writeThumbnailAsync
            }
            if (picture == null) return@writeThumbnailAsync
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
     * Get PDF thumbnail (the first page) descriptor, rendered at least as large as the size hint if given.
     * @param getCacheKey Get the keys of the thumbnail cache. Null if not cached.
     */
    internal fun getPdfThumbnailDescriptor(
        sizeHint: Size?,
        getCacheKey: suspend () -> ThumbnailCache.Keys?,
        getFileDescriptor: suspend () -> ParcelFileDescriptor,
        onFileRelease: suspend () -> Unit,
    ): ParcelFileDescriptor {
        return writeThumbnailAsync(onFileRelease) { output ->
            val cacheKey = getCacheKey()
            if (writeCache(cacheKey, output)) return@writeThumbnailAsync
            val validSizeHint = sizeHint?.takeIf { ThumbnailDecoder.isValidSizeHint(it) }
            val bitmap = try {
                renderPdfPage(getFileDescriptor(), validSizeHint)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // e.g. Encrypted (SecurityException), corrupted (IOException). Retried after the failure expires.
                logW(e)
                null
            }
            if (bitmap == null) {
                cacheFailure(cacheKey)
                return@writeThumbnailAsync
            }
            val data = try {
                ThumbnailDecoder.encodeBitmap(bitmap)
            } finally {
                bitmap.recycle()
            }
            writeAndCache(cacheKey, data, output)
        }
    }

    /**
     * Render the first page of the PDF on a white background.
     * @param pfd Seekable file descriptor of the PDF. Closed by this method.
     * @return Page bitmap, or null if the PDF has no page.
     */
    private fun renderPdfPage(pfd: ParcelFileDescriptor, sizeHint: Size?): Bitmap? {
        // The renderer closes the file descriptor when closed.
        val pdfRenderer = try {
            PdfRenderer(pfd)
        } catch (e: Exception) {
            pfd.close()
            throw e
        }
        return pdfRenderer.use { renderer ->
            if (renderer.pageCount <= 0) return@use null
            renderer.openPage(0).use { page ->
                val (width, height) = ThumbnailDecoder.calculatePageSize(page.width, page.height, sizeHint?.width ?: 0, sizeHint?.height ?: 0)
                    ?: return@use null
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    try {
                        // The page is transparent.
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        // Opaque, to be encoded as JPEG.
                        bitmap.setHasAlpha(false)
                    } catch (e: Exception) {
                        bitmap.recycle()
                        throw e
                    }
                }
            }
        }
    }

    /**
     * Use the retriever and release it.
     */
    private inline fun <T> MediaMetadataRetriever.useRetriever(block: (MediaMetadataRetriever) -> T): T {
        return try {
            block(this)
        } finally {
            release()
        }
    }

    /**
     * Get a frame of the video, at least as large as the size hint (but not larger than the video).
     * The representative frame (usually the first key frame) is used, so that only the head of the data is read.
     * @return Frame bitmap, or null if not a video or failed.
     */
    private fun getVideoFrame(mmr: MediaMetadataRetriever, sizeHint: Size?): Bitmap? {
        return try {
            val width = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            // The frame is rotated.
            val (w, h) = if (rotation % 180 != 0) height to width else width to height
            val (frameWidth, frameHeight) = ThumbnailDecoder.calculateFrameSize(w, h, sizeHint?.width ?: 0, sizeHint?.height ?: 0)
                ?: return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                mmr.getScaledFrameAtTime(FRAME_TIME_REPRESENTATIVE, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, frameWidth, frameHeight)
            } else {
                mmr.getFrameAtTime(FRAME_TIME_REPRESENTATIVE, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { frame ->
                    if (frame.width == frameWidth && frame.height == frameHeight) return@let frame
                    frame.scale(frameWidth, frameHeight, true).also {
                        if (it !== frame) frame.recycle()
                    }
                }
            }
        } catch (e: Exception) {
            logW(e)
            null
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
        /** Frame time to get the representative frame */
        private const val FRAME_TIME_REPRESENTATIVE = -1L
        /** Maximum depth of the causes to check (not to loop with a circular cause) */
        private const val MAX_CAUSE_DEPTH = 10
    }
}
