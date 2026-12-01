package com.example.cardrecognition.ui.connect

import android.nfc.Tag
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.cardrecognition.card.ConnectionMode
import com.example.cardrecognition.data.repository.ConnectResult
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

data class ConnectUiState(
    val mode: ConnectionMode = ConnectionMode.SIMULATOR,
    val serverUrl: String = "http://127.0.0.1:8080",
    val agentUrl: String = "http://127.0.0.1:8765",
    val showSettings: Boolean = false,
    val isConnecting: Boolean = false,
    val errorTitle: String? = null,
    val errorMessage: String? = null
)

sealed interface ConnectNavEvent {
    data object GoToPin : ConnectNavEvent
    data object GoToPuk : ConnectNavEvent
}

@HiltViewModel
class ConnectViewModel @Inject constructor(
    private val repository: VaultRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ConnectUiState())
    val uiState: StateFlow<ConnectUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<ConnectNavEvent>()
    val events: SharedFlow<ConnectNavEvent> = _events.asSharedFlow()

    init {
        val s = repository.session.value
        _uiState.value = _uiState.value.copy(
            mode = s.mode,
            serverUrl = s.serverUrl,
            agentUrl = s.agentUrl
        )
    }

    fun selectMode(mode: ConnectionMode) {
        _uiState.value = _uiState.value.copy(mode = mode, errorTitle = null, errorMessage = null)
        repository.updateSettings(mode, _uiState.value.serverUrl, _uiState.value.agentUrl)
    }

    fun toggleSettings() {
        _uiState.value = _uiState.value.copy(showSettings = !_uiState.value.showSettings)
    }

    fun updateUrls(serverUrl: String, agentUrl: String) {
        _uiState.value = _uiState.value.copy(serverUrl = serverUrl, agentUrl = agentUrl)
        repository.updateSettings(_uiState.value.mode, serverUrl, agentUrl)
    }

    fun connect() {
        if (_uiState.value.isConnecting) return
        val s = _uiState.value
        repository.updateSettings(s.mode, s.serverUrl, s.agentUrl)
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isConnecting = true, errorTitle = null, errorMessage = null)
            runCatching { repository.connectAndVerify(s.mode) }
                .onSuccess { result ->
                    _uiState.value = _uiState.value.copy(isConnecting = false)
                    when (result) {
                        ConnectResult.ReadyForPin -> _events.emit(ConnectNavEvent.GoToPin)
                        ConnectResult.NeedPukUnblock -> _events.emit(ConnectNavEvent.GoToPuk)
                        is ConnectResult.Blocked -> {
                            _uiState.value = _uiState.value.copy(
                                errorTitle = result.title,
                                errorMessage = result.detail
                            )
                        }
                    }
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isConnecting = false,
                        errorTitle = "Không kết nối được",
                        errorMessage = e.message ?: "Lỗi không xác định"
                    )
                }
        }
    }

    fun onNfcTagDetected(tag: Tag) {
        if (_uiState.value.mode != ConnectionMode.NFC) return
        repository.attachNfcTag(tag)
        connect()
    }
}
