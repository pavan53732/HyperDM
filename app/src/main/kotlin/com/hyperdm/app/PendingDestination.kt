package com.hyperdm.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A destination requested by an external deep link (for example tapping the download
 * progress notification). Handed from [MainActivity] to the navigation host without touching
 * persisted state. Consumed exactly once.
 */
object PendingDestination {

    private val _route = MutableStateFlow<String?>(null)
    val route: StateFlow<String?> = _route.asStateFlow()

    fun set(value: String?) {
        _route.value = value
    }

    fun consume(): String? = _route.value.also { _route.value = null }
}
