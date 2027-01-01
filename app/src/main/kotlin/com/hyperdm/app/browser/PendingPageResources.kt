package com.hyperdm.app.browser

import com.hyperdm.app.di.PendingPageResourcesHolder
import com.hyperdm.app.features.pageresources.PageResourceRow
import kotlinx.coroutines.flow.StateFlow

/**
 * A read-only snapshot of the selected tab's page resources, handed from [BrowserScreen] to the
 * page-resources route without cross-screen ViewModel plumbing. Only host labels and dispositions
 * are stored; raw URLs, credentials and signed parameters never enter this holder.
 *
 * State now lives in [PendingPageResourcesHolder]; this object is a source-compatible facade kept
 * for existing call sites.
 */
object PendingPageResources {

    @Volatile
    internal var holder: PendingPageResourcesHolder = PendingPageResourcesHolder()

    val rows: StateFlow<List<PageResourceRow>> get() = holder.rows

    fun set(values: List<PageResourceRow>) = holder.set(values)

    internal fun resetForTest() {
        holder = PendingPageResourcesHolder()
    }
}
