package com.wa2c.android.cifsdocumentsprovider.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.wa2c.android.cifsdocumentsprovider.common.values.StorageType
import kotlinx.serialization.Serializable

@Serializable
@Entity(
    tableName = ConnectionSettingEntity.TABLE_NAME,
    indices = [
        Index(value = ["sort_order"]),
    ]
)
data class ConnectionSettingEntity(
    /** ID */
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    /** Name */
    @ColumnInfo(name = "name")
    val name: String,
    /** Type */
    @ColumnInfo(name = "type")
    val type: String = StorageType.default.value,
    /** URI */
    @ColumnInfo(name = "uri")
    val uri: String,
    /** Icon data (PNG). Null if not set. */
    @Serializable(with = Base64ByteArraySerializer::class)
    @ColumnInfo(name = "icon", typeAffinity = ColumnInfo.BLOB)
    val icon: ByteArray? = null,
    /** Preset icon value. Null if not set. */
    @ColumnInfo(name = "icon_preset")
    val iconPreset: String? = null,
    /** Data (Encrypted) */
    @ColumnInfo(name = "data")
    val data: String,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
    /** Modified Date */
    @ColumnInfo(name = "modified_date")
    val modifiedDate: Long,
) {

    // Compare the icon by content (ByteArray uses reference equality by default)
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ConnectionSettingEntity) return false
        return id == other.id &&
                name == other.name &&
                type == other.type &&
                uri == other.uri &&
                data == other.data &&
                sortOrder == other.sortOrder &&
                icon.contentEquals(other.icon) &&
                iconPreset == other.iconPreset &&
                modifiedDate == other.modifiedDate
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + type.hashCode()
        result = 31 * result + uri.hashCode()
        result = 31 * result + data.hashCode()
        result = 31 * result + sortOrder
        result = 31 * result + icon.contentHashCode()
        result = 31 * result + (iconPreset?.hashCode() ?: 0)
        result = 31 * result + modifiedDate.hashCode()
        return result
    }

    companion object {
        /** Table name.  */
        const val TABLE_NAME = "connection_setting"

    }
}
