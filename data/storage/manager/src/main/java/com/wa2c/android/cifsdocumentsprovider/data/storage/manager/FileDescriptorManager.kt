package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import com.wa2c.android.cifsdocumentsprovider.common.utils.logE
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.common.values.BUFFER_SIZE
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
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

    private val thumbnailJobs = mutableSetOf<Job>()

    /**
     * Get thumbnail descriptor
     */
    fun getThumbnailDescriptor(
        getFileDescriptor: suspend () -> ParcelFileDescriptor,
        onFileRelease: suspend () -> Unit,
    ): ParcelFileDescriptor? {
        val pipe = ParcelFileDescriptor.createReliablePipe()
        CoroutineScope(Dispatchers.IO + Job()).launch {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
                    getFileDescriptor().use { fd ->
                        MediaMetadataRetriever().use { mmr ->
                            mmr.setDataSource(fd.fileDescriptor)
                            val imageBytes = mmr.embeddedPicture
                            if (imageBytes != null) {
                                // Embedded cover art (audio files, some videos)
                                imageBytes.inputStream().use { input ->
                                    val buffer = ByteArray(BUFFER_SIZE)
                                    var bytes = input.read(buffer)
                                    while (bytes >= 0) {
                                        if (isActive.not()) break
                                        output.write(buffer, 0, bytes)
                                        bytes = input.read(buffer)
                                    }
                                }
                            } else {
                                // No embedded art: extract a video frame
                                extractVideoFrame(mmr)?.let { bitmap ->
                                    if (isActive) {
                                        bitmap.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_JPEG_QUALITY, output)
                                    }
                                    bitmap.recycle()
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                logE(e)
            } finally {
                thumbnailJobs.remove(this.coroutineContext.job)
                onFileRelease()
            }
        }.also {
            thumbnailJobs.add(it)
        }
        return pipe[0]
    }

    /**
     * Extract a scaled frame from a video for thumbnail use.
     */
    private fun extractVideoFrame(mmr: MediaMetadataRetriever): Bitmap? {
        val durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val timeUs = durationMs * 100L // 10% into the video (ms -> us x1000, x0.1)
        val width = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val maxSrc = maxOf(width, height)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && maxSrc > THUMBNAIL_MAX_SIZE) {
            // Decoder-level downscaling (API 27+)
            val scale = THUMBNAIL_MAX_SIZE.toFloat() / maxSrc
            mmr.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                (width * scale).toInt().coerceAtLeast(1),
                (height * scale).toInt().coerceAtLeast(1),
            )
        } else {
            mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { frame ->
                val maxDim = maxOf(frame.width, frame.height)
                if (maxDim > THUMBNAIL_MAX_SIZE) {
                    val scale = THUMBNAIL_MAX_SIZE.toFloat() / maxDim
                    Bitmap.createScaledBitmap(
                        frame,
                        (frame.width * scale).toInt().coerceAtLeast(1),
                        (frame.height * scale).toInt().coerceAtLeast(1),
                        true,
                    ).also { scaled -> if (scaled != frame) frame.recycle() }
                } else {
                    frame
                }
            }
        }
    }

    fun cancelThumbnailLoading() {
        thumbnailJobs.forEach { it.cancel() }
        thumbnailJobs.clear()
    }

    fun close() {
        cancelThumbnailLoading()
        if (fileHandler.isInitialized()) fileHandler.value.looper.quit()
    }

    companion object {
        /** Max thumbnail dimension (px) */
        private const val THUMBNAIL_MAX_SIZE = 640
        /** Thumbnail JPEG quality */
        private const val THUMBNAIL_JPEG_QUALITY = 80
    }
}

