package com.hyperdm.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import kotlin.math.roundToInt

/** Pure numeric entry parser for slider settings (2.22.12): valid integers clamped to range. */
fun parseManualSliderValue(raw: String, min: Int, max: Int): Int? {
    if (min > max) return null
    return raw.trim().toIntOrNull()?.coerceIn(min, max)
}

/**
 * Slider paired with direct numeric entry, step buttons and an explicit Apply action (2.22.12).
 * Every interactive control is at least 48 dp and every icon button has a text description.
 */
@Composable
fun ManualEntrySlider(
    value: Int,
    valueRange: IntRange,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    enabled: Boolean = true,
) {
    val min = valueRange.first.coerceAtMost(valueRange.last)
    val max = valueRange.last.coerceAtLeast(valueRange.first)
    val safeValue = value.coerceIn(min, max)
    var text by remember(safeValue) { mutableStateOf(safeValue.toString()) }
    val errorLabel = stringResource(R.string.w10_slider_invalid)
    val typedValue = parseManualSliderValue(text, min, max)
    val isInvalid = text.isNotBlank() && typedValue == null
    val inputLabel = label ?: stringResource(R.string.w10_slider_value_label)

    fun commit(raw: String = text) {
        val parsed = parseManualSliderValue(raw, min, max)
        if (parsed != null) {
            onValueChange(parsed)
            text = parsed.toString()
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label != null) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = safeValue.toFloat(),
            onValueChange = { onValueChange(it.roundToInt().coerceIn(min, max)) },
            valueRange = min.toFloat()..max.toFloat(),
            steps = (max - min - 1).coerceAtLeast(0),
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics { contentDescription = inputLabel },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(
                onClick = { onValueChange((safeValue - 1).coerceIn(min, max)) },
                enabled = enabled && safeValue > min,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.w10_slider_decrease))
            }
            OutlinedTextField(
                value = text,
                onValueChange = { candidate ->
                    if (candidate.length <= 9 && candidate.all { it.isDigit() || it == '-' || it == '+' }) {
                        text = candidate
                        val immediate = parseManualSliderValue(candidate, min, max)
                        if (immediate != null && candidate.trim().toIntOrNull() == immediate) {
                            onValueChange(immediate)
                        }
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                enabled = enabled,
                isError = isInvalid,
                singleLine = true,
                label = { Text(stringResource(R.string.w10_slider_manual_hint, min, max)) },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { commit() }),
            )
            IconButton(
                onClick = { onValueChange((safeValue + 1).coerceIn(min, max)) },
                enabled = enabled && safeValue < max,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.w10_slider_increase))
            }
            OutlinedButton(
                onClick = { commit() },
                enabled = enabled && text.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.w10_apply))
            }
        }
        if (isInvalid) {
            Text(errorLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}
