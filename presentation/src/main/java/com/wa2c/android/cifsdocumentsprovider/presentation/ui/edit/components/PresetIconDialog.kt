package com.wa2c.android.cifsdocumentsprovider.presentation.ui.edit.components

import android.content.res.Configuration
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.wa2c.android.cifsdocumentsprovider.common.values.StorageIconPreset
import com.wa2c.android.cifsdocumentsprovider.presentation.R
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.iconRes
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.common.CommonDialog
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.common.DialogButton
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.common.Theme

/**
 * Preset icon dialog.
 * @param selected Currently selected preset. Null if not selected.
 */
@Composable
fun PresetIconDialog(
    selected: StorageIconPreset?,
    onSelect: (StorageIconPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    CommonDialog(
        title = stringResource(id = R.string.edit_icon_input_preset),
        confirmButtons = null,
        dismissButton = DialogButton(label = stringResource(id = R.string.general_close)) {
            onDismiss()
        },
        onDismiss = onDismiss,
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(StorageIconPreset.entries) { preset ->
                val shape = RoundedCornerShape(Theme.Sizes.S)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(Theme.Sizes.SS)
                        .aspectRatio(1f)
                        .clip(shape)
                        .then(
                            if (preset == selected) {
                                Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
                            } else {
                                Modifier
                            }
                        )
                        .clickable { onSelect(preset) },
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(preset.iconRes),
                        contentDescription = preset.value,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxSize(0.6f),
                    )
                }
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
private fun PresetIconDialogPreview() {
    Theme.AppTheme {
        PresetIconDialog(
            selected = StorageIconPreset.HOME,
            onSelect = {},
            onDismiss = {},
        )
    }
}
