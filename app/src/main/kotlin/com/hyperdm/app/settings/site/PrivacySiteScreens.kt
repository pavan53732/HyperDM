package com.hyperdm.app.settings.site

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.app.R
import com.hyperdm.browser.security.*
import kotlinx.coroutines.launch

@Composable
private fun SettingSwitch(title: Int, description: Int, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(stringResource(title))
            Text(stringResource(description), style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingScaffold(title: Int, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(title)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.Close, stringResource(R.string.close)) } },
        )
    }) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

class PrivacySettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val webRtcPreference = GeckoWebRtcPreference()
    val webRtcBlocked = mutableStateOf<Boolean?>(null)
    val webRtcError = mutableStateOf(false)

    fun readWebRtc() {
        webRtcError.value = false
        webRtcPreference.read { result ->
            webRtcBlocked.value = result.getOrNull()
            webRtcError.value = result.isFailure
        }
    }

    fun setWebRtcBlocked(blocked: Boolean) {
        webRtcBlocked.value = null
        webRtcPreference.setBlocked(blocked) { result ->
            webRtcBlocked.value = result.getOrNull()
            webRtcError.value = result.isFailure
            result.onSuccess { actual -> update { it.copy(webRtcBlocked = actual) } }
        }
    }

    val privacy = BrowserPrivacyPreferencesStore(application)
    val state = privacy.state
    val dns = mutableStateOf(privacy.dnsConfiguration())
    fun update(transform: (BrowserPrivacyPreferences) -> BrowserPrivacyPreferences) {
        privacy.update(transform)
        val next = privacy.state.value
        com.hyperdm.browser.protection.BrowserExtensionPort.saveData = next.saveData
        com.hyperdm.browser.protection.BrowserExtensionPort.globalFilteringEnabled = next.adBlocking
        com.hyperdm.browser.protection.BrowserExtensionPort.publishPrivacy()
        com.hyperdm.browser.protection.BrowserExtensionPort.publishFilters(com.hyperdm.browser.protection.BrowserExtensionPort.filterRegistry.snapshot)
    }
    fun permission(kind: SitePermissionKind, value: SitePermissionDecision) {
        update {
            it.copy(permissions = when (kind) {
                SitePermissionKind.CAMERA -> it.permissions.copy(camera = value)
                SitePermissionKind.MICROPHONE -> it.permissions.copy(microphone = value)
                SitePermissionKind.LOCATION -> it.permissions.copy(location = value)
                SitePermissionKind.EXTERNAL_APPS -> it.permissions.copy(externalApps = value)
            })
        }
    }
    fun selectDns(configuration: DnsConfiguration) {
        if (privacy.setDns(configuration)) dns.value = configuration
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun PrivacySettingsScreen(onBack: () -> Unit, onManageFilters: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val model = remember(context.applicationContext as Application) { PrivacySettingsViewModel(context.applicationContext as Application) }
    val state by model.state.collectAsState()
    val dns by model.dns
    val actualWebRtcBlocked by model.webRtcBlocked
    val webRtcError by model.webRtcError
    LaunchedEffect(Unit) { model.readWebRtc() }
    var custom by remember(dns) { mutableStateOf(dns.customEndpoint.orEmpty()) }
    SettingScaffold(R.string.privacy_title, onBack) {
        SettingSwitch(R.string.privacy_ad_blocking, R.string.privacy_ad_blocking_description, state.adBlocking) { model.update { s -> s.copy(adBlocking = it) } }
        SettingSwitch(R.string.privacy_save_data, R.string.privacy_save_data_description, state.saveData) { model.update { s -> s.copy(saveData = it) } }
        val selectedFlags = ArrayList<Triple<Int, Int, (BrowserPrivacyPreferences, Boolean) -> BrowserPrivacyPreferences>>()
        selectedFlags += Triple(R.string.privacy_history_exit, R.string.privacy_clear_exit_description, { s, value -> s.copy(clearHistoryOnExit = value) })
        selectedFlags += Triple(R.string.privacy_cookies_exit, R.string.privacy_clear_exit_description, { s, value -> s.copy(clearCookiesOnExit = value) })
        selectedFlags += Triple(R.string.privacy_cache_exit, R.string.privacy_clear_exit_description, { s, value -> s.copy(clearCacheOnExit = value) })
        selectedFlags += Triple(R.string.privacy_site_data_exit, R.string.privacy_clear_exit_description, { s, value -> s.copy(clearSiteDataOnExit = value) })
        listOf(state.clearHistoryOnExit, state.clearCookiesOnExit, state.clearCacheOnExit, state.clearSiteDataOnExit)
            .forEachIndexed { index, checked ->
                val (title, description, transform) = selectedFlags[index]
                SettingSwitch(title, description, checked) { model.update { s -> transform(s, it) } }
            }
        HorizontalDivider()
        Text(stringResource(R.string.privacy_permissions), style = MaterialTheme.typography.titleMedium)
        SitePermissionKind.entries.forEach { kind ->
            val value = when (kind) { SitePermissionKind.CAMERA -> state.permissions.camera; SitePermissionKind.MICROPHONE -> state.permissions.microphone; SitePermissionKind.LOCATION -> state.permissions.location; SitePermissionKind.EXTERNAL_APPS -> state.permissions.externalApps }
            Text(stringResource(when (kind) { SitePermissionKind.CAMERA -> R.string.permission_camera; SitePermissionKind.MICROPHONE -> R.string.permission_microphone; SitePermissionKind.LOCATION -> R.string.permission_location; SitePermissionKind.EXTERNAL_APPS -> R.string.permission_external }))
            PrivacyPolicyChoice(value) { model.permission(kind, it) }
        }
        HorizontalDivider()
        Text(stringResource(R.string.privacy_secured_dns), style = MaterialTheme.typography.titleMedium)
        DnsPreset.entries.forEach { preset ->
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                RadioButton(selected = dns.preset == preset, enabled = preset !in setOf(DnsPreset.DOT_UNSUPPORTED, DnsPreset.CUSTOM_DOT_UNSUPPORTED), onClick = { model.selectDns(DnsConfiguration(preset, custom)) })
                Text(stringResource(when (preset) {
                    DnsPreset.SYSTEM -> R.string.dns_system
                    DnsPreset.CLOUDFLARE -> R.string.dns_cloudflare
                    DnsPreset.GOOGLE -> R.string.dns_google
                    DnsPreset.QUAD9 -> R.string.dns_quad9
                    DnsPreset.CUSTOM -> R.string.dns_custom_doh
                    DnsPreset.DOT_UNSUPPORTED -> R.string.dns_dot
                    DnsPreset.CUSTOM_DOT_UNSUPPORTED -> R.string.dns_dot_custom
                }), modifier = Modifier.weight(1f).padding(top = 12.dp))
            }
        }
        if (dns.preset in setOf(DnsPreset.CUSTOM, DnsPreset.CUSTOM_DOT_UNSUPPORTED)) {
            OutlinedTextField(value = custom, onValueChange = { custom = it }, label = { Text(stringResource(R.string.dns_endpoint)) }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { model.selectDns(DnsConfiguration(dns.preset, custom)) }) { Text(stringResource(R.string.filter_save)) }
        }
        if (dns.preset == DnsPreset.CUSTOM) Text(stringResource(if (dns.validate() == DnsValidation.SUPPORTED) R.string.dns_applies_on_restart else R.string.dns_invalid), color = MaterialTheme.colorScheme.primary)
        if (dns.preset in setOf(DnsPreset.DOT_UNSUPPORTED, DnsPreset.CUSTOM_DOT_UNSUPPORTED)) Text(stringResource(R.string.webrtc_unavailable), color = MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.privacy_doh_note), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.privacy_web_rtc_description), style = MaterialTheme.typography.bodySmall)
        SettingSwitch(R.string.privacy_web_rtc_title, R.string.privacy_web_rtc_description,
            actualWebRtcBlocked == true, enabled = actualWebRtcBlocked != null) { model.setWebRtcBlocked(it) }
        if (actualWebRtcBlocked == null || webRtcError) {
            Text(stringResource(R.string.webrtc_unavailable), color = MaterialTheme.colorScheme.error)
        }
        TextButton(onClick = onManageFilters) { Text(stringResource(R.string.filter_manage)) }
    }
}
@Composable private fun PrivacyPolicyChoice(value: SitePermissionDecision, select: (SitePermissionDecision) -> Unit) {
    Row { SitePermissionDecision.entries.forEach { choice ->
        FilterChip(selected = value == choice, onClick = { select(choice) }, label = { Text(stringResource(when (choice) { SitePermissionDecision.ASK -> R.string.filter_allow; SitePermissionDecision.ALLOW -> R.string.privacy_allow; SitePermissionDecision.DENY -> R.string.filter_block })) }, modifier = Modifier.padding(end = 6.dp))
    } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun FilterManagementScreen(onBack: () -> Unit) {
    val application = androidx.compose.ui.platform.LocalContext.current.applicationContext as Application
    val vm = remember { FilterSettingsViewModel(application) }
    val c = vm.controller
    val sources by c.store.sources.collectAsState()
    val settings by vm.settings.collectAsState()
    val sourceStatuses by vm.sourceStatuses.collectAsState()
    val cachedRuleCount by vm.cachedRuleCount.collectAsState()
    val progress by c.rebuildProgress.collectAsState()
    val message by c.message.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var manual by remember { mutableStateOf(c.store.manualRules.value) }
    var cosmetics by remember { mutableStateOf(c.store.cosmeticRules.value) }
    var name by remember { mutableStateOf("") }; var url by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }; var selector by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    var showFilterSettings by remember { mutableStateOf(false) }
    val import = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importDocument(it, subscription = tab != 2) }
    }
    val export = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let { vm.exportDocument(it, subscription = tab != 2) }
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { c.checkAutoUpdateIfDue() }
    message?.let {
        val text = stringResource(when (it) { FilterManagementMessage.SAVED -> R.string.filter_saved; FilterManagementMessage.INVALID_URL -> R.string.filter_invalid_url; FilterManagementMessage.TOO_LARGE -> R.string.filter_too_large; FilterManagementMessage.INVALID_RULE -> R.string.filter_invalid_rule; FilterManagementMessage.CLEARED -> R.string.cache_clear_done; FilterManagementMessage.RESET -> R.string.done })
        LaunchedEffect(it) { snackbar.showSnackbar(text); c.consumeMessage() }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.filter_manage)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.Close, stringResource(R.string.close)) } },
                actions = {
                    IconButton(onClick = { showFilterSettings = true }) {
                        Icon(Icons.Default.Settings, stringResource(R.string.filter_settings_title))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row {
                listOf(R.string.filters_title, R.string.manual_filter_title, R.string.filter_hide_elements_title).forEachIndexed { i, res ->
                    FilterChip(selected = tab == i, onClick = { tab = i }, label = { Text(stringResource(res)) }, modifier = Modifier.padding(end = 8.dp))
                }
            }
            if (progress.running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.filter_rebuild_progress, progress.completedSources, progress.totalSources))
            Text(stringResource(R.string.filter_total_rules, cachedRuleCount), style = MaterialTheme.typography.bodySmall)
            progress.error?.let { Text(stringResource(R.string.filter_build_failed), color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = c::requestRebuild) { Text(stringResource(R.string.filter_rebuild)) }
                OutlinedButton(onClick = { showFilterSettings = true }) { Text(stringResource(R.string.filter_settings_title)) }
            }
            if (tab == 0) {
                Row { Button({ confirm = false }) { Text(stringResource(R.string.cache_clear)) }; TextButton({ confirm = true }) { Text(stringResource(R.string.restore_defaults)) } }
                sources.forEach { source ->
                    val status = sourceStatuses[source.id]
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(source.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (status != null) {
                                Text(
                                    stringResource(
                                        if (status.lastError != null) R.string.filter_source_cached_fallback else R.string.filter_source_rules,
                                        status.ruleCount,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (status.lastError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Switch(source.enabled, { c.updateSource(source.id, it) })
                        if (source.id != "builtin") IconButton({ c.remove(source.id) }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                }
                Row { TextButton({ c.enableAll(true) }) { Text(stringResource(R.string.filter_enable_all)) }; TextButton({ c.enableAll(false) }) { Text(stringResource(R.string.filter_disable_all)) } }
                HorizontalDivider()
                Text(stringResource(R.string.filter_presets_title), style = MaterialTheme.typography.titleSmall)
                com.hyperdm.media.filter.FilterSubscriptionStore.presets().forEach { preset ->
                    val alreadyAdded = sources.any { it.uri.equals(preset.uri, ignoreCase = true) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(preset.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { c.addPreset(preset) }, enabled = !alreadyAdded) {
                            Text(stringResource(if (alreadyAdded) R.string.filter_preset_added else R.string.filter_add))
                        }
                    }
                }
                HorizontalDivider()
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.filter_source_name)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(url, { url = it }, label = { Text(stringResource(R.string.filter_subscription_url)) }, modifier = Modifier.fillMaxWidth())
                Button({ c.add(name, url); name = ""; url = "" }) { Text(stringResource(R.string.filter_add)) }
                TextButton({ tab = 2 }) { Text(stringResource(R.string.filter_hide_elements_tip)) }
            } else if (tab == 1) {
                OutlinedTextField(manual, { manual = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 260.dp), label = { Text(stringResource(R.string.manual_filter_default_hint)) })
                TextButton({ export.launch("hyperdm-filter-rules.txt") }) { Text(stringResource(R.string.filter_export)) }; TextButton({ import.launch(arrayOf("text/plain")) }) { Text(stringResource(R.string.import_filters)) }
                Row { Button({ c.saveManual(manual) }) { Text(stringResource(R.string.filter_save)) }; TextButton({ c.import(true, "example.com##iframe[src*=\"ads\"]") }) { Text(stringResource(R.string.filter_create_ads)) } }
                Text(stringResource(R.string.filter_supported_syntax), style = MaterialTheme.typography.bodySmall)
            } else {
                OutlinedTextField(host, { host = it }, label = { Text(stringResource(R.string.site_host)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(selector, { selector = it }, label = { Text(stringResource(R.string.css_selector)) }, modifier = Modifier.fillMaxWidth())
                Button({ c.saveCosmetic(host, selector) }) { Text(stringResource(R.string.filter_create) ) }
                HorizontalDivider(); OutlinedTextField(cosmetics, { cosmetics = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp))
                Row { Button({ c.saveCosmetic(text = cosmetics) }) { Text(stringResource(R.string.filter_save)) }; TextButton({ export.launch("hyperdm-hide-elements.txt") }) { Text(stringResource(R.string.filter_export)) }; TextButton({ import.launch(arrayOf("text/plain")) }) { Text(stringResource(R.string.import_filters)) } }
            }
        }
    }
    if (showFilterSettings) {
        FilterSettingsDialog(
            initial = settings,
            onDismiss = { showFilterSettings = false },
            onSave = { next ->
                c.saveFilterSettings(next)
                showFilterSettings = false
            },
        )
    }
    if (confirm == null) return
    val reset = confirm ?: return
    AlertDialog(
        onDismissRequest = { confirm = null },
        confirmButton = {
            TextButton(onClick = {
                if (reset) c.reset() else c.clearCache()
                confirm = null
            }) { Text(stringResource(R.string.done)) }
        },
        dismissButton = {
            TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) }
        },
        text = {
            Text(stringResource(
                if (reset) R.string.restore_defaults_confirmation else R.string.cache_clear_confirmation,
            ))
        },
    )
}

@Composable
private fun FilterSettingsDialog(
    initial: com.hyperdm.media.filter.FilterSettings,
    onDismiss: () -> Unit,
    onSave: (com.hyperdm.media.filter.FilterSettings) -> Unit,
) {
    var useHosts by remember(initial) { mutableStateOf(initial.useHostsToBlockWebsite) }
    var autoUpdate by remember(initial) { mutableStateOf(initial.autoUpdateEnabled) }
    var intervalText by remember(initial) { mutableStateOf(initial.autoUpdateIntervalDays.toString()) }
    var partsText by remember(initial) { mutableStateOf(initial.downloadParts.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.filter_settings_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.filter_use_hosts_block), Modifier.weight(1f).padding(end = 8.dp))
                    Checkbox(checked = useHosts, onCheckedChange = { useHosts = it })
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.filter_enable_auto_update), Modifier.weight(1f).padding(end = 8.dp))
                    Checkbox(checked = autoUpdate, onCheckedChange = { autoUpdate = it })
                }
                OutlinedTextField(
                    value = intervalText,
                    onValueChange = { value -> intervalText = value.filter { it.isDigit() }.take(3) },
                    label = { Text(stringResource(R.string.filter_auto_update_interval)) },
                    enabled = autoUpdate,
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = partsText,
                    onValueChange = { value -> partsText = value.filter { it.isDigit() }.take(2) },
                    label = { Text(stringResource(R.string.filter_download_parts)) },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    initial.copy(
                        useHostsToBlockWebsite = useHosts,
                        autoUpdateEnabled = autoUpdate,
                        autoUpdateIntervalDays = intervalText.toIntOrNull() ?: initial.autoUpdateIntervalDays,
                        downloadParts = partsText.toIntOrNull() ?: initial.downloadParts,
                    ).clamped(),
                )
            }) { Text(stringResource(R.string.filter_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
