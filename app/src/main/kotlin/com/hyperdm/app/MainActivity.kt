package com.hyperdm.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.hyperdm.app.browser.BrowserScreen
import com.hyperdm.app.browser.BrowserViewModel
import com.hyperdm.app.browser.PendingOpenUrl
import com.hyperdm.app.browser.PendingPlayerUrl
import com.hyperdm.app.downloads.DownloadsScreen
import com.hyperdm.app.downloads.DownloadsViewModel
import com.hyperdm.app.features.browserdata.ClearBrowsingDataScreen
import com.hyperdm.app.features.cloud.CloudPickerDependencies
import com.hyperdm.app.features.mediaplayer.OverlayVideoPlayer
import com.hyperdm.app.features.mediaplayer.VideoPlaybackController
import com.hyperdm.app.features.onboarding.OnboardingLaunchPolicy
import com.hyperdm.app.features.onboarding.OnboardingRoute
import com.hyperdm.app.features.onboarding.OnboardingStore
import com.hyperdm.app.features.reader.ReaderController
import com.hyperdm.app.features.reader.ReaderExtractionPort
import com.hyperdm.app.features.reader.ReaderReadAloudWiring
import com.hyperdm.app.features.reader.ReaderScreen
import com.hyperdm.app.features.reader.ReaderScreenCallbacks
import com.hyperdm.app.features.reader.ReaderSpeechSource
import com.hyperdm.app.features.reader.ReaderTileService
import com.hyperdm.app.features.reader.ReaderViewModel
import com.hyperdm.app.features.reader.TtsController
import com.hyperdm.app.features.userscripts.USERSCRIPT_HELP_ROUTE
import com.hyperdm.app.features.userscripts.USERSCRIPT_MANAGER_ROUTE
import com.hyperdm.app.features.userscripts.UserscriptHelpEntry
import com.hyperdm.app.features.userscripts.UserscriptManagerEntry
import com.hyperdm.app.features.userscripts.UserscriptManagerViewModel
import com.hyperdm.app.features.userscripts.UserscriptRuntimePort
import com.hyperdm.app.features.userscripts.UserscriptShortcutContract
import com.hyperdm.app.features.userscripts.UserscriptStoragePort
import com.hyperdm.app.features.vault.AndroidBiometricAuthenticator
import com.hyperdm.app.features.vault.StorageVaultTransferPort
import com.hyperdm.app.features.vault.VaultLockManager
import com.hyperdm.app.features.vault.VaultLockManagerSession
import com.hyperdm.app.features.vault.VaultLockState
import com.hyperdm.app.features.vault.VaultScreen
import com.hyperdm.app.features.vault.VaultViewModel
import com.hyperdm.app.features.scheduler.SchedulerStore
import com.hyperdm.app.manage.ManageScreen
import com.hyperdm.app.manage.ManageViewModel
import com.hyperdm.app.manage.PendingShare
import com.hyperdm.app.settings.SettingsHubScreen
import com.hyperdm.app.settings.ai.AiRankingScreen
import com.hyperdm.app.settings.browser.BrowserSettingsScreen
import com.hyperdm.app.settings.site.SiteControlsScreen
import com.hyperdm.app.settings.site.SiteControlsViewModel
import com.hyperdm.app.settings.transfers.TransferSettingsScreen
import com.hyperdm.app.tabs.TabSwitcherScreen
import com.hyperdm.app.tabs.TabsViewModel
import com.hyperdm.app.ui.ScreenPrivacyController
import com.hyperdm.app.ui.SecureWindowPort
import com.hyperdm.app.ui.theme.HyperDMTheme
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.tabs.GeckoTabEngine
import com.hyperdm.browser.tabs.TabManager
import com.hyperdm.core.vault.PasswordVaultRepository
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var siteControlStore: SiteControlStore

    @Inject
    lateinit var tabManager: TabManager

    @Inject
    lateinit var schedulerStore: SchedulerStore

    @Inject
    lateinit var readerController: ReaderController

    @Inject
    lateinit var readerTts: TtsController

    @Inject
    lateinit var readerExtractionPort: ReaderExtractionPort

    @Inject
    lateinit var userscriptRuntimePort: UserscriptRuntimePort

    @Inject
    lateinit var userscriptStoragePort: UserscriptStoragePort

    @Inject
    lateinit var passwordVaultRepository: PasswordVaultRepository

    @Inject
    lateinit var vaultLockManager: VaultLockManager

    @Inject
    lateinit var vaultKeyHealthPort: com.hyperdm.app.features.vault.AndroidVaultKeyHealthPort

    @Inject
    lateinit var vaultBiometricAuthenticator: AndroidBiometricAuthenticator

    @Inject
    lateinit var onboardingStore: OnboardingStore

    @Inject
    lateinit var cloudPickerDependencies: CloudPickerDependencies

    private val browserViewModel: BrowserViewModel by viewModels()
    private var canFinishOnBack: () -> Boolean = { true }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Hold the system splash until the first frame is ready to draw. The condition is
        // released right after Hilt injection and the onboarding decision, so the splash never
        // outlives the work it is covering.
        var startupReady = false
        val splashScreen = installSplashScreen()
        splashScreen.setKeepOnScreenCondition { !startupReady }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Hilt injection has completed by now, so onboardingStore is usable. A shared or viewed
        // link is an external deep link: the user asked for that content, not for onboarding.
        val isExternalDeepLink = intent?.action == Intent.ACTION_SEND ||
            (intent?.action == Intent.ACTION_VIEW && intent?.data != null)
        val showOnboarding = OnboardingLaunchPolicy.shouldShowOnboarding(
            completedVersion = onboardingStore.completedVersion(),
            isExternalDeepLink = isExternalDeepLink,
        )
        startupReady = true
        // Privacy hardening (W13-10 P1): FLAG_SECURE is scoped, not blanket. AppNav drives
        // ScreenPrivacyController so only the vault destination, an unlocked vault session and the
        // autofill prompt sheet are hidden from screenshots, screen recordings and the recents
        // thumbnail. Ordinary browser and download screens stay capturable.
        vaultBiometricAuthenticator.attach(this)
        onBackPressedDispatcher.addCallback(this) {
            if (!canFinishOnBack()) {
                // Keep Back inside the app when canFinishOnBack() is false.
                return@addCallback
            }
            if (!browserViewModel.hasClearOnExitSelection()) {
                finish()
                return@addCallback
            }
            isEnabled = false
            lifecycleScope.launch {
                val result = browserViewModel.clearDataOnExit()
                if (result.isSuccess) {
                    finish()
                } else {
                    // Do not finish after a failed wipe: tabs and metadata remain untouched.
                    Toast.makeText(this@MainActivity, R.string.clear_on_exit_failed, Toast.LENGTH_LONG).show()
                    isEnabled = true
                }
            }
        }
        if (!showOnboarding) requestNotificationPermission()
        handleSendIntent(intent)
        handleViewIntent(intent)
        handleOpenDestinationIntent(intent)
        handleUserscriptShortcutIntent(intent)
        maybeRunTabStress(intent)
        setContent {
            HyperDMTheme {
                val context = LocalContext.current
                LaunchedEffect(Unit) { FixtureServer.start(context) }
                AppNav(
                    siteControlStore = siteControlStore,
                    tabManager = tabManager,
                    schedulerStore = schedulerStore,
                    readerController = readerController,
                    readerTts = readerTts,
                    readerExtractionPort = readerExtractionPort,
                    userscriptRuntimePort = userscriptRuntimePort,
                    userscriptStoragePort = userscriptStoragePort,
                    passwordVaultRepository = passwordVaultRepository,
                    vaultLockManager = vaultLockManager,
                    vaultKeyHealthPort = vaultKeyHealthPort,
                    cloudPickerDependencies = cloudPickerDependencies,
                    showOnboarding = showOnboarding,
                    secureWindowPort = SecureWindowPort { secure ->
                        if (secure) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        }
                    },
                ) { canFinishOnBack = it }
            }
        }
        lifecycleScope.launch(Dispatchers.Default) {
            runCatching { com.hyperdm.app.userscripts.UserscriptUpdateWorker.schedule(applicationContext) }
            runCatching {
                ReaderReadAloudWiring.install(
                    tts = readerTts,
                    textProvider = {
                        readerController.textForSpeech()?.let { text ->
                            ReaderSpeechSource(readerController.state.value.document?.title, text)
                        }
                    },
                    onStateChanged = {
                        runCatching {
                            TileService.requestListeningState(
                                applicationContext,
                                ComponentName(applicationContext, ReaderTileService::class.java),
                            )
                        }
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vaultLockManager.onAppForegrounded()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) vaultLockManager.onAppBackgrounded()
    }

    override fun onDestroy() {
        vaultBiometricAuthenticator.detach(this)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSendIntent(intent)
        handleViewIntent(intent)
        handleOpenDestinationIntent(intent)
        handleUserscriptShortcutIntent(intent)
    }

    /**
     * The static launcher shortcut (2.14.9, W14-05) carries [UserscriptShortcutContract.EXTRA_OPEN_USERSCRIPTS].
     * The extra is consumed once so a later config change or relaunch does not reopen the manager.
     */
    private fun handleUserscriptShortcutIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(UserscriptShortcutContract.EXTRA_OPEN_USERSCRIPTS, false) != true) return
        intent.removeExtra(UserscriptShortcutContract.EXTRA_OPEN_USERSCRIPTS)
        PendingDestination.set(UserscriptShortcutContract.ROUTE)
    }

    /**
     * The download progress notification's tap opens the Downloads destination via
     * [com.hyperdm.app.downloads.DownloadForegroundService.ACTION_OPEN_DOWNLOADS].
     */
    private fun handleOpenDestinationIntent(intent: Intent?) {
        if (intent?.action != com.hyperdm.app.downloads.DownloadForegroundService.ACTION_OPEN_DOWNLOADS) {
            return
        }
        val destination = intent.getStringExtra(
            com.hyperdm.app.downloads.DownloadForegroundService.EXTRA_OPEN_DESTINATION,
        )
        if (destination == com.hyperdm.app.downloads.DownloadForegroundService.DESTINATION_DOWNLOADS) {
            PendingDestination.set(ROUTE_DOWNLOADS)
        }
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
