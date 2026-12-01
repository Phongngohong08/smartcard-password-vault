package com.example.cardrecognition.ui.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cardrecognition.ui.profile.ProfileScreen
import com.example.cardrecognition.ui.profile.ProfileViewModel
import com.example.cardrecognition.ui.security.SecurityScreen
import com.example.cardrecognition.ui.security.SecurityViewModel
import com.example.cardrecognition.ui.vault.VaultScreen
import com.example.cardrecognition.ui.vault.VaultViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainVaultScreen(
    onLoggedOut: () -> Unit,
    onPinBlocked: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val vaultViewModel: VaultViewModel = hiltViewModel()
    val profileViewModel: ProfileViewModel = hiltViewModel()
    val securityViewModel: SecurityViewModel = hiltViewModel()
    val session by securityViewModel.session.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val cardId = session.status?.cardId ?: "---"
                    val owner = session.ownerName.ifBlank { "Thẻ Vault" }
                    Text("$owner ($cardId)")
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Key, null) },
                    label = { Text("Két mật khẩu") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Person, null) },
                    label = { Text("Hồ sơ") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Security, null) },
                    label = { Text("Bảo mật") }
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            when (selectedTab) {
                0 -> VaultScreen(vaultViewModel)
                1 -> ProfileScreen(profileViewModel)
                2 -> SecurityScreen(
                    viewModel = securityViewModel,
                    onLoggedOut = onLoggedOut,
                    onPinBlocked = onPinBlocked
                )
            }
        }
    }
}
