package com.hyperdm.app.browser

import com.hyperdm.app.features.pageresources.PageResourceRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A read-only snapshot of the selected tab's page resources, handed from [BrowserScreen] to the
 * page-resources route without cross-screen ViewModel plumbing. Only host labels and dispositions
 * are stored; raw URLs, credentials and signed parameters never enter this holder.
 */
object PendingPageResources {

    private val _rows = MutableStateFlow<List<PageResourceRow>>(emptyList())
    val rows: StateFlow<List<PageResourceRow>> = _rows.asStateFlow()

    fun set(values: List<PageResourceRow>) {
        _rows.value = values.take(MAX_ROWS)
    }

    private const val MAX_ROWS = 40
}
