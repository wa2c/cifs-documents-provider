package com.wa2c.android.cifsdocumentsprovider.data.storage.manager

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WritingFilesTest {

    private val files = WritingFiles()

    @Test
    fun waitUntilReleased() = runBlocking {
        for (uri in listOf("smb://host/a/b.txt", "smb://host/a", "smb://host/a/")) {
            val entry = files.add("smb://host/a/b.txt")
            val job = async { files.awaitReleased(uri, openTimeout = 5_000) }
            delay(50)
            entry.startRelease()
            delay(50)
            assertFalse(uri, job.isCompleted)
            files.remove(entry)
            job.await()
        }
    }

    @Test
    fun otherFilesAreNotBlocked() = runBlocking {
        files.add("smb://host/a/b.txt")
        val start = System.nanoTime()
        for (uri in listOf("smb://host/a/b", "smb://host/a/c.txt", "smb://host/a/b.txt2", "smb://host/ab")) {
            files.awaitReleased(uri, openTimeout = 5_000)
        }
        assertTrue(System.nanoTime() - start < 2_000_000_000)
    }

    @Test
    fun openFile_timeout() = runBlocking {
        files.add("smb://host/a/b.txt")
        files.awaitReleased("smb://host/a/b.txt", openTimeout = 50)
    }
}
