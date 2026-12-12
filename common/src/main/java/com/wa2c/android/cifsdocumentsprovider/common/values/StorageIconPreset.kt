package com.wa2c.android.cifsdocumentsprovider.common.values

/**
 * Preset icon of the storage.
 * The value is saved in the database, so do not change it.
 */
enum class StorageIconPreset(
    val value: String,
) {
    FOLDER("folder"),
    SHARED_FOLDER("shared_folder"),
    FOLDER_CHECK("folder_check"),
    FOLDER_LIMITED("folder_limited"),
    SERVER("server"),
    STORAGE("storage"),
    COMPUTER("computer"),
    LAPTOP("laptop"),
    ROUTER("router"),
    CLOUD("cloud"),
    GLOBE("globe"),
    LOCK("lock"),
    FAVORITE("favorite"),
    PHOTO("photo"),
    VIDEO("video"),
    MUSIC("music"),
    HOME("home"),
    WORK("work"),
    DOCUMENT("document"),
    ARCHIVE("archive"),
    ;

    companion object {
        /**
         * Find preset icon.
         */
        fun findByValue(value: String?): StorageIconPreset? {
            return entries.firstOrNull { it.value == value }
        }
    }
}
