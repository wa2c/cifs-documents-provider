package com.wa2c.android.cifsdocumentsprovider.presentation.ui.common

import androidx.annotation.DrawableRes

/**
 * Option item.
 */
data class OptionItem<T>(
    /** Value */
    val value: T,
    /** Label */
    val label: String,
    /** Icon shown before the label. Null if no icon. */
    @param:DrawableRes
    val iconRes: Int? = null,
)
