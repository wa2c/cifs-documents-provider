package com.wa2c.android.cifsdocumentsprovider.presentation.ui.edit

import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wa2c.android.cifsdocumentsprovider.common.exception.EditException
import com.wa2c.android.cifsdocumentsprovider.common.utils.generateUUID
import com.wa2c.android.cifsdocumentsprovider.common.values.StorageIconPreset
import com.wa2c.android.cifsdocumentsprovider.domain.model.AppMessage
import com.wa2c.android.cifsdocumentsprovider.domain.model.ConnectionResult
import com.wa2c.android.cifsdocumentsprovider.domain.model.RemoteConnection
import com.wa2c.android.cifsdocumentsprovider.domain.model.StorageIcon
import com.wa2c.android.cifsdocumentsprovider.domain.repository.AppRepository
import com.wa2c.android.cifsdocumentsprovider.domain.repository.EditRepository
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.EditScreenParamHost
import com.wa2c.android.cifsdocumentsprovider.presentation.ui.EditScreenParamId
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/**
 * Edit Screen ViewModel
 */
@HiltViewModel
class EditViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val editRepository: EditRepository,
    private val appRepository: AppRepository,
) : ViewModel() {

    private val paramId: String? = savedStateHandle[EditScreenParamId]
    private val paramHost: String? = savedStateHandle[EditScreenParamHost]

    /** Current ID */
    private var currentId: String = paramId ?: generateUUID()

    /** Init connection */
    private var initConnection: RemoteConnection = RemoteConnection.INVALID_CONNECTION

    /** Current RemoteConnection */
    val remoteConnection = MutableStateFlow<RemoteConnection>(initConnection)

    /** True if adding new settings */
    val isNew: Boolean
        get() = paramId.isNullOrEmpty()

    /** Init icon */
    private var initIcon: StorageIcon = StorageIcon.Default

    /** Current icon */
    private val _icon = MutableStateFlow<StorageIcon>(StorageIcon.Default)
    val icon = _icon.asStateFlow()

    /** True if data changed */
    val isChanged: Boolean
        get() = isNew || initConnection != remoteConnection.value || initIcon != icon.value

    init {
        viewModelScope.launch {
            val connection = paramId?.let {
                editRepository.getConnection(paramId)?.also { initConnection = it }
            } ?: RemoteConnection(id = currentId, name = paramHost ?: "", host = paramHost ?: "")
            paramId?.let { id ->
                initIcon = editRepository.getIcon(id)
                _icon.emit(initIcon)
            }
            remoteConnection.emit(connection)
        }
    }

    private val _navigateSearchHost = MutableSharedFlow<String>()
    val navigateSearchHost = _navigateSearchHost.asSharedFlow()

    private val _navigateSelectFolder = MutableSharedFlow<RemoteConnection>()
    val navigateSelectFolder = _navigateSelectFolder.asSharedFlow()

    private val _navigateBack = MutableSharedFlow<Unit>()
    val navigateBack = _navigateBack.asSharedFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy = _isBusy.asStateFlow()

    private val _connectionResult = MutableSharedFlow<ConnectionResult?>()
    val connectionResult = channelFlow<ConnectionResult?> {
        launch { _connectionResult.collect { send(it) } }
        launch {
            var prevConnection = initConnection
            remoteConnection.collect {
                if (prevConnection != initConnection && it.isChangedConnection(prevConnection)) {
                    send(null)
                }
                prevConnection = it
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private val _keyChecked = MutableSharedFlow<Unit>()
    val keyChecked = _keyChecked.asSharedFlow()

    // first: grant permission uri / second: revoke permission uri
    private val _updatePermission = MutableSharedFlow<Pair<Uri?, Uri?>>()
    val updatePermission = _updatePermission.asSharedFlow()

    /**
     * Send message
     */
    fun sendMessage(message: AppMessage) {
        viewModelScope.launch {
            appRepository.sendMessage(message)
        }
    }

    /**
     * Set connection result and notify message.
     */
    private suspend fun setConnectionResult(result: ConnectionResult) {
        _connectionResult.emit(result)
        appRepository.sendMessage(AppMessage.ConnectionChecked(result))
    }

    /**
     * Notify key check result.
     */
    private suspend fun notifyKeyCheckResult(result: Result<Unit>) {
        result.fold(
            onSuccess = {
                _keyChecked.emit(Unit)
                appRepository.sendMessage(AppMessage.KeyChecked)
            },
            onFailure = {
                appRepository.sendMessage(AppMessage.Error(it))
            },
        )
    }

    /**
     * Check connection
     */
    fun onClickCheckConnection(addKnownHost: Boolean = false) {
        viewModelScope.launch {
            _isBusy.emit(true)
            runCatching {
                _connectionResult.emit(null)
                if (addKnownHost) {
                    editRepository.addKnownHost(remoteConnection.value)
                }
                editRepository.checkConnection(remoteConnection.value)
            }.fold(
                onSuccess = { setConnectionResult(it) },
                onFailure = { setConnectionResult(ConnectionResult.Failure(it)) }
            ).also {
                _isBusy.emit(false)
            }
        }
    }

    fun onClickSearchHost() {
        viewModelScope.launch {
            _navigateSearchHost.emit(currentId)
        }
    }

    /**
     * Select Folder Click
     */
    fun onClickSelectFolder() {
        viewModelScope.launch {
            _isBusy.emit(true)
            runCatching {
                // Start from the home directory if the folder is not specified
                if (remoteConnection.value.folder.isNullOrEmpty()) {
                    val homeConnection = editRepository.getHomeConnection(remoteConnection.value)
                    if (homeConnection != null && editRepository.checkConnection(homeConnection) is ConnectionResult.Success) {
                        editRepository.saveTemporaryConnection(homeConnection)
                        _navigateSelectFolder.emit(homeConnection)
                        return@runCatching
                    }
                }

                val folderConnection = remoteConnection.value
                val result = editRepository.checkConnection(folderConnection)
                if (result !is ConnectionResult.Failure) {
                    editRepository.saveTemporaryConnection(folderConnection)
                    _navigateSelectFolder.emit(folderConnection)
                } else {
                    setConnectionResult(result)
                }
            }.onFailure {
                setConnectionResult(ConnectionResult.Failure(cause = it))
            }.also {
                _isBusy.emit(false)
            }
        }
    }

    /**
     * Delete Click
     */
    fun onClickDelete() {
        viewModelScope.launch {
            _isBusy.emit(true)
            runCatching {
                editRepository.deleteConnection(currentId)
            }.onSuccess {
                _navigateBack.emit(Unit)
                _isBusy.emit(false)
            }.onFailure {
                appRepository.sendMessage(AppMessage.Error(it))
                _isBusy.emit(false)
            }
        }
    }

    /**
     * Save Click
     */
    fun onClickSave() {
        viewModelScope.launch {
            _isBusy.emit(true)
            runCatching {
                remoteConnection.value.let { con ->
                    if (RemoteConnection.isInvalidConnectionId(con.id)) {
                        throw EditException.SaveCheck.InvalidIdException()
                    }
                    if (con.name.isEmpty() || con.host.isEmpty()) {
                        throw EditException.SaveCheck.InputRequiredException()
                    }
                    if (isNew && editRepository.getConnection(con.id) != null) {
                        throw EditException.SaveCheck.DuplicatedIdException()
                    }
                    val currentIcon = icon.value
                    editRepository.saveConnection(con, currentIcon)

                    // update permission
                    val grantPermissionUri = con.keyFileUri?.toUri()
                    _updatePermission.emit(grantPermissionUri to null) // not revoke permission

                    currentId = con.id
                    initConnection = con
                    initIcon = currentIcon
                }
            }.onSuccess {
                _navigateBack.emit(Unit)
            }.onFailure {
                appRepository.sendMessage(AppMessage.Error(it))
            }.also {
                _isBusy.emit(false)
            }
        }
    }

    /**
     * Select icon image. The icon is saved when the connection is saved.
     * @param uri Content URI of the image (Photo Picker or SAF).
     */
    fun selectIcon(uri: Uri) {
        viewModelScope.launch {
            _isBusy.emit(true)
            runCatching {
                editRepository.createIconData(uri.toString())
            }.onSuccess {
                _icon.emit(StorageIcon.Image(it))
            }.onFailure {
                appRepository.sendMessage(AppMessage.Error(it))
            }.also {
                _isBusy.emit(false)
            }
        }
    }

    /**
     * Select preset icon. The icon is saved when the connection is saved.
     */
    fun selectPresetIcon(preset: StorageIconPreset) {
        viewModelScope.launch {
            _icon.emit(StorageIcon.Preset(preset))
        }
    }

    /**
     * Use the default icon of the storage type.
     */
    fun resetIcon() {
        viewModelScope.launch {
            _icon.emit(StorageIcon.Default)
        }
    }

    /**
     * Select external key
     */
    fun selectKey(uri: Uri) {
        viewModelScope.launch {
            _isBusy.emit(true)
            runCatching {
                editRepository.loadKeyFile(uri.toString()) // check key
            }.onSuccess {
                remoteConnection.emit(remoteConnection.value.copy(keyFileUri = uri.toString(), keyData = null))
                notifyKeyCheckResult(Result.success(Unit))
            }.onFailure {
                notifyKeyCheckResult(Result.failure(it))
            }.also {
                _isBusy.emit(false)
            }
        }
    }

    /**
     * Import external key
     */
    fun importKey(uri: Uri) {
        viewModelScope.launch {
            _isBusy.emit(true)
            runCatching {
                editRepository.loadKeyFile(uri.toString())
            }.onSuccess {
                remoteConnection.emit(remoteConnection.value.copy(keyFileUri = null, keyData = it))
                notifyKeyCheckResult(Result.success(Unit))
            }.onFailure {
                notifyKeyCheckResult(Result.failure(it))
            }.also {
                _isBusy.emit(false)
            }
        }
    }

    /**
     * Input key
     */
    fun inputKey(key: String) {
        viewModelScope.launch {
            _isBusy.emit(true)
            runCatching {
                editRepository.checkKey(key)
            }.onSuccess {
                remoteConnection.emit(remoteConnection.value.copy(keyFileUri = null, keyData = key))
                notifyKeyCheckResult(Result.success(Unit))
            }.onFailure {
                notifyKeyCheckResult(Result.failure(it))
            }.also {
                _isBusy.emit(false)
            }
        }
    }

    fun clearKey() {
        viewModelScope.launch {
            remoteConnection.emit(remoteConnection.value.copy(keyFileUri = null, keyData = null))
        }
    }

    override fun onCleared() {
        runBlocking {
            editRepository.saveTemporaryConnection(null)
        }
    }
}
