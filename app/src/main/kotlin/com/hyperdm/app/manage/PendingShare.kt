package com.hyperdm.app.manage

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One-way holder for a shared/imported link arriving via `ACTION_SEND`.
 *
 * MainActivity accepts the shared text here; the Manage screen consumes it. In-memory only —
 * shared text is never persisted.
 */
object PendingShare {

    private val _text = MutableStateFlow<String?>(null)
    val text: StateFlow<String?> = _text.asStateFlow()

    fun accept(text: String?) {
        if (!text.isNullOrBlank()) _text.value = text.trim()
    }

    fun consume(): String? {
        val t = _text.value
        _text.value = null
        return t
    }
}
