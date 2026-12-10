package com.hyperdm.app.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A link delivered by `ACTION_VIEW`, handed from [com.hyperdm.app.MainActivity] to the browser
 * screen without touching persisted state. Consumed exactly once.
 */
object PendingOpenUrl {

    private val _url = MutableStateFlow<String?>(null)
    val url: StateFlow<String?> = _url.asStateFlow()

    fun set(value: String?) {
        _url.value = value
    }

    fun consume(): String? = _url.value.also { _url.value = null }
}
