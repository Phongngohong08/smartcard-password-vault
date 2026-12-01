package com.example.cardrecognition.ui.auth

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PinScreen(
    viewModel: PinViewModel,
    onUnlocked: () -> Unit,
    onGoToPuk: () -> Unit,
    onDisconnected: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val session by viewModel.session.collectAsStateWithLifecycle()
    var showPin by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { ev ->
            when (ev) {
                PinNavEvent.Unlocked -> onUnlocked()
                PinNavEvent.PinBlocked -> onGoToPuk()
                PinNavEvent.Disconnected -> onDisconnected()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Mở khoá bằng PIN") },
                navigationIcon = {
                    IconButton(onClick = viewModel::disconnect) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Ngắt kết nối")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                Icons.Default.Lock,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = session.ownerName.ifBlank { "Chủ thẻ" },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = {},
                    label = { Text("Mã thẻ: ${session.status?.cardId ?: "---"}") }
                )
                AssistChip(
                    onClick = {},
                    label = { Text("Còn ${session.status?.pinTriesLeft ?: 0}/3 lượt PIN") }
                )
            }

            if (!session.pendingNotice.isNullOrBlank()) {
                Spacer(Modifier.height(12.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Text(
                        text = session.pendingNotice.orEmpty(),
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            OutlinedTextField(
                value = state.pin,
                onValueChange = viewModel::onPinChange,
                label = { Text("Mã PIN (6–12 ký tự)") },
                singleLine = true,
                visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPin = !showPin }) {
                        Icon(if (showPin) Icons.Default.VisibilityOff else Icons.Default.Visibility, null)
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )

            if (state.error != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = state.error.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Spacer(Modifier.height(20.dp))
            Button(
                onClick = viewModel::submitPin,
                enabled = !state.isLoading,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                if (state.isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Text("Mở khoá két mật khẩu")
                }
            }

            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onGoToPuk) {
                Text("Quên PIN? Mở khoá bằng PUK")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PukScreen(
    viewModel: PukViewModel,
    onUnblocked: () -> Unit,
    onDisconnected: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val session by viewModel.session.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.events.collect { ev ->
            when (ev) {
                PukNavEvent.Unblocked -> onUnblocked()
                PukNavEvent.Disconnected -> onDisconnected()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Mở khoá bằng PUK") },
                navigationIcon = {
                    IconButton(onClick = viewModel::disconnect) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Ngắt kết nối")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                Icons.Default.LockReset,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Khôi phục PIN cho thẻ ${session.status?.cardId ?: "---"}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Còn ${session.status?.pukTriesLeft ?: 0}/5 lượt thử PUK. Nhập sai 5 lần thẻ sẽ bị vô hiệu vĩnh viễn và mất toàn bộ dữ liệu!",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )

            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = state.puk,
                onValueChange = viewModel::updatePuk,
                label = { Text("Mã PUK (8 chữ số)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                visualTransformation = PasswordVisualTransformation(),
                enabled = !state.disabledForever,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = state.newPin,
                onValueChange = viewModel::updateNewPin,
                label = { Text("PIN mới (6–12 ký tự)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                enabled = !state.disabledForever,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = state.confirmPin,
                onValueChange = viewModel::updateConfirmPin,
                label = { Text("Nhập lại PIN mới") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                enabled = !state.disabledForever,
                modifier = Modifier.fillMaxWidth()
            )

            if (state.error != null) {
                Spacer(Modifier.height(10.dp))
                Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
            }

            Spacer(Modifier.height(20.dp))
            if (!state.disabledForever) {
                Button(
                    onClick = viewModel::submitUnblock,
                    enabled = !state.isLoading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    if (state.isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Mở khoá & Đặt PIN mới")
                    }
                }
            } else {
                OutlinedButton(
                    onClick = viewModel::disconnect,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Quay lại màn hình kết nối")
                }
            }
        }
    }
}
