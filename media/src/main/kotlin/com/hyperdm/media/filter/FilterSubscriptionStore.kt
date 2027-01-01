package com.hyperdm.media.filter

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Base64

data class FilterSubscription(
    val id: String,
    val name: String,
    val uri: String,
    val enabled: Boolean = true,
)

/** Persistent configuration matching the 1DM+ Filter settings dialog (§4 item 47). */
data class FilterSettings(
    val useHostsToBlockWebsite: Boolean = true,
    val autoUpdateEnabled: Boolean = false,
    val autoUpdateIntervalDays: Int = 7,
    val downloadParts: Int = 4,
    val lastAutoUpdateEpochMs: Long = 0L,
) {
    fun clamped(): FilterSettings = copy(
        autoUpdateIntervalDays = autoUpdateIntervalDays.coerceIn(1, 365),
        downloadParts = downloadParts.coerceIn(1, 16),
        lastAutoUpdateEpochMs = lastAutoUpdateEpochMs.coerceAtLeast(0L),
    )
}

/** Per-source build status so users can inspect rule counts and sync health. */
data class FilterSourceStatus(
    val sourceId: String,
    val ruleCount: Int = 0,
    val lastError: String? = null,
    val updatedAtEpochMs: Long = 0L,
)

/** Curated HTTPS hosts/filter list presets for one-tap setup. */
data class FilterPreset(
    val id: String,
    val name: String,
    val uri: String,
)

/** A persistence boundary whose implementation is a private app preference file, not a log. */
interface FilterPreferenceStorage {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun remove(key: String)
}

