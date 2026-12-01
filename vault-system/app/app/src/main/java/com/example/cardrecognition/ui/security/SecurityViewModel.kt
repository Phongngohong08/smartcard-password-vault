package com.example.cardrecognition.ui.security

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.cardrecognition.card.BackupRecord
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

data class SecurityUiState(
    val oldPin: String = "",
    val newPin: String = "",
    val confirmPin: String = "",
    val backupPassphrase: String = "",
    val restorePassphrase: String = "",
    val backups: List<BackupRecord> = emptyList(),
    val selectedBackup: BackupRecord? = null,
    val isBusy: Boolean = false,
    val isLoadingBackups: Boolean = false,
    val message: String? = null,
    val error: String? = null
)

sealed interface SecurityNavEvent {
    data object LoggedOut : SecurityNavEvent
    data object PinBlocked : SecurityNavEvent
}

@HiltViewModel
class SecurityViewModel @Inject constructor(
    private val repository: VaultRepository
) : ViewModel() {

    val session: StateFlow<CardSessionState> = repository.session

    private val _uiState = MutableStateFlow(SecurityUiState())
    val uiState: StateFlow<SecurityUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<SecurityNavEvent>()
    val events: SharedFlow<SecurityNavEvent> = _events.asSharedFlow()

    init {
        loadBackups()
    }

    fun updateField(transform: (SecurityUiState) -> SecurityUiState) {
        _uiState.value = transform(_uiState.value).copy(error = null, message = null)
    }

    fun loadBackups() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoadingBackups = true)
            runCatching { repository.listBackups() }
                .onSuccess { list ->
                    _uiState.value = _uiState.value.copy(backups = list, isLoadingBackups = false)
                }
                .onFailure {
                    _uiState.value = _uiState.value.copy(isLoadingBackups = false)
                }
        }
    }

    fun changePin() {
        val s = _uiState.value
        if (s.oldPin.length !in 6..12 || s.newPin.length !in 6..12) {
            _uiState.value = s.copy(error = "PIN phải dài 6–12 ký tự")
            return
        }
        if (s.newPin != s.confirmPin) {
            _uiState.value = s.copy(error = "Xác nhận PIN mới không khớp")
            return
        }
        viewModelScope.launch {
            _uiState.value = s.copy(isBusy = true, error = null, message = null)
            runCatching { repository.changePin(s.oldPin, s.newPin) }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        oldPin = "",
                        newPin = "",
                        confirmPin = "",
                        isBusy = false,
                        message = "Đã đổi mã PIN (dữ liệu két giữ nguyên)"
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isBusy = false,
                        error = e.message ?: "Đổi PIN thất bại"
                    )
                    if (e is VaultCardException && e.isBlocked) {
                        _events.emit(SecurityNavEvent.PinBlocked)
                    }
                }
        }
    }

    fun createBackup() {
        val pass = _uiState.value.backupPassphrase
        if (pass.toByteArray().size !in 8..64) {
            _uiState.value = _uiState.value.copy(error = "Passphrase sao lưu phải dài 8–64 ký tự")
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true, error = null, message = null)
            runCatching { repository.createBackup(pass) }
                .onSuccess { bid ->
                    _uiState.value = _uiState.value.copy(
                        backupPassphrase = "",
                        isBusy = false,
                        message = "Đã tạo bản sao lưu #$bid (VBK1 mã hoá) lên server"
                    )
                    loadBackups()
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isBusy = false,
                        error = e.message ?: "Sao lưu thất bại"
                    )
                }
        }
    }

    fun selectBackupForRestore(record: BackupRecord?) {
        _uiState.value = _uiState.value.copy(selectedBackup = record, restorePassphrase = "", error = null)
    }

    fun restoreSelectedBackup() {
        val record = _uiState.value.selectedBackup ?: return
        val pass = _uiState.value.restorePassphrase
        if (pass.toByteArray().size !in 8..64) {
            _uiState.value = _uiState.value.copy(error = "Passphrase phải dài 8–64 ký tự")
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true, error = null, message = null)
            runCatching { repository.restoreBackup(record.id, pass) }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        selectedBackup = null,
                        restorePassphrase = "",
                        isBusy = false,
                        message = "Đã khôi phục ${record.entries} bản ghi từ sao lưu #${record.id}!"
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isBusy = false,
                        error = e.message ?: "Khôi phục thất bại"
                    )
                }
        }
    }

    fun logout() {
        viewModelScope.launch {
            repository.logoutAndDisconnect()
            _events.emit(SecurityNavEvent.LoggedOut)
        }
    }
}
