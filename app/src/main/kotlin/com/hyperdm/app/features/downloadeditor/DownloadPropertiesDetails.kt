package com.hyperdm.app.features.downloadeditor

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.hyperdm.app.R
import com.hyperdm.app.features.downloadmanager.DownloadFileDigest
import com.hyperdm.app.features.downloadmanager.DownloadMetricValue
import com.hyperdm.downloads.DownloadJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DownloadPropertiesDetails(job: DownloadJob, metrics: DownloadMetricValue? = null) {
    val context = LocalContext.current
    var sha256 by remember(job.id, job.publishedUri) { mutableStateOf<String?>(null) }
    LaunchedEffect(job.id, job.publishedUri) {
        val uri = job.publishedUri
        if (uri != null) {
            sha256 = withContext(Dispatchers.IO) {
                runCatching {
                    DownloadFileDigest { context.contentResolver.openInputStream(Uri.parse(it)) }.sha256(uri)
                }.getOrNull()
            }
        }
    }
    Column {
        MetricRow(stringResource(R.string.downloads_properties_sha256), sha256 ?: stringResource(R.string.downloads_properties_not_available))
        MetricRow(
            stringResource(R.string.downloads_properties_average_speed),
            metrics?.let { String.format("%.1f KiB/s", it.averageBytesPerSecond / 1024.0) }
                ?: stringResource(R.string.downloads_properties_not_available),
        )
        MetricRow(
            stringResource(R.string.downloads_properties_active_time),
            metrics?.activeMs?.let { "%d.%03d s".format(it / 1_000, it % 1_000) }
                ?: stringResource(R.string.downloads_properties_not_available),
        )
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
