package com.wa2c.android.cifsdocumentsprovider.presentation.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wa2c.android.cifsdocumentsprovider.common.values.ImportOption
import com.wa2c.android.cifsdocumentsprovider.domain.model.AppMessage
import com.wa2c.android.cifsdocumentsprovider.domain.model.KnownHost
import com.wa2c.android.cifsdocumentsprovider.domain.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Settings Screen ViewModel
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val appRepository: AppRepository,
): ViewModel() {

    val connectionListFlow = appRepository.connectionListFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyList())

    /**
     * Initialize
     */
    fun initialize() {
        updateKnownHosts()
    }

    /** UI Theme */
    val uiTheme = appRepository.uiTheme

    /** Open file limit */
    val openFileLimit = appRepository.openFileLimit

    /** Use as local */
    val useAsLocal = appRepository.useAsLocal

    /** Use foreground to make the app resilient to closing by Android OS */
    val useForeground = appRepository.useForeground

    /** Use the thumbnails embedded in the images (EXIF) */
    val useExifThumbnail = appRepository.useExifThumbnail

    private val _knownHostsFlow = MutableStateFlow(emptyList<KnownHost>())
    val knownHostsFlow = _knownHostsFlow.asStateFlow()

    /**
     * Update known hosts
     */
    private fun updateKnownHosts() {
        viewModelScope.launch {
            _knownHostsFlow.emit(appRepository.getKnownHosts())
        }
    }

    /**
     * Delete known host
     */
    fun deleteKnownHost(knownHost: KnownHost) {
        viewModelScope.launch {
            appRepository.deleteKnownHost(knownHost)
            updateKnownHosts()
        }
    }

    /**
     * Export settings
     */
    fun exportSettings(
        uriText: String,
        password: String,
        checkedId: Set<String>,
    ) {
        viewModelScope.launch {
            runCatching {
                appRepository.exportSettings(uriText, password, checkedId)
            }.onSuccess {
                appRepository.sendMessage(AppMessage.SettingsExported(it))
            }.onFailure { e ->
                appRepository.sendMessage(AppMessage.Error(e))
            }
        }
    }

    /**
     * Import settings
     */
    fun importSettings(uriText: String, password: String, importOption: ImportOption) {
        viewModelScope.launch {
            runCatching {
                appRepository.importSettings(uriText, password, importOption)
            }.onSuccess {
                appRepository.sendMessage(AppMessage.SettingsImported(it))
            }.onFailure { e ->
                appRepository.sendMessage(AppMessage.Error(e))
            }
        }
    }

    /**
     * Send message
     */
    fun sendMessage(message: AppMessage) {
        viewModelScope.launch {
            appRepository.sendMessage(message)
        }
    }

}
