package com.hyperdm.app.features.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.app.ui.theme.data
import com.hyperdm.downloads.DownloadJob
import com.hyperdm.downloads.DownloadJobRepository
import com.hyperdm.downloads.DownloadState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import java.util.Locale
import javax.inject.Inject

/** Live jobs for a category screen; the repository is the single source of truth. */
@HiltViewModel
internal class CategoryDownloadsViewModel @Inject constructor(
    repository: DownloadJobRepository,
) : ViewModel() {
    val jobs: StateFlow<List<DownloadJob>> = repository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}

/**
 * A real category screen: brand toolbar, back navigation and a filtered list of live jobs.
 * The raw job URL is never read, logged or displayed here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryDownloadsScreen(
    category: DownloadCategory,
    onBack: () -> Unit,
) {
    val viewModel: CategoryDownloadsViewModel = hiltViewModel()
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val filter: DownloadCategoryFilter = remember { DefaultDownloadCategoryFilter() }
    val visible = remember(jobs, category) { filter.filter(jobs, category) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(category.labelRes()),
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.drawer_back),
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
        if (visible.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier.padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        Icons.Filled.Download,
                        contentDescription = null,
                        modifier = Modifier.size(40.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.drawer_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                verticalArrangement = Arrangement.spacedBy(5.dp),
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 5.dp, bottom = 16.dp),
            ) {
                items(visible, key = { it.id }) { job ->
                    CategoryJobRow(job)
                }
            }
        }
    }
}

@Composable
private fun CategoryJobRow(job: DownloadJob) {
    val fraction = if (job.totalBytes > 0) {
        (job.downloadedBytes.toFloat() / job.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }
    val percent = fraction?.let { stringResource(R.string.drawer_percent, (it * 100).toInt()) }
    val size = job.sizeLabel()
    val statusColor = when (job.state) {
        DownloadState.FAILED, DownloadState.ACTION_REQUIRED -> HyperDMSemanticColors.error
        DownloadState.COMPLETED -> HyperDMSemanticColors.success
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CategoryFileIcon(job.fileName)
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    job.fileName.ifBlank { stringResource(R.string.drawer_untitled) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(job.state.labelRes()),
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        job.hostLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                val figures = listOfNotNull(size.takeIf { it.isNotEmpty() }, percent)
                if (figures.isNotEmpty()) {
                    Text(
                        figures.joinToString(" · "),
                        style = MaterialTheme.typography.data,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryFileIcon(fileName: String) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            fileIcon(fileName),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun fileIcon(fileName: String): ImageVector =
    when (fileName.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)) {
        "mp4", "mkv", "webm", "avi", "mov" -> Icons.Filled.Movie
        "mp3", "m4a", "ogg", "wav", "flac", "aac", "opus" -> Icons.Filled.MusicNote
        "srt", "vtt", "ass", "ssa" -> Icons.Filled.Subtitles
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic" -> Icons.Filled.Image
        "pdf" -> Icons.Filled.PictureAsPdf
        "doc", "docx", "txt", "md", "rtf" -> Icons.Filled.Description
        "zip", "rar", "7z", "tar", "gz" -> Icons.Filled.FolderZip
        "apk", "apks", "xapk" -> Icons.Filled.Android
        else -> Icons.AutoMirrored.Filled.InsertDriveFile
    }

@Composable
private fun DownloadJob.sizeLabel(): String = when {
    state == DownloadState.COMPLETED && totalBytes > 0 -> bytes(totalBytes)
    totalBytes > 0 -> stringResource(
        R.string.drawer_size_of_total,
        bytes(downloadedBytes),
        bytes(totalBytes),
    )
    downloadedBytes > 0 -> bytes(downloadedBytes)
    else -> ""
}

@Composable
private fun bytes(value: Long): String = when {
    value >= 1_000_000_000L -> stringResource(R.string.drawer_size_gb, value / 1_000_000_000.0)
    value >= 1_000_000L -> stringResource(R.string.drawer_size_mb, value / 1_000_000.0)
    value >= 1_000L -> stringResource(R.string.drawer_size_kb, value / 1_000.0)
    else -> stringResource(R.string.drawer_size_bytes, value)
}

private fun DownloadState.labelRes(): Int = when (this) {
    DownloadState.QUEUED -> R.string.drawer_state_queued
    DownloadState.HELD -> R.string.drawer_state_held
    DownloadState.RUNNING -> R.string.drawer_state_running
    DownloadState.PAUSED -> R.string.drawer_state_paused
    DownloadState.RETRY_PENDING -> R.string.drawer_state_retrying
    DownloadState.FINALIZING -> R.string.drawer_state_finishing
    DownloadState.COMPLETED -> R.string.drawer_state_completed
    DownloadState.FAILED -> R.string.drawer_state_failed
    DownloadState.ACTION_REQUIRED -> R.string.drawer_state_needs_action
    DownloadState.CANCELLED -> R.string.drawer_state_cancelled
}
