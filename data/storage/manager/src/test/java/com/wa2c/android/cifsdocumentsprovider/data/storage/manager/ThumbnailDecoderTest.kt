package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import org.junit.Assert.assertFalse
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

}
