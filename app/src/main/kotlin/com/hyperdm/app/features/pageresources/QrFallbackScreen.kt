package com.hyperdm.app.features.pageresources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import java.net.URI

/**
 * Honest fallback for the browser overflow's "Scan QR code" item.
 *
 * This build ships no camera or QR dependency, so the user pastes the link a QR code would have
 * encoded. The raw input is held only in local UI state and is **never logged**. [onOpenUrl]
 * receives a normalized http(s) URL: surrounding whitespace trimmed, credentials removed, and
 * the fragment dropped. Validation is synchronous and has no injected dependencies.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrFallbackScreen(
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    val validation = remember(input) { validateQrInput(input) }
    val error = when (validation) {
        is QrValidation.Invalid -> stringResource(validation.messageRes)
        else -> null
    }
    val normalized = (validation as? QrValidation.Valid)?.url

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
                onValueChange = { input = it },
                label = { Text(stringResource(R.string.resources_qr_field_label)) },
                singleLine = true,
                isError = error != null,
                supportingText = if (error != null) {
                    { Text(error, style = MaterialTheme.typography.bodySmall) }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(
                    onGo = { normalized?.let(onOpenUrl) },
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { normalized?.let(onOpenUrl) },
                enabled = normalized != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.resources_qr_open))
            }
        }
    }
}

/** Immutable result of validating the pasted link, so validation has no side effects. */
private sealed class QrValidation {
    object Empty : QrValidation()
    data class Invalid(val messageRes: Int) : QrValidation()
    data class Valid(val url: String) : QrValidation()
}

/**
 * Validates a pasted link: returns a [QrValidation.Valid] carrying the normalized URL to open,
 * or the reason the input is unusable.
 *
 * Rules: trim surrounding whitespace, require an `http`/`https` scheme and a non-empty host,
 * then rebuild the URL from scheme + host + port + path + query — deliberately dropping any
 * credentials (`userInfo`) and the fragment. The original string is never logged or stored
 * beyond the field's own UI state.
 */
private fun validateQrInput(raw: String): QrValidation {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return QrValidation.Empty

    val uri = runCatching { URI(trimmed) }.getOrNull()
        ?: return QrValidation.Invalid(R.string.resources_qr_error_invalid)
    val scheme = uri.scheme ?: return QrValidation.Invalid(R.string.resources_qr_error_scheme)
    if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) {
        return QrValidation.Invalid(R.string.resources_qr_error_scheme)
    }
    val host = uri.host
    if (host.isNullOrBlank()) return QrValidation.Invalid(R.string.resources_qr_error_host)

    val authority = if (uri.port >= 0) "$host:${uri.port}" else host
    val path = uri.rawPath.orEmpty()
    val query = uri.rawQuery?.let { "?$it" }.orEmpty()
    val normalizedUrl = "${scheme.lowercase()}://$authority$path$query"
    return QrValidation.Valid(normalizedUrl)
}
