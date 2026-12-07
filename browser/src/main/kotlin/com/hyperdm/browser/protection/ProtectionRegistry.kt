package com.hyperdm.browser.protection

import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory registry of per-tab protection controllers.
 *
 * One controller exists per open tab, including private tabs: protection state is
 * never persisted and never leaves this registry. Removing a tab (on tab close)
 * drops its protection state; the registry itself has no persistence surface.
 */
class ProtectionRegistry(
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val controllers = ConcurrentHashMap<String, TabProtectionController>()

    /** Returns the controller for a tab, creating it on first access. */
    fun controller(tabId: String): TabProtectionController =
        controllers.computeIfAbsent(tabId) { TabProtectionController(it, clock) }

    /** Drops a tab's protection state. Returns false when the tab was unknown. */
    fun remove(tabId: String): Boolean {
        val controller = controllers.remove(tabId) ?: return false
        controller.close()
        return true
    }

    /** Drops all protection state (e.g. on browser shutdown). */
    fun clear() {
        controllers.values.forEach { it.close() }
        controllers.clear()
    }

    fun size(): Int = controllers.size

    fun tabIds(): Set<String> = controllers.keys
}
