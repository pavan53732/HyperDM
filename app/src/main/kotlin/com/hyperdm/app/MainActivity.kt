package com.hyperdm.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.hyperdm.app.browser.BrowserScreen
import com.hyperdm.app.browser.BrowserViewModel
import com.hyperdm.app.downloads.DownloadsScreen
import com.hyperdm.app.downloads.DownloadsViewModel
import com.hyperdm.app.manage.ManageScreen
import com.hyperdm.app.manage.ManageViewModel
import com.hyperdm.app.manage.PendingShare
import com.hyperdm.app.settings.SettingsHubScreen
import com.hyperdm.app.settings.ai.AiRankingScreen
import com.hyperdm.app.settings.site.SiteControlsScreen
import com.hyperdm.app.settings.site.SiteControlsViewModel
import com.hyperdm.app.tabs.TabSwitcherScreen
import com.hyperdm.app.tabs.TabsViewModel
import com.hyperdm.app.ui.theme.HyperDMTheme
import com.hyperdm.browser.manage.SiteControlStore
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var siteControlStore: SiteControlStore
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestNotificationPermission()
        handleSendIntent(intent)
        handleViewIntent(intent)
        maybeRunTabStress(intent)
        setContent {
            HyperDMTheme {
                val context = LocalContext.current
                LaunchedEffect(Unit) { FixtureServer.start(context) }
                AppNav(siteControlStore)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSendIntent(intent)
        handleViewIntent(intent)
    }

    /** A VIEW http(s) link opens in the browser, not silently ignored. */
    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        if (uri.scheme != "http" && uri.scheme != "https") return
        com.hyperdm.app.browser.PendingOpenUrl.set(uri.toString())
    }

    /**
     * Android 13+ requires POST_NOTIFICATIONS for the download progress notification to be
     * visible. The foreground service itself still runs when it is denied.
     */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_POST_NOTIFICATIONS)
        }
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

    /**
     * Starts the 1000-tab stress harness when the launch intent carries its extras.
     * The harness lives in `src/debug`; reflection keeps it out of the release build.
     */
    private fun maybeRunTabStress(intent: Intent) {
        if (!BuildConfig.DEBUG) return
        runCatching {
            val runner = Class.forName("com.hyperdm.app.stress.TabStressRunner")
            val instance = runner.getField("INSTANCE").get(null)
            runner.getMethod("maybeRun", ComponentActivity::class.java, Intent::class.java)
                .invoke(instance, this, intent)
        }
    }

    private companion object {
        const val REQUEST_POST_NOTIFICATIONS = 1001
    }
}

@Composable
private fun AppNav(siteControlStore: SiteControlStore) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    fun go(route: String) {
        // Single top-level instance each; no duplicate back-stack entries.
        navController.navigate(route) {
            launchSingleTop = true
            popUpTo(navController.graph.startDestinationId) { saveState = true }
            restoreState = true
        }
    }

    Scaffold(
        bottomBar = {
            if (currentRoute != "tabs") {
                NavigationBar {
                    NavigationBarItem(
                        selected = currentRoute == "browser",
                        onClick = { go("browser") },
                        icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                        label = { Text("Browser") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "downloads",
                        onClick = { go("downloads") },
                        icon = { Icon(Icons.Filled.Download, contentDescription = null) },
                        label = { Text("Downloads") },
                    )
                    NavigationBarItem(
                        selected = currentRoute?.startsWith("settings") == true,
                        onClick = { go("settings") },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        label = { Text("Settings") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "manage",
                        onClick = { go("manage") },
                        icon = { Icon(Icons.Filled.Star, contentDescription = null) },
                        label = { Text("Manage") },
                    )
                }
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
                BrowserScreen(vm, onOpenTabs = { navController.navigate("tabs") })
            }
            composable("tabs") {
                val vm: TabsViewModel = hiltViewModel()
                TabSwitcherScreen(vm, onBack = { navController.popBackStack() })
            }
            composable("downloads") {
                val vm: DownloadsViewModel = hiltViewModel()
                DownloadsScreen(vm)
            }
            composable("settings") {
                SettingsHubScreen(
                    onOpenAiRanking = { navController.navigate("settings/ai-ranking") },
                    onOpenDownloads = { go("downloads") },
                    onOpenSiteProtection = { navController.navigate("settings/site-controls") },
                    versionLabel = "HyperDM ${BuildConfig.VERSION_NAME}",
                )
            }
            composable("settings/site-controls") {
                val vm: SiteControlsViewModel = viewModel(
                    factory = SiteControlsViewModel.factory(siteControlStore),
                )
                SiteControlsScreen(vm, onBack = { navController.popBackStack() })
            }
            composable("settings/ai-ranking") {
                AiRankingScreen()
            }
            composable("manage") {
                val vm: ManageViewModel = hiltViewModel()
                ManageScreen(vm)
            }
        }
    }
}