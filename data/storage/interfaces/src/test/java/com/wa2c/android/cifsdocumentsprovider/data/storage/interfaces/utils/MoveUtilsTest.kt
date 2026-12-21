package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import android.os.ProxyFileDescriptorCallback
import com.wa2c.android.cifsdocumentsprovider.common.exception.StorageException
import com.wa2c.android.cifsdocumentsprovider.common.values.AccessMode
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageClient
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageConnection
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageFile
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MoveUtilsTest {

    private val source = createRequest("1", "a.txt")
    private val target = createRequest("2", "a.txt")

    private fun createRequest(id: String, path: String) = StorageRequest(
        StorageConnection.Cifs(id = id, name = id, host = "host$id", port = null, folder = "share", user = null, password = null, anonymous = false, domain = null, enableDfs = false),
        path
    )

    /** Client on memory */
    private inner class FakeClient(
        val copiedSize: Long? = 10,
        val isDeletable: Boolean = true,
        val isDeleteResponseLost: Boolean = false,
        val isDirectory: Boolean = false,
    ) : StorageClient {
        val files = mutableMapOf(source.uri to 10L)

        override suspend fun getFile(request: StorageRequest, ignoreCache: Boolean): StorageFile {
            val size = files[request.uri] ?: throw StorageException.File.NotFound()
            return StorageFile(request.uri, request.uri, size, 0, isDirectory)
        }

        override suspend fun copyFile(sourceRequest: StorageRequest, targetRequest: StorageRequest): StorageFile {
            files[targetRequest.uri] = copiedSize ?: 3
            if (copiedSize == null) throw StorageException.Error("disconnected")
            return getFile(targetRequest)
        }

        override suspend fun deleteFile(request: StorageRequest): Boolean {
            if (request == source && !isDeletable) return false
            files.remove(request.uri)
            return !(request == source && isDeleteResponseLost)
        }

        override suspend fun exists(request: StorageRequest) = files.containsKey(request.uri)

        override suspend fun getChildren(request: StorageRequest, ignoreCache: Boolean) = throw NotImplementedError()
        override suspend fun createDirectory(request: StorageRequest) = throw NotImplementedError()
        override suspend fun createFile(request: StorageRequest) = throw NotImplementedError()
        override suspend fun renameFile(request: StorageRequest, newName: String) = throw NotImplementedError()
        override suspend fun moveFile(sourceRequest: StorageRequest, targetRequest: StorageRequest) = throw NotImplementedError()
        override suspend fun getProxyFileDescriptorCallback(
            request: StorageRequest, mode: AccessMode, onFileRelease: suspend () -> Unit
        ): ProxyFileDescriptorCallback = throw NotImplementedError()
        override suspend fun removeCache(request: StorageRequest?) = true
        override suspend fun close() {}
    }

    private fun move(client: StorageClient) = runBlocking { client.moveFileByCopy(source, target) }

    @Test
    fun success() {
        val client = FakeClient()
        move(client)
        assertEquals(mapOf(target.uri to 10L), client.files)
    }

    @Test
    fun copyFailed_keepsSource() {
        for (client in listOf(FakeClient(copiedSize = null), FakeClient(copiedSize = 5))) {
            assertThrows(StorageException::class.java) { move(client) }
            assertEquals(mapOf(source.uri to 10L), client.files)
        }
    }

    @Test
    fun deleteFailed_keepsSource() {
        val client = FakeClient(isDeletable = false)
        assertThrows(StorageException::class.java) { move(client) }
        assertEquals(mapOf(source.uri to 10L), client.files)
    }

    @Test
    fun deleteResponseLost_keepsTarget() {
        val client = FakeClient(isDeleteResponseLost = true)
        move(client)
        assertEquals(mapOf(target.uri to 10L), client.files)
    }

    @Test
    fun directory_isNotSupported() {
        val client = FakeClient(isDirectory = true)
        assertThrows(StorageException.Operation.Unsupported::class.java) { move(client) }
        assertEquals(mapOf(source.uri to 10L), client.files)
    }
}
