package com.hyperdm.browser.manage

/**
 * Durable backing store for [SiteControlStore].
 *
 * The port is synchronous because the store's public API is synchronous. The Room adapter
 * lives in `:storage` and performs disk I/O, so callers should invoke store operations from a
 * background thread where possible. Implementations must be safe to call from whichever thread
 * the store is used on.
 */
interface SiteControlPersistence {

    /** Every persisted per-site control record, in any order. */
    fun loadControls(): List<SiteControlState>

    /** Every persisted trusted-activation popup exception, in any order. */
    fun loadPopupExceptions(): List<SavedPopupException>

    /** Inserts [state], replacing any record with the same site key. */
    fun upsertControl(state: SiteControlState)

    /** Removes the record for [siteKey]; returns true when one existed. */
    fun removeControl(siteKey: String): Boolean

    /** Inserts [exception], replacing an identical source/destination pair. */
    fun upsertPopupException(exception: SavedPopupException)

    /** Removes one exact exception pair; returns true when one existed. */
    fun removePopupException(sourceSite: String, destinationOrigin: String): Boolean
}
