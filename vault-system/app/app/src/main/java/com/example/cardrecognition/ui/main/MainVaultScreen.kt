package com.example.cardrecognition.ui.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.cardrecognition.ui.demo.CanvasDemoScreen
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

    val tabs = listOf(
        BottomNavTab("Dữ liệu", Icons.Filled.Key, Icons.Outlined.Key),
        BottomNavTab("Hồ sơ", Icons.Filled.Person, Icons.Outlined.Person),
        BottomNavTab("Bảo mật", Icons.Filled.Settings, Icons.Outlined.Settings),
        BottomNavTab("Mô phỏng", Icons.Filled.Draw, Icons.Outlined.Draw)
    )

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            CurvedBottomBar(
                tabs = tabs,
                selectedIndex = selectedTab,
                onSelect = { selectedTab = it }
            )
        }
    ) { padding ->
        val verticalPadding = padding.calculateTopPadding() +32.dp
        Box(modifier = Modifier.padding(top = verticalPadding)) {
            when (selectedTab) {
                0 -> VaultScreen(vaultViewModel)
                1 -> ProfileScreen(profileViewModel)
                2 -> SecurityScreen(
                    viewModel = securityViewModel,
                    onLoggedOut = onLoggedOut,
                    onPinBlocked = onPinBlocked
                )
                3 -> CanvasDemoScreen()
            }
        }
    }
}
