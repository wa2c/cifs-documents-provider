package com.wa2c.android.cifsdocumentsprovider.domain.model

import android.os.Parcelable
import com.wa2c.android.cifsdocumentsprovider.common.values.StorageIconPreset
import kotlinx.parcelize.Parcelize

/**
 * Storage icon
 */
sealed interface StorageIcon : Parcelable {

    /** Icon of the storage type */
    @Parcelize
    data object Default : StorageIcon

    /** Preset icon (resource) */
    @Parcelize
    data class Preset(val preset: StorageIconPreset) : StorageIcon

    /** Image icon (PNG) */
    @Parcelize
    class Image(val data: ByteArray) : StorageIcon {
        // Compare by content (ByteArray uses reference equality by default)
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            return other is Image && data.contentEquals(other.data)
        }

        override fun hashCode(): Int = data.contentHashCode()
    }
}
