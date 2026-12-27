package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LinkUtilsTest {

    private fun createSymlinkData(target: String, isRelative: Boolean, tag: Long = 0xA000000CL): ByteArray {
        val print = "print".toByteArray(Charsets.UTF_16LE)
        val name = target.toByteArray(Charsets.UTF_16LE)
        return ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(tag.toInt()).putShort((12 + print.size + name.size).toShort()).putShort(0)
            .putShort(print.size.toShort()).putShort(name.size.toShort()).putShort(0).putShort(print.size.toShort())
            .putInt(if (isRelative) 1 else 0).put(print).put(name).array()
    }

    @Test
    fun linkTag() {
        assertTrue(isLinkReparseTag(0xA000000CL)) // Symbolic link
        assertTrue(isLinkReparseTag(0xA0000003L)) // Junction
        assertTrue(isLinkReparseTag(0xA000001DL)) // Symbolic link of WSL
        assertFalse(isLinkReparseTag(0x80000013L)) // Deduplicated file
        assertFalse(isLinkReparseTag(0x9000001AL)) // OneDrive
        assertFalse(isLinkReparseTag(0L))
    }

    @Test
    fun symlinkTarget() {
        assertEquals("..\\日本 a", getRelativeSymlinkTarget(createSymlinkData("..\\日本 a", isRelative = true)))
        assertNull(getRelativeSymlinkTarget(createSymlinkData("\\??\\C:\\a", isRelative = false)))
        assertNull(getRelativeSymlinkTarget(createSymlinkData("a", isRelative = true, tag = 0xA0000003L)))
    }

    @Test
    fun pathWithoutLink() {
        assertTrue(isPathWithoutLink("", "a/b.txt", "\\a\\b.txt"))
        assertTrue(isPathWithoutLink("\\base", "A/b.txt/", "\\Base\\a\\B.TXT"))
        assertTrue(isPathWithoutLink("\\base", "", "\\base"))
        assertTrue(isPathWithoutLink("", "\u304c", "\\\u304b\u3099")) // NFC and NFD
        assertTrue(isPathWithoutLink("\\base", "AB1CD~X.TXT", "\\base\\a:b.txt")) // Short name
        assertFalse(isPathWithoutLink("\\base", "link", "\\base\\target")) // In the same folder
        assertFalse(isPathWithoutLink("\\base", "link~1", "\\base\\target"))
        assertFalse(isPathWithoutLink("\\base", "link", "\\other\\link")) // The same name
        assertFalse(isPathWithoutLink("\\base\\a", "loop", "\\base\\a")) // Parent
        assertFalse(isPathWithoutLink("\\base", "link/a.txt", "\\base\\target\\a.txt")) // Through a link
    }

    @Test
    fun resolvePath() {
        assertEquals("a/c/d", resolveLinkPath("/a/b/link", "..\\c\\.\\d"))
        assertEquals("a/c", resolveLinkPath("a/link", "c"))
        assertEquals("", resolveLinkPath("a/link", ".."))
        assertNull(resolveLinkPath("a/link", "..\\..\\x"))
    }
}
