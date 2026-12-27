package com.hyperdm.app.features.vault

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R

/**
 * Browser save/update password prompt (catalog 2.13.3, worker W13-08).
 *
 * A stateless Compose bottom sheet: the [state] is hoisted by the host (browser screen) and
 * every interaction is a pure callback. It has no ViewModel, DI or vault dependency, so the host
 * wires it to [AutofillPromptStateMachine] (see the W13-08 report for the wiring snippet):
 *
 *  - [onConfirm]  - Save / Update / Try again (host calls `AutofillPromptStateMachine.confirm()`).
 *  - [onDismiss]  - Not now, outside tap, Back, Close or Done
 *                   (host calls `AutofillPromptStateMachine.dismiss()`).
 *  - [onToggleNeverPrompt] - the "Never prompt for this site" toggle
 *                   (host calls `AutofillPromptStateMachine.setNeverPromptSelected(checked)`).
 *  - [onNeverPromptForSite] - "Never for this site" without saving
 *                   (host calls `AutofillPromptStateMachine.neverPromptForSite()`).
 *
 * The password is only ever rendered as the fixed mask [AUTOFILL_PROMPT_PASSWORD_MASK]; there is
 * no reveal control and no text field, so the plaintext value cannot reach the composable tree.
 * Renders nothing for [AutofillPromptState.Idle] and [AutofillPromptState.Dismissed].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutofillPromptSheet(
    state: AutofillPromptState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onToggleNeverPrompt: (Boolean) -> Unit,
    onNeverPromptForSite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val presentation = autofillPromptPresentation(state) ?: return
    val primaryAction = autofillPromptPrimaryAction(state)
    val primaryClick = if (primaryAction == AutofillPromptPrimaryAction.DONE) onDismiss else onConfirm

    ModalBottomSheet(
        onDismissRequest = { if (presentation.dismissActionEnabled) onDismiss() },
        modifier = modifier,
    ) {
        AutofillPromptContent(
            presentation = presentation,
            primaryClick = primaryClick,
            onDismiss = onDismiss,
            onToggleNeverPrompt = onToggleNeverPrompt,
            onNeverPromptForSite = onNeverPromptForSite,
        )
    }
}

@Composable
private fun AutofillPromptContent(
    presentation: AutofillPromptPresentation,
    primaryClick: () -> Unit,
    onDismiss: () -> Unit,
    onToggleNeverPrompt: (Boolean) -> Unit,
    onNeverPromptForSite: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header: title plus (for a terminal confirmation) a Close affordance.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(presentation.titleRes),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            if (presentation.showCloseAction) {
                IconButton(
                    onClick = onDismiss,
                    enabled = presentation.dismissActionEnabled,
                    modifier = Modifier.heightIn(min = 48.dp).width(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.autofill_prompt_close),
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Exact origin (scheme + host + port) so the user can verify the site before saving.
        Text(
            text = stringResource(R.string.autofill_prompt_origin_label, presentation.origin),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        // Username, or an explicit "No username" label for password-only forms.
        Text(
            text = if (presentation.showUsername) {
                stringResource(R.string.autofill_prompt_username_label, presentation.username)
            } else {
                stringResource(R.string.autofill_prompt_username_empty)
            },
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        presentation.existingTitle?.takeIf { it.isNotBlank() }?.let { existingTitle ->
            Text(
                text = stringResource(R.string.autofill_prompt_existing_title, existingTitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Password presence: fixed mask only, never a value, never revealable, never editable.
        if (presentation.confirmationRes == null) {
            val hiddenDescription = stringResource(R.string.autofill_prompt_password_hidden)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.autofill_prompt_password_label),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = presentation.maskedPassword,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { contentDescription = hiddenDescription },
                )
            }
        }

        presentation.errorRes?.let { errorRes ->
            Text(
                text = stringResource(errorRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        presentation.confirmationRes?.let { confirmationRes ->
            Text(
                text = stringResource(confirmationRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (presentation.neverPromptSavedNote) {
            Text(
                text = stringResource(R.string.autofill_prompt_never_saved_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (presentation.neverPromptToggleVisible) {
            // Whole row is the switch target (>= 48 dp) with Role.Switch semantics.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = presentation.neverPromptToggleChecked,
                        enabled = presentation.neverPromptToggleEnabled,
                        role = Role.Switch,
                        onValueChange = onToggleNeverPrompt,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.autofill_prompt_toggle_never),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = presentation.neverPromptToggleChecked,
                    onCheckedChange = null,
                    enabled = presentation.neverPromptToggleEnabled,
                )
            }
        }

        if (presentation.neverPromptStandaloneVisible) {
            TextButton(
                onClick = onNeverPromptForSite,
                enabled = presentation.neverPromptStandaloneEnabled,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.autofill_prompt_action_never_site))
            }
        }

        Spacer(Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!presentation.showCloseAction) {
                TextButton(
                    onClick = onDismiss,
                    enabled = presentation.dismissActionEnabled,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(presentation.dismissActionRes))
                }
                Spacer(Modifier.width(8.dp))
            }
            Button(
                onClick = primaryClick,
                enabled = presentation.primaryActionEnabled,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = if (presentation.submitting) {
                        stringResource(R.string.autofill_prompt_submitting)
                    } else {
                        stringResource(presentation.primaryActionRes)
                    },
                )
            }
        }
    }
}
