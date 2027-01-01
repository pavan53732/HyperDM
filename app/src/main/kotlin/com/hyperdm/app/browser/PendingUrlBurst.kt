package com.hyperdm.app.browser

import com.hyperdm.app.di.PendingUrlBurstHolder
import kotlinx.coroutines.flow.StateFlow

/**
 * A bounded batch of validated links handed from a feature screen to the browser without
 * touching persisted state. Consumed exactly once; raw URLs never reach a log or diagnostic.
 *
 * State now lives in [PendingUrlBurstHolder]; this object is a source-compatible facade kept for
 * existing call sites.
 */
object PendingUrlBurst {

    @Volatile
    internal var holder: PendingUrlBurstHolder = PendingUrlBurstHolder()

    val urls: StateFlow<List<String>> get() = holder.urls

    fun set(values: List<String>) = holder.set(values)

    fun consume(): List<String> = holder.consume()

    internal fun resetForTest() {
        holder = PendingUrlBurstHolder()
    }
}
