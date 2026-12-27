package com.hyperdm.app.features.userscripts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R

/**
 * Read-only userscript help screen (catalog 2.14.11). All content is bundled string resources;
 * the page opens no external links and performs no action beyond navigating back.
 */
@Composable
fun UserscriptHelpEntry(onBack: () -> Unit, modifier: Modifier = Modifier) {
    UserscriptHelpScreen(onBack = onBack, modifier = modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserscriptHelpScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.usr_help_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.usr_action_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HelpSection(R.string.usr_help_intro_title, R.string.usr_help_intro_body)
            HelpSection(R.string.usr_help_install_title, R.string.usr_help_install_body)
            HelpSection(R.string.usr_help_permissions_title, R.string.usr_help_permissions_body)
            HelpSection(R.string.usr_help_updates_title, R.string.usr_help_updates_body)
            HelpSection(R.string.usr_help_privacy_title, R.string.usr_help_privacy_body)
            HelpSection(R.string.usr_help_manage_title, R.string.usr_help_manage_body)
            Text(
                text = stringResource(R.string.usr_help_offline_note),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun HelpSection(titleRes: Int, bodyRes: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = stringResource(bodyRes),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
