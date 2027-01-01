package com.hyperdm.app.di

import android.content.Context
import com.hyperdm.app.features.reader.AndroidTextToSpeechEngine
import com.hyperdm.app.features.reader.AppReaderSaveSink
import com.hyperdm.app.features.reader.ReaderController
import com.hyperdm.app.features.reader.ReaderExtractionPort
import com.hyperdm.app.features.reader.TtsController
import com.hyperdm.app.features.translate.MlKitTranslateEngine
import com.hyperdm.app.features.translate.PageTranslationEnginePort
import com.hyperdm.app.features.translate.SharedPreferencesSiteTranslationPreferences
import com.hyperdm.app.features.translate.TranslateEnginePort
import com.hyperdm.app.settings.site.FilterManagementController
import com.hyperdm.app.ui.theme.ThemeSettingsStoreImpl
import com.hyperdm.browser.GeckoRuntimeProvider
import com.hyperdm.browser.HyperDMBrowser
import com.hyperdm.browser.chrome.BrowserPreferencesEditor
import com.hyperdm.browser.chrome.BrowserPreferencesProvider
import com.hyperdm.browser.chrome.resolveDesktopMode
import com.hyperdm.browser.manage.PrivateDownloadGate
import com.hyperdm.browser.manage.ProtectionLevelHook
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.manage.SiteProtectionLevelSource
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.search.SearchPreferencesEditor
import com.hyperdm.browser.search.SearchPreferencesProvider
import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.browser.session.TabStore
import com.hyperdm.browser.tabs.GeckoTabEngineFactory
import com.hyperdm.browser.tabs.TabLimits
import com.hyperdm.browser.tabs.TabManager
import com.hyperdm.browser.translate.ExternalHandoffProvider
import com.hyperdm.browser.translate.MlKitTranslationProvider
import com.hyperdm.browser.translate.SiteTranslationPreferences
import com.hyperdm.browser.translate.TranslationProviderRegistry
import com.hyperdm.browser.userscript.UserscriptEngine
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.media.MediaCatalogRegistry
import com.hyperdm.media.detection.DetectionPreferencesEditor
import com.hyperdm.media.detection.DetectionPreferencesProvider
import com.hyperdm.media.filter.FilterEngineAdapter
import com.hyperdm.media.filter.FilterEngineFactory
import com.hyperdm.storage.preferences.DataStoreBrowserPreferences
import com.hyperdm.storage.preferences.DataStoreDetectionPreferences
import com.hyperdm.storage.preferences.DataStoreSearchPreferences
import com.hyperdm.storage.savedpages.RoomSavedPageStore
import com.hyperdm.storage.tabs.FileTabStore
import dagger.EntryPoint
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoRuntime
import java.io.File
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TranslateBarEntryPoint {
    fun translateEnginePort(): TranslateEnginePort
    fun siteTranslationPreferences(): SiteTranslationPreferences
}

@Module
@InstallIn(SingletonComponent::class)
object BrowserModule {

    // No remote rule-list endpoint is configured. The previous value pointed at a GitHub
    // repository that does not exist, so every startup fired a guaranteed-404 request and
    // silently fell back to the synthetic ruleset. An empty default means the bundled
    // synthetic ruleset is used deliberately and no network call is made until a verified
    // list URL is configured here.
    private const val FILTER_RULES_URL = ""

    @Provides
    @Singleton
    fun geckoRuntime(@ApplicationContext context: Context): GeckoRuntime =
        GeckoRuntimeProvider.get(context)

