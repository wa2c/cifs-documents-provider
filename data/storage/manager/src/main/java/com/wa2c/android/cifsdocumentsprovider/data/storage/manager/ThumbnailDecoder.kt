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
 * The data cannot be decoded as a thumbnail. (Not a temporary error such as reading the file)
 */
internal class UndecodableException(message: String) : IOException(message)

/**
 * Thumbnail decoder.
 *
 * Following DocumentsProvider.openDocumentThumbnail, a thumbnail is at least as large as the size hint,
 * and may be larger (up to about twice, because images are decoded with power-of-2 sampling).
 */
internal object ThumbnailDecoder {

    /** JPEG quality */
    private const val JPEG_QUALITY = 90

    /** Maximum size of the video frame without the size hint */
    private const val DEFAULT_FRAME_SIZE = 1024

    /** Maximum size of the rendered PDF page */
    private const val MAX_PAGE_SIZE = 2048

    /** Tolerance of the floating point error when rounding up */
    private const val ROUNDING_TOLERANCE = 1e-6

    /** Allowed difference of the aspect ratio between the EXIF thumbnail and the image */
    private const val EXIF_THUMBNAIL_ASPECT_TOLERANCE = 0.05

    /**
     * Decode the image file as a thumbnail.
     * @param fd Seekable file descriptor of the image.
     * @param useExifThumbnail True to use the thumbnail embedded in the image (EXIF) even if it is smaller than the size hint,
     *   which is much faster (only the head of the file is read), but may be blurry.
     *   If false, the EXIF thumbnail is not used.
     * @return Thumbnail bitmap, or null if the original image is small enough to be used as is.
     * @throws UndecodableException if the image cannot be decoded.
     * @throws IOException if failed to read the file.
     */
    fun decodeImage(fd: FileDescriptor, sizeHint: Size, useExifThumbnail: Boolean): Bitmap? {
        val exif = try {
            seekToStart(fd)
            ExifInterface(fd)
        } catch (e: Exception) {
            logW(e) // Not supported by ExifInterface (e.g. BMP, GIF)
            null
        }
        val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            ?: ExifInterface.ORIENTATION_NORMAL

        // Use the EXIF thumbnail, without reading the whole image.
        if (useExifThumbnail && exif != null) {
            try {
                exif.thumbnailBitmap?.let { thumbnail ->
                    if (thumbnail.hasSameAspectRatio(exif)) return thumbnail.applyOrientation(orientation)
                    thumbnail.recycle()
                }
            } catch (e: Exception) {
                logW(e)
            }
        }

        // Read size
        seekToStart(fd)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFileDescriptor(fd, null, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw UndecodableException("Unsupported image")

        val sampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, orientation, sizeHint)
        if (sampleSize <= 1) return null

        // Decode with downsampling
        seekToStart(fd)
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap = BitmapFactory.decodeFileDescriptor(fd, null, options) ?: throw UndecodableException("Failed to decode image")
        return bitmap.applyOrientation(orientation)
    }

    /**
     * Decode the image data (e.g. embedded picture) as a thumbnail.
     * @return Thumbnail bitmap, or null if the original image is small enough to be used as is.
     * @throws UndecodableException if the image cannot be decoded.
     */
    fun decodeImage(data: ByteArray, sizeHint: Size): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw UndecodableException("Unsupported image")

        val sampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, ExifInterface.ORIENTATION_NORMAL, sizeHint)
        if (sampleSize <= 1) return null

        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: throw UndecodableException("Failed to decode image")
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
     * Get the size of the video frame, at least as large as the hint, keeping the aspect ratio.
     * The frame is not enlarged. Without the hint (0), the frame fits in the default size.
     * @return Frame size (width to height), or null if the video size is unknown.
     */
    fun calculateFrameSize(width: Int, height: Int, hintWidth: Int, hintHeight: Int): Pair<Int, Int>? {
        if (width <= 0 || height <= 0) return null
        val scale = if (hintWidth > 0 && hintHeight > 0) {
            maxOf(hintWidth.toDouble() / width, hintHeight.toDouble() / height)
        } else {
            minOf(DEFAULT_FRAME_SIZE.toDouble() / width, DEFAULT_FRAME_SIZE.toDouble() / height)
        }.coerceAtMost(1.0)
        // Round up, ignoring the floating point error.
        fun scaled(length: Int) = kotlin.math.ceil(length * scale - ROUNDING_TOLERANCE).toInt().coerceIn(1, length)
        return scaled(width) to scaled(height)
    }

    /**
     * Get the size to render the PDF page, at least as large as the hint, keeping the aspect ratio.
     * The page is vector, so it may be enlarged, but fits in the maximum size not to use too much memory.
     * Without the hint (0), the page fits in the default size.
     * @param width Page width (points)
     * @param height Page height (points)
     * @return Render size (width to height), or null if the page size is unknown.
     */
    fun calculatePageSize(width: Int, height: Int, hintWidth: Int, hintHeight: Int): Pair<Int, Int>? {
        if (width <= 0 || height <= 0) return null
        val scale = if (hintWidth > 0 && hintHeight > 0) {
            maxOf(hintWidth.toDouble() / width, hintHeight.toDouble() / height)
        } else {
            minOf(DEFAULT_FRAME_SIZE.toDouble() / width, DEFAULT_FRAME_SIZE.toDouble() / height)
        }.coerceAtMost(minOf(MAX_PAGE_SIZE.toDouble() / width, MAX_PAGE_SIZE.toDouble() / height))
        // Round up, ignoring the floating point error.
        fun scaled(length: Int) = kotlin.math.ceil(length * scale - ROUNDING_TOLERANCE).toInt().coerceAtLeast(1)
        return scaled(width) to scaled(height)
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

    /**
     * True if the EXIF thumbnail has the same aspect ratio as the image.
     * Some cameras store a 4:3 thumbnail with black bars for a 16:9 image, which would look wrong.
     * True if the image size is unknown.
     */
    private fun Bitmap.hasSameAspectRatio(exif: ExifInterface): Boolean {
        val imageWidth = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
            .takeIf { it > 0 } ?: exif.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0)
        val imageHeight = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
            .takeIf { it > 0 } ?: exif.getAttributeInt(ExifInterface.TAG_PIXEL_Y_DIMENSION, 0)
        if (imageWidth <= 0 || imageHeight <= 0 || width <= 0 || height <= 0) return true
        return isSameAspectRatio(width, height, imageWidth, imageHeight)
    }

    /**
     * True if the aspect ratios are the same, allowing the rounding of small images.
     */
    fun isSameAspectRatio(width1: Int, height1: Int, width2: Int, height2: Int): Boolean {
        val ratio1 = width1.toDouble() / height1
        val ratio2 = width2.toDouble() / height2
        return kotlin.math.abs(ratio1 - ratio2) / ratio2 <= EXIF_THUMBNAIL_ASPECT_TOLERANCE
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
