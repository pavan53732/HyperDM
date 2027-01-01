package com.hyperdm.storage.tabs

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * A single HLS/DASH quality variant of a media item.
 *
 * [url] points at a manifest or segment playlist and is redacted in [toString].
 */
data class CachedTabMediaVariant(
    val url: String,
    val resolution: String? = null,
    val codecs: String? = null,
    val bandwidth: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
) {
    override fun toString(): String =
        "CachedTabMediaVariant(url=${redactForLog(url)}, resolution=$resolution, " +
            "codecs=$codecs, bandwidth=$bandwidth, width=$width, height=$height)"
}

/**
 * A single audio/subtitle track of a media item.
 *
 * [url] points at a track manifest and is redacted in [toString].
 */
data class CachedTabMediaTrack(
    val url: String,
    val kind: String,
    val label: String? = null,
    val language: String? = null,
) {
    override fun toString(): String =
        "CachedTabMediaTrack(url=${redactForLog(url)}, kind=$kind, label=$label, " +
            "language=$language)"
}

/**
 * A media item captured for a tab.
 *
 * [url], [referrer] and every variant/track URL are redacted in [toString] so they can never
 * leak into logs.
 */
data class CachedTabMedia(
    val id: String,
    val tabId: String,
    val url: String,
    val title: String,
    val mimeType: String? = null,
    val qualityLabel: String? = null,
    val referrer: String? = null,
    val capturedAtMs: Long = System.currentTimeMillis(),
    val variants: List<CachedTabMediaVariant> = emptyList(),
    val tracks: List<CachedTabMediaTrack> = emptyList(),
    val durationMs: Long? = null,
    val estimatedSizeBytes: Long? = null,
    val segmentCount: Int? = null,
) {
    override fun toString(): String =
        "CachedTabMedia(id=$id, tabId=$tabId, url=${redactForLog(url)}, title=$title, " +
            "mimeType=$mimeType, qualityLabel=$qualityLabel, " +
            "referrer=${redactForLog(referrer)}, capturedAtMs=$capturedAtMs, " +
            "variantCount=${variants.size}, trackCount=${tracks.size}, " +
            "durationMs=$durationMs, estimatedSizeBytes=$estimatedSizeBytes, " +
            "segmentCount=$segmentCount)"
}

/**
 * Room-backed per-tab media cache (Wave 1).
 *
 * Keeps the media a tab surfaced so it can be restored after a restart, and exposes a
 * per-tab count for badge rendering.
 */
