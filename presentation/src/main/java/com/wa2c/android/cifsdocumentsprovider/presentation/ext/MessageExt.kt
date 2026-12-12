package com.wa2c.android.cifsdocumentsprovider.presentation.ext

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.wa2c.android.cifsdocumentsprovider.common.values.PopupMessageType
import com.wa2c.android.cifsdocumentsprovider.domain.model.AppMessage
import com.wa2c.android.cifsdocumentsprovider.presentation.R

/** Message type */
val AppMessage.type: PopupMessageType
    get() = when (this) {
        is AppMessage.CopiedToClipboard -> PopupMessageType.Success
        is AppMessage.Error -> PopupMessageType.Error
        is AppMessage.OpenFileNoConnection -> PopupMessageType.Warning
        is AppMessage.FileManagerNotFound -> PopupMessageType.Warning
        is AppMessage.LocalNetworkPermissionDenied -> PopupMessageType.Error
        is AppMessage.ConnectionChecked -> result.messageType
        is AppMessage.KeyChecked -> PopupMessageType.Success
        is AppMessage.SettingsExported -> PopupMessageType.Success
        is AppMessage.SettingsImported -> PopupMessageType.Success
    }

/** Error detail */
val AppMessage.error: Throwable?
    get() = when (this) {
        is AppMessage.Error -> error
        is AppMessage.ConnectionChecked -> result.cause
        else -> null
    }

/** Message text */
@Composable
fun AppMessage.getText(): String {
    return when (this) {
        is AppMessage.CopiedToClipboard -> stringResource(R.string.general_copy_clipboard_message)
        is AppMessage.Error -> stringResource(error.labelRes)
        is AppMessage.OpenFileNoConnection -> stringResource(R.string.home_open_file_ng_message)
        is AppMessage.FileManagerNotFound -> stringResource(R.string.home_open_file_manager_ng_message)
        is AppMessage.LocalNetworkPermissionDenied -> stringResource(R.string.host_local_network_permission_denied)
        is AppMessage.ConnectionChecked -> stringResource(result.messageRes)
        is AppMessage.KeyChecked -> stringResource(R.string.edit_check_key_ok_messaged)
        is AppMessage.SettingsExported -> stringResource(R.string.settings_transfer_export_message, count)
        is AppMessage.SettingsImported -> stringResource(R.string.settings_transfer_import_message, count)
    }
}
