package com.example.cardrecognition.ui.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun SecurityScreen(
    viewModel: SecurityViewModel,
    onLoggedOut: () -> Unit,
    onPinBlocked: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.events.collect { ev ->
            when (ev) {
                SecurityNavEvent.LoggedOut -> onLoggedOut()
                SecurityNavEvent.PinBlocked -> onPinBlocked()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Bảo mật & Sao lưu", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

        if (state.error != null) {
            Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
        }
        if (state.message != null) {
            Text(state.message.orEmpty(), color = MaterialTheme.colorScheme.primary)
        }

        // Đổi PIN
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Đổi mã PIN", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = state.oldPin,
                    onValueChange = { v -> viewModel.updateField { it.copy(oldPin = v) } },
                    label = { Text("PIN hiện tại") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = state.newPin,
                    onValueChange = { v -> viewModel.updateField { it.copy(newPin = v) } },
                    label = { Text("PIN mới (6–12 ký tự)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = state.confirmPin,
                    onValueChange = { v -> viewModel.updateField { it.copy(confirmPin = v) } },
                    label = { Text("Nhập lại PIN mới") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = viewModel::changePin,
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Cập nhật PIN")
                }
            }
        }

        // Sao lưu VBK1
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sao lưu két lên Server (VBK1)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Thẻ tự mã hoá toàn bộ két bằng passphrase trước khi gửi lên server. Server không đọc được nội dung.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = state.backupPassphrase,
                    onValueChange = { v -> viewModel.updateField { it.copy(backupPassphrase = v) } },
                    label = { Text("Passphrase sao lưu (8–64 ký tự)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = viewModel::createBackup,
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("Tạo bản sao lưu")
                }
            }
        }

        // Khôi phục từ Server
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Khôi phục từ Server", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    IconButton(onClick = viewModel::loadBackups, enabled = !state.isLoadingBackups) {
                        Icon(Icons.Default.Refresh, contentDescription = "Tải lại")
                    }
                }
                if (state.backups.isEmpty()) {
                    Text("Chưa có bản sao lưu nào trên server.", style = MaterialTheme.typography.bodySmall)
                } else {
                    state.backups.forEachIndexed { idx, b ->
                        if (idx > 0) HorizontalDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Bản #${b.id} (${b.cardId})", fontWeight = FontWeight.Medium)
                                Text(
                                    "${b.entries} bản ghi • ${b.size} byte • ${b.createdAt}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(onClick = { viewModel.selectBackupForRestore(b) }) {
                                Icon(Icons.Default.CloudDownload, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Khôi phục")
                            }
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = viewModel::logout,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Icon(Icons.AutoMirrored.Filled.Logout, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Đăng xuất & Ngắt kết nối thẻ")
        }
    }

    val restoreTarget = state.selectedBackup
    if (restoreTarget != null) {
        AlertDialog(
            onDismissRequest = { viewModel.selectBackupForRestore(null) },
            title = { Text("Khôi phục bản #${restoreTarget.id}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Nhập đúng passphrase đã dùng khi tạo bản sao lưu (${restoreTarget.entries} bản ghi).")
                    OutlinedTextField(
                        value = state.restorePassphrase,
                        onValueChange = { v -> viewModel.updateField { it.copy(restorePassphrase = v) } },
                        label = { Text("Passphrase") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = viewModel::restoreSelectedBackup, enabled = !state.isBusy) {
                    Text(if (state.isBusy) "Đang nạp..." else "Khôi phục")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.selectBackupForRestore(null) }) { Text("Huỷ") }
            }
        )
    }
}
