package com.wa2c.android.cifsdocumentsprovider.presentation.ext

import android.Manifest
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.DocumentsContract
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.values.URI_AUTHORITY
import com.wa2c.android.cifsdocumentsprovider.domain.model.SendData
import com.wa2c.android.cifsdocumentsprovider.domain.model.SendDataState
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch


val notificationPermission: String?
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.POST_NOTIFICATIONS
    } else {
        null
    }

val localNetworkPermission: String?
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
        Manifest.permission.ACCESS_LOCAL_NETWORK
    } else {
        null
    }

/**
 * True if local network access is allowed.
 */
fun Context.isLocalNetworkPermissionGranted(): Boolean {
    val permission = localNetworkPermission ?: return true
    return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}

/**
 * Collect flow
 */
fun <T> Flow<T>.collectIn(
    lifecycleOwner: LifecycleOwner,
    state: Lifecycle.State = Lifecycle.State.STARTED,
    observer: (T) -> Unit = { },
) {
    lifecycleOwner.lifecycleScope.launch {
        lifecycleOwner.repeatOnLifecycle(state) {
            this@collectIn.collect { observer(it) }
        }
    }
}

/**
 * StateFlow map
 */
fun <T, K> StateFlow<T>.mapState(
    viewModelScope: CoroutineScope,
    transform: (data: T) -> K
): StateFlow<K> {
    return map {
        transform(it)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, transform(this.value))
}

/**
 * Summary Text
 * ex. 10% [10MB/100MB] 1MB/s (1:00)
 */
fun SendData.getSummaryText(context: Context): String {
    return when (state) {
        SendDataState.PROGRESS -> {
            val sendSize = " (${Formatter.formatShortFileSize(context, progressSize)}/${Formatter.formatShortFileSize(context, size)})"
            val sendSpeed = "${Formatter.formatShortFileSize(context, bps)}/s (${DateUtils.formatElapsedTime(elapsedTime / 1000)})"
            "$progress% $sendSize $sendSpeed"
        }
        else -> {
            context.getString(state.labelRes)
        }
    }
}

fun Context.createAuthenticatePendingIntent(id: String): PendingIntent {
    return PendingIntent.getActivity(
        this,
        100,
        Intent(this, MainActivity::class.java).also {
             it.putExtra("STORAGE_ID", id)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

fun Intent.getStorageId(): String? {
    return getStringExtra("STORAGE_ID")
}

/** Package names of the system file manager (DocumentsUI) */
private val documentsUiPackages = listOf(
    "com.google.android.documentsui",
    "com.android.documentsui",
)

/**
 * Open the storage root in a file manager.
 * The system file manager is preferred, because other file managers may open this app instead of the storage.
 * @return False if no file manager can open it.
 */
fun Context.openFileManager(): Boolean {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(
            DocumentsContract.buildRootUri(URI_AUTHORITY, URI_AUTHORITY), // Root ID is same as the authority
            DocumentsContract.Root.MIME_TYPE_ITEM,
        )
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    // null: any app
    return (documentsUiPackages + null).any { packageName ->
        try {
            startActivity(Intent(intent).setPackage(packageName))
            true
        } catch (e: ActivityNotFoundException) {
            logD(e)
            false
        } catch (e: SecurityException) {
            logW(e)
            false
        }
    }
}
