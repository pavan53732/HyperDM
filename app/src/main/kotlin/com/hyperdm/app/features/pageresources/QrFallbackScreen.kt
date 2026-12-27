package com.hyperdm.app.features.pageresources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors

/**
 * Honest fallback for the browser overflow's "Scan QR code" item (decision H5).
 *
 * This build ships no camera or QR dependency, so the user pastes the link a QR code would have
 * encoded; the screen says so. Parsing lives in [parseQrLink] and the state transitions live in
 * [QrFallbackStates], both pure and JVM-testable. The raw input is held only in local UI state
 * and is **never logged**. [onOpenUrl] receives a normalized http(s) URL: surrounding whitespace
 * trimmed, invisible formatting characters removed, credentials and fragment dropped.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrFallbackScreen(
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    // Computed from the restored input so a configuration change never desyncs the field and state.
    var state by remember {
        mutableStateOf(QrFallbackStates.onInput(QrFallbackUiState.Empty, input))
    }
    var pendingOpen by remember { mutableStateOf<String?>(null) }

    val error = (state as? QrFallbackUiState.Invalid)?.error
    val errorMessage = if (error != null) stringResource(qrErrorMessageRes(error)) else null
    val readyHost = (state as? QrFallbackUiState.Ready)?.link?.host
    val loading = state is QrFallbackUiState.Loading

    // Hand the normalized link to the host; navigation removes this screen. If the host keeps the
    // screen (for example a caller that declines the link), restore the editable Ready state.
    LaunchedEffect(pendingOpen) {
        val url = pendingOpen ?: return@LaunchedEffect
        onOpenUrl(url)
        pendingOpen = null
        state = QrFallbackStates.cancelOpen(state)
    }

    fun submitOpen() {
        val request = QrFallbackStates.requestOpen(state)
        val url = request.urlToOpen ?: return
        state = request.state
        pendingOpen = url
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.resources_qr_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                    actionIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.resources_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.resources_qr_no_camera),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = input,
                onValueChange = { newInput ->
                    if (!loading) {
                        input = newInput
                        state = QrFallbackStates.onInput(state, newInput)
                    }
                },
                enabled = !loading,
                label = { Text(stringResource(R.string.resources_qr_field_label)) },
                singleLine = true,
                isError = errorMessage != null,
                supportingText = when {
                    errorMessage != null -> {
                        { Text(errorMessage, style = MaterialTheme.typography.bodySmall) }
                    }
                    loading -> {
                        {
                            Text(
                                stringResource(R.string.qr_state_opening),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    readyHost != null -> {
                        {
                            Text(
                                stringResource(R.string.qr_state_ready, readyHost),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    else -> null
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(
                    onGo = { submitOpen() },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { submitOpen() },
                enabled = state is QrFallbackUiState.Ready,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    stringResource(
                        if (loading) R.string.qr_state_opening else R.string.resources_qr_open,
                    ),
                )
            }
        }
    }
}

/** Maps a parser error to the user-facing message resource. */
private fun qrErrorMessageRes(error: QrLinkError): Int = when (error) {
    QrLinkError.TOO_LONG -> R.string.qr_error_too_long
    QrLinkError.MISSING_SCHEME, QrLinkError.UNSUPPORTED_SCHEME -> R.string.resources_qr_error_scheme
    QrLinkError.MISSING_HOST -> R.string.resources_qr_error_host
    QrLinkError.MALFORMED -> R.string.resources_qr_error_invalid
}
