package com.hyperdm.app.di

import android.content.Context
import com.hyperdm.app.settings.ai.AiRankingConnectionTester
import com.hyperdm.app.settings.ai.AiRankingTester
import com.hyperdm.app.browser.HttpSuggestFetcher
import com.hyperdm.app.downloads.AndroidNetworkStatus
import com.hyperdm.app.settings.ai.DefaultAiEndpointCaller
import com.hyperdm.browser.GeckoRuntimeProvider
import com.hyperdm.browser.HyperDMBrowser
import com.hyperdm.browser.chrome.BrowserPreferencesEditor
import com.hyperdm.browser.chrome.BrowserPreferencesProvider
import com.hyperdm.browser.chrome.resolveDesktopMode
import com.hyperdm.browser.manage.BookmarkPersistence
import com.hyperdm.browser.manage.ProtectionLevelHook
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.manage.SiteProtectionLevelSource
import com.hyperdm.browser.manage.HistoryPersistence
import com.hyperdm.browser.manage.PrivateDownloadGate
import com.hyperdm.browser.protection.SiteKey
import com.hyperdm.browser.search.SearchPreferencesEditor
import com.hyperdm.browser.search.SearchPreferencesProvider
import com.hyperdm.media.detection.DetectionPreferencesEditor
import com.hyperdm.media.detection.DetectionPreferencesProvider
import com.hyperdm.browser.search.SuggestFetcher
import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.browser.session.TabStore
import com.hyperdm.browser.tabs.GeckoTabEngineFactory
import com.hyperdm.browser.tabs.TabLimits
import com.hyperdm.browser.tabs.TabManager
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.preferences.AiRankingPreferencesProvider
import com.hyperdm.core.preferences.CredentialFingerprinter
import com.hyperdm.downloads.DirectTransfer
import com.hyperdm.downloads.DownloadDiagnostics
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.NetworkStatus
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.downloads.TransferPreferencesEditor
import com.hyperdm.downloads.TransferPreferencesProvider
import com.hyperdm.media.MediaCatalogRegistry
import com.hyperdm.media.filter.FilterEngineAdapter
import com.hyperdm.media.filter.FilterEngineFactory
import com.hyperdm.storage.database.HyperDatabase
import com.hyperdm.storage.database.RoomBookmarkRepository
import com.hyperdm.storage.database.RoomDownloadJobRepository
import com.hyperdm.storage.database.RoomHistoryRepository
import com.hyperdm.storage.database.RoomSiteControlRepository
import com.hyperdm.storage.files.RoutingOutputPublisher
import com.hyperdm.storage.tabs.FileTabStore
import com.hyperdm.storage.preferences.DataStoreAiRankingPreferences
import com.hyperdm.storage.preferences.DataStoreBrowserPreferences
import com.hyperdm.storage.preferences.DataStoreDetectionPreferences
import com.hyperdm.storage.preferences.DataStoreSearchPreferences
import com.hyperdm.storage.preferences.DataStoreTransferPreferences
import com.hyperdm.storage.preferences.FileDownloadDiagnostics
import com.hyperdm.storage.security.KeystoreSecretCipher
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

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    // No remote rule-list endpoint is configured. The previous value pointed at a GitHub
    // repository that does not exist, so every startup fired a guaranteed-404 request and
    // silently fell back to the synthetic ruleset. An empty default means the bundled
    // synthetic ruleset is used deliberately and no network call is made until a verified
    // list URL is configured here.
    private const val FILTER_RULES_URL = ""

    @Provides
    @Singleton
    fun httpClient(): HttpClient = HttpClient()

    @Provides
    @Singleton
    fun downloadDiagnostics(@ApplicationContext context: Context): DownloadDiagnostics =
        FileDownloadDiagnostics(context)

    @Provides
    @Singleton
    fun geckoRuntime(@ApplicationContext context: Context): GeckoRuntime =
        GeckoRuntimeProvider.get(context)

    @Provides
    @Singleton
    fun hyperDMBrowser(
        runtime: GeckoRuntime,
        siteControls: SiteControlStore,
        filterEngine: FilterEngineAdapter,
        protectionLevel: SiteProtectionLevelSource,
        browserPreferences: BrowserPreferencesProvider,
    ): HyperDMBrowser = HyperDMBrowser(
        runtime = runtime,
        adRules = filterEngine,
        navigationAdRules = filterEngine,
        popupExceptionAllowed = { sourceSite, destinationOrigin ->
            siteControls.isPopupExceptionAllowed(SiteKey(sourceSite), destinationOrigin)
        },
        protectionLevel = protectionLevel,
        desktopModeForUrl = { url -> resolveDesktopMode(url, browserPreferences.current()) },
    ).also { it.start() }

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

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): HyperDatabase = HyperDatabase.create(context)

    @Provides
    @Singleton
    fun siteControlStore(db: HyperDatabase): SiteControlStore {
        val store = SiteControlStore(RoomSiteControlRepository(db.siteControlDao()))
        // The Room adapter does disk I/O through a blocking bridge: load persisted
        // overrides and popup exceptions off the main thread at startup. Reads merge
        // into memory, so a later screen refresh sees them.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                store.load()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: IllegalStateException) {
                // DB closed during shutdown or Robolectric test teardown before startup load finished.
            }
        }
        return store
    }

    /** One gate for the browser and the manage screens, so consents cannot be split. */
    @Provides
    @Singleton
    fun privateDownloadGate(registry: TabRegistry): PrivateDownloadGate =
        PrivateDownloadGate(registry)

    @Provides
    @Singleton
    fun bookmarkPersistence(db: HyperDatabase): BookmarkPersistence =
        RoomBookmarkRepository(db.bookmarkDao())

    @Provides
    @Singleton
    fun historyPersistence(db: HyperDatabase): HistoryPersistence =
        RoomHistoryRepository(db.historyDao())

    @Provides
    @Singleton
    fun downloadJobRepository(db: HyperDatabase): DownloadJobRepository =
        RoomDownloadJobRepository(db.downloadJobDao())

    @Provides
    @Singleton
    fun outputPublisher(@ApplicationContext context: Context): OutputPublisher =
        RoutingOutputPublisher(context)

    @Provides
    @Singleton
    fun transferPreferencesStore(
        @ApplicationContext context: Context,
    ): DataStoreTransferPreferences = DataStoreTransferPreferences(context)

    @Provides
    @Singleton
    fun transferPreferences(store: DataStoreTransferPreferences): TransferPreferencesProvider =
        store

    @Provides
    @Singleton
    fun transferPreferencesEditor(store: DataStoreTransferPreferences): TransferPreferencesEditor =
        store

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
    fun searchPreferencesEditor(store: DataStoreSearchPreferences): SearchPreferencesEditor =
        store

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

    @Provides
    @Singleton
    fun suggestFetcher(http: HttpClient): SuggestFetcher = HttpSuggestFetcher(http)

    @Provides
    @Singleton
    fun networkStatus(@ApplicationContext context: Context): NetworkStatus =
        AndroidNetworkStatus(context)

    @Provides
    @Singleton
    fun aiRankingStore(@ApplicationContext context: Context): DataStoreAiRankingPreferences =
        DataStoreAiRankingPreferences(context, KeystoreSecretCipher())

    @Provides
    @Singleton
    fun aiRankingPreferences(store: DataStoreAiRankingPreferences): AiRankingPreferencesProvider = store

    @Provides
    @Singleton
    fun aiRankingFingerprinter(store: DataStoreAiRankingPreferences): CredentialFingerprinter =
        store.fingerprinter

    @Provides
    @Singleton
    fun aiRankingTester(http: HttpClient): AiRankingTester =
        AiRankingConnectionTester(caller = DefaultAiEndpointCaller(http))

    @Provides
    @Singleton
    fun directTransfer(http: HttpClient, prefs: TransferPreferencesProvider): DirectTransfer =
        DirectTransfer(http, prefs)

    /** Lossless sample-copy remuxer for completed HLS/DASH segmented transfers. */
    @Provides
    @Singleton
    fun mediaAssembler(): com.hyperdm.media.output.MediaAssembler =
        com.hyperdm.media.output.MediaMuxerAssembler()

    @Provides
    @Singleton
    fun downloadQueue(
        repo: DownloadJobRepository,
        publisher: OutputPublisher,
        transfer: DirectTransfer,
        mediaAssembler: com.hyperdm.media.output.MediaAssembler,
        http: HttpClient,
        prefs: TransferPreferencesProvider,
        diagnostics: DownloadDiagnostics,
        networkStatus: NetworkStatus,
        postCompletion: com.hyperdm.app.downloads.DownloadPostCompletion,
        @ApplicationContext context: Context,
    ): DownloadQueue {
        val tempDir = File(context.filesDir, "downloads_tmp").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return DownloadQueue(
            repo, publisher, transfer, prefs, tempDir, scope,
            networkStatus = networkStatus,
            diagnostics = diagnostics,
            remuxHook = { job, plan, target, onProgress ->
                // Reuses the shared client so the manifest probe keeps the job's authorized
                // headers and referrer instead of starting an unauthenticated bare client.
                com.hyperdm.app.downloads.remuxSegments(http, mediaAssembler, job, target, onProgress)
            },
            manifestTransferHook = { job, target, onProgress ->
                com.hyperdm.app.downloads.assembleManifestStream(http, job, target, onProgress, prefs)
            },
            onCompleted = { job ->
                // Post-completion automation (2.19.5): move, rename, map extension, remove link.
                val removeLink = postCompletion.handle(job)
                if (removeLink) repo.remove(job.id)
            },
        )
    }
}