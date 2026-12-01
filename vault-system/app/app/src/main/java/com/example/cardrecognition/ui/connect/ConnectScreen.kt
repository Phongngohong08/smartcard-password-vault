package com.example.cardrecognition.ui.connect

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.filled.Contactless
import androidx.compose.material.icons.filled.DeveloperBoard
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cardrecognition.card.ConnectionMode

@Composable
fun ConnectScreen(
    viewModel: ConnectViewModel,
    onGoToPin: () -> Unit,
    onGoToPuk: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                ConnectNavEvent.GoToPin -> onGoToPin()
                ConnectNavEvent.GoToPuk -> onGoToPuk()
            }
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                IconButton(onClick = viewModel::toggleSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "Cấu hình kết nối")
                }
            }

            Icon(
                imageVector = if (state.mode == ConnectionMode.NFC) Icons.Default.Contactless else Icons.Default.Shield,
                contentDescription = null,
                modifier = Modifier.size(72.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "SmartCard Password Vault",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Két mật khẩu phần cứng bảo vệ bằng AES-128 & RSA-2048",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(20.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(
                    selected = state.mode == ConnectionMode.SIMULATOR,
                    onClick = { viewModel.selectMode(ConnectionMode.SIMULATOR) },
                    label = { Text("Simulator (PC)") },
                    leadingIcon = { Icon(Icons.Default.DeveloperBoard, null, modifier = Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = state.mode == ConnectionMode.NFC,
                    onClick = { viewModel.selectMode(ConnectionMode.NFC) },
                    label = { Text("Thẻ NFC thật") },
                    leadingIcon = { Icon(Icons.Default.Contactless, null, modifier = Modifier.size(18.dp)) }
                )
            }

            AnimatedVisibility(visible = state.showSettings) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Cấu hình địa chỉ máy chủ", style = MaterialTheme.typography.titleSmall)
                        OutlinedTextField(
                            value = state.serverUrl,
                            onValueChange = { viewModel.updateUrls(it, state.agentUrl) },
                            label = { Text("Vault Server URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (state.mode == ConnectionMode.SIMULATOR) {
                            OutlinedTextField(
                                value = state.agentUrl,
                                onValueChange = { viewModel.updateUrls(state.serverUrl, it) },
                                label = { Text("Card Agent Bridge URL (--dev)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))

            if (state.mode == ConnectionMode.SIMULATOR) {
                Button(
                    onClick = viewModel::connect,
                    enabled = !state.isConnecting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                ) {
                    if (state.isConnecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.size(10.dp))
                        Text("Đang xác thực RSA với thẻ...")
                    } else {
                        Text("Kết nối thẻ & Xác thực RSA")
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Yêu cầu: start-dev.ps1 -Dev đang chạy trên PC và APDU Console Eclipse đã Disconnect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            } else {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (state.isConnecting) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            Spacer(Modifier.height(8.dp))
                            Text("Đang đọc thẻ và xác thực RSA...")
                        } else {
                            Text(
                                "Chạm thẻ Java Card vào mặt sau điện thoại để kết nối",
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            if (state.errorTitle != null) {
                Spacer(Modifier.height(20.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Column {
                            Text(
                                text = state.errorTitle.orEmpty(),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            if (!state.errorMessage.isNullOrBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = state.errorMessage.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
