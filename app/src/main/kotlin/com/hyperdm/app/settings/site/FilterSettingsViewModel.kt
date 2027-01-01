package com.hyperdm.app.settings.site

import android.app.Application
import android.content.Context
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hyperdm.browser.protection.BrowserFilterRegistry
import com.hyperdm.browser.protection.BrowserFilterRule
import com.hyperdm.browser.protection.BrowserCosmeticRule
import com.hyperdm.browser.protection.BrowserFilterSnapshot
import com.hyperdm.media.filter.FilterPreferenceStorage
import com.hyperdm.media.filter.FilterSubscription
import com.hyperdm.media.filter.FilterSubscriptionStore
import com.hyperdm.media.filter.FilterRebuildException
import com.hyperdm.media.filter.FilterSnapshotBuilder
import com.hyperdm.media.filter.HttpSubscriptionReceiver
import com.hyperdm.media.filter.RebuildProgress
import com.hyperdm.media.filter.SingleQueuedFilterRebuilder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

/** Shared, application-owned filter state; ViewModel recreation never starts a competing worker. */
class FilterManagementController(private val application: Application) {
    private val preferences = application.applicationContext.getSharedPreferences("hyperdm_filter_sources", Context.MODE_PRIVATE)
    val store = FilterSubscriptionStore(
        storage = object : FilterPreferenceStorage {
            override fun read(key: String): String? = preferences.getString(key, null)
            override fun write(key: String, value: String) { preferences.edit().putString(key, value).apply() }
            override fun remove(key: String) { preferences.edit().remove(key).apply() }
        },
        cacheStorage = FileFilterCacheStorage(java.io.File(application.filesDir, "filters")),
    )
    val registry = BrowserFilterRegistry()
    private val liveAdapterRef = java.util.concurrent.atomic.AtomicReference(
        com.hyperdm.media.filter.FilterEngineAdapter(emptyList()),
    )
    val liveAdapter: com.hyperdm.media.filter.FilterEngineAdapter get() = liveAdapterRef.get()
    val rebuilt = SingleQueuedFilterRebuilder(
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default),
        FilterSnapshotBuilder(store, HttpSubscriptionReceiver())::invoke,
    )
    val rebuildProgress: StateFlow<RebuildProgress> = rebuilt.progress
    val message = MutableStateFlow<FilterManagementMessage?>(null)
    val export = MutableStateFlow<String?>(null)

    init {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launchProgress()
        requestRebuild()
        FilterUpdateScheduler.sync(application, store.settings.value)
    }
    private fun kotlinx.coroutines.CoroutineScope.launchProgress() = launch {
        rebuilt.snapshot.collect { snapshot ->
            liveAdapterRef.set(com.hyperdm.media.filter.FilterEngineAdapter(snapshot.rules))
            registry.publish(snapshot.toBrowserFilterSnapshot())
        }
    }
    fun requestRebuild() { rebuilt.requestRebuild() }
    fun checkAutoUpdateIfDue(nowMs: Long = System.currentTimeMillis()) {
        if (store.isAutoUpdateDue(nowMs)) requestRebuild()
    }
    fun saveFilterSettings(settings: com.hyperdm.media.filter.FilterSettings) {
        val prevUseHosts = store.settings.value.useHostsToBlockWebsite
        store.saveSettings(settings)
        FilterUpdateScheduler.sync(application, store.settings.value)
        message.value = FilterManagementMessage.SAVED
        if (prevUseHosts != settings.useHostsToBlockWebsite || store.isAutoUpdateDue(System.currentTimeMillis())) {
            requestRebuild()
        }
    }
    fun addPreset(preset: com.hyperdm.media.filter.FilterPreset) {
        add(preset.name, preset.uri)
    }
    fun updateSource(id: String, enabled: Boolean) { store.setSourceEnabled(id, enabled); requestRebuild() }
    fun enableAll(enabled: Boolean) {
        store.sources.value.forEach { store.setSourceEnabled(it.id, enabled) }
        requestRebuild()
    }
    fun remove(id: String) { store.removeSource(id); requestRebuild() }
    fun add(name: String, uri: String) {
        val result = store.addSubscription(name, uri)
        message.value = if (result is com.hyperdm.media.filter.FilterEditResult.Added) FilterManagementMessage.SAVED
            else FilterManagementMessage.INVALID_URL
        if (result is com.hyperdm.media.filter.FilterEditResult.Added) requestRebuild()
    }
    fun saveManual(text: String) {
        if (text.length > MAX_CHARS) { message.value = FilterManagementMessage.TOO_LARGE; return }
        store.saveManualRules(text); message.value = FilterManagementMessage.SAVED; requestRebuild()
    }
    fun saveCosmetic(host: String? = null, selector: String? = null, text: String? = null) {
        val value = text ?: if (host != null && selector != null) appendCosmetic(host, selector) else return
        if (value.length > MAX_CHARS) { message.value = FilterManagementMessage.TOO_LARGE; return }
        store.saveCosmeticRules(value); message.value = FilterManagementMessage.SAVED; requestRebuild()
    }
    private fun appendCosmetic(host: String, selector: String): String {
        val normalized = host.trim().lowercase().removeSuffix(".")
        if (normalized.isBlank() || '/' in normalized || selector.isBlank() || '{' in selector || '}' in selector) {
            message.value = FilterManagementMessage.INVALID_RULE; return store.cosmeticRules.value
        }
        return (store.cosmeticRules.value.split('\n') + "$normalized##$selector").joinToString("\n")
    }
    fun consumeMessage() { message.value = null }
    fun import(subscription: Boolean, text: String) {
        if (text.length > MAX_CHARS) { message.value = FilterManagementMessage.TOO_LARGE; return }
        if (subscription) {
            if (text.lines().none { it.isNotBlank() && !it.startsWith('!') }) { message.value = FilterManagementMessage.INVALID_RULE; return }
            store.saveManualRules(text.trim())
        } else {
            val parsed = com.hyperdm.media.filter.CosmeticRuleParser.parse(text)
            if (parsed.isEmpty() && text.any { !it.isWhitespace() }) { message.value = FilterManagementMessage.INVALID_RULE; return }
            store.saveCosmeticRules(text.trim())
        }
        message.value = FilterManagementMessage.SAVED; requestRebuild()
    }
    fun clearCache() { store.clearCache(); message.value = FilterManagementMessage.CLEARED; requestRebuild() }
    fun reset() { store.resetDefaults(); message.value = FilterManagementMessage.RESET; requestRebuild() }
    companion object { const val MAX_CHARS = 4 * 1024 * 1024 }
}
fun com.hyperdm.media.filter.FilterSnapshot.toBrowserFilterSnapshot() = BrowserFilterSnapshot(
    network = rules.map { BrowserFilterRule(
        hostPattern = it.hostPattern,
        pathPattern = it.pathPattern,
        allow = it.exception,
        sourceName = it.sourceName,
        source = it.hostPattern,
        original = it.source ?: it.hostPattern,
        thirdPartyOnly = it.thirdPartyOnly,
        requestType = it.requestType.name,
        domains = it.domains,
    ) },
    cosmetic = cosmeticRules.flatMap { rule ->
        rule.domains.map { BrowserCosmeticRule(it, rule.selector, rule.source) }
    },
)

