package com.example.cardrecognition.ui.vault

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.cardrecognition.card.EntryGroup
import com.example.cardrecognition.card.VaultCardClient
import com.example.cardrecognition.card.VaultEntryMeta
import com.example.cardrecognition.data.repository.VaultRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class EntryEditorState(
    val editingSlot: Int? = null,
    val service: String = "",
    val url: String = "",
    val username: String = "",
    val note: String = "",
    val group: EntryGroup = EntryGroup.OTHER,
    val password: String = "",
    val genLength: Int = 16,
    val genLower: Boolean = true,
    val genUpper: Boolean = true,
    val genDigit: Boolean = true,
    val genSymbol: Boolean = true,
    val isSaving: Boolean = false,
    val isGenerating: Boolean = false,
    val error: String? = null
)

data class VaultUiState(
    val entries: List<VaultEntryMeta> = emptyList(),
    val totalUsedSlots: Int = 0,
    val selectedGroup: EntryGroup? = null,
    val searchQuery: String = "",
    val isLoading: Boolean = false,
    val error: String? = null,
    val selectedEntry: VaultEntryMeta? = null,
    val revealedPassword: String? = null,
    val isPasswordLoading: Boolean = false,
    val editor: EntryEditorState? = null,
    val snackMessage: String? = null
)

