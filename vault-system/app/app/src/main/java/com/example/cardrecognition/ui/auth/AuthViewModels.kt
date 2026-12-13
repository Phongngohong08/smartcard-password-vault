package com.example.cardrecognition.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.cardrecognition.card.CardState
import com.example.cardrecognition.card.VaultCardException
import com.example.cardrecognition.data.repository.CardSessionState
import com.example.cardrecognition.data.repository.VaultRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PinUiState(
    val pin: String = "",
    val isLoading: Boolean = false,
    val error: String? = null
)

sealed interface PinNavEvent {
    data object Unlocked : PinNavEvent
    data object PinBlocked : PinNavEvent
    data object Disconnected : PinNavEvent
}

@HiltViewModel
class PinViewModel @Inject constructor(
    private val repository: VaultRepository
) : ViewModel() {

    val session: StateFlow<CardSessionState> = repository.session

    private val _uiState = MutableStateFlow(PinUiState())
    val uiState: StateFlow<PinUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<PinNavEvent>()
    val events: SharedFlow<PinNavEvent> = _events.asSharedFlow()

    fun onPinChange(value: String) {
        if (value.length <= 12) {
            _uiState.value = _uiState.value.copy(pin = value, error = null)
        }
    }

    fun submitPin() {
        val pin = _uiState.value.pin
        if (pin.length !in 6..12) {
            _uiState.value = _uiState.value.copy(error = "PIN phải từ 6 đến 12 ký tự")
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            runCatching { repository.verifyPin(pin) }
                .onSuccess {
                    _uiState.value = PinUiState()
                    _events.emit(PinNavEvent.Unlocked)
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        pin = "",
                        isLoading = false,
                        error = e.message ?: "Xác thực PIN thất bại"
                    )
                    if (e is VaultCardException && e.isBlocked) {
                        _events.emit(PinNavEvent.PinBlocked)
                    }
                }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            repository.logoutAndDisconnect()
            _events.emit(PinNavEvent.Disconnected)
        }
    }
}

data class PukUiState(
    val puk: String = "",
    val newPin: String = "",
    val confirmPin: String = "",
    val isLoading: Boolean = false,
    val error: String? = null,
    val pukExhausted: Boolean = false,
    val successMessage: String? = null
)

sealed interface PukNavEvent {
    data object Unblocked : PukNavEvent
    data object Disconnected : PukNavEvent
}

@HiltViewModel
class PukViewModel @Inject constructor(
    private val repository: VaultRepository
) : ViewModel() {

    val session: StateFlow<CardSessionState> = repository.session

    private val _uiState = MutableStateFlow(PukUiState())
    val uiState: StateFlow<PukUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<PukNavEvent>()
    val events: SharedFlow<PukNavEvent> = _events.asSharedFlow()

    fun updatePuk(v: String) {
        if (v.length <= 8 && v.all { it.isDigit() }) {
            _uiState.value = _uiState.value.copy(puk = v, error = null)
        }
    }

    fun updateNewPin(v: String) {
        if (v.length <= 12) {
            _uiState.value = _uiState.value.copy(newPin = v, error = null)
        }
    }

    fun updateConfirmPin(v: String) {
        if (v.length <= 12) {
            _uiState.value = _uiState.value.copy(confirmPin = v, error = null)
        }
    }

    fun submitUnblock() {
        val s = _uiState.value
        if (s.puk.length != 8) {
            _uiState.value = s.copy(error = "PUK phải gồm đúng 8 chữ số")
            return
        }
        if (s.newPin.length !in 6..12) {
            _uiState.value = s.copy(error = "PIN mới phải từ 6 đến 12 ký tự")
            return
        }
        if (s.newPin != s.confirmPin) {
            _uiState.value = s.copy(error = "Xác nhận PIN mới không khớp")
            return
        }
        viewModelScope.launch {
            _uiState.value = s.copy(isLoading = true, error = null)
            runCatching { repository.unblockPuk(s.puk, s.newPin) }
                .onSuccess {
                    _uiState.value = PukUiState(successMessage = "Đã đặt lại PIN thành công! Hãy đăng nhập bằng PIN mới.")
                    _events.emit(PukNavEvent.Unblocked)
                }
                .onFailure { e ->
                    val state = repository.session.value.status?.state
                    val exhausted = state == CardState.DISABLED || state == CardState.PUK_BLOCKED ||
                        (e is VaultCardException && e.isBlocked)
                    _uiState.value = _uiState.value.copy(
                        puk = "",
                        isLoading = false,
                        pukExhausted = exhausted,
                        error = when {
                            state == CardState.DISABLED -> "Sai PUK 5 lần: thẻ đã bị vô hiệu vĩnh viễn."
                            exhausted -> "Sai PUK 5 lần: thẻ đã khoá PUK. Hãy mang thẻ và giấy tờ tuỳ thân tới quầy " +
                                "để quản trị viên đặt lại PIN và PUK. Dữ liệu trên thẻ vẫn còn nguyên."
                            else -> e.message ?: "Mở khoá PUK thất bại"
                        }
                    )
                }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            repository.logoutAndDisconnect()
            _events.emit(PukNavEvent.Disconnected)
        }
    }
}
