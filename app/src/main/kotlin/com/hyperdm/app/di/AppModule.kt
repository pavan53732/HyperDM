package com.hyperdm.app.di

import android.content.Context
import com.hyperdm.app.settings.ai.AiRankingConnectionTester
import com.hyperdm.app.settings.ai.AiRankingTester
import com.hyperdm.app.downloads.AndroidNetworkStatus
import com.hyperdm.app.settings.ai.DefaultAiEndpointCaller
import com.hyperdm.browser.GeckoRuntimeProvider
import com.hyperdm.browser.HyperDMBrowser
import com.hyperdm.browser.manage.BookmarkPersistence
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.manage.HistoryPersistence
import com.hyperdm.browser.session.TabRegistry
import com.hyperdm.browser.session.TabStore
import com.hyperdm.browser.tabs.GeckoTabEngineFactory
import com.hyperdm.browser.tabs.TabLimits
import com.hyperdm.browser.tabs.TabManager
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.preferences.AiRankingPreferencesProvider
import com.hyperdm.core.preferences.CredentialFingerprinter
import com.hyperdm.downloads.DirectTransfer
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.NetworkStatus
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.downloads.TransferPreferencesEditor
import com.hyperdm.downloads.TransferPreferencesProvider
import com.hyperdm.media.MediaCatalogRegistry
import com.hyperdm.storage.database.HyperDatabase
import com.hyperdm.storage.database.RoomBookmarkRepository
import com.hyperdm.storage.database.RoomDownloadJobRepository
import com.hyperdm.storage.database.RoomHistoryRepository
import com.hyperdm.storage.database.RoomSiteControlRepository
import com.hyperdm.storage.files.RoutingOutputPublisher
import com.hyperdm.storage.tabs.FileTabStore
import com.hyperdm.storage.preferences.DataStoreAiRankingPreferences
import com.hyperdm.storage.preferences.DataStoreTransferPreferences
import com.hyperdm.storage.security.KeystoreSecretCipher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.mozilla.geckoview.GeckoRuntime
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun httpClient(): HttpClient = HttpClient()

    @Provides
    @Singleton
    fun geckoRuntime(@ApplicationContext context: Context): GeckoRuntime =
        GeckoRuntimeProvider.get(context)

    @Provides
    @Singleton
    fun hyperDMBrowser(runtime: GeckoRuntime): HyperDMBrowser =
        HyperDMBrowser(runtime).also { it.start() }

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
    fun siteControlStore(db: HyperDatabase): SiteControlStore =
        SiteControlStore(RoomSiteControlRepository(db.siteControlDao()))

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
    fun directTransfer(http: HttpClient): DirectTransfer = DirectTransfer(http)

    @Provides
    @Singleton
    fun downloadQueue(
        repo: DownloadJobRepository,
        publisher: OutputPublisher,
        transfer: DirectTransfer,
        prefs: TransferPreferencesProvider,
        networkStatus: NetworkStatus,
        @ApplicationContext context: Context,
    ): DownloadQueue {
        val tempDir = File(context.filesDir, "downloads_tmp").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return DownloadQueue(repo, publisher, transfer, prefs, tempDir, scope, networkStatus = networkStatus)
    }
}