package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailDecoderTest {

    @Test
    fun isSameAspectRatio() {
        // Typical EXIF thumbnails
        assertTrue(ThumbnailDecoder.isSameAspectRatio(160, 120, 4000, 3000)) // 4:3
        assertTrue(ThumbnailDecoder.isSameAspectRatio(160, 107, 6000, 4000)) // 3:2, rounded
        assertTrue(ThumbnailDecoder.isSameAspectRatio(160, 90, 1920, 1080)) // 16:9
        assertTrue(ThumbnailDecoder.isSameAspectRatio(120, 160, 3000, 4000)) // Portrait
        // 4:3 thumbnail with black bars for a 16:9 image
        assertFalse(ThumbnailDecoder.isSameAspectRatio(160, 120, 4000, 2250))
        // Rotated
        assertFalse(ThumbnailDecoder.isSameAspectRatio(160, 120, 3000, 4000))
        // Square
        assertFalse(ThumbnailDecoder.isSameAspectRatio(160, 120, 3000, 3000))
    }

    @Test
    fun calculateFrameSize() {
        // At least as large as the hint, keeping the aspect ratio
        assertEquals(456 to 256, ThumbnailDecoder.calculateFrameSize(1920, 1080, 256, 256))
        assertEquals(256 to 456, ThumbnailDecoder.calculateFrameSize(1080, 1920, 256, 256))
        assertEquals(512 to 288, ThumbnailDecoder.calculateFrameSize(1920, 1080, 512, 200))
        // Not enlarged
        assertEquals(320 to 240, ThumbnailDecoder.calculateFrameSize(320, 240, 512, 512))
        // Without the hint
        assertEquals(1024 to 576, ThumbnailDecoder.calculateFrameSize(1920, 1080, 0, 0))
        assertEquals(640 to 480, ThumbnailDecoder.calculateFrameSize(640, 480, 0, 0))
        // Unknown size
        assertNull(ThumbnailDecoder.calculateFrameSize(0, 1080, 256, 256))
    }

}
