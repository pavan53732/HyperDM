package com.hyperdm.app.browser

import com.hyperdm.browser.tabs.TabManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * Bridges the Application's memory-pressure callbacks to the tab manager.
 *
 * The Application must not construct the tab manager (and through it the Gecko runtime) at
 * startup, so it holds no direct reference. The browser screen attaches the live manager
 * weakly; trimming before the browser was opened is a no-op.
 */
object TabMemoryPressure {

    @Volatile
    private var manager: WeakReference<TabManager>? = null

    /**
     * Scope for the heavier critical trim. It uses the main dispatcher because the tab manager
     * mutates its state on the main thread; the work itself is dispatched, never run inline
     * from `onTrimMemory`.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun attach(tabManager: TabManager) {
        manager = WeakReference(tabManager)
    }

    /**
     * Releases renderers of inactive tabs.
     *
     * A non-critical trim only suspends inactive tabs. A [critical] trim additionally drains
     * pooled Gecko sessions, which is the last thing that can be reclaimed without closing
     * tabs the user can see.
     */
    fun trimMemory(critical: Boolean = false) {
        val tabManager = manager?.get() ?: return
        if (critical) {
            scope.launch { tabManager.trimMemory(critical = true) }
        } else {
            tabManager.requestSuspendInactive()
        }
    }
}
