package com.hyperdm.app.features.browserdata

import android.app.Application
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.browser.manage.HistoryPersistence
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.StorageController
import javax.inject.Inject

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
    private val persistence: HistoryPersistence,
    private val runtime: GeckoRuntime,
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
                runCatching { persistence.clear() }
                    .onSuccess { cleared += ClearKind.HISTORY }
                    .onFailure { error = it.message }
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
                runCatching { runtime.storageController.clearData(flags) }
                    .onSuccess { cleared += geckoKinds }
                    .onFailure { error = it.message }
            }

            _outcome.value = ClearOutcome(cleared, error)
            _running.value = false
        }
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
                        text = "Clear browsing data",
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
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
                        text = kind.label(),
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
                Icon(Icons.Filled.DeleteForever, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(text = "Clear", modifier = Modifier.padding(start = 10.dp))
            }

            outcome?.let { result ->
                val clearedLabel = if (result.cleared.isEmpty()) {
                    "Nothing was cleared"
                } else {
                    "Cleared: " + result.cleared.joinToString(", ") { it.label() }
                }
                val message = buildString {
                    append(clearedLabel)
                    result.error?.let { append("\nError: ").append(it) }
                }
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
                    Text("Clearing…", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    if (confirmOpen) {
        AlertDialog(
            onDismissRequest = { confirmOpen = false },
            title = { Text("Clear browsing data?") },
            text = { Text("This removes the selected data from this device. This cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmOpen = false
                        viewModel.clearAll()
                    },
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmOpen = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

private fun ClearKind.label(): String = when (this) {
    ClearKind.HISTORY -> "Browsing history"
    ClearKind.COOKIES -> "Cookies and site data"
    ClearKind.CACHE -> "Cached images and files"
    ClearKind.SITE_DATA -> "Site settings and permissions"
}
