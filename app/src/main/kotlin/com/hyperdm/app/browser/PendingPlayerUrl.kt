package com.hyperdm.app.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The URL the overlay video player should open, handed from the browser overflow to the
 * player route without cross-screen ViewModel plumbing. It is consumed on navigation; the
 * raw URL is never logged or persisted.
 */
object PendingPlayerUrl {

    private val _url = MutableStateFlow<String?>(null)
    val url: StateFlow<String?> = _url.asStateFlow()

    fun set(value: String?) {
        _url.value = value
    }
}
