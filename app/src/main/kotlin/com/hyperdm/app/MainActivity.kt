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
    lateinit var vaultBiometricAuthenticator: AndroidBiometricAuthenticator

    @Inject
    lateinit var onboardingStore: OnboardingStore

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
                // Let page/fullscreen/detail navigation consume Back instead of exiting early.
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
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
        // Daily userscript update pass (W14-04): idempotent KEEP; safe if WorkManager is unavailable.
        runCatching { com.hyperdm.app.userscripts.UserscriptUpdateWorker.schedule(applicationContext) }
        // Read-aloud host for the Quick Settings tile (W14-08/W14-11): shares the singleton TTS controller.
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

@Composable
private fun AppNav(
    siteControlStore: SiteControlStore,
    tabManager: TabManager,
    schedulerStore: SchedulerStore,
    readerController: ReaderController,
    readerTts: TtsController,
    readerExtractionPort: ReaderExtractionPort,
    userscriptRuntimePort: UserscriptRuntimePort,
    userscriptStoragePort: UserscriptStoragePort,
    passwordVaultRepository: PasswordVaultRepository,
    vaultLockManager: VaultLockManager,
    showOnboarding: Boolean,
    secureWindowPort: SecureWindowPort,
    onExitBoundaryChanged: (() -> Boolean) -> Unit,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    onExitBoundaryChanged {
        val route = navController.currentBackStackEntry?.destination?.route
        // Onboarding is a root destination too: Back there exits the app instead of leaving an
        // empty back stack behind.
        route == ROUTE_ONBOARDING ||
            (route == ROUTE_BROWSER && navController.previousBackStackEntry == null)
    }
    // The browser can take over the whole screen; its bottom navigation is part of that.
    var browserFullscreen by rememberSaveable { mutableStateOf(false) }

    // W13-10 P1: screenshot / recents protection follows the vault destination, the unlocked
    // vault session and the autofill prompt sheet, never the whole app.
    val vaultLockState by vaultLockManager.state.collectAsStateWithLifecycle()
    var autofillPromptVisible by remember { mutableStateOf(false) }
    val screenPrivacy = remember(secureWindowPort) { ScreenPrivacyController(secureWindowPort) }
    LaunchedEffect(currentRoute, vaultLockState, autofillPromptVisible) {
        screenPrivacy.onState(
            vaultRouteActive = currentRoute == ROUTE_VAULT,
            vaultUnlocked = vaultLockState is VaultLockState.Unlocked,
            autofillPromptVisible = autofillPromptVisible,
        )
    }
    DisposableEffect(Unit) {
        onDispose { screenPrivacy.clear() }
    }

    fun go(route: String) {
        // Single top-level instance each; no duplicate back-stack entries.
        navController.navigate(route) {
            launchSingleTop = true
            popUpTo(navController.graph.startDestinationId) { saveState = true }
            restoreState = true
        }
    }

    // Settings details push on top of the hub. Single-top keeps a fast double tap from
    // stacking the same screen twice, so Back always returns to the hub in one step.
    fun openDetail(route: String) {
        navController.navigate(route) { launchSingleTop = true }
    }

    fun openTabs() {
        navController.navigate(ROUTE_TABS) { launchSingleTop = true }
    }

    Scaffold(
        // Screens apply their own insets. Padding again here would stack a second
        // system-bar inset on top of the screen's and leave an empty band above
        // the browser toolbar instead of letting it paint edge to edge.
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (currentRoute !in FULLSCREEN_ROUTES && !browserFullscreen) {
                NavigationBar(modifier = Modifier.semantics { testTag = "app_bottom_nav" }) {
                    NavigationBarItem(
                        selected = currentRoute == ROUTE_BROWSER,
                        onClick = { go(ROUTE_BROWSER) },
                        icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                        label = { Text(stringResource(R.string.browser)) },
                    )
                    NavigationBarItem(
                        selected = currentRoute == ROUTE_DOWNLOADS,
                        onClick = { go(ROUTE_DOWNLOADS) },
                        icon = { Icon(Icons.Filled.Download, contentDescription = null) },
                        label = { Text(stringResource(R.string.downloads)) },
                    )
                    NavigationBarItem(
                        selected = currentRoute?.startsWith(ROUTE_SETTINGS) == true,
                        onClick = { go(ROUTE_SETTINGS) },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        label = { Text(stringResource(R.string.settings)) },
                    )
                    NavigationBarItem(
                        selected = currentRoute == ROUTE_MANAGE,
                        onClick = { go(ROUTE_MANAGE) },
                        icon = { Icon(Icons.Filled.Star, contentDescription = null) },
                        label = { Text(stringResource(R.string.manage_title)) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = if (showOnboarding) ROUTE_ONBOARDING else ROUTE_BROWSER,
            modifier = Modifier
                .padding(padding)
                .clipToBounds(),
            enterTransition = { enterMotion() },
            exitTransition = { exitMotion() },
            popEnterTransition = { popEnterMotion() },
            popExitTransition = { popExitMotion() },
        ) {
            composable(ROUTE_ONBOARDING) {
                OnboardingRoute(
                    onFinished = {
                        // Onboarding is a one-shot root: drop it so Back from the browser exits.
                        navController.navigate(ROUTE_BROWSER) {
                            popUpTo(ROUTE_ONBOARDING) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(ROUTE_BROWSER) {
                val vm: BrowserViewModel = hiltViewModel()
                val context = LocalContext.current
                BrowserScreen(
                    vm,
                    onOpenTabs = { openTabs() },
                    onFullscreenChange = { browserFullscreen = it },
                    onAutofillPromptVisibilityChanged = { autofillPromptVisible = it },
                    onOpenDownloads = { go(ROUTE_DOWNLOADS) },
                    onOpenBookmarks = { navController.navigate(ROUTE_BOOKMARKS) },
                    onOpenHistory = { navController.navigate(ROUTE_HISTORY) },
                    onOpenScheduler = { navController.navigate(ROUTE_SCHEDULER) },
                    onOpenClipboardLinks = { navController.navigate(ROUTE_CLIPBOARD) },
                    onOpenPageResources = { navController.navigate(ROUTE_PAGE_RESOURCES) },
                    onOpenLinkGrabber = { navController.navigate(ROUTE_LINK_GRABBER) },
                    onOpenSavedPages = { navController.navigate(ROUTE_SAVED_PAGES) },
                    onOpenQr = { navController.navigate(ROUTE_QR) },
                    onOpenClearData = { navController.navigate(ROUTE_CLEAR_DATA) },
                    onOpenPrivacy = { openDetail("settings/privacy") },
                    onManageFilters = { openDetail("settings/filters") },
                    onOpenVault = { navController.navigate(ROUTE_VAULT) },
                    onOpenSiteControls = { navController.navigate(ROUTE_SITE_CONTROLS) },
                    onOpenUserscripts = { navController.navigate(USERSCRIPT_MANAGER_ROUTE) },
                    onOpenBrowserSettings = { navController.navigate(ROUTE_BROWSER_SETTINGS) },
                    onOpenSettings = { go(ROUTE_SETTINGS) },
                    onOpenAbout = { navController.navigate(ROUTE_ABOUT) },
                    onOpenLinkEditor = { url, origin, tabId, documentId ->
                        com.hyperdm.app.downloads.PendingEditorRequest.accept(url, origin, tabId, documentId)
                        go(ROUTE_DOWNLOADS)
                    },
                    onOpenPlayer = { url ->
                        PendingPlayerUrl.set(url)
                        navController.navigate(ROUTE_PLAYER)
                    },
                    onOpenReader = { tabId -> navController.navigate("reader/${android.net.Uri.encode(tabId)}") },
                    onTranslatePage = { pageUrl ->
                        com.hyperdm.app.features.browseractions.Translate.buildIntent(context, pageUrl)
                            ?.let { intent ->
                                try {
                                    context.startActivity(intent)
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(
                                        context,
                                        R.string.translate_unavailable,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                    },
                )
            }
            composable(ROUTE_TABS) {
                val vm: TabsViewModel = hiltViewModel()
                TabSwitcherScreen(vm, onBack = { navController.popBackStack() })
            }
            composable(ROUTE_DOWNLOADS) {
                val vm: DownloadsViewModel = hiltViewModel()
                var drawerSelection by rememberSaveable {
                    mutableStateOf(
                        com.hyperdm.app.features.drawer.DownloadCategory.EVERYTHING.name,
                    )
                }
                val category = com.hyperdm.app.features.drawer.DownloadCategory.entries
                    .firstOrNull { it.name == drawerSelection }
                    ?: com.hyperdm.app.features.drawer.DownloadCategory.EVERYTHING
                val drawerState = rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
                val scope = rememberCoroutineScope()
                com.hyperdm.app.features.drawer.DownloadsDrawer(
                    current = category,
                    onSelect = { selected ->
                        drawerSelection = selected.name
                        if (selected != com.hyperdm.app.features.drawer.DownloadCategory.EVERYTHING) {
                            navController.navigate("feature/drawer/category/${selected.name}")
                        }
                    },
                    onDownloads = { go(ROUTE_DOWNLOADS) },
                    onSettings = { go(ROUTE_SETTINGS) },
                    onManage = { go(ROUTE_MANAGE) },
                    drawerState = drawerState,
                ) {
                    DownloadsScreen(
                        vm,
                        onOpenBrowser = { go(ROUTE_BROWSER) },
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onOpenTorrents = { go(ROUTE_TORRENT) },
                    )
                }
            }
            composable("feature/drawer/category/{category}") { backStackEntry ->
                val name = backStackEntry.arguments?.getString("category").orEmpty()
                val category = com.hyperdm.app.features.drawer.DownloadCategory.entries
                    .firstOrNull { it.name == name }
                    ?: com.hyperdm.app.features.drawer.DownloadCategory.EVERYTHING
                com.hyperdm.app.features.drawer.CategoryDownloadsScreen(
                    category = category,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(ROUTE_SETTINGS) {
                SettingsHubScreen(
                    onOpenAiRanking = { openDetail(ROUTE_AI_RANKING) },
                    onOpenDownloads = { go(ROUTE_DOWNLOADS) },
                    onOpenSiteProtection = { openDetail(ROUTE_SITE_CONTROLS) },
                    onOpenPrivacy = { openDetail("settings/privacy") },
                    onManageFilters = { openDetail("settings/filters") },
                    onOpenTransfers = { openDetail(ROUTE_TRANSFERS) },
                    onOpenAbout = { openDetail(ROUTE_ABOUT) },
                    onOpenSearchEngine = { openDetail(ROUTE_SEARCH_ENGINE) },
                    onOpenBrowserSettings = { openDetail(ROUTE_BROWSER_SETTINGS) },
                    onOpenMediaDetection = { openDetail(ROUTE_MEDIA_DETECTION) },
                    onOpenLinkGrabber = { navController.navigate(ROUTE_LINK_GRABBER) },
                    onOpenHomepage = { navController.navigate(ROUTE_HOMEPAGE) },
                    onOpenSavedPages = { navController.navigate(ROUTE_SAVED_PAGES) },
                    onOpenBackup = { navController.navigate(ROUTE_BACKUP) },
                    onOpenTorrents = { navController.navigate(ROUTE_TORRENT) },
                    onOpenUserscripts = { navController.navigate(USERSCRIPT_MANAGER_ROUTE) },
                    onOpenVault = { navController.navigate(ROUTE_VAULT) },
                    versionLabel = "${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME}",
                )
            }
            composable("settings/privacy") {
                com.hyperdm.app.settings.site.PrivacySettingsScreen(
                    onBack = { navController.popBackStack() },
                    onManageFilters = { openDetail("settings/filters") },
                )
            }
            composable("settings/filters") {
                com.hyperdm.app.settings.site.FilterManagementScreen(onBack = { navController.popBackStack() })
            }
            composable(ROUTE_ABOUT) {
                com.hyperdm.app.settings.AboutScreen(
                    onBack = { navController.popBackStack() },
                    versionLabel = "${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME}",
                    buildTypeLabel = stringResource(
                        if (BuildConfig.DEBUG) R.string.about_build_debug
                        else R.string.about_build_release,
                    ),
                )
            }
            composable(ROUTE_SITE_CONTROLS) {
                // The protection controller of the tab the user came from, when it is live;
                // null means the screen edits durable site settings only.
                val protection = remember {
                    tabManager.selected.value?.tabId
                        ?.let { tabManager.engineFor(it) as? GeckoTabEngine }
                        ?.session
                        ?.protection
                }
                val vm: SiteControlsViewModel = viewModel(
                    factory = SiteControlsViewModel.factory(siteControlStore, protection),
                )
                SiteControlsScreen(vm, onBack = { navController.popBackStack() })
            }
            composable(ROUTE_TRANSFERS) {
                TransferSettingsScreen(onBack = { navController.popBackStack() })
            }
            composable(ROUTE_SEARCH_ENGINE) {
                com.hyperdm.app.settings.search.SearchSettingsScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            composable(ROUTE_BROWSER_SETTINGS) {
                BrowserSettingsScreen(onBack = { navController.popBackStack() })
            }
            composable(ROUTE_MEDIA_DETECTION) {
                com.hyperdm.app.settings.media.MediaDetectionSettingsScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            composable(ROUTE_AI_RANKING) {
                AiRankingScreen()
            }
            composable(ROUTE_MANAGE) {
                val vm: ManageViewModel = hiltViewModel()
                ManageScreen(vm)
            }
            composable(ROUTE_BOOKMARKS) {
                com.hyperdm.app.features.bookmarks.BookmarksScreen(
                    onBack = { navController.popBackStack() },
                    onOpenUrl = { url -> PendingOpenUrl.set(url); go(ROUTE_BROWSER) },
                )
            }
            composable(ROUTE_HISTORY) {
                com.hyperdm.app.features.history.HistoryScreen(
                    onBack = { navController.popBackStack() },
                    onOpenUrl = { url -> PendingOpenUrl.set(url); go(ROUTE_BROWSER) },
                )
            }
            composable(ROUTE_SCHEDULER) {
                com.hyperdm.app.features.scheduler.SchedulerScreen(
                    onBack = { navController.popBackStack() },
                    onRunNow = { url ->
                        // Re-validate the stored link at the navigation boundary: http(s)
                        // only, credentials and fragment stripped. A rejected link opens
                        // nothing instead of handing a raw URL to the browser.
                        schedulerStore.cleanUrl(url)?.let { clean ->
                            PendingOpenUrl.set(clean)
                            go(ROUTE_BROWSER)
                        }
                    },
                )
            }
            composable(ROUTE_CLIPBOARD) {
                com.hyperdm.app.features.browseractions.ClipboardLinksScreen(
                    onBack = { navController.popBackStack() },
                    onOpenLinks = { urls ->
                        com.hyperdm.app.browser.PendingUrlBurst.set(urls)
                        go(ROUTE_BROWSER)
                    },
                    onOpenUrl = { url -> PendingOpenUrl.set(url); go(ROUTE_BROWSER) },
                )
            }
            composable(ROUTE_QR) {
                com.hyperdm.app.features.pageresources.QrFallbackScreen(
                    onBack = { navController.popBackStack() },
                    onOpenUrl = { url -> PendingOpenUrl.set(url); go(ROUTE_BROWSER) },
                )
            }
            composable(ROUTE_PAGE_RESOURCES) {
                val rows by com.hyperdm.app.browser.PendingPageResources.rows
                    .collectAsStateWithLifecycle()
                com.hyperdm.app.features.pageresources.PageResourcesScreen(
                    title = stringResource(R.string.browser_page_resources),
                    rows = rows,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(ROUTE_PLAYER) {
                val url by PendingPlayerUrl.url.collectAsStateWithLifecycle()
                val playerUrl = url
                if (playerUrl == null) {
                    LaunchedEffect(Unit) { navController.popBackStack() }
                } else {
                    val context = LocalContext.current
                    val controller = remember(playerUrl) { VideoPlaybackController(context) }
                    OverlayVideoPlayer(
                        uri = playerUrl,
                        controller = controller,
                        onClose = {
                            PendingPlayerUrl.set(null)
                            navController.popBackStack()
                        },
                    )
                }
            }
            composable(ROUTE_CLEAR_DATA) {
                ClearBrowsingDataScreen(onBack = { navController.popBackStack() })
            }
            composable(ROUTE_BACKUP) {
                com.hyperdm.app.features.backup.BackupScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            composable(ROUTE_TORRENT) {
                com.hyperdm.app.features.torrent.TorrentScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            composable(ROUTE_READER) { entry ->
                val tabId = entry.arguments?.getString("tabId").orEmpty()
                val readerVm: ReaderViewModel = viewModel(
                    factory = object : ViewModelProvider.Factory {
                        override fun <T : ViewModel> create(modelClass: Class<T>): T {
                            @Suppress("UNCHECKED_CAST")
                            return ReaderViewModel(
                                controller = readerController,
                                extractionPort = readerExtractionPort,
                                tts = readerTts,
                            ) as T
                        }
                    },
                )
                val state by readerVm.state.collectAsStateWithLifecycle()
                LaunchedEffect(tabId) { readerVm.open(tabId) }
                ReaderScreen(
                    state = state,
                    callbacks = ReaderScreenCallbacks(
                        onClose = { readerVm.close(); navController.popBackStack() },
                        onRetry = readerVm::retry,
                        onToggleSearch = readerVm::toggleSearch,
                        onSearchQueryChange = { readerVm.find(it) },
                        onSearchNext = { readerVm.nextMatch() },
                        onSearchPrevious = { readerVm.previousMatch() },
                        onFontIncrease = readerVm::increaseFontSize,
                        onFontDecrease = readerVm::decreaseFontSize,
                        onThemeChange = readerVm::setTheme,
                        onTextAlignChange = readerVm::setTextAlign,
                        onLineSpacingIncrease = readerVm::increaseLineSpacing,
                        onLineSpacingDecrease = readerVm::decreaseLineSpacing,
                        onReadAloud = readerVm::startReadAloud,
                        onPauseReadAloud = readerVm::pauseReadAloud,
                        onResumeReadAloud = readerVm::resumeReadAloud,
                        onStopReadAloud = readerVm::stopReadAloud,
                        onSave = { readerVm.save() },
                    ),
                )
            }
            composable(ROUTE_VAULT) {
                val lockSession = remember { VaultLockManagerSession(vaultLockManager) }
                val transferPort = remember { StorageVaultTransferPort() }
                val vaultVm: VaultViewModel = viewModel(
                    factory = VaultViewModel.factory(
                        repository = passwordVaultRepository,
                        lockSession = lockSession,
                        transferPort = transferPort,
                    ),
                )
                VaultScreen(viewModel = vaultVm, onBack = { navController.popBackStack() })
            }
            composable(USERSCRIPT_MANAGER_ROUTE) {
                val scope = rememberCoroutineScope()
                val managerVm = remember(userscriptRuntimePort, userscriptStoragePort, scope) {
                    UserscriptManagerViewModel(
                        runtime = userscriptRuntimePort,
                        storage = userscriptStoragePort,
                        scope = scope,
                    )
                }
                UserscriptManagerEntry(
                    viewModel = managerVm,
                    onBack = { navController.popBackStack() },
                    onOpenHelp = { navController.navigate(USERSCRIPT_HELP_ROUTE) },
                )
            }
            composable(USERSCRIPT_HELP_ROUTE) {
                UserscriptHelpEntry(onBack = { navController.popBackStack() })
            }
            composable(ROUTE_SAVED_PAGES) {
                com.hyperdm.app.features.savedpages.SavedPagesScreen(
                    onBack = { navController.popBackStack() },
                )
            }
            composable(ROUTE_LINK_GRABBER) {
                com.hyperdm.app.features.linkgrabber.LinkGrabberScreen(
                    onBack = { navController.popBackStack() },
                    onPreviewLink = { link ->
                        com.hyperdm.app.features.browseractions.PendingLinkPreview.set(
                            com.hyperdm.app.features.browseractions.LinkPreviewRequest(url = link.url),
                        )
                        navController.navigate(ROUTE_LINK_PREVIEW)
                    },
                    onOpenUrl = { url -> PendingOpenUrl.set(url); go(ROUTE_BROWSER) },
                )
            }
            composable(ROUTE_HOMEPAGE) {
                com.hyperdm.app.features.homepage.HomepageScreen(
                    onOpenUrl = { url -> PendingOpenUrl.set(url); go(ROUTE_BROWSER) },
                    onOpenUrls = { urls ->
                        if (urls.size == 1) {
                            PendingOpenUrl.set(urls.first()); go(ROUTE_BROWSER)
                        } else if (urls.isNotEmpty()) {
                            com.hyperdm.app.browser.PendingUrlBurst.set(urls); go(ROUTE_BROWSER)
                        }
                    },
                )
            }
            composable(ROUTE_LINK_PREVIEW) {
                val request by com.hyperdm.app.features.browseractions.PendingLinkPreview.request
                    .collectAsStateWithLifecycle()
                val current = request
                if (current == null) {
                    LaunchedEffect(Unit) { navController.popBackStack() }
                } else {
                    com.hyperdm.app.features.browseractions.LinkPreviewScreen(
                        request = current,
                        onBack = {
                            com.hyperdm.app.features.browseractions.PendingLinkPreview.clear()
                            navController.popBackStack()
                        },
                        onOpenUrl = { url -> PendingOpenUrl.set(url); go(ROUTE_BROWSER) },
                    )
                }
            }
        }
        LaunchedEffect(Unit) {
            PendingDestination.route.collect { route ->
                if (route != null) {
                    go(route)
                    PendingDestination.set(null)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Navigation motion
//
// The bottom bar switches between top-level tabs, so those transitions use Material
// "fade through" (quick fade out, then a delayed fade in). Settings details are a
// hierarchy, so they use "shared axis X" (push slides in from the end, pop returns from
// the start). The tab switcher is a full-screen overlay, so it slides up from the bottom.
// ---------------------------------------------------------------------------------------------

/** Routes that are pushed on top of the Settings hub. */
private val DETAIL_ROUTES =
    setOf(
        ROUTE_AI_RANKING,
        ROUTE_SITE_CONTROLS,
        ROUTE_TRANSFERS,
        ROUTE_SEARCH_ENGINE,
        ROUTE_BROWSER_SETTINGS,
        ROUTE_MEDIA_DETECTION,
        ROUTE_ABOUT,
    )

/**
 * Routes that cover the whole screen. The app bottom navigation is hidden on these screens so
 * their own top bar (or media surface) is the only navigation chrome.
 */
private val FULLSCREEN_ROUTES = setOf(
    ROUTE_ONBOARDING,
    ROUTE_TABS,
    ROUTE_PLAYER,
    ROUTE_CLEAR_DATA,
    ROUTE_QR,
    ROUTE_PAGE_RESOURCES,
    ROUTE_CLIPBOARD,
    ROUTE_SCHEDULER,
    ROUTE_BOOKMARKS,
    ROUTE_HISTORY,
    ROUTE_TORRENT,
    ROUTE_READER,
    ROUTE_VAULT,
)

private fun String?.isDetailRoute(): Boolean = this != null && this in DETAIL_ROUTES

private fun AnimatedContentTransitionScope<NavBackStackEntry>.enterMotion(): EnterTransition =
    when {
        targetState.destination.route == ROUTE_TABS -> overlayEnter()
        targetState.destination.route.isDetailRoute() -> sharedAxisPushEnter()
        else -> tabEnter()
    }

private fun AnimatedContentTransitionScope<NavBackStackEntry>.exitMotion(): ExitTransition =
    when {
        // Keep the current tab visible while the overlay slides over it.
        targetState.destination.route == ROUTE_TABS -> fadeOut(tween(MOTION_FADE_IN_MS))
        targetState.destination.route.isDetailRoute() -> sharedAxisPushExit()
        else -> tabExit()
    }

private fun AnimatedContentTransitionScope<NavBackStackEntry>.popEnterMotion(): EnterTransition =
    when {
        initialState.destination.route.isDetailRoute() -> sharedAxisPopEnter()
        else -> fadeIn(tween(MOTION_FADE_IN_MS))
    }

private fun AnimatedContentTransitionScope<NavBackStackEntry>.popExitMotion(): ExitTransition =
    when {
        initialState.destination.route == ROUTE_TABS -> overlayExit()
        initialState.destination.route.isDetailRoute() -> sharedAxisPopExit()
        else -> tabExit()
    }

/** Fade through: the outgoing tab fades quickly. */
private fun tabExit(): ExitTransition =
    fadeOut(tween(durationMillis = MOTION_QUICK_MS))

/** Fade through: the incoming tab fades in after the outgoing one has cleared. */
private fun tabEnter(): EnterTransition =
    fadeIn(tween(durationMillis = MOTION_FADE_IN_MS, delayMillis = MOTION_FADE_DELAY_MS))

/** Shared axis X, push: the detail slides in from the end while fading in. */
private fun sharedAxisPushEnter(): EnterTransition =
    slideInHorizontally(
        animationSpec = tween(MOTION_AXIS_MS, easing = FastOutSlowInEasing),
        initialOffsetX = { it / 4 },
    ) + fadeIn(tween(MOTION_AXIS_MS))

/** Shared axis X, push: the hub slides toward the start while fading out. */
private fun sharedAxisPushExit(): ExitTransition =
    slideOutHorizontally(
        animationSpec = tween(MOTION_AXIS_MS, easing = FastOutSlowInEasing),
        targetOffsetX = { -it / 4 },
    ) + fadeOut(tween(MOTION_AXIS_MS))

/** Shared axis X, pop: the hub returns from the start while fading in. */
private fun sharedAxisPopEnter(): EnterTransition =
    slideInHorizontally(
        animationSpec = tween(MOTION_AXIS_MS, easing = FastOutSlowInEasing),
        initialOffsetX = { -it / 4 },
    ) + fadeIn(tween(MOTION_AXIS_MS))

/** Shared axis X, pop: the detail slides out toward the end while fading out. */
private fun sharedAxisPopExit(): ExitTransition =
    slideOutHorizontally(
        animationSpec = tween(MOTION_AXIS_MS, easing = FastOutSlowInEasing),
        targetOffsetX = { it / 4 },
    ) + fadeOut(tween(MOTION_AXIS_MS))

/** The tab switcher rises from the bottom edge. */
private fun overlayEnter(): EnterTransition =
    slideInVertically(
        animationSpec = tween(MOTION_OVERLAY_MS, easing = FastOutSlowInEasing),
        initialOffsetY = { it / 3 },
    ) + fadeIn(tween(MOTION_OVERLAY_MS))

/** The tab switcher settles back down to the bottom edge. */
private fun overlayExit(): ExitTransition =
    slideOutVertically(
        animationSpec = tween(MOTION_OVERLAY_MS, easing = FastOutSlowInEasing),
        targetOffsetY = { it / 3 },
    ) + fadeOut(tween(MOTION_OVERLAY_MS))

// Routes are stable ids shared by the NavHost, the bottom bar, and the motion rules.
private const val ROUTE_BROWSER = "browser"
private const val ROUTE_ONBOARDING = "onboarding"
private const val ROUTE_TABS = "tabs"
private const val ROUTE_DOWNLOADS = "downloads"
private const val ROUTE_SETTINGS = "settings"
private const val ROUTE_AI_RANKING = "settings/ai-ranking"
private const val ROUTE_SITE_CONTROLS = "settings/site-controls"
private const val ROUTE_TRANSFERS = "settings/transfers"
private const val ROUTE_SEARCH_ENGINE = "settings/search-engine"
private const val ROUTE_BROWSER_SETTINGS = "settings/browser"
private const val ROUTE_MEDIA_DETECTION = "settings/media-detection"
private const val ROUTE_ABOUT = "settings/about"
private const val ROUTE_MANAGE = "manage"
private const val ROUTE_BOOKMARKS = "feature/bookmarks"
private const val ROUTE_HISTORY = "feature/history"
private const val ROUTE_SCHEDULER = "feature/scheduler"
private const val ROUTE_CLIPBOARD = "feature/clipboard-links"
private const val ROUTE_PAGE_RESOURCES = "feature/page-resources"
private const val ROUTE_QR = "feature/qr"
private const val ROUTE_PLAYER = "feature/player"
private const val ROUTE_CLEAR_DATA = "feature/clear-data"
private const val ROUTE_BACKUP = "feature/backup"
private const val ROUTE_SAVED_PAGES = "feature/saved-pages"
private const val ROUTE_LINK_GRABBER = "feature/link-grabber"
private const val ROUTE_HOMEPAGE = "feature/homepage"
private const val ROUTE_LINK_PREVIEW = "feature/link-preview"
private const val ROUTE_TORRENT = "feature/torrent"
private const val ROUTE_READER = "reader/{tabId}"
private const val ROUTE_VAULT = "feature/vault"

// Material motion timings, in milliseconds.
private const val MOTION_QUICK_MS = 90
private const val MOTION_FADE_IN_MS = 210
private const val MOTION_FADE_DELAY_MS = 90
private const val MOTION_AXIS_MS = 300
private const val MOTION_OVERLAY_MS = 260
