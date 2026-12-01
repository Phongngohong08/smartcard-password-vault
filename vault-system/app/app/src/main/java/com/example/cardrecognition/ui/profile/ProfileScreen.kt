package com.example.cardrecognition.ui.profile

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun ProfileScreen(viewModel: ProfileViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val session by viewModel.session.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes != null) {
                viewModel.uploadAvatar(bytes)
            }
        }
    }

    val avatarBitmap = remember(state.avatarBytes) {
        if (state.avatarBytes.isNotEmpty()) {
            BitmapFactory.decodeByteArray(state.avatarBytes, 0, state.avatarBytes.size)?.asImageBitmap()
        } else {
            null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Hồ sơ trên thẻ", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (!state.isEditing) {
                IconButton(onClick = { viewModel.setEditing(true) }) {
                    Icon(Icons.Default.Edit, contentDescription = "Sửa hồ sơ")
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            if (avatarBitmap != null) {
                Image(
                    bitmap = avatarBitmap,
                    contentDescription = "Ảnh đại diện",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(Icons.Default.Person, null, modifier = Modifier.size(48.dp))
            }
        }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = { imagePicker.launch("image/*") },
            enabled = !state.isSaving
        ) {
            Icon(Icons.Default.PhotoCamera, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text("Đổi ảnh (tự nén ≤ 3 KB)")
        }

        Spacer(Modifier.height(8.dp))
        AssistChip(onClick = {}, label = { Text("Mã thẻ: ${session.status?.cardId ?: "---"}") })

        Spacer(Modifier.height(12.dp))

        if (state.isLoading) {
            CircularProgressIndicator()
        } else {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = state.profile.name,
                        onValueChange = { v -> viewModel.updateProfileField { it.copy(name = v) } },
                        label = { Text("Họ tên") },
                        enabled = state.isEditing,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = state.profile.dob,
                        onValueChange = { v -> viewModel.updateProfileField { it.copy(dob = v) } },
                        label = { Text("Ngày sinh (đúng 10 ký tự, vd 2004-05-17)") },
                        enabled = state.isEditing,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = state.profile.email,
                        onValueChange = { v -> viewModel.updateProfileField { it.copy(email = v) } },
                        label = { Text("Email") },
                        enabled = state.isEditing,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = state.profile.phone,
                        onValueChange = { v -> viewModel.updateProfileField { it.copy(phone = v) } },
                        label = { Text("Số điện thoại") },
                        enabled = state.isEditing,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        if (state.error != null) {
            Spacer(Modifier.height(10.dp))
            Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
        }
        if (state.message != null) {
            Spacer(Modifier.height(10.dp))
            Text(state.message.orEmpty(), color = MaterialTheme.colorScheme.primary)
        }

        if (state.isEditing) {
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        viewModel.setEditing(false)
                        viewModel.load()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Huỷ")
                }
                Button(
                    onClick = viewModel::saveProfile,
                    enabled = !state.isSaving,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (state.isSaving) "Đang lưu..." else "Lưu lên thẻ")
                }
            }
        }
    }
}
