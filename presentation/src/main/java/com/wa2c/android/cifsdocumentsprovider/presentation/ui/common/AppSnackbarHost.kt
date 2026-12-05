package com.wa2c.android.cifsdocumentsprovider.presentation.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import com.wa2c.android.cifsdocumentsprovider.common.values.PopupMessageType
import com.wa2c.android.cifsdocumentsprovider.domain.model.AppMessage
import com.wa2c.android.cifsdocumentsprovider.presentation.R
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.error
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.getText
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.type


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
 * Snackbar host. Uses the shared snackbar host state by default.
 */
@Composable
fun AppSnackbarHost(
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = LocalSnackbarHostState.current,
) = SnackbarHost(hostState = snackbarHostState, modifier = modifier) { data ->
    (data.visuals as? MessageSnackbarVisual)?.let {
        AppSnackbar(message = it.appMessage) { data.dismiss() }
    } ?: run {
        Snackbar(snackbarData = data)
    }
}

@Composable
private fun AppSnackbar(message: AppMessage, onDismiss: () -> Unit) {
    Snackbar(
        modifier = Modifier
            .clickable { onDismiss() }
            .padding(Theme.Sizes.S)
    ) {
        Row {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .padding(end = Theme.Sizes.M)
            ) {
                MessageIcon(type = message.type)
            }
            val text = message.getText()
            Column(
                modifier = Modifier
                    .align(Alignment.CenterVertically)
            ) {
                Text(
                    text = text,
                    fontWeight = FontWeight.Bold,
                )
                // Error message
                message.error?.let { error ->
                    error.localizedMessage?.substringAfter(": ") ?: error.message
                }?.let {
                    Text(text = "[$it]")
                }
            }
        }
    }
}

@Composable
fun MessageIcon(type: PopupMessageType?) {
    when (type) {
        PopupMessageType.Success -> {
            Icon(
                imageVector = ImageVector.vectorResource(id = R.drawable.ic_check_ok),
                contentDescription = "Success",
                tint = Theme.Colors.CheckOk,
            )
        }

        PopupMessageType.Warning -> {
            Icon(
                imageVector = ImageVector.vectorResource(id = R.drawable.ic_check_wn),
                contentDescription = "Warning",
                tint = Theme.Colors.CheckWn,
            )
        }

        PopupMessageType.Error -> {
            Icon(
                imageVector = ImageVector.vectorResource(id = R.drawable.ic_check_ng),
                contentDescription = "Error",
                tint = Theme.Colors.CheckNg,
            )
        }
        null -> {
            Icon(
                imageVector = ImageVector.vectorResource(id = R.drawable.ic_check_uc),
                contentDescription = "Unchecked",
                tint = Theme.Colors.CheckUc
            )
        }
    }
}
