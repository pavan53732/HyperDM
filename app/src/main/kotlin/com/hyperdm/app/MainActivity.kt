package com.hyperdm.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.hyperdm.app.browser.BrowserScreen
import com.hyperdm.app.browser.BrowserViewModel
import com.hyperdm.app.downloads.DownloadsScreen
import com.hyperdm.app.downloads.DownloadsViewModel
import com.hyperdm.app.manage.ManageScreen
import com.hyperdm.app.manage.ManageViewModel
import com.hyperdm.app.manage.PendingShare
import com.hyperdm.app.settings.ai.AiRankingScreen
import com.hyperdm.app.ui.theme.HyperDMTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleSendIntent(intent)
        setContent {
            HyperDMTheme {
                val context = LocalContext.current
                LaunchedEffect(Unit) { FixtureServer.start(context) }
                AppNav()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSendIntent(intent)
    }

    /**
     * Accepts a shared text link (ACTION_SEND) into [PendingShare] so the Manage screen can
     * offer it for import. In-memory only; shared text is never persisted.
     */
    private fun handleSendIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            PendingShare.accept(intent.getStringExtra(Intent.EXTRA_TEXT))
        }
    }
}

@Composable
private fun AppNav() {
    val navController = rememberNavController()
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = false,
                    onClick = { navController.navigate("browser") { popUpTo("browser") } },
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                    label = { Text("Browser") },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = { navController.navigate("downloads") { popUpTo("downloads") } },
                    icon = { Icon(Icons.Filled.Download, contentDescription = null) },
                    label = { Text("Downloads") },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = { navController.navigate("settings/ai-ranking") { popUpTo("settings/ai-ranking") } },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text("Settings") },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = { navController.navigate("manage") { popUpTo("manage") } },
                    icon = { Icon(Icons.Filled.Star, contentDescription = null) },
                    label = { Text("Manage") },
                )
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "browser",
            modifier = Modifier.padding(padding),
        ) {
            composable("browser") {
                val vm: BrowserViewModel = hiltViewModel()
                BrowserScreen(vm)
            }
            composable("downloads") {
                val vm: DownloadsViewModel = hiltViewModel()
                DownloadsScreen(vm)
            }
            composable("settings/ai-ranking") {
                AiRankingScreen()
            }
            composable("manage") {
                val vm: ManageViewModel = viewModel { ManageViewModel() }
                ManageScreen(vm)
            }
        }
    }
}