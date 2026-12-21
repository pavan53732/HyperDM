package com.hyperdm.app.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A bounded batch of validated links handed from a feature screen to the browser without
 * touching persisted state. Consumed exactly once; raw URLs never reach a log or diagnostic.
 */
object PendingUrlBurst {

    private val _urls = MutableStateFlow<List<String>>(emptyList())
    val urls: StateFlow<List<String>> = _urls.asStateFlow()

    fun set(values: List<String>) {
        _urls.value = values.distinct().take(MAX_BURST)
    }

    fun consume(): List<String> = _urls.value.also { _urls.value = emptyList() }

    private const val MAX_BURST = 20
}
