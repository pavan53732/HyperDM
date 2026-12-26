package com.hyperdm.app.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.browser.context.ContextMenuAction
import com.hyperdm.browser.context.ContextMenuActionId
import com.hyperdm.browser.context.ContextMenuTarget
import com.hyperdm.browser.context.ContextMenuTargetKind
import com.hyperdm.core.network.UrlRedaction

/**
 * The long-press menu for a link or media element.
 *
 * The rows come straight from [ContextMenuTarget.actions] in `:browser`, so the sheet and the
 * engine agree on order and on which media-only rows appear. The header row shows the target's
 * title (or its URL when there is no title) and the redacted host; the full URI stays in memory
 * for the lifetime of the menu and is never logged.
 *
 * Every row dismisses the menu by dispatching its [ContextMenuAction]; tap-outside and Back
 * dismiss through [onDismiss]. When [requireDownloadConfirmation] is set (a private tab), the
 * Download row asks once more before it proceeds: that explicit answer is the action the
 * private-download policy requires before a durable transfer can be created.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContextMenuSheet(
    target: ContextMenuTarget,
    requireDownloadConfirmation: Boolean,
    onDismiss: () -> Unit,
    onAction: (ContextMenuAction) -> Unit,
) {
    val actions = remember(target) { target.actions() }
    var pendingConfirmation by remember(target) { mutableStateOf<ContextMenuAction?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            ContextMenuHeader(target)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            actions.forEach { action ->
                ContextMenuRow(
                    action = action,
                    onClick = {
                        val durable = action.id == ContextMenuActionId.DOWNLOAD ||
                            action.id == ContextMenuActionId.DOWNLOAD_IMAGE ||
                            action.id == ContextMenuActionId.OPEN_IN_EDITOR
                        if (requireDownloadConfirmation && durable) {
                            pendingConfirmation = action
                        } else {
                            onAction(action)
                        }
                    },
                )
            }
        }
    }

    pendingConfirmation?.let { pending ->
        AlertDialog(
            onDismissRequest = { pendingConfirmation = null },
            title = { Text("Download from a private tab?") },
            text = {
                Text(
                    "The file will be saved to storage and kept after the private tab is closed.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirmation = null
                        onAction(pending)
                    },
                ) {
                    Text("Download")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirmation = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ContextMenuHeader(target: ContextMenuTarget) {
    val title = target.headerTitle()
    val host = target.headerUri()?.let { UrlRedaction.hostLabel(it) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (host != null && host != title) {
                Text(
                    text = host,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        kindLabel(target.kind)?.let { label ->
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

/** One 48 dp text row; the label is derived from the stable action id only. */
@Composable
private fun ContextMenuRow(action: ContextMenuAction, onClick: () -> Unit) {
    Text(
        text = actionLabel(action.id),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    )
}

private fun ContextMenuTarget.headerTitle(): String =
    title?.takeIf { it.isNotBlank() }
        ?: altText?.takeIf { it.isNotBlank() }
        ?: linkText?.takeIf { it.isNotBlank() }
        ?: headerUri().orEmpty()

private fun ContextMenuTarget.headerUri(): String? =
    linkUri?.takeIf { it.isNotBlank() } ?: mediaUri?.takeIf { it.isNotBlank() }

private fun kindLabel(kind: ContextMenuTargetKind): String? = when (kind) {
    ContextMenuTargetKind.NONE -> null
    ContextMenuTargetKind.LINK -> "Link"
    ContextMenuTargetKind.IMAGE -> "Image"
    ContextMenuTargetKind.VIDEO -> "Video"
    ContextMenuTargetKind.AUDIO -> "Audio"
}

@Composable
private fun actionLabel(id: ContextMenuActionId): String = when (id) {
    ContextMenuActionId.DOWNLOAD -> "Download"
    ContextMenuActionId.OPEN_IN_NEW_TAB -> "Open in new tab"
    ContextMenuActionId.OPEN_IN_BACKGROUND_TAB -> "Open in background tab"
    ContextMenuActionId.OPEN_IN_INCOGNITO_TAB -> "Open in incognito tab"
    ContextMenuActionId.COPY_LINK -> "Copy link"
    ContextMenuActionId.SHARE_LINK -> "Share link"
    ContextMenuActionId.PREVIEW -> "Preview"
    ContextMenuActionId.DOWNLOAD_IMAGE -> "Download image"
    ContextMenuActionId.OPEN_IN_EDITOR -> stringResource(R.string.sheet_open_in_editor)
}
