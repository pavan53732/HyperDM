package com.hyperdm.app.di

import android.content.Context
import com.hyperdm.browser.manage.BookmarkPersistence
import com.hyperdm.browser.manage.HistoryPersistence
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.storage.database.HyperDatabase
import com.hyperdm.storage.database.RoomBookmarkRepository
import com.hyperdm.storage.database.RoomDownloadJobRepository
import com.hyperdm.storage.database.RoomHistoryRepository
import com.hyperdm.storage.database.RoomSiteControlRepository
import com.hyperdm.storage.security.KeystoreSecretCipher
import com.hyperdm.storage.torrent.RoomTorrentJobRepository
import com.hyperdm.storage.torrent.TorrentJobRepository
import com.hyperdm.storage.userscript.RoomUserscriptStore
import com.hyperdm.storage.userscript.UserscriptStore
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
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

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

    /**
     * Wave 11 torrent job persistence (W11-05). Backs [TorrentPersistenceCoordinator], which
     * mirrors the live engine job list here and re-registers these rows after process death.
     */
    @Provides
    @Singleton
    fun torrentJobRepository(db: HyperDatabase): TorrentJobRepository =
        RoomTorrentJobRepository(db.torrentDao())

    /** Wave 13 encrypted password vault (W13-02): dedicated Keystore alias, never shared. */
    @Provides
    @Singleton
    fun vaultKeyHealthPort(
        @ApplicationContext context: Context,
        db: HyperDatabase,
    ): com.hyperdm.app.features.vault.AndroidVaultKeyHealthPort =
        com.hyperdm.app.features.vault.AndroidVaultKeyHealthPort(context, db.vaultDao())

    @Provides
    @Singleton
    fun passwordVaultRepository(
        db: HyperDatabase,
        keyHealth: com.hyperdm.app.features.vault.AndroidVaultKeyHealthPort,
    ): PasswordVaultRepository =
        RoomPasswordVaultRepository(
            dao = db.vaultDao(),
            cipher = keyHealth.activeCipher(),
        )

    /** Wave 14 userscript store (W14-04) and daily update runner (WorkManager entry point). */
    @Provides
    @Singleton
    fun userscriptStore(db: HyperDatabase): UserscriptStore =
        RoomUserscriptStore(db.userscriptDao())

    /**
     * Wave 2 durable tab metadata store. Private tabs are filtered out inside the store, so
     * nothing private can reach the table through this binding.
     */
    @Provides
    @Singleton
    fun roomTabStore(db: HyperDatabase): com.hyperdm.storage.tabs.RoomTabStore =
        com.hyperdm.storage.tabs.RoomTabStore(db.tabPersistenceDao())

    /** Wave 2 per-tab media cache, sharing the tab persistence DAO with [roomTabStore]. */
    @Provides
    @Singleton
    fun roomTabMediaCache(db: HyperDatabase): com.hyperdm.storage.tabs.RoomTabMediaCache =
        com.hyperdm.storage.tabs.RoomTabMediaCache(db.tabPersistenceDao())
}
