package com.hyperdm.media.filter

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Safe single-source fetch, with no log or exception message containing its URI. */
interface SubscriptionReceiver {
    suspend fun receive(source: FilterSubscription): String
    suspend fun receive(source: FilterSubscription, parts: Int): String = receive(source)
}

class HttpSubscriptionReceiver(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .dns(com.hyperdm.core.network.PublicOnlyDns)
        .addInterceptor { chain ->
            val request = chain.request()
            com.hyperdm.core.network.PublicOnlyDns.rejectIfPrivateLiteral(request.url.host)
            chain.proceed(request)
        }
        .build(),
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

    override suspend fun receive(source: FilterSubscription, parts: Int): String {
        val partCount = parts.coerceIn(1, 16)
        if (partCount <= 1) return receive(source)
        val uri = source.uri.removePrefix("loadurl:")
        val headInfo = withContext(Dispatchers.IO) {
            runCatching {
                val headReq = Request.Builder().url(uri).head().header("Accept", "text/plain, */*;q=0.1").build()
                client.newCall(headReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val acceptsRanges = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                    if (acceptsRanges && len in MIN_MULTIPART_BYTES..MAX_BYTES) len else null
                }
            }.getOrNull()
        } ?: return receive(source)

        val chunkSize = (headInfo + partCount - 1) / partCount
        val ranges = (0 until partCount).mapNotNull { idx ->
            val start = idx * chunkSize
            if (start >= headInfo) null else start to minOf(headInfo - 1, start + chunkSize - 1)
        }
        val chunks = runCatching {
            coroutineScope {
                ranges.map { (start, end) ->
                    async(Dispatchers.IO) {
                        val req = Request.Builder()
                            .url(uri)
                            .header("Accept", "text/plain, */*;q=0.1")
                            .header("Range", "bytes=$start-$end")
                            .build()
                        client.newCall(req).execute().use { resp ->
                            if (resp.code != 206) throw FilterRebuildException("Range unsupported")
                            val body = resp.body ?: throw FilterRebuildException("Empty range body")
                            body.bytes()
                        }
                    }
                }.awaitAll()
            }
        }.getOrNull() ?: return receive(source)

        val out = ByteArrayOutputStream(headInfo.toInt().coerceAtMost(MAX_BYTES.toInt()))
        chunks.forEach { out.write(it) }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    companion object {
        private const val MIN_MULTIPART_BYTES = 256L * 1024L
        private const val MAX_BYTES = 16L * 1024 * 1024
    }
}

/** Updates only successful enabled subscription caches; a failed source never erases a good one. */
class FilterSnapshotBuilder(
    private val store: FilterSubscriptionStore,
    private val receiver: SubscriptionReceiver,
) {
    suspend operator fun invoke(report: (RebuildProgress) -> Unit): FilterSnapshot {
        val enabled = store.sources.value.filter { it.enabled }
        val settings = store.settings.value
        val nowMs = System.currentTimeMillis()
        report(RebuildProgress(0, enabled.size + 1))
        val rules = mutableListOf<FilterRule>()
        val cosmetics = mutableListOf<CosmeticRule>()
        val statuses = LinkedHashMap<String, FilterSourceStatus>()
        var rejected = 0
        fun addText(text: String, name: String): Int {
            var addedCount = 0
            val validLines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("!") && !it.startsWith("[") }
            validLines.forEach { line ->
                val hostsRules = FilterRuleParser.parseHostsEntries(line, name)
                if (hostsRules.isNotEmpty() && !line.startsWith("||") && !line.startsWith("@@") &&
                    !line.startsWith("popup||") && !line.startsWith("document||") && "##" !in line && "#@#" !in line
                ) {
                    hostsRules.forEach { hr ->
                        rules += hr
                        addedCount++
                        if (settings.useHostsToBlockWebsite) {
                            rules += hr.copy(category = FilterRuleCategory.DOCUMENT, requestType = ResourceType.DOCUMENT)
                        }
                    }
                } else {
                    val parsed = FilterRuleParser.parseLine(line, name)
                    if (parsed != null) {
                        rules += parsed
                        addedCount++
                        if (parsed.isHostsEntry && settings.useHostsToBlockWebsite) {
                            rules += parsed.copy(category = FilterRuleCategory.DOCUMENT, requestType = ResourceType.DOCUMENT)
                        }
                    } else if ("##" !in line && "#@#" !in line) {
                        rejected++
                    }
                }
            }
            val cosmetic = CosmeticRuleParser.parse(text)
            cosmetics += cosmetic
            return addedCount + cosmetic.size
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
        enabled.forEachIndexed { index, source ->
            if (source.id != "builtin") {
                var errorMsg: String? = null
                val text = try {
                    receiver.receive(source, settings.downloadParts).also { store.cacheSubscription(source.id, it) }
                } catch (e: FilterRebuildException) {
                    errorMsg = e.message
                    store.cachedText(source.id) ?: throw FilterRebuildException("Subscription unavailable: ${source.name}", e)
                }
                val count = addText(text, source.name)
                statuses[source.id] = FilterSourceStatus(
                    sourceId = source.id,
                    ruleCount = count,
                    lastError = errorMsg,
                    updatedAtEpochMs = nowMs,
                )
            } else {
                statuses[source.id] = FilterSourceStatus(
                    sourceId = source.id,
                    ruleCount = 0,
                    updatedAtEpochMs = nowMs,
                )
            }
            report(RebuildProgress(index + 1, enabled.size + 1, rejected))
        }
        store.recordSourceStatuses(statuses)
        store.recordCachedRuleCount(rules.size + cosmetics.size)
        if (settings.autoUpdateEnabled && statuses.values.none { it.lastError != null }) {
            store.recordAutoUpdate(nowMs)
        }
        val snapshot = FilterSnapshot(rules, cosmetics)
        report(RebuildProgress(enabled.size + 1, enabled.size + 1, rejected))
        return snapshot
    }
}
