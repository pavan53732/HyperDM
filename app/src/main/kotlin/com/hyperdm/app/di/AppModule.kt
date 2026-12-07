package com.hyperdm.app.di

import android.content.Context
import com.hyperdm.app.settings.ai.AiRankingConnectionTester
import com.hyperdm.app.settings.ai.AiRankingTester
import com.hyperdm.app.settings.ai.DefaultAiEndpointCaller
import com.hyperdm.browser.GeckoRuntimeProvider
import com.hyperdm.browser.HyperDMBrowser
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.preferences.AiRankingPreferencesProvider
import com.hyperdm.core.preferences.CredentialFingerprinter
import com.hyperdm.downloads.DirectTransfer
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.downloads.OutputPublisher
import com.hyperdm.downloads.TransferPreferencesProvider
import com.hyperdm.media.MediaCatalog
import com.hyperdm.storage.database.HyperDatabase
import com.hyperdm.storage.database.RoomDownloadJobRepository
import com.hyperdm.storage.files.MediaStorePublisher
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
    fun mediaCatalog(): MediaCatalog = MediaCatalog()

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): HyperDatabase = HyperDatabase.create(context)

    @Provides
    @Singleton
    fun downloadJobRepository(db: HyperDatabase): DownloadJobRepository =
        RoomDownloadJobRepository(db.downloadJobDao())

    @Provides
    @Singleton
    fun outputPublisher(@ApplicationContext context: Context): OutputPublisher =
        MediaStorePublisher(context)

    @Provides
    @Singleton
    fun transferPreferences(@ApplicationContext context: Context): TransferPreferencesProvider =
        DataStoreTransferPreferences(context)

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
        @ApplicationContext context: Context,
    ): DownloadQueue {
        val tempDir = File(context.filesDir, "downloads_tmp").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return DownloadQueue(repo, publisher, transfer, prefs, tempDir, scope)
    }
}