class RoomTabMediaCache(
    private val dao: TabPersistenceDao,
) {

    suspend fun put(item: CachedTabMedia) {
        dao.upsertMedia(item.toEntity())
    }

    suspend fun putAll(items: List<CachedTabMedia>) {
        if (items.isEmpty()) return
        dao.upsertAllMedia(items.map { it.toEntity() })
    }

    suspend fun getForTab(tabId: String): List<CachedTabMedia> =
        dao.getMediaForTab(tabId).map { it.toCached() }

    suspend fun countForTab(tabId: String): Int = dao.countMediaForTab(tabId)

    fun observeCountForTab(tabId: String): Flow<Int> = dao.observeMediaCountForTab(tabId)

    /**
     * Per-tab media counts for every tab that owns media, keyed by tab id.
     *
     * One grouped query feeds all badges, so a 1,000-tab session costs a single observation
     * instead of one per row. Only counts are exposed; no URL, cookie or token leaves the cache.
     */
    fun observeAllTabMediaCounts(): Flow<Map<String, Int>> =
        dao.observeAllMediaCounts().map { rows -> rows.associate { it.tabId to it.count } }

    suspend fun deleteForTab(tabId: String) {
        dao.deleteMediaForTab(tabId)
    }

    private fun CachedTabMedia.toEntity(): TabMediaCacheEntity =
        TabMediaCacheEntity(
            id = id,
            tabId = tabId,
            url = url,
            title = title,
            mimeType = mimeType,
            qualityLabel = qualityLabel,
            referrer = referrer,
            capturedAtMs = capturedAtMs,
            variantsJson = encodeVariants(variants),
            tracksJson = encodeTracks(tracks),
            durationMs = durationMs,
            estimatedSizeBytes = estimatedSizeBytes,
            segmentCount = segmentCount,
        )

    private fun TabMediaCacheEntity.toCached(): CachedTabMedia =
        CachedTabMedia(
            id = id,
            tabId = tabId,
            url = url,
            title = title,
            mimeType = mimeType,
            qualityLabel = qualityLabel,
            referrer = referrer,
            capturedAtMs = capturedAtMs,
            variants = decodeVariants(variantsJson),
            tracks = decodeTracks(tracksJson),
            durationMs = durationMs,
            estimatedSizeBytes = estimatedSizeBytes,
            segmentCount = segmentCount,
        )

    /**
     * Serialises [variants] to a JSON array, or `null` when there is nothing to store.
     *
     * The payload contains raw manifest URLs, so it is never logged.
     */
    private fun encodeVariants(variants: List<CachedTabMediaVariant>): String? {
        if (variants.isEmpty()) return null
        return try {
            val array = JSONArray()
            variants.forEach { variant ->
                array.put(
                    JSONObject().apply {
                        put(KEY_URL, variant.url)
                        variant.resolution?.let { put(KEY_RESOLUTION, it) }
                        variant.codecs?.let { put(KEY_CODECS, it) }
                        variant.bandwidth?.let { put(KEY_BANDWIDTH, it) }
                        variant.width?.let { put(KEY_WIDTH, it) }
                        variant.height?.let { put(KEY_HEIGHT, it) }
                    },
                )
            }
            array.toString()
        } catch (e: JSONException) {
            null
        }
    }

    /**
     * Serialises [tracks] to a JSON array, or `null` when there is nothing to store.
     *
     * The payload contains raw track URLs, so it is never logged.
     */
    private fun encodeTracks(tracks: List<CachedTabMediaTrack>): String? {
        if (tracks.isEmpty()) return null
        return try {
            val array = JSONArray()
            tracks.forEach { track ->
                array.put(
                    JSONObject().apply {
                        put(KEY_URL, track.url)
                        put(KEY_KIND, track.kind)
                        track.label?.let { put(KEY_LABEL, it) }
                        track.language?.let { put(KEY_LANGUAGE, it) }
                    },
                )
            }
            array.toString()
        } catch (e: JSONException) {
            null
        }
    }

    /** Decodes [json] into variants, returning an empty list for missing or malformed data. */
    private fun decodeVariants(json: String?): List<CachedTabMediaVariant> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(json)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val url = obj.optStringOrNull(KEY_URL) ?: return@mapNotNull null
                CachedTabMediaVariant(
                    url = url,
                    resolution = obj.optStringOrNull(KEY_RESOLUTION),
                    codecs = obj.optStringOrNull(KEY_CODECS),
                    bandwidth = obj.optIntOrNull(KEY_BANDWIDTH),
                    width = obj.optIntOrNull(KEY_WIDTH),
                    height = obj.optIntOrNull(KEY_HEIGHT),
                )
            }
        } catch (e: JSONException) {
            emptyList()
        }
    }

    /** Decodes [json] into tracks, returning an empty list for missing or malformed data. */
    private fun decodeTracks(json: String?): List<CachedTabMediaTrack> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(json)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val url = obj.optStringOrNull(KEY_URL) ?: return@mapNotNull null
                val kind = obj.optStringOrNull(KEY_KIND) ?: return@mapNotNull null
                CachedTabMediaTrack(
                    url = url,
                    kind = kind,
                    label = obj.optStringOrNull(KEY_LABEL),
                    language = obj.optStringOrNull(KEY_LANGUAGE),
                )
            }
        } catch (e: JSONException) {
            emptyList()
        }
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.optIntOrNull(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        return optInt(key)
    }

    private companion object {
        const val KEY_URL = "url"
        const val KEY_RESOLUTION = "resolution"
        const val KEY_CODECS = "codecs"
        const val KEY_BANDWIDTH = "bandwidth"
        const val KEY_WIDTH = "width"
        const val KEY_HEIGHT = "height"
        const val KEY_KIND = "kind"
        const val KEY_LABEL = "label"
        const val KEY_LANGUAGE = "language"
    }
}
