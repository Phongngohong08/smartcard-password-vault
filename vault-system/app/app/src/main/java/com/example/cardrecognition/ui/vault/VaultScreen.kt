package com.example.cardrecognition.ui.vault

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableChipColors
import com.example.cardrecognition.ui.components.AppOutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cardrecognition.R
import com.example.cardrecognition.card.EntryGroup
import com.example.cardrecognition.card.VaultEntryMeta
import com.example.cardrecognition.ui.theme.BrandGray
import com.example.cardrecognition.ui.theme.LightOnSurfaceVariant
import com.example.cardrecognition.ui.theme.LightSurfaceVariant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultScreen(viewModel: VaultViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackHost = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(state.snackMessage) {
        val msg = state.snackMessage ?: return@LaunchedEffect
        snackHost.showSnackbar(msg)
        viewModel.consumeSnack()
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 100),
        snackbarHost = { SnackbarHost(snackHost) },
        floatingActionButton = {
            FloatingActionButton(onClick = viewModel::openAddEditor) {
                Icon(Icons.Default.Add, contentDescription = "Thêm mật khẩu")
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    text = "Két mật khẩu (${state.totalUsedSlots}/32 ô)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = BrandGray,
                    fontSize = 22.sp
                )
                IconButton(modifier = Modifier.padding(horizontal = 16.dp),
                    onClick = viewModel::refresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Tải lại")
                }
            }

            AppOutlinedTextField(
                value = state.searchQuery,
                onValueChange = viewModel::onQueryChange,
                placeholder = "Tìm dịch vụ, URL, tên đăng nhập...",
                trailingIcon = {
                    IconButton(onClick = viewModel::refresh) {
                        Icon(Icons.Default.Search, contentDescription = "Tìm trên thẻ")
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            )

            Spacer(Modifier.height(8.dp))
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    FilterChip(
                        selected = state.selectedGroup == null,
                        onClick = { viewModel.selectGroup(null) },
                        label = { Text("Tất cả") },
                        shape = RoundedCornerShape(12.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            labelColor = LightOnSurfaceVariant,
                            selectedLabelColor = Color.White,
                            selectedContainerColor = LightOnSurfaceVariant,
                        ),
                        elevation = FilterChipDefaults.filterChipElevation(
                            elevation = 5.dp
                        )
                    )
                }
                items(EntryGroup.entries) {
                        grp ->
                    FilterChip(
                        selected = state.selectedGroup == grp,
                        onClick = { viewModel.selectGroup(grp) },
                        label = { Text(grp.label) },
                        shape = RoundedCornerShape(12.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            labelColor = LightOnSurfaceVariant,
                            selectedLabelColor = Color.White,
                            containerColor = MaterialTheme.colorScheme.surface,
                            selectedContainerColor = LightOnSurfaceVariant,
                        ),
                        elevation = FilterChipDefaults.filterChipElevation(
                            elevation = 5.dp
                        )
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            when {
                state.isLoading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                state.error != null -> {
                    Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                }
                state.entries.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(R.drawable.empty),
                            contentDescription = "",
                            modifier = Modifier.size(150.dp).align(Alignment.Center),
                            tint = Color.Unspecified

                        )
                    }
                }
                else -> {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 84.dp)
                    ) {
                        items(state.entries, key = { it.slot }) { item ->
                            EntryRow(item = item, onClick = { viewModel.openDetail(item) })
                        }
                    }
                }
            }
        }
    }

    val selected = state.selectedEntry
    if (selected != null) {
        ModalBottomSheet(onDismissRequest = viewModel::closeDetail) {
            EntryDetailSheet(
                entry = selected,
                revealedPassword = state.revealedPassword,
                isLoadingPassword = state.isPasswordLoading,
                onReveal = viewModel::revealPassword,
                onCopy = {
                    viewModel.copyPassword { pw ->
                        copySensitiveWithAutoClear(context, pw, scope)
                    }
                },
                onEdit = { viewModel.openEditEditor(selected) },
                onDelete = { viewModel.deleteEntry(selected) }
            )
        }
    }

    val editor = state.editor
    if (editor != null) {
        EntryEditorDialog(
            state = editor,
            onChange = viewModel::updateEditor,
            onGenerate = viewModel::generatePasswordInEditor,
            onSave = viewModel::saveEditor,
            onDismiss = viewModel::closeEditor
        )
    }
}

