package com.hyperdm.app.browser

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.browser.BrowserTabState
import com.hyperdm.browser.security.CertificateDetails
import java.text.DateFormat
import java.util.Date

/** Facts come only from Gecko's security delegate. An absent certificate is never inferred. */
@Composable
fun ConnectionSecurityDialog(
    page: BrowserTabState?,
    blockCount: Int,
    onDismiss: () -> Unit,
    onSiteSettings: () -> Unit,
    onManageFilters: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.certificate_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val secure = page?.certificate != null
                Text(stringResource(when {
                    secure -> R.string.certificate_secure
                    page?.url?.startsWith("https://", true) == true -> R.string.certificate_missing
                    else -> R.string.certificate_insecure
                }))
                Text(
                    text = stringResource(R.string.protection_blocked_count, blockCount),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
                page?.certificate?.let { CertificateRows(it) }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                TextButton(onClick = onSiteSettings) { Text(stringResource(R.string.site_settings_action)) }
                TextButton(onClick = onManageFilters) { Text(stringResource(R.string.filter_manage)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun ColumnScope.CertificateRows(certificate: CertificateDetails) {
    Text(stringResource(R.string.certificate_subject), style = MaterialTheme.typography.labelLarge)
    Text(certificate.subject)
    Text(stringResource(R.string.certificate_issuer), style = MaterialTheme.typography.labelLarge)
    Text(certificate.issuer)
    FingerprintRow(R.string.certificate_sha1, certificate.sha1)
    FingerprintRow(R.string.certificate_sha256, certificate.sha256)
    certificate.validFromEpochMillis?.let { DateRow(R.string.certificate_not_before, it) }
    certificate.validToEpochMillis?.let { DateRow(R.string.certificate_not_after, it) }
}

@Composable
private fun FingerprintRow(label: Int, value: String) {
    Text(stringResource(label), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
    Text(value, Modifier.fillMaxWidth(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun DateRow(label: Int, epochMillis: Long) {
    Text("${stringResource(label)}: ${DateFormat.getDateTimeInstance().format(Date(epochMillis))}")
}