enum class FilterManagementMessage { SAVED, INVALID_URL, TOO_LARGE, INVALID_RULE, CLEARED, RESET }

class FilterSettingsViewModel(application: Application) : AndroidViewModel(application) {
    val controller = FILTER_MANAGEMENT.get(application)
    val sources = controller.store.sources
    val settings = controller.store.settings
    val sourceStatuses = controller.store.sourceStatuses
    val cachedRuleCount = controller.store.cachedRuleCount
    val manualText = controller.store.manualRules
    val cosmeticText = controller.store.cosmeticRules
    val progress = controller.rebuildProgress
    val message = controller.message

    fun importDocument(uri: android.net.Uri, subscription: Boolean) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                        input.readNBytes(FilterManagementController.MAX_CHARS + 1).toString(Charsets.UTF_8)
                    } ?: error("Unable to open selected document")
                }
            }
            result.onSuccess { controller.import(subscription, it) }
                .onFailure { controller.message.value = FilterManagementMessage.INVALID_RULE }
        }
    }

    fun exportDocument(uri: android.net.Uri, subscription: Boolean) {
        viewModelScope.launch {
            val value = if (subscription) controller.store.manualRules.value else controller.store.cosmeticRules.value
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use { output ->
                        output.write(value.toByteArray(Charsets.UTF_8))
                    } ?: error("Unable to open destination document")
                }
            }
            controller.message.value = if (result.isSuccess) FilterManagementMessage.SAVED else FilterManagementMessage.INVALID_RULE
        }
    }
}
object FILTER_MANAGEMENT {
    @Volatile private var controller: FilterManagementController? = null
    fun get(app: Context): FilterManagementController {
        val application = requireNotNull(app.applicationContext as? Application) {
            "Filter management requires an application context"
        }
        return controller ?: synchronized(this) {
            controller ?: FilterManagementController(application).also { controller = it }
        }
    }
    fun registry(app: Context) = get(app).registry
}