@Composable
private fun EntryRow(item: VaultEntryMeta, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Icons.Default.Key, null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(item.service, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (item.username.isNotBlank()) {
                    Text(item.username, style = MaterialTheme.typography.bodyMedium)
                }
                if (item.url.isNotBlank()) {
                    Text(
                        item.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            AssistChip(onClick = onClick, label = { Text(item.group.label) })
        }
    }
}

@Composable
private fun EntryDetailSheet(
    entry: VaultEntryMeta,
    revealedPassword: String?,
    isLoadingPassword: Boolean,
    onReveal: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(entry.service, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Ô số ${entry.slot} • Nhóm: ${entry.group.label}", style = MaterialTheme.typography.bodySmall)
        if (entry.username.isNotBlank()) Text("Tên đăng nhập: ${entry.username}")
        if (entry.url.isNotBlank()) Text("URL: ${entry.url}")
        if (entry.note.isNotBlank()) Text("Ghi chú: ${entry.note}")

        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Mật khẩu", style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = when {
                            isLoadingPassword -> "Đang giải mã trên thẻ..."
                            revealedPassword != null -> revealedPassword
                            else -> "••••••••••••"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                IconButton(onClick = onReveal, enabled = !isLoadingPassword) {
                    Icon(Icons.Default.Visibility, contentDescription = "Hiện mật khẩu")
                }
                IconButton(onClick = onCopy, enabled = !isLoadingPassword) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Sao chép")
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(onClick = onEdit, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Edit, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("Sửa")
            }
            OutlinedButton(
                onClick = onDelete,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Delete, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("Xoá")
            }
        }
    }
}

@Composable
private fun EntryEditorDialog(
    state: EntryEditorState,
    onChange: ((EntryEditorState) -> EntryEditorState) -> Unit,
    onGenerate: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        containerColor = LightSurfaceVariant,
        onDismissRequest = onDismiss,
        title = { Text(if (state.editingSlot == null) "Thêm tài khoản mới" else "Sửa ô #${state.editingSlot}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppOutlinedTextField(
                    value = state.service,
                    onValueChange = { v -> onChange { it.copy(service = v) } },
                    label = "Dịch vụ",
                    modifier = Modifier.fillMaxWidth()
                )
                AppOutlinedTextField(
                    value = state.username,
                    onValueChange = { v -> onChange { it.copy(username = v) } },
                    label = "Tên đăng nhập",
                    modifier = Modifier.fillMaxWidth()
                )
                AppOutlinedTextField(
                    value = state.url,
                    onValueChange = { v -> onChange { it.copy(url = v) } },
                    label = "URL",
                    modifier = Modifier.fillMaxWidth()
                )
                AppOutlinedTextField(
                    value = state.note,
                    onValueChange = { v -> onChange { it.copy(note = v) } },
                    label = "Ghi chú",
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Nhóm", style = MaterialTheme.typography.labelMedium)
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(EntryGroup.entries) {
                            grp ->
                        FilterChip(
                            selected = state.group == grp,
                            onClick = { onChange { it.copy(group = grp) } },
                            label = { Text(grp.label) },
                            shape = RoundedCornerShape(8.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                selectedContainerColor = LightOnSurfaceVariant,
                                labelColor = LightOnSurfaceVariant,
                                selectedLabelColor = Color.White,
                            ),
                            elevation = FilterChipDefaults.filterChipElevation(
                                elevation = 5.dp
                            )
                        )
                    }
                }
                AppOutlinedTextField(
                    value = state.password,
                    onValueChange = { v -> onChange { it.copy(password = v) } },
                    label = if (state.editingSlot == null) {
                        "Mật khẩu *"
                    } else {
                        "Mật khẩu mới (để trống nếu giữ nguyên)"
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (state.error != null) {
                    Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(onClick = onSave, enabled = !state.isSaving) {
                Text(if (state.isSaving) "Đang ghi..." else "Lưu lên thẻ")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Huỷ") }
        }
    )
}

@Composable
private fun FlagCheck(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

private fun copySensitiveWithAutoClear(
    context: Context,
    secret: String,
    scope: kotlinx.coroutines.CoroutineScope
) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText("VaultPassword", secret).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
    }
    cm.setPrimaryClip(clip)
    scope.launch {
        delay(30_000L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            cm.clearPrimaryClip()
        } else {
            cm.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }
}
