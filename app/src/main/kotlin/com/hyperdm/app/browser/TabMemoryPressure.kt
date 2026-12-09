package com.hyperdm.app.browser

import com.hyperdm.browser.tabs.TabManager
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

    fun attach(tabManager: TabManager) {
        manager = WeakReference(tabManager)
    }

    /** Releases renderers of inactive tabs on the manager's own main-thread scope. */
    fun trimMemory() {
        manager?.get()?.requestSuspendInactive()
    }
}
