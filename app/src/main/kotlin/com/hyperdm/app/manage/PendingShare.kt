package com.hyperdm.app.manage

import com.hyperdm.app.di.PendingShareHolder
import kotlinx.coroutines.flow.StateFlow

/**
 * One-way holder for a shared/imported link arriving via `ACTION_SEND`.
 *
 * MainActivity accepts the shared text here; the Manage screen consumes it. In-memory only —
 * shared text is never persisted.
 *
 * State now lives in [PendingShareHolder]; this object is a source-compatible facade kept for
 * existing call sites.
 */
object PendingShare {

    @Volatile
    internal var holder: PendingShareHolder = PendingShareHolder()

    val text: StateFlow<String?> get() = holder.text

    fun accept(text: String?) = holder.accept(text)

    fun consume(): String? = holder.consume()

    internal fun resetForTest() {
        holder = PendingShareHolder()
    }
}
