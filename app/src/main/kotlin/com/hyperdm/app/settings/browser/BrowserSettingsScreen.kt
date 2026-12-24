package com.hyperdm.app.settings.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hyperdm.app.R
import com.hyperdm.app.ui.theme.HyperDMSemanticColors
import com.hyperdm.browser.chrome.AddressBarPosition
import com.hyperdm.browser.chrome.BrowserPreferences
import com.hyperdm.browser.chrome.OneHandMode

private val TouchTarget = 48.dp

/** Browser shell settings: address-bar position, one-hand mode, desktop mode, fullscreen strip. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserSettingsScreen(
    onBack: () -> Unit,
    viewModel: BrowserSettingsViewModel = hiltViewModel(),
) {
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    BrowserSettingsContent(
        preferences = preferences,
        onBack = onBack,
        onAddressBarPosition = viewModel::setAddressBarPosition,
        onOneHandMode = viewModel::setOneHandMode,
        onDesktopModeDefault = viewModel::setDesktopModeDefault,
        onHideMenuStrip = viewModel::setHideMenuStripOnScroll,
        onSiteDesktopMode = viewModel::setSiteDesktopMode,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserSettingsContent(
    preferences: BrowserPreferences,
    onBack: () -> Unit,
    onAddressBarPosition: (AddressBarPosition) -> Unit,
    onOneHandMode: (OneHandMode) -> Unit,
    onDesktopModeDefault: (Boolean) -> Unit,
    onHideMenuStrip: (Boolean) -> Unit,
    onSiteDesktopMode: (String, Boolean?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.browser_settings_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = HyperDMSemanticColors.toolbar,
                    titleContentColor = HyperDMSemanticColors.onToolbar,
                    navigationIconContentColor = HyperDMSemanticColors.onToolbar,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.browser_settings_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(stringResource(R.string.browser_settings_address_bar_section))
            SettingsCard {
                ChoiceRow(
                    label = stringResource(R.string.browser_settings_address_bar_top),
                    selected = preferences.addressBarPosition == AddressBarPosition.TOP,
                    onClick = { onAddressBarPosition(AddressBarPosition.TOP) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ChoiceRow(
                    label = stringResource(R.string.browser_settings_address_bar_bottom),
                    selected = preferences.addressBarPosition == AddressBarPosition.BOTTOM,
                    onClick = { onAddressBarPosition(AddressBarPosition.BOTTOM) },
                )
            }

            SectionHeader(stringResource(R.string.browser_settings_one_hand_section))
            SettingsCard {
                ChoiceRow(
                    label = stringResource(R.string.browser_settings_one_hand_off),
                    selected = preferences.oneHandMode == OneHandMode.OFF,
                    onClick = { onOneHandMode(OneHandMode.OFF) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ChoiceRow(
                    label = stringResource(R.string.browser_settings_one_hand_left),
                    selected = preferences.oneHandMode == OneHandMode.LEFT,
                    onClick = { onOneHandMode(OneHandMode.LEFT) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ChoiceRow(
                    label = stringResource(R.string.browser_settings_one_hand_right),
                    selected = preferences.oneHandMode == OneHandMode.RIGHT,
                    onClick = { onOneHandMode(OneHandMode.RIGHT) },
                )
            }

            SectionHeader(stringResource(R.string.browser_settings_display_section))
            SettingsCard {
                SwitchRow(
                    label = stringResource(R.string.browser_settings_desktop_default),
                    description = stringResource(R.string.browser_settings_desktop_default_summary),
                    checked = preferences.desktopModeDefault,
                    onCheckedChange = onDesktopModeDefault,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SwitchRow(
                    label = stringResource(R.string.browser_settings_hide_strip),
                    description = stringResource(R.string.browser_settings_hide_strip_summary),
                    checked = preferences.hideMenuStripOnScroll,
                    onCheckedChange = onHideMenuStrip,
                )
            }

            SectionHeader(stringResource(R.string.browser_settings_site_overrides_section))
            val overrides = preferences.siteDesktopOverrides.toList()
                .sortedBy { (site, _) -> site }
            SettingsCard {
                if (overrides.isEmpty()) {
                    Text(
                        text = stringResource(R.string.browser_settings_site_overrides_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    overrides.forEachIndexed { index, (site, desktop) ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        SiteOverrideRow(
                            site = site,
                            desktop = desktop,
                            onDesktopChange = { onSiteDesktopMode(site, it) },
                            onRemove = { onSiteDesktopMode(site, null) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = 4.dp, top = 8.dp)
            .semantics { heading() },
    )
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column { content() }
    }
}

@Composable
private fun ChoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun SwitchRow(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SiteOverrideRow(
    site: String,
    desktop: Boolean,
    onDesktopChange: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = site,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    if (desktop) R.string.browser_settings_site_desktop_on
                    else R.string.browser_settings_site_desktop_off,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(checked = desktop, onCheckedChange = onDesktopChange)
        TextButton(onClick = onRemove) {
            Text(stringResource(R.string.browser_settings_site_remove))
        }
    }
}
