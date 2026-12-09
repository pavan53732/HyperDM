package com.hyperdm.app

import android.app.Application
import android.content.ComponentCallbacks2
import com.hyperdm.app.browser.TabMemoryPressure
import com.hyperdm.downloads.DownloadQueue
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Reconcile jobs interrupted by the previous process death as soon as the app starts,
        // not only when the downloads screen is opened.
        scope.launch { queue.recover() }
        // The Gecko runtime is deliberately not created here: the tab manager is constructed
        // from the browser screen (an Activity), which is where GeckoView expects to start.
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) TabMemoryPressure.trimMemory()
    }
}
