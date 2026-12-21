package com.hyperdm.app.features.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.downloads.DownloadJob
import kotlinx.coroutines.launch
import java.util.Locale

/** The ten drawer categories, in the order 1DM presents them. */
enum class DownloadCategory {
    EVERYTHING,
    TORRENTS,
    COMPRESSED,
    DOCUMENTS,
    MUSIC,
    VIDEOS,
    SUBTITLES,
    PHOTOS,
    PROGRAMS,
    OTHERS,
}

private val VideoExtensions = setOf("mp4", "mkv", "webm", "avi", "mov")
private val MusicExtensions = setOf("mp3", "m4a", "ogg", "wav", "flac", "aac", "opus")
private val SubtitleExtensions = setOf("srt", "vtt", "ass", "ssa")
private val PhotoExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
private val DocumentExtensions = setOf("pdf", "doc", "docx", "txt", "md", "rtf")
private val CompressedExtensions = setOf("zip", "rar", "7z", "tar", "gz")
private val ProgramExtensions = setOf("apk", "apks", "xapk")

/**
 * Classifies a job by its file extension. Matching is case-insensitive and never throws;
 * anything unrecognised falls into [DownloadCategory.OTHERS].
 */
fun DownloadJob.matchesCategory(category: DownloadCategory): Boolean {
    if (category == DownloadCategory.EVERYTHING) return true
    val fullName = fileName.trim().lowercase(Locale.ROOT)
    val leaf = fullName.substringAfterLast('/', fullName).substringAfterLast('\\', fullName)
    val extension = leaf.substringAfterLast('.', "")
    return when (category) {
        DownloadCategory.EVERYTHING -> true
        DownloadCategory.TORRENTS -> extension == "torrent" || extension == "magnet" ||
            fullName.startsWith("magnet:")
        DownloadCategory.COMPRESSED -> extension in CompressedExtensions
        DownloadCategory.DOCUMENTS -> extension in DocumentExtensions
        DownloadCategory.MUSIC -> extension in MusicExtensions
        DownloadCategory.VIDEOS -> extension in VideoExtensions
        DownloadCategory.SUBTITLES -> extension in SubtitleExtensions
        DownloadCategory.PHOTOS -> extension in PhotoExtensions
        DownloadCategory.PROGRAMS -> extension in ProgramExtensions
        DownloadCategory.OTHERS -> extension !in VideoExtensions && extension !in MusicExtensions &&
            extension !in SubtitleExtensions && extension !in PhotoExtensions &&
            extension !in DocumentExtensions && extension !in CompressedExtensions &&
            extension !in ProgramExtensions && extension != "torrent" && extension != "magnet" &&
            !fullName.startsWith("magnet:")
    }
}

internal fun DownloadCategory.labelRes(): Int = when (this) {
    DownloadCategory.EVERYTHING -> R.string.drawer_everything
    DownloadCategory.TORRENTS -> R.string.drawer_torrents
    DownloadCategory.COMPRESSED -> R.string.drawer_compressed
    DownloadCategory.DOCUMENTS -> R.string.drawer_documents
    DownloadCategory.MUSIC -> R.string.drawer_music
    DownloadCategory.VIDEOS -> R.string.drawer_videos
    DownloadCategory.SUBTITLES -> R.string.drawer_subtitles
    DownloadCategory.PHOTOS -> R.string.drawer_photos
    DownloadCategory.PROGRAMS -> R.string.drawer_programs
    DownloadCategory.OTHERS -> R.string.drawer_others
}

private fun DownloadCategory.icon(): ImageVector = when (this) {
    DownloadCategory.EVERYTHING -> Icons.Filled.Download
    DownloadCategory.TORRENTS -> Icons.Filled.Link
    DownloadCategory.COMPRESSED -> Icons.Filled.FolderZip
    DownloadCategory.DOCUMENTS -> Icons.Filled.Description
    DownloadCategory.MUSIC -> Icons.Filled.MusicNote
    DownloadCategory.VIDEOS -> Icons.Filled.Movie
    DownloadCategory.SUBTITLES -> Icons.Filled.Subtitles
    DownloadCategory.PHOTOS -> Icons.Filled.Image
    DownloadCategory.PROGRAMS -> Icons.Filled.Android
    DownloadCategory.OTHERS -> Icons.AutoMirrored.Filled.InsertDriveFile
}

private val DrawerWidth = 260.dp
private val DrawerGutter = 10.dp

/**
 * A 260dp modal drawer. The header row opens the plain Downloads screen via [onDownloads];
 * the ten categories report through [onSelect]; Settings and Manage report through their own
 * callbacks. Every row closes the drawer after invoking its callback.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsDrawer(
    current: DownloadCategory,
    onSelect: (DownloadCategory) -> Unit,
    onDownloads: () -> Unit,
    onSettings: () -> Unit,
    onManage: () -> Unit,
    drawerState: DrawerState = rememberDrawerState(DrawerValue.Closed),
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()

    fun closeAfter(action: () -> Unit) {
        action()
        scope.launch { drawerState.close() }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(DrawerWidth)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp)
                        .clickable(role = Role.Button) { closeAfter(onDownloads) }
                        .padding(horizontal = DrawerGutter, vertical = DrawerGutter),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .background(HyperDMSemanticColors.toolbar, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Download,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = HyperDMSemanticColors.onToolbar,
                        )
                    }
                    Spacer(Modifier.width(DrawerGutter))
                    Column {
                        Text(
                            stringResource(R.string.drawer_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            stringResource(R.string.drawer_downloads),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    DownloadCategory.entries.forEach { category ->
                        DrawerRow(
                            icon = category.icon(),
                            label = stringResource(category.labelRes()),
                            selected = category == current,
                            onClick = { closeAfter { onSelect(category) } },
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    DrawerRow(
                        icon = Icons.Filled.Settings,
                        label = stringResource(R.string.drawer_settings),
                        selected = false,
                        onClick = { closeAfter(onSettings) },
                    )
                    DrawerRow(
                        icon = Icons.Filled.MoreVert,
                        label = stringResource(R.string.drawer_manage),
                        selected = false,
                        onClick = { closeAfter(onManage) },
                    )
                }
            }
        },
        content = content,
    )
}

@Composable
private fun DrawerRow(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val container = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        Color.Transparent
    }
    val content = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val iconTint = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .background(container, MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = DrawerGutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = iconTint)
        Spacer(Modifier.width(DrawerGutter))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
