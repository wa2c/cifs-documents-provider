package com.wa2c.android.cifsdocumentsprovider.presentation.ui.common

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.staticCompositionLocalOf
import com.wa2c.android.cifsdocumentsprovider.domain.model.AppMessage

/**
 * Snackbar host state shared by all screens.
 * Provided by MainActivity.
 */
val LocalSnackbarHostState = staticCompositionLocalOf { SnackbarHostState() }

/**
 * Snackbar visuals for AppMessage
 */
data class MessageSnackbarVisual(
    override val message: String,
    override val actionLabel: String?,
    override val duration: SnackbarDuration,
    override val withDismissAction: Boolean,
    val appMessage: AppMessage,
) : SnackbarVisuals {
    companion object {
        fun create(appMessage: AppMessage): MessageSnackbarVisual {
            return MessageSnackbarVisual(
                message = "",
                actionLabel = null,
                duration = SnackbarDuration.Short,
                withDismissAction = false,
                appMessage = appMessage,
            )
        }
    }
}

/**
 * Message icon
 */
enum class PopupMessageType {
    /** Success */
    Success,

    /** Warning */
    Warning,

    /** Error */
    Error,
}

/**
 * Show message on snackbar. The current snackbar is dismissed.
 */
suspend fun SnackbarHostState.showMessage(message: AppMessage) {
    currentSnackbarData?.dismiss()
    showSnackbar(MessageSnackbarVisual.create(message))
}
