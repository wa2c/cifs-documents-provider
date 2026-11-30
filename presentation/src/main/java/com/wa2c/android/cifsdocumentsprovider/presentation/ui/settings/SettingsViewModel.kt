package com.wa2c.android.cifsdocumentsprovider.presentation.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wa2c.android.cifsdocumentsprovider.common.values.ImportOption
import com.wa2c.android.cifsdocumentsprovider.domain.model.KnownHost
import com.wa2c.android.cifsdocumentsprovider.domain.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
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

    private val _exportResult = MutableSharedFlow<Result<Int>>()
    val exportResult = _exportResult.asSharedFlow()

    private val _importResult = MutableSharedFlow<Result<Int>>()
    val importResult = _importResult.asSharedFlow()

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
                _exportResult.emit(Result.success(it))
            }.onFailure { e ->
                _exportResult.emit(Result.failure(e))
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
                _importResult.emit(Result.success(it))
            }.onFailure { e ->
                _importResult.emit(Result.failure(e))
            }
        }
    }

}
