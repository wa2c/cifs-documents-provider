package com.wa2c.android.cifsdocumentsprovider.domain.model

import android.os.Parcelable
import com.wa2c.android.cifsdocumentsprovider.common.values.StorageType
import kotlinx.parcelize.Parcelize

/**
 * CIFS Connection
 */
@Parcelize
data class RemoteConnectionIndex(
    val id: String,
    val name: String,
    val storage: StorageType = StorageType.default,
    val uri: String,
    val icon: ByteArray? = null,
): Parcelable {

    // Compare the icon by content (ByteArray uses reference equality by default)
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RemoteConnectionIndex) return false
        return id == other.id &&
                name == other.name &&
                storage == other.storage &&
                uri == other.uri &&
                icon.contentEquals(other.icon)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + storage.hashCode()
        result = 31 * result + uri.hashCode()
        result = 31 * result + icon.contentHashCode()
        return result
    }
}
