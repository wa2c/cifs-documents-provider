package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class FolderDeleteUtilsTest {

    /** Path and type (d: folder, f: file, l: link to /other) */
    private val files = sortedMapOf(
        "/work" to 'd', "/work/a.txt" to 'f', "/work/link" to 'l',
        "/work/sub" to 'd', "/work/sub/b.txt" to 'f', "/work/sub/empty" to 'd',
        "/work2" to 'd', "/other" to 'd', "/other/c.txt" to 'f',
    )
    private var errorPath: String? = null

    private fun remove(path: String, isFolder: Boolean) {
        if (path == errorPath) throw IOException("denied")
        val type = files[path] ?: throw IOException("not found: $path")
        if ((type == 'd') != isFolder) throw IOException("type mismatch: $path")
        if (files.keys.any { it.startsWith("$path/") }) throw IOException("not empty: $path")
        files.remove(path)
    }

    private fun delete(path: String) = deleteFolderRecursively(
        path = path,
        getEntries = { parent ->
            val folder = if (files[parent] == 'l') "/other" else parent
            listOf(FolderEntry(".", true), FolderEntry("..", true)) + files
                .filterKeys { it.substringBeforeLast('/') == folder }
                .map { FolderEntry(it.key.substringAfterLast('/'), it.value == 'd') }
        },
        deleteFile = { remove(it, false) },
        deleteFolder = { remove(it, true) },
    )

    @Test
    fun deleteContents_linkIsNotFollowed() {
        delete("/work/")
        assertEquals(setOf("/work2", "/other", "/other/c.txt"), files.keys.toSet())
    }

    @Test
    fun error_isReported() {
        errorPath = "/work/sub/b.txt"
        assertThrows(IOException::class.java) { delete("/work") }
        assertEquals('f', files["/work/sub/b.txt"])
    }

    @Test
    fun root_isNotDeleted() {
        val count = files.size
        assertThrows(IOException::class.java) { delete("/") }
        assertThrows(IOException::class.java) { delete("") }
        assertEquals(count, files.size)
    }
}
