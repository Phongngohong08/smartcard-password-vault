package com.example.cardrecognition.ui.navigation

import androidx.compose.runtime.Composable
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.cardrecognition.ui.auth.PinScreen
import com.example.cardrecognition.ui.auth.PinViewModel
import com.example.cardrecognition.ui.auth.PukScreen
import com.example.cardrecognition.ui.auth.PukViewModel
import com.example.cardrecognition.ui.connect.ConnectScreen
import com.example.cardrecognition.ui.connect.ConnectViewModel
import com.example.cardrecognition.ui.main.MainVaultScreen

object Routes {
    const val CONNECT = "connect"
    const val PIN = "pin"
    const val PUK = "puk"
    const val VAULT = "vault"
}

@Composable
fun AppNavHost(connectViewModel: ConnectViewModel = hiltViewModel()) {
    val nav = rememberNavController()

    NavHost(navController = nav, startDestination = Routes.CONNECT) {
        composable(Routes.CONNECT) {
            ConnectScreen(
                viewModel = connectViewModel,
                onGoToPin = {
                    nav.navigate(Routes.PIN) { launchSingleTop = true }
                },
                onGoToPuk = {
                    nav.navigate(Routes.PUK) { launchSingleTop = true }
                }
            )
        }
        composable(Routes.PIN) {
            val vm: PinViewModel = hiltViewModel()
            PinScreen(
                viewModel = vm,
                onUnlocked = {
                    nav.navigate(Routes.VAULT) {
                        popUpTo(Routes.PIN) { inclusive = true }
                    }
                },
                onGoToPuk = {
                    nav.navigate(Routes.PUK) {
                        popUpTo(Routes.PIN) { inclusive = true }
                    }
                },
                onDisconnected = {
                    nav.popBackStack(Routes.CONNECT, inclusive = false)
                }
            )
        }
        composable(Routes.PUK) {
            val vm: PukViewModel = hiltViewModel()
            PukScreen(
                viewModel = vm,
                onUnblocked = {
                    nav.navigate(Routes.PIN) {
                        popUpTo(Routes.PUK) { inclusive = true }
                    }
                },
                onDisconnected = {
                    nav.popBackStack(Routes.CONNECT, inclusive = false)
                }
            )
        }
        composable(Routes.VAULT) {
            MainVaultScreen(
                onLoggedOut = {
                    nav.popBackStack(Routes.CONNECT, inclusive = false)
                },
                onPinBlocked = {
                    nav.navigate(Routes.PUK) {
                        popUpTo(Routes.VAULT) { inclusive = true }
                    }
                }
            )
        }
    }
}