@HiltViewModel
class VaultViewModel @Inject constructor(
    private val repository: VaultRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(VaultUiState())
    val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        val group = _uiState.value.selectedGroup
        val query = _uiState.value.searchQuery
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            runCatching {
                val list = repository.loadEntries(group, query)
                val total = if (group == null && query.isBlank()) list.size else repository.loadEntries().size
                list to total
            }.onSuccess { (list, total) ->
                _uiState.value = _uiState.value.copy(
                    entries = list,
                    totalUsedSlots = total,
                    isLoading = false
                )
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = e.message ?: "Không tải được két mật khẩu"
                )
            }
        }
    }

    fun onQueryChange(q: String) {
        _uiState.value = _uiState.value.copy(searchQuery = q)
    }

    fun selectGroup(group: EntryGroup?) {
        _uiState.value = _uiState.value.copy(selectedGroup = group)
        refresh()
    }

    fun openDetail(entry: VaultEntryMeta) {
        _uiState.value = _uiState.value.copy(
            selectedEntry = entry,
            revealedPassword = null,
            isPasswordLoading = false
        )
    }

    fun closeDetail() {
        _uiState.value = _uiState.value.copy(
            selectedEntry = null,
            revealedPassword = null,
            isPasswordLoading = false
        )
    }

    fun revealPassword() {
        val entry = _uiState.value.selectedEntry ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isPasswordLoading = true)
            runCatching { repository.readPassword(entry) }
                .onSuccess { pw ->
                    _uiState.value = _uiState.value.copy(
                        isPasswordLoading = false,
                        revealedPassword = pw ?: "(Chưa đặt mật khẩu)"
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isPasswordLoading = false,
                        snackMessage = e.message ?: "Không đọc được mật khẩu"
                    )
                }
        }
    }

    fun copyPassword(onCopyText: (String) -> Unit) {
        val entry = _uiState.value.selectedEntry ?: return
        val cached = _uiState.value.revealedPassword
        if (cached != null && cached != "(Chưa đặt mật khẩu)") {
            onCopyText(cached)
            viewModelScope.launch { repository.logCopyPassword(entry.service) }
            _uiState.value = _uiState.value.copy(snackMessage = "Đã sao chép mật khẩu (tự xoá sau 30 giây)")
            return
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isPasswordLoading = true)
            runCatching { repository.readPassword(entry) }
                .onSuccess { pw ->
                    _uiState.value = _uiState.value.copy(isPasswordLoading = false)
                    if (pw.isNullOrEmpty()) {
                        _uiState.value = _uiState.value.copy(snackMessage = "Ô này chưa có mật khẩu")
                    } else {
                        onCopyText(pw)
                        repository.logCopyPassword(entry.service)
                        _uiState.value = _uiState.value.copy(
                            revealedPassword = pw,
                            snackMessage = "Đã sao chép mật khẩu (tự xoá sau 30 giây)"
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isPasswordLoading = false,
                        snackMessage = e.message ?: "Không đọc được mật khẩu"
                    )
                }
        }
    }

    fun openAddEditor() {
        _uiState.value = _uiState.value.copy(editor = EntryEditorState())
    }

    fun openEditEditor(entry: VaultEntryMeta) {
        _uiState.value = _uiState.value.copy(
            selectedEntry = null,
            revealedPassword = null,
            editor = EntryEditorState(
                editingSlot = entry.slot,
                service = entry.service,
                url = entry.url,
                username = entry.username,
                note = entry.note,
                group = entry.group
            )
        )
    }

    fun updateEditor(transform: (EntryEditorState) -> EntryEditorState) {
        val current = _uiState.value.editor ?: return
        _uiState.value = _uiState.value.copy(editor = transform(current).copy(error = null))
    }

    fun closeEditor() {
        _uiState.value = _uiState.value.copy(editor = null)
    }

    fun generatePasswordInEditor() {
        val ed = _uiState.value.editor ?: return
        var flags = 0
        if (ed.genLower) flags = flags or VaultCardClient.GEN_LOWER
        if (ed.genUpper) flags = flags or VaultCardClient.GEN_UPPER
        if (ed.genDigit) flags = flags or VaultCardClient.GEN_DIGIT
        if (ed.genSymbol) flags = flags or VaultCardClient.GEN_SYMBOL
        if (flags == 0) {
            updateEditor { it.copy(error = "Chọn ít nhất 1 loại ký tự để sinh mật khẩu") }
            return
        }
        viewModelScope.launch {
            updateEditor { it.copy(isGenerating = true, error = null) }
            runCatching { repository.generatePassword(ed.genLength.coerceIn(8, 64), flags) }
                .onSuccess { pw ->
                    updateEditor { it.copy(password = pw, isGenerating = false) }
                }
                .onFailure { e ->
                    updateEditor { it.copy(isGenerating = false, error = e.message ?: "Sinh mật khẩu lỗi") }
                }
        }
    }

    fun saveEditor() {
        val ed = _uiState.value.editor ?: return
        if (ed.service.isBlank()) {
            updateEditor { it.copy(error = "Tên dịch vụ không được để trống") }
            return
        }
        if (ed.editingSlot == null && ed.password.isEmpty()) {
            updateEditor { it.copy(error = "Nhập hoặc sinh mật khẩu cho tài khoản mới") }
            return
        }
        viewModelScope.launch {
            updateEditor { it.copy(isSaving = true, error = null) }
            val meta = VaultEntryMeta(
                slot = ed.editingSlot ?: 0,
                service = ed.service.trim(),
                url = ed.url.trim(),
                username = ed.username.trim(),
                note = ed.note.trim(),
                group = ed.group
            )
            runCatching { repository.saveEntry(ed.editingSlot, meta, ed.password) }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        editor = null,
                        snackMessage = if (ed.editingSlot == null) "Đã thêm vào két" else "Đã cập nhật"
                    )
                    refresh()
                }
                .onFailure { e ->
                    updateEditor { it.copy(isSaving = false, error = e.message ?: "Lưu thất bại") }
                }
        }
    }

    fun deleteEntry(entry: VaultEntryMeta) {
        viewModelScope.launch {
            runCatching { repository.deleteEntry(entry) }
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        selectedEntry = null,
                        revealedPassword = null,
                        snackMessage = "Đã xoá ${entry.service}"
                    )
                    refresh()
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(snackMessage = e.message ?: "Xoá thất bại")
                }
        }
    }

    fun consumeSnack() {
        _uiState.value = _uiState.value.copy(snackMessage = null)
    }
}
