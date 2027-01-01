package com.hyperdm.browser.session

/**
 * Persistence contract for ordinary tab metadata; `:storage` implements this adapter.
 *
 * Only ordinary tabs are ever passed in: private-tab metadata is in-memory only and never
 * reaches a store. See [TabRegistry.persistentMetadata].
 */
interface TabStore {

    suspend fun saveOrdinaryTabs(metadata: List<TabMetadata>)

    suspend fun loadOrdinaryTabs(): List<TabMetadata>

    /**
     * True when [upsertTab] and [deleteTab] are real single-row writes.
     *
     * When this is false the caller keeps using [saveOrdinaryTabs] for every change, so legacy
     * and test implementations keep working unchanged.
     */
    val supportsIncrementalUpdates: Boolean get() = false

    /**
     * Inserts or updates one ordinary tab at [position] in the strip.
     *
     * Only called when [supportsIncrementalUpdates] is true. The default is a no-op so an
     * implementation that does not opt in can never be written to by accident.
     */
    suspend fun upsertTab(metadata: TabMetadata, position: Int = 0, muted: Boolean = false) {
        // No incremental support: the debounced full save covers this change.
    }

    /**
     * Removes one tab row.
     *
     * Only called when [supportsIncrementalUpdates] is true. The default is a no-op.
     */
    suspend fun deleteTab(tabId: String) {
        // No incremental support: the debounced full save covers this change.
    }
}
