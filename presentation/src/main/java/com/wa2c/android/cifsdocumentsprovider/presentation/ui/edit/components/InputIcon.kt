package com.wa2c.android.cifsdocumentsprovider.presentation.ui.edit.components

import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.wa2c.android.cifsdocumentsprovider.common.values.StorageType
import com.wa2c.android.cifsdocumentsprovider.domain.model.StorageIcon
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.IconInputType
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.labelRes
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.common.ConnectionIcon
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.common.Theme

/** Icon size on the edit screen */
private val EditIconSize = 56.dp

/** Top space for the label drawn on the outline */
private val LabelTopSpace = 8.dp

/**
 * Input connection icon
 */
@Composable
fun InputIcon(
    title: String,
    icon: StorageIcon,
    storage: StorageType,
    enabled: Boolean = true,
    onSelect: (IconInputType) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .padding(top = Theme.Sizes.SS + LabelTopSpace)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = ripple(),
            ) { expanded = true }
    ) {
        OutlinedTextFieldDefaults.DecorationBox(
            value = " ", // Non-empty value keeps the label minimized on the outline
            innerTextField = {
                ConnectionIcon(storage = storage, icon = icon, size = EditIconSize)
            },
            enabled = enabled,
            singleLine = true,
            visualTransformation = VisualTransformation.None,
            interactionSource = interactionSource,
            label = { Text(title) },
            contentPadding = PaddingValues(Theme.Sizes.M),
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            IconInputType.entries
                .filter { it != IconInputType.DEFAULT || icon != StorageIcon.Default }
                .forEach {
                    DropdownMenuItem(
                        text = { Text(text = stringResource(id = it.labelRes)) },
                        onClick = {
                            expanded = false
                            onSelect(it)
                        },
                    )
                }
        }
    }
}

@Preview(
    name = "Preview",
    group = "Group",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
)
@Composable
private fun InputIconPreview() {
    Theme.AppTheme {
        InputIcon(
            title = "Icon",
            icon = StorageIcon.Default,
            storage = StorageType.APACHE_SFTP,
        ) {
        }
    }
}