/** Serializes source configuration and cached text. No raw URLs are included in error messages. */
class FilterSubscriptionStore(
    private val storage: FilterPreferenceStorage,
    private val cacheStorage: FilterPreferenceStorage = storage,
) {
    private val _sources = MutableStateFlow(readSources())
    val sources: StateFlow<List<FilterSubscription>> = _sources.asStateFlow()
    private val _manualRules = MutableStateFlow(storage.read(MANUAL).orEmpty())
    val manualRules: StateFlow<String> = _manualRules.asStateFlow()
    private val _cosmeticRules = MutableStateFlow(storage.read(COSMETIC).orEmpty())
    val cosmeticRules: StateFlow<String> = _cosmeticRules.asStateFlow()
    private val _cachedRuleCount = MutableStateFlow(storage.read(RULE_COUNT)?.toIntOrNull() ?: 0)
    val cachedRuleCount: StateFlow<Int> = _cachedRuleCount.asStateFlow()
    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<FilterSettings> = _settings.asStateFlow()
    private val _sourceStatuses = MutableStateFlow<Map<String, FilterSourceStatus>>(emptyMap())
    val sourceStatuses: StateFlow<Map<String, FilterSourceStatus>> = _sourceStatuses.asStateFlow()

    fun saveSettings(next: FilterSettings) {
        val clamped = next.clamped()
        _settings.value = clamped
        persistSettings(clamped)
    }

    fun isAutoUpdateDue(nowMs: Long): Boolean {
        val current = _settings.value
        if (!current.autoUpdateEnabled) return false
        val intervalMs = current.autoUpdateIntervalDays.toLong() * MILLIS_PER_DAY
        return current.lastAutoUpdateEpochMs <= 0L || (nowMs - current.lastAutoUpdateEpochMs) >= intervalMs
    }

    fun recordAutoUpdate(epochMs: Long) {
        val next = _settings.value.copy(lastAutoUpdateEpochMs = epochMs.coerceAtLeast(0L))
        _settings.value = next
        persistSettings(next)
    }

    fun recordSourceStatuses(statuses: Map<String, FilterSourceStatus>) {
        _sourceStatuses.value = statuses
    }

    fun setSourceEnabled(id: String, enabled: Boolean) {
        _sources.value = _sources.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        persistSources()
    }

    fun removeSource(id: String) {
        if (_sources.value.none { it.id == id }) return
        _sources.value = _sources.value.filterNot { it.id == id }
        cacheStorage.remove("cache.$id")
        persistSources()
    }

    fun addSubscription(name: String, uri: String): FilterEditResult {
        val trimmedName = name.trim().take(80)
        val location = uri.trim()
        if (trimmedName.isEmpty()) return FilterEditResult.Invalid("Name is required")
        if (!supportedUri(location)) return FilterEditResult.Invalid("Use a HTTP or HTTPS subscription URL")
        if (_sources.value.any { it.uri.equals(location, ignoreCase = true) }) {
            return FilterEditResult.Invalid("Subscription already exists")
        }
        val id = "subscription-${(storage.read(NEXT_ID)?.toLongOrNull() ?: 1L)}"
        storage.write(NEXT_ID, (id.removePrefix("subscription-").toLong() + 1).toString())
        _sources.value = _sources.value + FilterSubscription(id, trimmedName, location)
        persistSources()
        return FilterEditResult.Added(id)
    }

    fun saveManualRules(value: String) {
        if (value.length > MAX_CHARS) return
        _manualRules.value = value
        storage.write(MANUAL, value)
    }

    fun saveCosmeticRules(value: String) {
        if (value.length > MAX_CHARS) return
        _cosmeticRules.value = value
        storage.write(COSMETIC, value)
    }

    fun cachedText(id: String): String? = cacheStorage.read("cache.$id") ?: storage.read("cache.$id")

    fun cacheSubscription(id: String, text: String) {
        cacheStorage.write("cache.$id", text)
        if (cacheStorage !== storage) storage.remove("cache.$id")
    }

    fun recordCachedRuleCount(rules: Int) {
        val safe = rules.coerceAtLeast(0)
        _cachedRuleCount.value = safe
        storage.write(RULE_COUNT, safe.toString())
    }

    /** Clears cached parsed/received subscription text but preserves manual source configuration. */
    fun clearCache() {
        _sources.value.forEach {
            cacheStorage.remove("cache.${it.id}")
            if (cacheStorage !== storage) storage.remove("cache.${it.id}")
        }
        storage.remove(RULE_COUNT)
        _cachedRuleCount.value = 0
        _sourceStatuses.value = emptyMap()
    }

    fun resetDefaults() {
        clearCache()
        _manualRules.value = ""
        _cosmeticRules.value = ""
        _sources.value = defaults()
        _settings.value = FilterSettings()
        storage.remove(MANUAL)
        storage.remove(COSMETIC)
        storage.remove(NEXT_ID)
        storage.remove(SOURCES)
        storage.remove(SETTINGS)
    }

    private fun persistSettings(settings: FilterSettings) {
        val encoded = listOf(
            if (settings.useHostsToBlockWebsite) "1" else "0",
            if (settings.autoUpdateEnabled) "1" else "0",
            settings.autoUpdateIntervalDays.toString(),
            settings.downloadParts.toString(),
            settings.lastAutoUpdateEpochMs.toString(),
        ).joinToString("|")
        storage.write(SETTINGS, encoded)
    }

    private fun readSettings(): FilterSettings = try {
        val raw = storage.read(SETTINGS) ?: return FilterSettings()
        val parts = raw.split('|')
        if (parts.size < 4) return FilterSettings()
        FilterSettings(
            useHostsToBlockWebsite = parts[0] == "1",
            autoUpdateEnabled = parts[1] == "1",
            autoUpdateIntervalDays = parts[2].toIntOrNull() ?: 7,
            downloadParts = parts[3].toIntOrNull() ?: 4,
            lastAutoUpdateEpochMs = parts.getOrNull(4)?.toLongOrNull() ?: 0L,
        ).clamped()
    } catch (_: Exception) { FilterSettings() }

    private fun persistSources() = storage.write(SOURCES, _sources.value.joinToString("\n") { source ->
        listOf(source.id, source.name, source.uri).joinToString("|") {
            Base64.getEncoder().encodeToString(it.toByteArray(StandardCharsets.UTF_8))
        } + "|${if (source.enabled) 1 else 0}" })

    private fun readSources(): List<FilterSubscription> = try {
        val fields = storage.read(SOURCES)?.takeIf { it.length < MAX_CHARS }?.lineSequence()
            ?.filter { it.isNotBlank() }?.map { record ->
                val field = record.split('|')
                    .dropLast(1).map { String(Base64.getDecoder().decode(it), StandardCharsets.UTF_8) }
                val enabled = record.endsWith("|1")
                require(field.size == 3 && supportedUri(field[2]))
                FilterSubscription(field[0], field[1].take(80), field[2], enabled)
            }?.toList()
        fields?.take(MAX_SOURCES) ?: defaults()
    } catch (_: Exception) { defaults() }

    private fun supportedUri(value: String): Boolean = try {
        val uri = URI(value.removePrefix("loadurl:"))
        uri.scheme in setOf("http", "https") && uri.host != null && uri.userInfo == null
    } catch (_: Exception) { false }

    companion object {
        private const val SOURCES = "sources"
        private const val MANUAL = "manual"
        private const val COSMETIC = "cosmetic"
        private const val RULE_COUNT = "count"
        private const val NEXT_ID = "next"
        private const val SETTINGS = "settings"
        private const val MILLIS_PER_DAY = 86_400_000L
        private const val MAX_CHARS = 16 * 1024 * 1024
        private const val MAX_SOURCES = 32
        fun defaults() = listOf(FilterSubscription("builtin", "Built-in rules", "loadurl:https://localhost/hyperdm/empty", true))
        fun presets() = listOf(
            FilterPreset("stevenblack", "StevenBlack Unified Hosts", "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"),
            FilterPreset("adguard_dns", "AdGuard DNS Filter", "https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt"),
            FilterPreset("easylist", "EasyList", "https://easylist.to/easylist/easylist.txt"),
        )
    }
}

sealed interface FilterEditResult {
    data class Added(val id: String) : FilterEditResult
    data class Invalid(val message: String) : FilterEditResult
}

object CosmeticRuleCodec {
    fun export(rules: List<CosmeticRule>): String = rules.joinToString("\n") {
        "${it.domains.joinToString(",")}##${it.selector}"
    }
}
