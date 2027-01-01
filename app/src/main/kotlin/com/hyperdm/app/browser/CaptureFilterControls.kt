package com.hyperdm.app.browser

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.downloads.sheet.CaptureMediaType
import com.hyperdm.downloads.sheet.MediaCaptureSettings

/** Captured-list controls. Only redacted labels and safe metadata are searchable. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureFilterControls(
    settings: MediaCaptureSettings,
    query: String,
    onSearch: (String) -> Unit,
    onSettings: (MediaCaptureSettings) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var extensions by remember(settings.skippedExtensions) {
        mutableStateOf(settings.skippedExtensions.joinToString(","))
    }
    var types by remember(settings.skippedContentTypes) {
        mutableStateOf(settings.skippedContentTypes.joinToString(","))
    }
    OutlinedTextField(
        value = query,
        onValueChange = onSearch,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.capture_search)) },
        supportingText = {
            Text(stringResource(if (settings.filter.useRegex) R.string.capture_regex_help else R.string.capture_search_help))
        },
    )
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.height(48.dp)) {
        Icon(Icons.Filled.FilterList, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.capture_filters))
    }
    if (!expanded) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(CaptureMediaType.ALL, CaptureMediaType.VIDEO, CaptureMediaType.AUDIO).forEach { type ->
                FilterChip(
                    selected = settings.filter.mediaType == type,
                    onClick = { onSettings(settings.copy(filter = settings.filter.copy(mediaType = type))) },
                    label = {
                        Text(stringResource(when (type) {
                            CaptureMediaType.ALL -> R.string.capture_type_all
                            CaptureMediaType.VIDEO -> R.string.capture_type_video
                            CaptureMediaType.AUDIO -> R.string.capture_type_audio
                        }))
                    },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.capture_regex), Modifier.weight(1f))
            Switch(checked = settings.filter.useRegex, onCheckedChange = {
                onSettings(settings.copy(filter = settings.filter.copy(useRegex = it)))
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterNumberField(settings.filter.minDurationSeconds?.toString().orEmpty(), R.string.capture_min_seconds, Modifier.weight(1f)) { value ->
                onSettings(settings.copy(filter = settings.filter.copy(minDurationSeconds = value.toIntOrNull())))
            }
            FilterNumberField(settings.filter.maxDurationSeconds?.toString().orEmpty(), R.string.capture_max_seconds, Modifier.weight(1f)) { value ->
                onSettings(settings.copy(filter = settings.filter.copy(maxDurationSeconds = value.toIntOrNull())))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterNumberField(settings.filter.minSizeMiB?.toString().orEmpty(), R.string.capture_min_mib, Modifier.weight(1f)) { value ->
                onSettings(settings.copy(filter = settings.filter.copy(minSizeMiB = value.toDoubleOrNull())))
            }
            FilterNumberField(settings.filter.maxSizeMiB?.toString().orEmpty(), R.string.capture_max_mib, Modifier.weight(1f)) { value ->
                onSettings(settings.copy(filter = settings.filter.copy(maxSizeMiB = value.toDoubleOrNull())))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.browser_capture_audio_video), Modifier.weight(1f))
            Switch(checked = settings.captureEnabled, onCheckedChange = { onSettings(settings.copy(captureEnabled = it)) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.capture_page_titles), Modifier.weight(1f))
            Switch(checked = settings.showPageTitle, onCheckedChange = { onSettings(settings.copy(showPageTitle = it)) })
        }
        Text(stringResource(R.string.capture_skips), style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(extensions, { extensions = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.capture_skip_extensions)) })
        OutlinedTextField(types, { types = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.capture_skip_types)) })
        Button(onClick = { onSettings(normalizeCaptureSettings(settings, extensions, types)); expanded = false }, Modifier.fillMaxWidth().height(48.dp)) {
            Text(stringResource(if (settings.filter.isValid) R.string.capture_apply else R.string.capture_invalid))
        }
    }
}

@Composable
private fun FilterNumberField(value: String, label: Int, modifier: Modifier, onValue: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        modifier = modifier,
        singleLine = true,
        label = { Text(stringResource(label)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}
