package com.wa2c.android.cifsdocumentsprovider.domain

import com.wa2c.android.cifsdocumentsprovider.common.utils.appendNumber
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Test for String.appendNumber
 */
class AppendNumberTest {
    @Test
    fun file() {
        assertEquals("a (1).txt", "a.txt".appendNumber(1, false))
        assertEquals("dir/a (12).txt", "dir/a.txt".appendNumber(12, false))
        assertEquals("dir/写真 (1).jpg", "dir/写真.jpg".appendNumber(1, false))
    }

    @Test
    fun fileWithoutExtension() {
        assertEquals("dir.d/a (1)", "dir.d/a".appendNumber(1, false))
        assertEquals("dir/.bashrc (1)", "dir/.bashrc".appendNumber(1, false))
    }

    @Test
    fun directory() {
        assertEquals("dir/v1.0 (1)/", "dir/v1.0/".appendNumber(1, true))
        assertEquals("dir/v1.0 (1)", "dir/v1.0".appendNumber(1, true))
    }
}
