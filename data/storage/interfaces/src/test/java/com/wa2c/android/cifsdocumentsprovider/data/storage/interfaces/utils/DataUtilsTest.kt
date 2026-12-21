package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import org.junit.Assert.assertEquals
import org.junit.Test

class DataUtilsTest {
    @Test
    fun rename() {
        assertEquals("smb://host/share/b.txt", "smb://host/share/a.txt".rename("b.txt"))
        assertEquals("smb://host/share/new", "smb://host/share/old/".rename("new"))
        assertEquals("b.txt", "a.txt".rename("b.txt"))
    }

    @Test
    fun accessMode() {
        mapOf(
            "r" to AccessMode.R,
            "w" to AccessMode.WT,
            "wt" to AccessMode.WT,
            "wa" to AccessMode.WA,
            "rw" to AccessMode.RW,
            "rwt" to AccessMode.RWT,
        ).forEach { (mode, expected) -> assertEquals(mode, expected, AccessMode.fromSafMode(mode)) }
    }
}