    @Provides
    @Singleton
    fun hyperDMBrowser(
        @ApplicationContext context: Context,
        runtime: GeckoRuntime,
        siteControls: SiteControlStore,
        filterEngine: FilterEngineAdapter,
        filterController: FilterManagementController,
        protectionLevel: SiteProtectionLevelSource,
        browserPreferences: BrowserPreferencesProvider,
        translationRegistry: TranslationProviderRegistry,
        translationPreferences: SiteTranslationPreferences,
        userscriptEngine: UserscriptEngine,
        passwordVaultRepository: PasswordVaultRepository,
    ): HyperDMBrowser {
        val privacyStore = com.hyperdm.browser.security.BrowserPrivacyPreferencesStore(context)
        return HyperDMBrowser(
            runtime = runtime,
            adRules = com.hyperdm.browser.navigation.popup.AdRuleMatcher { request ->
                privacyStore.state.value.adBlocking &&
                    (filterEngine.matches(request) || filterController.liveAdapter.matches(request))
            },
            navigationAdRules = com.hyperdm.browser.navigation.redirect.NavigationAdRuleMatcher { url ->
                privacyStore.state.value.adBlocking &&
                    (filterEngine.matchesNavigationAdRule(url) || filterController.liveAdapter.matchesNavigationAdRule(url))
            },
            popupExceptionAllowed = { sourceSite, destinationOrigin ->
                siteControls.isPopupExceptionAllowed(SiteKey(sourceSite), destinationOrigin)
            },
            protectionLevel = protectionLevel,
            desktopModeForUrl = { url -> resolveDesktopMode(url, browserPreferences.current()) },
            translationRegistry = translationRegistry,
            translationPreferences = translationPreferences,
            userscriptEngine = userscriptEngine,
            passwordVaultRepository = passwordVaultRepository,
        ).also { it.start() }
    }

    @Provides
    @Singleton
    fun siteTranslationPreferences(
        @ApplicationContext context: Context,
    ): SiteTranslationPreferences = SharedPreferencesSiteTranslationPreferences(context)

    @Provides
    @Singleton
    fun translateEnginePort(browser: HyperDMBrowser): TranslateEnginePort =
        PageTranslationEnginePort(
            requireNotNull(browser.translationEngine) {
                "HyperDMBrowser.translationEngine requires translationRegistry"
            },
        )

    /**
     * Wave 14 translation provider chain (H6): on-device ML Kit first (FREE, ON_DEVICE), the
     * external handoff page last. The registry rejects any PAID provider by construction.
     */
    @Provides
    @Singleton
    fun translationRegistry(): TranslationProviderRegistry = TranslationProviderRegistry(
        listOf(
            MlKitTranslationProvider(MlKitTranslateEngine(), allowModelDownload = true),
            ExternalHandoffProvider(),
        ),
    )

    /**
     * App-wide filter management controller. Provided once here so Hilt-managed classes receive
     * it by injection instead of reaching for the `FILTER_MANAGEMENT` service locator.
     */
    @Provides
    @Singleton
    fun filterManagementController(
        @ApplicationContext context: Context,
    ): FilterManagementController = com.hyperdm.app.settings.site.FILTER_MANAGEMENT.get(context)

    /**
     * App-wide theme settings store, so view models never call `ThemeSettingsStore.of(...)`.
     */
    @Provides
    @Singleton
    fun themeSettingsStore(
        @ApplicationContext context: Context,
    ): ThemeSettingsStoreImpl = com.hyperdm.app.ui.theme.ThemeSettingsStore.of(context)

    /**
     * The bundled navigation filter profile.
     *
     * Today this is the synthetic fixture ruleset: the repository ships no real filter list.
     * A real [com.hyperdm.media.filter.FilterRuleSource] replaces it here without touching the
     * browser wiring.
     */
    @Provides
    @Singleton
    fun filterEngine(@ApplicationContext context: Context): FilterEngineAdapter {
        val cache = java.io.File(context.cacheDir, "filter_rules.txt")
        val source = com.hyperdm.media.filter.RemoteFilterRuleSource(
            url = FILTER_RULES_URL,
            cacheFile = cache,
        )
        return FilterEngineFactory.create(source)
    }

    /**
     * Effective protection level consulted by the navigation guard. The per-tab controller
     * supplies temporary relaxation inside the guard itself; this source adds the durable
     * per-site preference.
     */
    @Provides
    @Singleton
    fun protectionLevelSource(siteControls: SiteControlStore): SiteProtectionLevelSource =
        ProtectionLevelHook(tabProtection = { null }, siteControls = siteControls)

