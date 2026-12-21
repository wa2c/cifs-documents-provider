package com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.utils

import com.wa2c.android.cifsdocumentsprovider.common.exception.StorageException
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageClient
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageFile
import com.wa2c.android.cifsdocumentsprovider.data.storage.interfaces.StorageRequest
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Move a file between different connections: copy, verify, and delete the source.
 * The source is deleted only if the copied file is complete.
 * @param targetRequest Target. Must not exist, because it is deleted on failure.
 */
suspend fun StorageClient.moveFileByCopy(
    sourceRequest: StorageRequest,
    targetRequest: StorageRequest,
): StorageFile {
    val source = getFile(sourceRequest)
    if (source.isDirectory) {
        // The caller should move the children one by one.
        throw StorageException.Operation.Unsupported(
            UnsupportedOperationException("Moving a directory between connections is not supported.")
        )
    }

    val target = try {
        copyFile(sourceRequest, targetRequest)
        getFile(targetRequest).also {
            if (it.size != source.size) {
                throw StorageException.Error("Copied file size mismatch: source=${source.size}, target=${it.size}")
            }
        }
    } catch (e: Exception) {
        deleteQuietly(targetRequest)
        throw e
    }

    // NOTE: deleteFile returns false even if the source was deleted but the response was lost.
    // The copied file must be kept unless the source surely exists.
    if (!deleteFile(sourceRequest) && exists(sourceRequest)) {
        deleteQuietly(targetRequest)
        throw StorageException.Error("Failed to delete the source file.")
    }
    return target
}

private suspend fun StorageClient.deleteQuietly(request: StorageRequest) {
    withContext(NonCancellable) {
        try { deleteFile(request) } catch (e: Exception) { logW(e) }
    }
}
