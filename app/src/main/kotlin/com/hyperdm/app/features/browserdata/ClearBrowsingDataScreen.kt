package com.hyperdm.app.features.browserdata

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.browser.manage.BrowserHistory
import com.hyperdm.browser.tabs.GeckoTabEngine
import com.hyperdm.browser.tabs.TabManager
import com.hyperdm.media.MediaCatalogRegistry
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.StorageController
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What the user can clear; each maps to a real store or a Gecko clearing flag. */
enum class ClearKind {
    HISTORY,
    COOKIES,
    CACHE,
    SITE_DATA,
}

/** What actually happened: kinds cleared (or attempted) and an optional error message. */
data class ClearOutcome(
    val cleared: List<ClearKind>,
    val error: String?,
)

@HiltViewModel
class ClearBrowsingDataViewModel @Inject constructor(
    application: Application,
    private val history: BrowserHistory,
    private val runtime: GeckoRuntime,
    private val catalogs: MediaCatalogRegistry,
    private val tabManager: TabManager,
) : AndroidViewModel(application) {

    private val _kinds = MutableStateFlow(
        setOf(ClearKind.HISTORY, ClearKind.COOKIES, ClearKind.CACHE, ClearKind.SITE_DATA),
    )
    val kinds: StateFlow<Set<ClearKind>> = _kinds.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _outcome = MutableStateFlow<ClearOutcome?>(null)
    val outcome: StateFlow<ClearOutcome?> = _outcome.asStateFlow()

    fun toggle(kind: ClearKind) {
        val current = _kinds.value
        _kinds.value = if (kind in current) current - kind else current + kind
    }

    /** Clears the selected kinds against the real stores. */
    fun clearAll() {
        viewModelScope.launch {
            _running.value = true
            val chosen = _kinds.value
            val cleared = mutableListOf<ClearKind>()
            var error: String? = null

            if (ClearKind.HISTORY in chosen) {
                try {
                    // BrowserHistory mirrors every mutation to Room, whose adapter bridges
                    // to suspend DAO calls: clear off the main thread.
                    withContext(Dispatchers.Default) { history.clear() }
                    // The recorded list is gone; also drop each live session's in-memory
                    // back/forward stack so Back cannot resurrect a cleared visit.
                    withContext(Dispatchers.Main) {
                        tabManager.entries.value.forEach { entry ->
                            (tabManager.engineFor(entry.tabId) as? GeckoTabEngine)
                                ?.session
                                ?.purgeHistory()
                        }
                    }
                    cleared += ClearKind.HISTORY
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    error = e.message
                }
            }

            val geckoKinds = chosen.filter { it != ClearKind.HISTORY }
            if (geckoKinds.isNotEmpty()) {
                var flags = 0L
                if (ClearKind.COOKIES in chosen) {
                    flags = flags or StorageController.ClearFlags.COOKIES
                }
                if (ClearKind.CACHE in chosen) {
                    flags = flags or StorageController.ClearFlags.NETWORK_CACHE or
                        StorageController.ClearFlags.IMAGE_CACHE
                }
                if (ClearKind.SITE_DATA in chosen) {
                    flags = flags or StorageController.ClearFlags.DOM_STORAGES or
                        StorageController.ClearFlags.AUTH_SESSIONS or
                        StorageController.ClearFlags.PERMISSIONS or
                        StorageController.ClearFlags.SITE_SETTINGS or
                        StorageController.ClearFlags.SITE_DATA
                }
                try {
                    runtime.storageController.clearData(flags).awaitValue()
                    cleared += geckoKinds
                    // Cached/site data can invalidate the media the catalogs still hold.
                    catalogs.prune(emptySet())
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    error = e.message
                }
            }

            _outcome.value = ClearOutcome(cleared, error)
            _running.value = false
        }
    }

    private suspend fun <T> GeckoResult<T>.awaitValue(): T? = suspendCancellableCoroutine { cont ->
        accept(
            { value -> if (cont.isActive) cont.resume(value) },
            { cause ->
                if (cont.isActive) {
                    cont.resumeWithException(
                        cause ?: IllegalStateException("Gecko operation failed without a cause"),
                    )
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClearBrowsingDataScreen(
    onBack: () -> Unit,
    viewModel: ClearBrowsingDataViewModel = hiltViewModel(),
) {
    val kinds by viewModel.kinds.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    val outcome by viewModel.outcome.collectAsStateWithLifecycle()
    var confirmOpen by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.clear_data_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.browserdata_back),
                            tint = HyperDMSemanticColors.onToolbar,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            ClearKind.entries.forEach { kind ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = kind in kinds,
                        onCheckedChange = { viewModel.toggle(kind) },
                    )
                    Text(
                        text = stringResource(kind.labelRes()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            Button(
                onClick = { confirmOpen = true },
                enabled = kinds.isNotEmpty() && !running,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    Icons.Filled.DeleteForever,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.clear_data_clear),
                    modifier = Modifier.padding(start = 10.dp),
                )
            }

            outcome?.let { result ->
                val labels = mutableListOf<String>()
                result.cleared.forEach { labels += stringResource(it.labelRes()) }
                val clearedLabel = if (labels.isEmpty()) {
                    stringResource(R.string.clear_data_nothing)
                } else {
                    stringResource(R.string.clear_data_cleared, labels.joinToString(", "))
                }
                val message = result.error?.let { reason ->
                    clearedLabel + "\n" + stringResource(R.string.clear_data_error, reason)
                } ?: clearedLabel
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (result.error == null) {
                        HyperDMSemanticColors.success
                    } else {
                        HyperDMSemanticColors.error
                    },
                )
            }

            if (running) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.clear_data_running),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }

    if (confirmOpen) {
        AlertDialog(
            onDismissRequest = { confirmOpen = false },
            title = { Text(stringResource(R.string.clear_data_confirm_title)) },
            text = { Text(stringResource(R.string.clear_data_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmOpen = false
                        viewModel.clearAll()
                    },
                ) {
                    Text(stringResource(R.string.clear_data_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmOpen = false }) {
                    Text(stringResource(R.string.browserdata_cancel))
                }
            },
        )
    }
}

@StringRes
private fun ClearKind.labelRes(): Int = when (this) {
    ClearKind.HISTORY -> R.string.clear_data_history
    ClearKind.COOKIES -> R.string.clear_data_cookies
    ClearKind.CACHE -> R.string.clear_data_cache
    ClearKind.SITE_DATA -> R.string.clear_data_site_data
}
