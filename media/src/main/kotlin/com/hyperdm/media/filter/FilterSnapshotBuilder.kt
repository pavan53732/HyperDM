package com.hyperdm.media.filter

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Safe single-source fetch, with no log or exception message containing its URI. */
interface SubscriptionReceiver {
    suspend fun receive(source: FilterSubscription): String
}

class HttpSubscriptionReceiver(
    private val client: OkHttpClient = OkHttpClient(),
) : SubscriptionReceiver {
    override suspend fun receive(source: FilterSubscription): String = withContext(Dispatchers.IO) {
        val uri = source.uri.removePrefix("loadurl:")
        val request = Request.Builder().url(uri).header("Accept", "text/plain, */*;q=0.1").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw FilterRebuildException("Subscription server returned ${response.code}")
            val body = response.body ?: throw FilterRebuildException("Subscription returned no rules")
            if (body.contentLength() > MAX_BYTES) throw FilterRebuildException("Subscription exceeds size limit")
            val text = body.source().inputStream().use { input ->
                val bytes = input.readNBytes(MAX_BYTES.toInt() + 1)
                if (bytes.size > MAX_BYTES) throw FilterRebuildException("Subscription exceeds size limit")
                String(bytes, Charsets.UTF_8)
            }
            text
        }
    }

    companion object { private const val MAX_BYTES = 4L * 1024 * 1024 }
}

/** Updates only successful enabled subscription caches; a failed source never erases a good one. */
class FilterSnapshotBuilder(
    private val store: FilterSubscriptionStore,
    private val receiver: SubscriptionReceiver,
) {
    suspend operator fun invoke(report: (RebuildProgress) -> Unit): FilterSnapshot {
        val enabled = store.sources.value.filter { it.enabled }
        report(RebuildProgress(0, enabled.size + 1))
        val rules = mutableListOf<FilterRule>()
        val cosmetics = mutableListOf<CosmeticRule>()
        var rejected = 0
        fun addText(text: String, name: String) {
            val validLines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("!") && !it.startsWith("[") }
            val parsed = validLines.mapNotNull { FilterRuleParser.parseLine(it, name) }
            val cosmetic = CosmeticRuleParser.parse(text)
            rejected += validLines.size - parsed.size - cosmetic.size
            rules += parsed
            cosmetics += cosmetic
        }
        suspend fun local() {
            val lines = store.manualRules.value.lines().map { it.trim() }.filter { it.isNotEmpty() }
            lines.filter { it.startsWith("loadurl:", ignoreCase = true) }.forEach { entry ->
                val source = FilterSubscription("manual-loadurl", "Manual URL rules", entry)
                if (source.uri.substringAfter(':').equals("local", true)) addText("", "Manual rules")
                else addText(receiver.receive(source), source.name)
            }
            addText(lines.filterNot { it.startsWith("loadurl:", ignoreCase = true) }.joinToString("\n"), "Manual rules")
        }
        addText(store.cosmeticRules.value, "Manual hide-element rules")
        local()
        enabled.forEach { source ->
            if (source.id != "builtin") {
                val text = try {
                    receiver.receive(source).also { store.cacheSubscription(source.id, it) }
                } catch (e: FilterRebuildException) {
                    store.cachedText(source.id) ?: throw FilterRebuildException("Subscription unavailable: ${source.name}", e)
                }
                addText(text, source.name)
            }
            report(RebuildProgress(enabled.indexOf(source) + 1, enabled.size + 1, rejected))
        }
        store.recordCachedRuleCount(rules.size + cosmetics.size)
        val snapshot = FilterSnapshot(rules, cosmetics)
        report(RebuildProgress(enabled.size + 1, enabled.size + 1, rejected))
        return snapshot
    }
}
