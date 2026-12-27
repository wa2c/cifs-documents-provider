package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class FolderCopyUtilsTest {

    /** Path and type (d: folder, f: file, others: absolute path of the link target) */
    private val files = sortedMapOf(
        "/src" to "d", "/src/a.txt" to "f", "/src/sub" to "d", "/src/sub/b.txt" to "f",
        "/src/sub/deep" to "d", "/src/sub/deep/c.txt" to "f", "/src/empty" to "d",
        "/other" to "d", "/other/d.txt" to "f", "/other/e" to "d", "/other/e/e.txt" to "f",
    )
    private var isIdSupported = true

    /** Resolve the links in the path, as the server does. */
    private fun real(path: String): String? {
        var current = ""
        path.split('/').filter { it.isNotEmpty() }.forEach { name ->
            current += "/$name"
            repeat(5) {
                files[current]?.takeIf { it.startsWith("/") }?.let { current = it }
            }
        }
        return current.takeIf { files[it]?.startsWith("/") == false }
    }

    private val source = object : FolderCopySource {
        override suspend fun getEntries(path: String): List<FolderEntry> {
            val folder = real(path)
            return listOf(FolderEntry(".", true), FolderEntry("..", true)) + files
                .filterKeys { it.substringBeforeLast('/') == folder }
                .map { FolderEntry(it.key.substringAfterLast('/'), it.value == "d", it.value.startsWith("/")) }
        }
        override suspend fun resolveLink(path: String) = real(path)?.let { LinkTarget(path, files[it] == "d") }
        override suspend fun getFolderId(path: String): Any? = if (isIdSupported) real(path) else null
    }

    private fun copy(followLinks: Boolean, sourcePath: String = "/src/", targetPath: String = "/dst"): Set<String> = runBlocking {
        copyFolderRecursively(
            source = source,
            sourcePath = sourcePath,
            targetPath = targetPath,
            followLinks = followLinks,
            createFolder = { if (files.put(it, "d") != null) throw IOException("exists: $it") },
            copyFile = { from, to ->
                assertEquals("f", files[real(from)])
                files[to] = "f"
            },
            getTargetFolderId = { if (isIdSupported) it else null },
        )
        files.keys.filter { it.startsWith("$targetPath/") }.map { it.removePrefix("$targetPath/") }.toSet()
    }

    private val normalFiles = setOf("a.txt", "sub", "sub/b.txt", "sub/deep", "sub/deep/c.txt", "empty")

    @Test
    fun allDescendants_areCopied() {
        assertEquals(normalFiles, copy(followLinks = false))
    }

    @Test
    fun links_areSkipped() {
        files["/src/folderLink"] = "/other"
        files["/src/sub/fileLink"] = "/other/d.txt"
        files["/src/broken"] = "/none"
        assertEquals(normalFiles, copy(followLinks = false))
    }

    @Test
    fun links_areFollowed() {
        files["/src/folderLink"] = "/other"
        files["/src/sub/fileLink"] = "/other/d.txt"
        files["/src/broken"] = "/none"
        assertEquals(
            normalFiles + setOf("folderLink", "folderLink/d.txt", "folderLink/e", "folderLink/e/e.txt", "sub/fileLink"),
            copy(followLinks = true),
        )
    }

    @Test
    fun sourceLink_isAlwaysCopied() {
        files["/link"] = "/other"
        files["/other/nested"] = "/src"
        assertEquals(setOf("d.txt", "e", "e/e.txt"), copy(followLinks = false, sourcePath = "/link"))
    }

    @Test
    fun cyclicLink_isSkipped() {
        files["/src/sub/loop"] = "/src"
        files["/src/self"] = "/src/self"
        assertEquals(normalFiles, copy(followLinks = true))
    }

    @Test
    fun linkToParentOfSourceAndTarget_isFinite() {
        files["/top"] = "d"
        files["/top/src"] = "d"
        files["/top/src/loop"] = "/top"
        files["/top/x.txt"] = "f"
        // Neither the source nor the target is copied again.
        assertEquals(setOf("loop", "loop/x.txt"), copy(followLinks = true, sourcePath = "/top/src", targetPath = "/top/dst"))
    }

    @Test
    fun cyclicLinkWithoutId_isError() {
        isIdSupported = false
        files["/src/loop"] = "/src"
        assertThrows(IOException::class.java) { copy(followLinks = true) }
    }

    @Test
    fun error_isReported() {
        files["/dst"] = "d"
        assertThrows(IOException::class.java) { copy(followLinks = false) }
    }
}
