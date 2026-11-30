package com.wa2c.android.cifsdocumentsprovider.presentation.ui.send

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wa2c.android.cifsdocumentsprovider.common.utils.logD
import com.wa2c.android.cifsdocumentsprovider.domain.model.SendData
import com.wa2c.android.cifsdocumentsprovider.domain.repository.SendRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Send Screen ViewModel
 */
@HiltViewModel
class SendViewModel @Inject constructor(
    private val sendRepository: SendRepository,
): ViewModel() {

    val sendDataList = sendRepository.sendDataList

    /**
     * Start send job
     * @param toReadyConfirm confirm
     */
    fun onStartSend(toReadyConfirm: Boolean) {
        logD("updateConfirmation")
        viewModelScope.launch {
            sendRepository.start(toReadyConfirm)
        }
    }

    fun onClickCancel(sendData: SendData) {
        logD("onClickCancel")
        viewModelScope.launch {
            sendRepository.cancel(sendData.id)
        }
    }

    fun onClickRetry(sendData: SendData) {
        logD("onClickRetry")
        viewModelScope.launch {
            sendRepository.retry(sendData.id)
        }
    }

    fun onClickRemove(sendData: SendData) {
        logD("onClickRemove")
        viewModelScope.launch {
            sendRepository.remove(sendData.id)
        }
    }

    /**
     * Cancel all
     */
    fun onClickCancelAll() {
        logD("onClickCancelAll")
        viewModelScope.launch {
            sendRepository.cancelAll()
        }
    }

}
