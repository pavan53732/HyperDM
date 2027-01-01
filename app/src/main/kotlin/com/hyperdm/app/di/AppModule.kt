package com.hyperdm.app.di

import android.content.Context
import com.hyperdm.app.settings.ai.AiRankingConnectionTester
import com.hyperdm.app.settings.ai.AiRankingTester
import com.hyperdm.app.browser.HttpSuggestFetcher
import com.hyperdm.app.settings.torrent.BuiltInTorrentDefaultTrackers
import com.hyperdm.app.settings.torrent.HttpTrackerListFetcher
import com.hyperdm.app.settings.torrent.SharedPreferencesTorrentSettingsStore
import com.hyperdm.app.settings.torrent.TorrentDefaultTrackers
import com.hyperdm.app.settings.torrent.TorrentSettingsStore
import com.hyperdm.downloads.torrent.TrackerListFetcher
import com.hyperdm.app.features.vault.AndroidBiometricAuthenticator
import com.hyperdm.app.features.vault.AutofillNeverPromptStore
import com.hyperdm.app.features.vault.AutofillPromptVaultPort
import com.hyperdm.app.features.vault.BiometricAuthenticator
import com.hyperdm.app.features.vault.Pbkdf2VaultPinHasher
import com.hyperdm.app.features.vault.SharedPreferencesNeverPromptStore
import com.hyperdm.app.features.vault.SharedPreferencesVaultLockStore
import com.hyperdm.app.features.vault.VaultAutofillPromptVaultPort
import com.hyperdm.app.features.vault.VaultLockManager
import com.hyperdm.app.features.vault.VaultLockStore
import com.hyperdm.app.features.vault.VaultPinHasher
import com.hyperdm.app.features.cloud.CloudPickerDependencies
import com.hyperdm.app.features.cloud.CloudPickerResolverProvider
import com.hyperdm.app.features.linkgrabber.CloudGrabberHook
import com.hyperdm.downloads.cloud.CloudProvider
import com.hyperdm.downloads.cloud.CloudResult
import com.hyperdm.downloads.cloud.CloudTokenProvider
import com.hyperdm.downloads.cloud.DropboxAccessTokenSource
import com.hyperdm.downloads.cloud.DropboxHttpClientPort
import com.hyperdm.downloads.cloud.DropboxResolver
import com.hyperdm.downloads.cloud.MegaHttpClientPort
import com.hyperdm.downloads.cloud.MegaResolver
import com.hyperdm.downloads.cloud.MegaSessionSaver
import com.hyperdm.downloads.cloud.MegaSessionTokenResult
import com.hyperdm.downloads.cloud.MegaSessionTokenSource
import com.hyperdm.storage.cloud.CloudTokenRecord
import com.hyperdm.storage.cloud.CloudTokenStore
import com.hyperdm.app.downloads.AndroidNetworkStatus
import com.hyperdm.app.downloads.torrent.AppTorrentMetainfoSink
import com.hyperdm.app.downloads.torrent.AppTorrentSafAutoPublish
import com.hyperdm.app.downloads.torrent.AppTorrentSafDocuments
import com.hyperdm.app.downloads.torrent.AppTorrentSaveDirectories
import com.hyperdm.app.downloads.torrent.TorrentSafAutoPublish
import com.hyperdm.app.settings.ai.DefaultAiEndpointCaller
import com.hyperdm.app.features.translate.MlKitTranslateEngine
import com.hyperdm.app.features.translate.PageTranslationEnginePort
import com.hyperdm.app.features.translate.SharedPreferencesSiteTranslationPreferences
import com.hyperdm.app.features.translate.TranslateEnginePort
import com.hyperdm.app.features.reader.AndroidTextToSpeechEngine
import com.hyperdm.app.features.reader.AppReaderSaveSink
import com.hyperdm.app.features.reader.ReaderController
import com.hyperdm.app.features.reader.ReaderExtractionPort
import com.hyperdm.app.features.reader.ReaderJsExtractionBridge
import com.hyperdm.app.features.reader.TtsController
import com.hyperdm.app.features.userscripts.EngineUserscriptRuntimePort
import com.hyperdm.app.features.userscripts.StoreUserscriptStoragePort
import com.hyperdm.app.features.userscripts.UserscriptRuntimePort
import com.hyperdm.app.features.userscripts.UserscriptStoragePort
import com.hyperdm.app.sdk.DownloadQueueSdkPort
import com.hyperdm.app.sdk.EngineSdkDownloadGateway
import com.hyperdm.app.sdk.SdkDownloadGateway
import com.hyperdm.browser.userscript.UserscriptEngine
import com.hyperdm.browser.GeckoRuntimeProvider
import com.hyperdm.browser.translate.SiteTranslationPreferences
import dagger.hilt.EntryPoint
import com.hyperdm.browser.translate.ExternalHandoffProvider
import com.hyperdm.browser.translate.MlKitTranslationProvider
import com.hyperdm.browser.translate.TranslationProviderRegistry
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
import com.hyperdm.downloads.torrent.TorrentEngine
import com.hyperdm.downloads.torrent.TorrentEngineAdapter
import com.hyperdm.downloads.torrent.TorrentSafPublisher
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
import com.hyperdm.storage.savedpages.RoomSavedPageStore
import com.hyperdm.app.userscripts.runtime.AppUserscriptUpdateFetcher
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.storage.userscript.RoomUserscriptStore
import com.hyperdm.storage.userscript.SystemUserscriptClock
import com.hyperdm.storage.userscript.UserscriptStore
import com.hyperdm.storage.userscript.UserscriptUpdateRunner
import com.hyperdm.storage.vault.RoomPasswordVaultRepository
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
        @ApplicationContext context: Context,
        runtime: GeckoRuntime,
        siteControls: SiteControlStore,
        filterEngine: FilterEngineAdapter,
        protectionLevel: SiteProtectionLevelSource,
        browserPreferences: BrowserPreferencesProvider,
        translationRegistry: TranslationProviderRegistry,
        translationPreferences: SiteTranslationPreferences,
        userscriptEngine: UserscriptEngine,
        passwordVaultRepository: PasswordVaultRepository,
    ): HyperDMBrowser {
        val filterController = com.hyperdm.app.settings.site.FILTER_MANAGEMENT.get(context)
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

    /**
     * Wave 11 real torrent engine (H3, `com.frostwire:jlibtorrent-android:2.1.3.5`). One
     * process-wide instance backs the Torrent screen; payload files stay in app-private
     * storage and `.torrent` auto-save writes into the SAF folder the user picked.
     */
    @Provides
    @Singleton
    fun torrentEngine(@ApplicationContext context: Context): TorrentEngine =
        TorrentEngineAdapter(
            saveDirectories = AppTorrentSaveDirectories(context),
            metainfoSink = AppTorrentMetainfoSink(context),
        )

    /**
     * Wave 11 SAF payload publish (W11-11 glue): finished jobs whose save folder is a SAF tree
     * are published into that folder once the job reaches COMPLETED.
     */
    @Provides
    @Singleton
    fun torrentSafAutoPublish(@ApplicationContext context: Context): TorrentSafAutoPublish =
        AppTorrentSafAutoPublish(
            directories = AppTorrentSaveDirectories(context),
            publisher = TorrentSafPublisher(AppTorrentSafDocuments(context)),
        )

    /**
     * Wave 12 encrypted cloud token store (W12-02): ciphertext in the app DataStore, key in
     * Android Keystore under a dedicated alias (never the AI-ranking key).
     */
    @Provides
    @Singleton
    fun cloudTokenStore(@ApplicationContext context: Context): CloudTokenStore =
        CloudTokenStore(
            context = context,
            cipher = KeystoreSecretCipher(alias = "hyperdm_cloud_tokens_key"),
        )

    @Provides
    @Singleton
    fun cloudTokenProvider(store: CloudTokenStore): CloudTokenProvider = store

    /**
     * Wave 12 Cloud Picker (W12-07) resolver registry. Dropbox and MEGA (W12-06) are wired to the
     * encrypted token store; Google Drive stays unregistered until an OAuth client id is configured
     * for the build (H4: no live credentials), so those links show the picker's honest
     * unsupported-link state instead of pretending to browse. MEGA uses its session id in
     * [CloudTokenRecord.accessToken] (tokenType "Session"), never an OAuth bearer token.
     */
    @Provides
    @Singleton
    fun cloudPickerDependencies(
        cloudTokenStore: CloudTokenStore,
        http: HttpClient,
    ): CloudPickerDependencies = CloudPickerDependencies(
        CloudPickerResolverProvider { provider ->
            when (provider) {
                CloudProvider.DROPBOX -> DropboxResolver(
                    http = DropboxHttpClientPort(http),
                    tokens = cloudTokenStore,
                    accessTokens = DropboxAccessTokenSource {
                        when (val token = cloudTokenStore.accessToken(CloudProvider.DROPBOX)) {
                            is CloudResult.Success -> token.value.accessToken
                            is CloudResult.Failure -> null
                        }
                    },
                )
                CloudProvider.GOOGLE_DRIVE -> null
                CloudProvider.MEGA -> MegaResolver(
                    http = MegaHttpClientPort(http),
                    tokens = cloudTokenStore,
                    sessionTokens = MegaSessionTokenSource {
                        when (val token = cloudTokenStore.accessToken(CloudProvider.MEGA)) {
                            is CloudResult.Success -> MegaSessionTokenResult.Available(
                                sessionId = token.value.accessToken,
                                expiresAtEpochMillis = token.value.expiresAtEpochMillis,
                            )
                            is CloudResult.Failure -> MegaSessionTokenResult.Unavailable(token.error)
                        }
                    },
                    sessionSaver = MegaSessionSaver { session ->
                        cloudTokenStore.save(
                            CloudTokenRecord(
                                provider = CloudProvider.MEGA,
                                accessToken = session.sessionId,
                                tokenType = "Session",
                                expiresAtEpochMillis = session.expiresAtEpochMillis,
                                obtainedAtEpochMillis = session.obtainedAtEpochMillis,
                                accountLabel = session.accountLabel,
                                extraSecrets = buildMap {
                                    session.userHandle?.let { put("mega.userHandle", it) }
                                },
                            ),
                        )
                    },
                )
            }
        },
    )

    /**
     * Wave 12 Link Grabber cloud expansion (W12-08): the Grabber resolves Drive/Dropbox/MEGA
     * share links through the same resolver registry as the Cloud Picker, so a cloud link pasted
     * into the Grabber becomes selectable downloads with honest non-READY states.
     */
    @Provides
    @Singleton
    fun cloudGrabberHook(cloudPickerDependencies: CloudPickerDependencies): CloudGrabberHook =
        CloudGrabberHook { provider -> cloudPickerDependencies.resolverFor(provider) }

    /**
     * Wave 13 vault lock (W13-03): PIN verifier in private SharedPreferences, biometric prompt
     * through the activity-attached [AndroidBiometricAuthenticator].
     */
    @Provides
    @Singleton
    fun vaultLockStore(@ApplicationContext context: Context): VaultLockStore =
        SharedPreferencesVaultLockStore(context)

    @Provides
    @Singleton
    fun vaultPinHasher(): VaultPinHasher = Pbkdf2VaultPinHasher()

    @Provides
    @Singleton
    fun biometricAuthenticator(
        impl: AndroidBiometricAuthenticator,
    ): BiometricAuthenticator = impl

    @Provides
    @Singleton
    fun vaultLockManager(
        store: VaultLockStore,
        hasher: VaultPinHasher,
        biometric: BiometricAuthenticator,
    ): VaultLockManager = VaultLockManager(
        store = store,
        pinHasher = hasher,
        biometricAuthenticator = biometric,
    )

    /** Wave 11 torrent settings screen ports (W11-08). */
    @Provides
    @Singleton
    fun torrentSettingsStore(@ApplicationContext context: Context): TorrentSettingsStore =
        SharedPreferencesTorrentSettingsStore(context)

    @Provides
    @Singleton
    fun trackerListFetcher(http: HttpClient): TrackerListFetcher = HttpTrackerListFetcher(http)

    @Provides
    @Singleton
    fun torrentDefaultTrackers(): TorrentDefaultTrackers = BuiltInTorrentDefaultTrackers

    /** Wave 14 userscript store (W14-04) and daily update runner (WorkManager entry point). */
    @Provides
    @Singleton
    fun userscriptStore(db: HyperDatabase): UserscriptStore =
        RoomUserscriptStore(db.userscriptDao())

    @Provides
    @Singleton
    fun userscriptUpdateRunner(
        store: UserscriptStore,
        http: HttpClient,
    ): UserscriptUpdateRunner = UserscriptUpdateRunner(
        store = store,
        fetcher = AppUserscriptUpdateFetcher(http),
        clock = SystemUserscriptClock,
    )

    /** Wave 14 userscript runtime engine (W14-03): one instance shared by the browser port bridge and the manager UI. */
    @Provides
    @Singleton
    fun userscriptEngine(): UserscriptEngine = UserscriptEngine()

    @Provides
    @Singleton
    fun userscriptRuntimePort(engine: UserscriptEngine): UserscriptRuntimePort =
        EngineUserscriptRuntimePort(engine)

    @Provides
    @Singleton
    fun userscriptStoragePort(
        store: UserscriptStore,
        updateRunner: UserscriptUpdateRunner,
    ): UserscriptStoragePort = StoreUserscriptStoragePort(store, updateRunner)

    /** Wave 15 SDK transfer gateway (W15-02-GATEWAY): real queue-backed implementation. */
    @Provides
    @Singleton
    fun sdkDownloadGateway(
        repository: DownloadJobRepository,
        queue: DownloadQueue,
        @ApplicationContext context: Context,
    ): SdkDownloadGateway = EngineSdkDownloadGateway(
        repository = repository,
        queue = DownloadQueueSdkPort(queue),
        resultContentAuthority = "${context.packageName}.fileprovider",
    )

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

    /** Wave 13 encrypted password vault (W13-02): dedicated Keystore alias, never shared. */
    @Provides
    @Singleton
    fun passwordVaultRepository(db: HyperDatabase): PasswordVaultRepository =
        RoomPasswordVaultRepository(
            dao = db.vaultDao(),
            cipher = KeystoreSecretCipher(alias = "hyperdm_vault_key"),
        )

    /** Wave 13 save/update prompt ports (W13-08): exact-origin vault writes + suppression store. */
    @Provides
    @Singleton
    fun autofillPromptVaultPort(
        repository: PasswordVaultRepository,
        lockManager: VaultLockManager,
    ): AutofillPromptVaultPort = VaultAutofillPromptVaultPort(repository, lockManager)

    @Provides
    @Singleton
    fun autofillNeverPromptStore(@ApplicationContext context: Context): AutofillNeverPromptStore =
        SharedPreferencesNeverPromptStore(context)
}