    @Provides
    @Singleton
    fun mediaCatalogRegistry(): MediaCatalogRegistry = MediaCatalogRegistry()

    @Provides
    @Singleton
    fun tabStore(@ApplicationContext context: Context): TabStore =
        FileTabStore(File(context.filesDir, "open_tabs.txt"))

    /**
     * App-wide tab manager. Its scope uses the main dispatcher (not `Main.immediate`) because
     * the scheduler starts loads synchronously from inside the manager's lock; launching on
     * immediate would re-enter the manager before that lock is released.
     */
    @Provides
    @Singleton
    fun tabManager(
        browser: HyperDMBrowser,
        tabStore: TabStore,
        registry: TabRegistry,
    ): TabManager {
        // One budget for both the manager's leases and the factory's pooled sessions, so the
        // real Gecko session count can never exceed maxLiveSessions.
        val limits = TabLimits()
        return TabManager(
            engineFactory = GeckoTabEngineFactory(browser, poolSize = limits.maxLiveSessions),
            tabStore = tabStore,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
            limits = limits,
            registry = registry,
        )
    }

    /** One gate for the browser and the manage screens, so consents cannot be split. */
    @Provides
    @Singleton
    fun privateDownloadGate(registry: TabRegistry): PrivateDownloadGate =
        PrivateDownloadGate(registry)

    @Provides
    @Singleton
    fun browserPreferencesStore(
        @ApplicationContext context: Context,
    ): DataStoreBrowserPreferences = DataStoreBrowserPreferences(context).also { store ->
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                store.load()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: IllegalStateException) {
                // DB closed during shutdown or Robolectric test teardown before startup load finished.
            }
        }
    }

    @Provides
    @Singleton
    fun browserPreferencesProvider(
        store: DataStoreBrowserPreferences,
    ): BrowserPreferencesProvider = store

    @Provides
    @Singleton
    fun browserPreferencesEditor(
        store: DataStoreBrowserPreferences,
    ): BrowserPreferencesEditor = store

    @Provides
    @Singleton
    fun searchPreferencesStore(
        @ApplicationContext context: Context,
    ): DataStoreSearchPreferences = DataStoreSearchPreferences(context)

    @Provides
    @Singleton
    fun searchPreferencesProvider(store: DataStoreSearchPreferences): SearchPreferencesProvider =
        store

    @Provides
    @Singleton
    fun searchPreferencesEditor(
        store: DataStoreSearchPreferences,
    ): SearchPreferencesEditor = store

    @Provides
    @Singleton
    fun detectionPreferencesStore(
        @ApplicationContext context: Context,
    ): DataStoreDetectionPreferences = DataStoreDetectionPreferences(context)

    @Provides
    @Singleton
    fun detectionPreferencesProvider(store: DataStoreDetectionPreferences): DetectionPreferencesProvider =
        store

    @Provides
    @Singleton
    fun detectionPreferencesEditor(store: DataStoreDetectionPreferences): DetectionPreferencesEditor =
        store

    /** Wave 14 reader mode (W14-08/W14-11): one shared controller and TTS session for the UI and tile. */
    @Provides
    @Singleton
    fun readerController(
        @ApplicationContext context: Context,
        db: HyperDatabase,
    ): ReaderController = ReaderController(saveSink = AppReaderSaveSink(context, RoomSavedPageStore(db.savedPageDao())))

    @Provides
    @Singleton
    fun readerTts(@ApplicationContext context: Context): TtsController =
        TtsController(AndroidTextToSpeechEngine(context))

    /**
     * Production Reader extraction port wired through the extension's `"reader"` native port
     * ([com.hyperdm.browser.reader.ReaderPortChannel] / `reader-extract.js` + `reader-host.js`).
     */
    @Provides
    @Singleton
    fun readerExtractionPort(browser: HyperDMBrowser): ReaderExtractionPort =
        com.hyperdm.app.features.reader.ReaderPortExtractionAdapter(browser.readerPortChannel.bridge)
}
