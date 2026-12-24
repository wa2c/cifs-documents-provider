package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.system.Os
import android.system.OsConstants
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.io.IOException

/**
 * Thumbnail decoder.
 *
 * Following DocumentsProvider.openDocumentThumbnail, a thumbnail is at least as large as the size hint,
 * and may be larger (up to about twice, because images are decoded with power-of-2 sampling).
 */
internal object ThumbnailDecoder {

    /** JPEG quality */
    private const val JPEG_QUALITY = 90

    /**
     * Decode the image file as a thumbnail.
     * @param fd Seekable file descriptor of the image.
     * @return Thumbnail bitmap, or null if the original image is small enough to be used as is.
     * @throws IOException if the image cannot be decoded.
     */
    fun decodeImage(fd: FileDescriptor, sizeHint: Size): Bitmap? {
        val exif = try {
            seekToStart(fd)
            ExifInterface(fd)
        } catch (e: Exception) {
            logW(e) // Not supported by ExifInterface (e.g. BMP, GIF)
            null
        }
        val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            ?: ExifInterface.ORIENTATION_NORMAL

        // Use the EXIF thumbnail if it is large enough, without reading the whole image.
        try {
            exif?.thumbnailBitmap?.let { thumbnail ->
                if (thumbnail.isLargeEnough(orientation, sizeHint)) return thumbnail.applyOrientation(orientation)
                thumbnail.recycle()
            }
        } catch (e: Exception) {
            logW(e)
        }

        // Read size
        seekToStart(fd)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFileDescriptor(fd, null, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Unsupported image")

        val sampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, orientation, sizeHint)
        if (sampleSize <= 1) return null

        // Decode with downsampling
        seekToStart(fd)
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap = BitmapFactory.decodeFileDescriptor(fd, null, options) ?: throw IOException("Failed to decode image")
        return bitmap.applyOrientation(orientation)
    }

    /**
     * Decode the image data (e.g. embedded picture) as a thumbnail.
     * @return Thumbnail bitmap, or null if the original image is small enough to be used as is.
     * @throws IOException if the image cannot be decoded.
     */
    fun decodeImage(data: ByteArray, sizeHint: Size): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Unsupported image")

        val sampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, ExifInterface.ORIENTATION_NORMAL, sizeHint)
        if (sampleSize <= 1) return null

        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: throw IOException("Failed to decode image")
    }

    /**
     * Encode the bitmap (JPEG, or PNG if it has transparency).
     */
    fun encodeBitmap(bitmap: Bitmap): ByteArray {
        val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val output = ByteArrayOutputStream()
        if (!bitmap.compress(format, JPEG_QUALITY, output)) throw IOException("Failed to encode thumbnail")
        return output.toByteArray()
    }

    /**
     * True if the hint is usable.
     */
    fun isValidSizeHint(sizeHint: Size?): Boolean {
        return sizeHint != null && sizeHint.width > 0 && sizeHint.height > 0
    }

    private fun seekToStart(fd: FileDescriptor) {
        Os.lseek(fd, 0, OsConstants.SEEK_SET)
    }

    /** True if the image is rotated by 90 or 270 degrees. */
    private fun isRotated(orientation: Int): Boolean {
        return when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_TRANSVERSE -> true
            else -> false
        }
    }

    /**
     * Get the largest power-of-2 sample size that keeps the image at least as large as the hint.
     */
    private fun calculateSampleSize(width: Int, height: Int, orientation: Int, sizeHint: Size): Int {
        val (w, h) = if (isRotated(orientation)) height to width else width to height
        var sampleSize = 1
        while (w / (sampleSize * 2) >= sizeHint.width && h / (sampleSize * 2) >= sizeHint.height) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun Bitmap.isLargeEnough(orientation: Int, sizeHint: Size): Boolean {
        val (w, h) = if (isRotated(orientation)) height to width else width to height
        return w >= sizeHint.width && h >= sizeHint.height
    }

    /**
     * Rotate and flip the bitmap following the EXIF orientation.
     */
    private fun Bitmap.applyOrientation(orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return this
        }
        return Bitmap.createBitmap(this, 0, 0, width, height, matrix, true).also {
            if (it !== this) recycle()
        }
    }
}
