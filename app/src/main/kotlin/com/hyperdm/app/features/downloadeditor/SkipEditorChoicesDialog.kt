package com.hyperdm.app.features.downloadeditor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.hyperdm.app.R

@Composable
fun SkipEditorChoicesDialog(store: EditorSkipChoicesStore, onDismiss: () -> Unit) {
    val selections = remember {
        mutableStateMapOf<DownloadEditorOrigin, Boolean>().apply {
            DownloadEditorOrigin.entries.forEach { put(it, !store.current().shouldOpen(it)) }
        }
    }
    val choices = listOf(
        DownloadEditorOrigin.BROWSER to R.string.downloads_skip_browser,
        DownloadEditorOrigin.IMAGE to R.string.downloads_skip_image,
        DownloadEditorOrigin.CAPTURED to R.string.downloads_skip_captured,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.downloads_skip_editor_title)) },
        text = {
            Column {
                choices.forEach { (origin, label) ->
                    Row(Modifier.fillMaxWidth()) {
                        Text(stringResource(label), Modifier.weight(1f))
                        Switch(
                            checked = selections[origin] == true,
                            onCheckedChange = {
                                selections[origin] = it
                                store.set(origin, it)
                            },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) } },
    )
}
