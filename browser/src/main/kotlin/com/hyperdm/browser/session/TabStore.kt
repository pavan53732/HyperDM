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
}
