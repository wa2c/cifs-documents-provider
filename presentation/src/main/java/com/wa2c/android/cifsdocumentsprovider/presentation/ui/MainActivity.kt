package com.wa2c.android.cifsdocumentsprovider.presentation.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.core.util.Consumer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.rememberNavController
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import com.wa2c.android.cifsdocumentsprovider.common.utils.mimeType
import com.wa2c.android.cifsdocumentsprovider.domain.model.AppMessage
import com.wa2c.android.cifsdocumentsprovider.domain.model.getCurrentReady
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.collectIn
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.getStorageId
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.isLocalNetworkPermissionGranted
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.localNetworkPermission
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.mode
import com.wa2c.android.cifsdocumentsprovider.presentation.ext.notificationPermission
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.common.LocalSnackbarHostState
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.common.MessageSnackbarVisual
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.common.Theme
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.common.isDark
import com.wa2c.android.cifsdocumentsprovider.presentation.worker.SendWorker
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

/**
 * Main Activity
 */
@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    // NOTE: Use AppCompatActivity (not ComponentActivity) for Language

    /** Main View Model */
    private val mainViewModel: MainViewModel by viewModels()
    /** Work manager */
    private val workManager: WorkManager = WorkManager.getInstance(this)

    private val permissions =  listOfNotNull(
        notificationPermission,
        localNetworkPermission,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()

        super.onCreate(savedInstanceState)

        AppCompatDelegate.setDefaultNightMode(mainViewModel.uiThemeFlow.value.mode) // Set theme

        // Skip on recreation (navigation state is restored)
        if (savedInstanceState == null) {
            showEditScreen(intent)
        }

        setContent {
            val navController = rememberNavController()
            DisposableEffect(navController) {
                val consumer = Consumer<Intent> {
                    navController.handleDeepLink(it)
                }
                this@MainActivity.addOnNewIntentListener(consumer)
                onDispose {
                    this@MainActivity.removeOnNewIntentListener(consumer)
                }
            }

            val snackbarHostState = remember { SnackbarHostState() }

            @Suppress("DEPRECATION")
            window.statusBarColor = Theme.Colors.StatusBackground.toArgb()

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) {
                if (!isLocalNetworkPermissionGranted()) {
                    mainViewModel.sendMessage(AppMessage.LocalNetworkPermissionDenied)
                }
            }

            CompositionLocalProvider(LocalSnackbarHostState provides snackbarHostState) {
                Theme.AppTheme(
                    darkTheme = mainViewModel.uiThemeFlow.collectAsStateWithLifecycle().value.isDark()
                ) {

                    val showSendScreen = mainViewModel.showSend.collectAsStateWithLifecycle(initialValue = false)

                    MainNavHost(
                        navController = navController,
                        showSendScreen = showSendScreen.value,
                        onSendUri = { uris, uri -> mainViewModel.sendUri(uris, uri) },
                        onOpenFile = { startApp(it) },
                        onCloseApp = {
                            mainViewModel.clearUri()
                            workManager.cancelUniqueWork(SendWorker.WORKER_NAME)
                            finishAffinity()
                        }
                    )
                }
            }

            LaunchedEffect(null) {
                // Show message
                mainViewModel.messageFlow.collectIn(this@MainActivity) { message ->
                    lifecycleScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(MessageSnackbarVisual.create(message))
                    }
                }

                // Start send worker
                mainViewModel.sendDataList.collectIn(this@MainActivity) { list ->
                    if (list.isEmpty()) {
                        workManager.cancelUniqueWork(SendWorker.WORKER_NAME)
                    } else if (list.getCurrentReady() == null) {
                        return@collectIn
                    } else {
                        val request = OneTimeWorkRequest.Builder(SendWorker::class.java).build()
                        workManager.enqueueUniqueWork(SendWorker.WORKER_NAME, ExistingWorkPolicy.KEEP, request)
                    }
                }

                // Permissions check
                permissionLauncher.launch(permissions.toTypedArray())
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        showEditScreen(intent)
    }

    /**
     * Show edit screen if the intent has a storage ID. (from authentication error)
     */
    private fun showEditScreen(intent: Intent) {
        intent.getStorageId()?.let {
            mainViewModel.showEditScreen(it)
        }
    }

    private fun startApp(uris: List<Uri>) {
        if (uris.isEmpty()) {
            return
        } else if (uris.size == 1) {
            // Single
            val uri = uris.first()
            val shareIntent: Intent = Intent().apply {
                action = Intent.ACTION_SEND
                putExtra(Intent.EXTRA_STREAM, uri)
                type = uri.toString().mimeType
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, null))
        } else {
            // Multiple
            val shareIntent = Intent().apply {
                action = Intent.ACTION_SEND_MULTIPLE
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                type = "*/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, null))
        }
    }

}
