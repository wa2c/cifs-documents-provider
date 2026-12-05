package com.wa2c.android.cifsdocumentsprovider.presentation.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wa2c.android.cifsdocumentsprovider.domain.model.AppMessage
import com.wa2c.android.cifsdocumentsprovider.domain.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/**
 * Home Screen ViewModel
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val appRepository: AppRepository,
): ViewModel() {

    val connectionListFlow = appRepository.connectionListFlow

    /**
     * Move item.
     */
    fun onItemMove(fromPosition: Int, toPosition: Int) {
        runBlocking {
            // run blocking for drag animation
            appRepository.moveConnection(fromPosition, toPosition)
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
