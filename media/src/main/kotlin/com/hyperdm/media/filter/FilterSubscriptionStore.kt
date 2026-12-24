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

/** A persistence boundary whose implementation is a private app preference file, not a log. */
interface FilterPreferenceStorage {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun remove(key: String)
}

/** Serializes source configuration and cached text. No raw URLs are included in error messages. */
class FilterSubscriptionStore(private val storage: FilterPreferenceStorage) {
    private val _sources = MutableStateFlow(readSources())
    val sources: StateFlow<List<FilterSubscription>> = _sources.asStateFlow()
    private val _manualRules = MutableStateFlow(storage.read(MANUAL).orEmpty())
    val manualRules: StateFlow<String> = _manualRules.asStateFlow()
    private val _cosmeticRules = MutableStateFlow(storage.read(COSMETIC).orEmpty())
    val cosmeticRules: StateFlow<String> = _cosmeticRules.asStateFlow()
    private val _cachedRuleCount = MutableStateFlow(storage.read(RULE_COUNT)?.toIntOrNull() ?: 0)
    val cachedRuleCount: StateFlow<Int> = _cachedRuleCount.asStateFlow()

    fun setSourceEnabled(id: String, enabled: Boolean) {
        _sources.value = _sources.value.map { it.copy(enabled = enabled) }
        persistSources()
    }

    fun removeSource(id: String) {
        if (_sources.value.none { it.id == id }) return
        _sources.value = _sources.value.filterNot { it.id == id }
        storage.remove("cache.$id")
        persistSources()
    }

    fun addSubscription(name: String, uri: String): FilterEditResult {
        val trimmedName = name.trim().take(80)
        val location = uri.trim()
        if (trimmedName.isEmpty()) return FilterEditResult.Invalid("Name is required")
        if (!supportedUri(location)) return FilterEditResult.Invalid("Use a HTTP or HTTPS subscription URL")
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

    fun cachedText(id: String): String? = storage.read("cache.$id")

    fun cacheSubscription(id: String, text: String) {
        storage.write("cache.$id", text)
    }

    fun recordCachedRuleCount(rules: Int) {
        val safe = rules.coerceAtLeast(0)
        _cachedRuleCount.value = safe
        storage.write(RULE_COUNT, safe.toString())
    }

    /** Clears cached parsed/received subscription text but preserves manual source configuration. */
    fun clearCache() {
        _sources.value.forEach { storage.remove("cache.${it.id}") }
        storage.remove(RULE_COUNT)
        _cachedRuleCount.value = 0
    }

    fun resetDefaults() {
        clearCache()
        _manualRules.value = ""
        _cosmeticRules.value = ""
        _sources.value = defaults()
        storage.remove(MANUAL)
        storage.remove(COSMETIC)
        storage.remove(NEXT_ID)
        storage.remove(SOURCES)
    }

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
    } catch (_: IllegalArgumentException) { false }

    companion object {
        private const val SOURCES = "sources"
        private const val MANUAL = "manual"
        private const val COSMETIC = "cosmetic"
        private const val RULE_COUNT = "count"
        private const val NEXT_ID = "next"
        private const val MAX_CHARS = 5 * 1024 * 1024
        private const val MAX_SOURCES = 32
        fun defaults() = listOf(FilterSubscription("builtin", "Built-in rules", "loadurl:https://localhost/hyperdm/empty", true))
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
