package com.hyperdm.app

import com.hyperdm.app.di.PendingDestinationHolder
import kotlinx.coroutines.flow.StateFlow

/**
 * A destination requested by an external deep link (for example tapping the download
 * progress notification). Handed from [MainActivity] to the navigation host without touching
 * persisted state. Consumed exactly once.
 *
 * State now lives in [PendingDestinationHolder]; this object is a source-compatible facade kept
 * for existing call sites.
 */
object PendingDestination {

    @Volatile
    internal var holder: PendingDestinationHolder = PendingDestinationHolder()

    val route: StateFlow<String?> get() = holder.route

    fun set(value: String?) = holder.set(value)

    fun consume(): String? = holder.consume()

    internal fun resetForTest() {
        holder = PendingDestinationHolder()
    }
}
