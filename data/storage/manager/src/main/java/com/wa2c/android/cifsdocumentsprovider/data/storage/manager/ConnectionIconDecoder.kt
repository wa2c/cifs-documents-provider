package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ThumbnailUtils
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

/**
 * Connection icon decoder.
 * Converts an image to icon data (square PNG).
 */
@Singleton
class ConnectionIconDecoder @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /**
     * Load an image and convert it to icon data (square PNG).
     * @param uri Content URI of the image (Photo Picker or SAF).
     * @throws IOException if the image cannot be loaded.
     */
    fun createIconData(uri: Uri): ByteArray {
        val resolver = context.contentResolver
        fun open(): InputStream = resolver.openInputStream(uri) ?: throw IOException("Failed to open: $uri")
        // Size
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Unsupported image: $uri")

        // Orientation
        val orientation = try {
            open().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        } catch (e: Exception) {
            logW(e)
            ExifInterface.ORIENTATION_NORMAL
        }

        // Decode with downsampling (keep the shorter side at least ICON_SIZE)
        var sampleSize = 1
        while (min(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= ICON_SIZE) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = open().use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("Failed to decode: $uri")

        val icon = decoded.toSquareIcon(orientation)
        return try {
            ByteArrayOutputStream().use { output ->
                if (!icon.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("Failed to encode icon")
                output.toByteArray()
            }
        } finally {
            icon.recycle()
        }
    }

    /**
     * Crop the center square, scale to ICON_SIZE and apply the EXIF orientation.
     */
    private fun Bitmap.toSquareIcon(orientation: Int): Bitmap {
        val size = min(width, height)
        val scale = min(1f, ICON_SIZE.toFloat() / size) // Do not enlarge small images
        val matrix = Matrix().apply {
            setScale(scale, scale)
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(-90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(-90f)
            }
        }
        return Bitmap.createBitmap(this, (width - size) / 2, (height - size) / 2, size, size, matrix, true).also {
            if (it !== this) recycle()
        }
    }

    companion object {
        /** Icon size (px) */
        private const val ICON_SIZE = 256
    }
}
