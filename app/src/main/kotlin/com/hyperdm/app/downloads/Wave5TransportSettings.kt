package com.hyperdm.app.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.downloads.dailyusage.DailyBudgetDecision
import com.hyperdm.downloads.transport.DataBudgetInput
import com.hyperdm.downloads.transport.DomainPartDefaults
import com.hyperdm.downloads.transport.SpeedUnit
import com.hyperdm.downloads.transport.TransferDisplayPolicy
import java.math.BigDecimal
import java.math.RoundingMode

/** Modular screen: caller collects DomainPartPreferences and launches its suspend save methods. */
@Composable
fun DomainPartsSettings(
    model: DomainPartDefaults,
    onSave: (DomainPartDefaults) -> Unit,
    modifier: Modifier = Modifier,
) {
    var domain by remember { mutableStateOf("") }
    var parts by remember { mutableStateOf("") }
    var defaultText by remember(model.defaultParts) { mutableStateOf(model.defaultParts.toString()) }
    var invalid by remember { mutableStateOf(false) }
    Column(
        modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.wave5_domain_parts_title), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.wave5_domain_parts_description), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = defaultText,
            onValueChange = { defaultText = it; invalid = false },
            label = { Text(stringResource(R.string.wave5_domain_parts_global)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            isError = invalid,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = domain,
            onValueChange = { domain = it; invalid = false },
            label = { Text(stringResource(R.string.wave5_domain_parts_domain)) },
            singleLine = true,
            isError = invalid,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = parts,
            onValueChange = { parts = it; invalid = false },
            label = { Text(stringResource(R.string.wave5_domain_parts_value)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            isError = invalid,
            modifier = Modifier.fillMaxWidth(),
        )
        if (invalid) {
            Text(stringResource(R.string.wave5_domain_parts_invalid), color = MaterialTheme.colorScheme.error)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val newDefault = defaultText.toIntOrNull()
                val parsed = runCatching {
                    val next = model.withDefault(requireNotNull(newDefault))
                    if (domain.isBlank() && parts.isBlank()) next else {
                        next.withDomain(domain, requireNotNull(parts.toIntOrNull()))
                    }
                }.getOrNull()
                invalid = parsed == null
                if (parsed != null) { domain = ""; parts = ""; onSave(parsed) }
            }) { Text(stringResource(R.string.wave5_domain_parts_add)) }
        }
        Text(stringResource(R.string.wave5_domain_parts_saved), style = MaterialTheme.typography.titleMedium)
        if (model.overrides.isEmpty()) {
            Text(stringResource(R.string.wave5_domain_parts_empty))
        }
        model.overrides.entries.sortedBy { it.key }.forEach { (savedDomain, savedParts) ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("$savedDomain · $savedParts", modifier = Modifier.weight(1f))
                TextButton(onClick = { onSave(model.withoutDomain(savedDomain)) }) {
                    Text(stringResource(R.string.wave5_domain_parts_remove, savedDomain))
                }
            }
        }
    }
}

/** App-only data display and bounded MiB editor; no Android network usage statistics are implied. */
@Composable
fun DailyDataBudgetSettings(
    decision: DailyBudgetDecision,
    speedUnit: SpeedUnit,
    onSpeedUnitChange: (SpeedUnit) -> Unit,
    onSave: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var limit by remember(decision.limitBytes) { mutableStateOf(decision.limitBytes.asMiBInput()) }
    var invalid by remember { mutableStateOf(false) }
    Column(modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.wave5_data_budget_title), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.wave5_data_budget_description))
        OutlinedTextField(
            value = limit,
            onValueChange = { limit = it; invalid = false },
            label = { Text(stringResource(R.string.wave5_data_budget_input)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            isError = invalid,
            modifier = Modifier.fillMaxWidth(),
        )
        if (invalid) {
            Text(stringResource(R.string.wave5_data_budget_invalid), color = MaterialTheme.colorScheme.error)
        }
        Button(onClick = {
            val parsed = DataBudgetInput.parseMebibytes(limit)
            invalid = parsed == null
            if (parsed != null) onSave(parsed)
        }) { Text(stringResource(R.string.wave5_data_budget_save)) }
        val limitLabel = if (decision.limitBytes == 0L) {
            stringResource(R.string.wave5_data_budget_unlimited)
        } else {
            " ${TransferDisplayPolicy.formatBytes(decision.limitBytes)}"
        }
        Text(stringResource(
            R.string.wave5_data_budget_used,
            TransferDisplayPolicy.formatBytes(decision.usedBytes),
            limitLabel,
        ))
        val progress = decision.progress
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress.toFloat() },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(stringResource(
                R.string.wave5_data_budget_limit,
                TransferDisplayPolicy.formatBytes(decision.limitBytes),
                TransferDisplayPolicy.formatBytes(decision.remainingBytes),
            ))
        }
        if (!decision.allowed) Text(stringResource(R.string.wave5_data_budget_reached))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.wave5_speed_units), modifier = Modifier.weight(1f))
            Switch(
                checked = speedUnit == SpeedUnit.BITS_PER_SECOND,
                onCheckedChange = { onSpeedUnitChange(if (it) SpeedUnit.BITS_PER_SECOND else SpeedUnit.BYTES_PER_SECOND) },
            )
        }
    }
}

private fun Long.asMiBInput(): String = if (this == 0L) "0" else {
    BigDecimal.valueOf(this).divide(BigDecimal.valueOf(1_048_576L), 6, RoundingMode.DOWN)
        .stripTrailingZeros().toPlainString()
}

/** Host screen can keep in-app routing explicit instead of presenting an inert system download menu. */
@Composable
fun SystemDownloaderSetting(enabled: Boolean, onEnabledChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.wave5_system_downloader_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.wave5_system_downloader_description))
        }
        Switch(checked = enabled, onCheckedChange = onEnabledChange)
    }
}
