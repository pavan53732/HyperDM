package com.hyperdm.app.features.downloadeditor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R

@Composable
fun ExtensionPickerDialog(
    edit: ExtensionEdit,
    onDismiss: () -> Unit,
    onChoose: (ExtensionEdit) -> Unit,
) {
    var extension by remember(edit) { mutableStateOf(edit.choices.firstOrNull().orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.downloads_invalid_extension_title)) },
        text = {
            Column {
                Text(stringResource(R.string.downloads_invalid_extension_text))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                    items(edit.choices.distinct()) { candidate ->
                        RadioButton(
                            selected = extension == candidate,
                            onClick = { extension = candidate },
                        )
                        Text(
                            "$candidate  ${edit.withExtension(candidate).fileName}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = extension.isNotBlank(),
                onClick = { onChoose(edit.withExtension(extension)) },
            ) { Text(stringResource(R.string.downloads_extension_choose)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.downloads_cancel)) }
        },
    )
}
