package com.wa2c.android.cifsdocumentsprovider.presentation.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.common.values.UiTheme
import com.wa2c.android.cifsdocumentsprovider.domain.model.AppMessage
import com.wa2c.android.cifsdocumentsprovider.domain.repository.AppRepository
import com.wa2c.android.cifsdocumentsprovider.domain.repository.SendRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    private val appRepository: AppRepository,
    private val sendRepository: SendRepository,
): ViewModel() {

    /** Message */
    val messageFlow = appRepository.messageFlow

    /** UI Theme */
    val uiThemeFlow = appRepository.uiTheme.data.stateIn(viewModelScope, SharingStarted.Eagerly, UiTheme.DEFAULT)

    /** Send data list */
    val sendDataList = sendRepository.sendDataList

    /** True if showing send screen */
    val showSend = sendRepository.sendDataList.map { it.isNotEmpty() }.distinctUntilChanged()

    private val _showEdit =  MutableSharedFlow<String>()
    val showEdit = _showEdit.asSharedFlow()

    /**
     * Send URI
     */
    fun sendUri(sourceUriList: List<Uri>, targetUri: Uri) {
        logD("sendUri")
        viewModelScope.launch {
            sendRepository.sendUri(sourceUriList, targetUri)
        }
    }


    fun clearUri() {
        viewModelScope.launch {
            sendRepository.clear()
        }
    }

    fun showEditScreen(storageId: String) {
        viewModelScope.launch {
            _showEdit.emit(storageId)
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
