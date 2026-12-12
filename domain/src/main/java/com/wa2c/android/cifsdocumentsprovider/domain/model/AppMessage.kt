package com.wa2c.android.cifsdocumentsprovider.domain.model

/**
 * App messages
 */
sealed class AppMessage {

    // General

    /** Copied to clipboard */
    data object CopiedToClipboard : AppMessage()

    /** Error */
    data class Error(val error: Throwable? = null) : AppMessage()

    // Home

    /** No connection to open file */
    data object OpenFileNoConnection : AppMessage()

    /** No file manager to open the storage */
    data object FileManagerNotFound : AppMessage()

    // Host

    /** Local network permission denied */
    data object LocalNetworkPermissionDenied : AppMessage()

    // Edit

    /** Connection checked */
    data class ConnectionChecked(val result: ConnectionResult) : AppMessage()

    /** Key checked */
    data object KeyChecked : AppMessage()

    // Settings

    /** Settings exported */
    data class SettingsExported(val count: Int) : AppMessage()

    /** Settings imported */
    data class SettingsImported(val count: Int) : AppMessage()
}
