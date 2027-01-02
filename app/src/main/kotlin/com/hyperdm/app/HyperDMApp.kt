package com.hyperdm.app

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import com.hyperdm.app.browser.TabMemoryPressure
import com.hyperdm.app.diagnostics.CrashReportStore
import com.hyperdm.app.downloads.DownloadForegroundService
import com.hyperdm.app.downloads.torrent.TorrentPersistenceCoordinator
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.downloads.DownloadQueue
import com.hyperdm.storage.preferences.DataStoreDetectionPreferences
import com.hyperdm.storage.preferences.DataStoreSearchPreferences
import com.hyperdm.storage.preferences.DataStoreTransferPreferences
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class HyperDMApp : Application() {

    @Inject
    lateinit var queue: DownloadQueue

    @Inject
    lateinit var transferPreferences: DataStoreTransferPreferences

    @Inject
    lateinit var searchPreferences: DataStoreSearchPreferences

    @Inject
    lateinit var detectionPreferences: DataStoreDetectionPreferences

    @Inject
    lateinit var siteControls: SiteControlStore

    @Inject
    lateinit var torrentPersistence: TorrentPersistenceCoordinator

    @Inject
    lateinit var torrentSettingsStore: com.hyperdm.app.settings.torrent.TorrentSettingsStore

    @Inject
    lateinit var torrentEngine: com.hyperdm.downloads.torrent.TorrentEngine

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Resumed activities; a background app may not start a foreground service on Android 12+. */
    private var resumedActivities = 0

    override fun onCreate() {
        super.onCreate()
        // Installed first so a crash during the startup hydration below is still captured.
        CrashReportStore.install(this, BuildConfig.VERSION_NAME)
        // Startup I/O stays off the main thread: the site-control store and the preference
        // cache are hydrated here, then interrupted jobs are reconciled.
        scope.launch {
            runCatching { siteControls.load() }
            runCatching {
                transferPreferences.load()
                queue.reloadPreferences()
            }
            runCatching { searchPreferences.load() }
            runCatching { detectionPreferences.load() }
            // Recovery still runs if hydration failed.
            runCatching { queue.recover() }
            // Torrent jobs survive process death: re-register the persisted jobs with the
            // engine first, then keep the database in sync with the engine's live job list.
            runCatching { torrentPersistence.restore() }
            runCatching {
                val snapshot = torrentSettingsStore.load()
                torrentEngine.applyIpFilter(
                    if (snapshot.ipFilterEnabled) snapshot.ipFilterRules else emptyList(),
                )
            }
            torrentPersistence.startObserving(scope)
        }
        registerActivityLifecycleCallbacks(ResumeTracking())
        registerNetworkCallback()
        // The Gecko runtime is deliberately not created here: the tab manager is constructed
        // from the browser screen (an Activity), which is where GeckoView expects to start.
    }

    /** Lets Wi-Fi-only transfers start as soon as an unmetered network becomes available. */
    private fun registerNetworkCallback() {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = resumeWaitingTransfers()

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) = resumeWaitingTransfers()
        })
    }

    /**
     * Starts jobs parked by the Wi-Fi-only preference, but only while an activity is visible:
     * starting a foreground service from the background is not allowed, and the transfer would
     * otherwise run without its progress notification.
     */
    private fun resumeWaitingTransfers() {
        if (resumedActivities == 0) return
        scope.launch {
            queue.onNetworkChanged()
            if (queue.activeCount.value > 0) {
                runCatching { DownloadForegroundService.start(this@HyperDMApp) }
            }
        }
    }

    private inner class ResumeTracking : ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            resumedActivities++
            resumeWaitingTransfers()
        }

        override fun onActivityPaused(activity: Activity) {
            resumedActivities = (resumedActivities - 1).coerceAtLeast(0)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            // The level constants are not ordered by severity: TRIM_MEMORY_UI_HIDDEN (20) is
            // numerically above TRIM_MEMORY_RUNNING_CRITICAL (15) but only means the UI went
            // away. Compare against the critical/moderate constants explicitly so ordinary
            // app-switching suspends inactive tabs without draining the whole renderer pool.
            TabMemoryPressure.trimMemory(
                critical = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            )
        }
    }
}
