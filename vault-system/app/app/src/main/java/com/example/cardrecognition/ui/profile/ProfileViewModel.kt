package com.example.cardrecognition.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.cardrecognition.card.CardProfile
import com.example.cardrecognition.data.repository.CardSessionState
import com.example.cardrecognition.data.repository.VaultRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ProfileUiState(
    val profile: CardProfile = CardProfile(),
    val avatarBytes: ByteArray = ByteArray(0),
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val isEditing: Boolean = false,
    val message: String? = null,
    val error: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProfileUiState) return false
        return profile == other.profile &&
            avatarBytes.contentEquals(other.avatarBytes) &&
            isLoading == other.isLoading &&
            isSaving == other.isSaving &&
            isEditing == other.isEditing &&
            message == other.message &&
            error == other.error
    }

    override fun hashCode(): Int {
        var r = profile.hashCode()
        r = 31 * r + avatarBytes.contentHashCode()
        r = 31 * r + isLoading.hashCode()
        r = 31 * r + isSaving.hashCode()
        r = 31 * r + isEditing.hashCode()
        r = 31 * r + (message?.hashCode() ?: 0)
        r = 31 * r + (error?.hashCode() ?: 0)
        return r
    }
}

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val repository: VaultRepository
) : ViewModel() {

    val session: StateFlow<CardSessionState> = repository.session

    private val _uiState = MutableStateFlow(ProfileUiState())
    val uiState: StateFlow<ProfileUiState> = _uiState.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            runCatching { repository.loadProfileAndAvatar() }
                .onSuccess { (profile, avatar) ->
                    _uiState.value = _uiState.value.copy(
                        profile = profile,
                        avatarBytes = avatar,
                        isLoading = false
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        error = e.message ?: "Không đọc được hồ sơ trên thẻ"
                    )
                }
        }
    }

    fun setEditing(editing: Boolean) {
        _uiState.value = _uiState.value.copy(isEditing = editing, error = null, message = null)
    }

    fun updateProfileField(transform: (CardProfile) -> CardProfile) {
        _uiState.value = _uiState.value.copy(profile = transform(_uiState.value.profile), error = null)
    }

    fun saveProfile() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSaving = true, error = null, message = null)
            runCatching { repository.saveProfile(_uiState.value.profile) }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        isSaving = false,
                        isEditing = false,
                        message = "Đã lưu hồ sơ (mã hoá AES trên thẻ)"
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isSaving = false,
                        error = e.message ?: "Lưu hồ sơ thất bại"
                    )
                }
        }
    }

    fun uploadAvatar(rawBytes: ByteArray) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSaving = true, error = null, message = null)
            runCatching { repository.saveAvatarFromImageBytes(rawBytes) }
                .onSuccess { compressed ->
                    _uiState.value = _uiState.value.copy(
                        avatarBytes = compressed,
                        isSaving = false,
                        message = "Đã lưu ảnh đại diện (${compressed.size} byte)"
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isSaving = false,
                        error = e.message ?: "Ghi ảnh lên thẻ thất bại"
                    )
                }
        }
    }
}
