package com.hyperdm.app.browser

import com.hyperdm.app.di.PendingOpenUrlHolder
import kotlinx.coroutines.flow.StateFlow

/**
 * A link delivered by `ACTION_VIEW`, handed from [com.hyperdm.app.MainActivity] to the browser
 * screen without touching persisted state. Consumed exactly once.
 *
 * State now lives in [PendingOpenUrlHolder]; this object is a source-compatible facade kept for
 * existing call sites.
 */
object PendingOpenUrl {

    @Volatile
    internal var holder: PendingOpenUrlHolder = PendingOpenUrlHolder()

    val url: StateFlow<String?> get() = holder.url

    fun set(value: String?) = holder.set(value)

    fun consume(): String? = holder.consume()

    internal fun resetForTest() {
        holder = PendingOpenUrlHolder()
    }
}
