package com.wa2c.android.cifsdocumentsprovider.presentation.ui.folder

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.domain.model.AppMessage
import com.wa2c.android.cifsdocumentsprovider.domain.model.RemoteConnection
import com.wa2c.android.cifsdocumentsprovider.domain.model.RemoteFile
import com.wa2c.android.cifsdocumentsprovider.domain.model.StorageUri
import com.wa2c.android.cifsdocumentsprovider.domain.repository.AppRepository
import com.wa2c.android.cifsdocumentsprovider.domain.repository.EditRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/**
 * Folder Screen ViewModel
 */
@HiltViewModel
class FolderViewModel @Inject constructor(
    private val editRepository: EditRepository,
    private val appRepository: AppRepository,
): ViewModel() {

    private val temporaryConnection: RemoteConnection by lazy {
        editRepository.loadTemporaryConnection() ?: throw IllegalStateException()
    }

    private val rootConnection = temporaryConnection.copy(folder = null)

    /** Home directory URI (null if not obtained yet) */
    private var homeUri: StorageUri? = null

    private val _currentUri = MutableStateFlow<StorageUri>(temporaryConnection.uri)
    val currentUri: StateFlow<StorageUri> = _currentUri

    private val _fileList = MutableStateFlow<List<RemoteFile>>(emptyList())
    val fileList: StateFlow<List<RemoteFile>> = _fileList

    private val _isLoading =  MutableStateFlow<Boolean>(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    init {
        viewModelScope.launch {
            loadList(currentUri.value)
        }
    }

    /**
     * On select folder
     */
    fun onSelectFolder(file: RemoteFile) {
        if (isLoading.value) return
        viewModelScope.launch {
            loadList(file.uri)
        }
    }

    /**
     * on up folder
     * @return true if not root
     */
    fun onUpFolder(): Boolean {
        val uri = currentUri.value.parentUri ?: return false
        viewModelScope.launch {
            loadList(uri)
        }
        return true
    }

    /**
     * Move to the home directory. Move to the root if it is not available.
     */
    fun onClickHome() {
        if (isLoading.value) return
        viewModelScope.launch {
            _isLoading.emit(true)
            val uri = homeUri ?: runCatching {
                editRepository.getHomeConnection(rootConnection)?.uri
            }.onFailure {
                logW(it)
            }.getOrNull()?.also {
                homeUri = it
            }
            loadList(uri ?: rootConnection.uri)
        }
    }

    /**
     * Reload current folder
     */
    fun onClickReload() {
        viewModelScope.launch {
            loadList(currentUri.value)
        }
    }

    /**
     * Load list
     */
    private suspend fun loadList(uri: StorageUri) {
        _isLoading.emit(true)
        runCatching {
            editRepository.getFileChildren(rootConnection, uri)
        }.onSuccess { list ->
            _fileList.emit(list.filter { it.isDirectory }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }))
        }.onFailure {
            _fileList.emit(emptyList())
            appRepository.sendMessage(AppMessage.Error(it))
        }.also {
            _currentUri.emit(uri)
            _isLoading.emit(false)
        }
    }

    override fun onCleared() {
        runBlocking {
            _isLoading.emit(false)
        }
    }

}
