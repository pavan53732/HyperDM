package com.hyperdm.app.browser

import com.hyperdm.app.di.PendingPlayerUrlHolder
import kotlinx.coroutines.flow.StateFlow

/**
 * The URL the overlay video player should open, handed from the browser overflow to the
 * player route without cross-screen ViewModel plumbing. It is consumed on navigation; the
 * raw URL is never logged or persisted.
 *
 * State now lives in [PendingPlayerUrlHolder]; this object is a source-compatible facade kept for
 * existing call sites.
 */
object PendingPlayerUrl {

    @Volatile
    internal var holder: PendingPlayerUrlHolder = PendingPlayerUrlHolder()

    val url: StateFlow<String?> get() = holder.url

    fun set(value: String?) = holder.set(value)

    internal fun resetForTest() {
        holder = PendingPlayerUrlHolder()
    }
}
