package com.hyperdm.app.di

import android.content.Context
import com.hyperdm.app.downloads.AndroidNetworkStatus
import com.hyperdm.app.downloads.torrent.AppTorrentMetainfoSink
import com.hyperdm.app.downloads.torrent.AppTorrentSafAutoPublish
import com.hyperdm.app.downloads.torrent.AppTorrentSafDocuments
import com.hyperdm.app.downloads.torrent.AppTorrentSaveDirectories
import com.hyperdm.app.downloads.torrent.TorrentSafAutoPublish
import com.hyperdm.app.sdk.DownloadQueueSdkPort
import com.hyperdm.app.sdk.EngineSdkDownloadGateway
import com.hyperdm.app.sdk.SdkDownloadGateway
import com.hyperdm.app.settings.torrent.BuiltInTorrentDefaultTrackers
import com.hyperdm.app.settings.torrent.HttpTrackerListFetcher
import com.hyperdm.app.settings.torrent.SharedPreferencesTorrentSettingsStore
import com.hyperdm.app.settings.torrent.TorrentDefaultTrackers
import com.hyperdm.app.settings.torrent.TorrentSettingsStore
import com.hyperdm.core.network.HttpClient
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
import com.hyperdm.downloads.torrent.TrackerListFetcher
import com.hyperdm.storage.files.RoutingOutputPublisher
import com.hyperdm.storage.preferences.DataStoreTransferPreferences
import com.hyperdm.storage.preferences.FileDownloadDiagnostics
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DownloadsModule {

    @Provides
    @Singleton
    fun downloadDiagnostics(@ApplicationContext context: Context): DownloadDiagnostics =
        FileDownloadDiagnostics(context)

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
        val globalSegmentSemaphore = kotlinx.coroutines.sync.Semaphore(DownloadQueue.GLOBAL_MAX_SEGMENTS)
        return DownloadQueue(
            repo, publisher, transfer, prefs, tempDir, scope,
            networkStatus = networkStatus,
            diagnostics = diagnostics,
            globalSegmentSemaphore = globalSegmentSemaphore,
            remuxHook = { job, plan, target, onProgress ->
                // Reuses the shared client so the manifest probe keeps the job's authorized
                // headers and referrer instead of starting an unauthenticated bare client.
                com.hyperdm.app.downloads.remuxSegments(http, mediaAssembler, job, target, onProgress)
            },
            manifestTransferHook = { job, target, onProgress ->
                com.hyperdm.app.downloads.assembleManifestStream(
                    http, job, target, onProgress, prefs, globalSegmentSemaphore,
                )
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
}
