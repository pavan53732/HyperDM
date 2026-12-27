package com.hyperdm.app.settings.torrent

import android.content.Context
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import com.hyperdm.downloads.torrent.IpFilterAction
import com.hyperdm.downloads.torrent.IpFilterRule
import com.hyperdm.downloads.torrent.TrackerAnnouncePolicy
import com.hyperdm.downloads.torrent.TrackerConfig
import com.hyperdm.downloads.torrent.TrackerListFetcher
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Private `SharedPreferences`-backed [TorrentSettingsStore] for the torrent settings screen
 * (W11-08). The snapshot is small and non-secret: tracker announce URLs the user typed, the
 * announce/PeX policy, IP filter ranges and the move-on-complete destination. Values are written
 * with `commit()` so a change survives a process kill right after leaving the screen. A corrupt
 * or unreadable record falls back to [TorrentSettingsSnapshot.DEFAULT] instead of crashing.
 */
class SharedPreferencesTorrentSettingsStore(
    context: Context,
    preferencesName: String = DEFAULT_PREFERENCES_NAME,
) : TorrentSettingsStore {
    private val preferences = context.applicationContext
        .getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    override suspend fun load(): TorrentSettingsSnapshot {
        val raw = preferences.getString(KEY_SNAPSHOT, null) ?: return TorrentSettingsSnapshot.DEFAULT
        return runCatching { decode(raw) }.getOrDefault(TorrentSettingsSnapshot.DEFAULT)
    }

    override suspend fun save(snapshot: TorrentSettingsSnapshot) {
        val encoded = encode(snapshot)
        if (!preferences.edit().putString(KEY_SNAPSHOT, encoded).commit()) {
            throw IOException("Torrent settings could not be stored.")
        }
    }

    private fun encode(snapshot: TorrentSettingsSnapshot): String {
        val root = JSONObject()
        val policy = snapshot.announcePolicy
        root.put(
            "announcePolicy",
            JSONObject()
                .put("announceToAllTrackers", policy.announceToAllTrackers)
                .put("announceToAllTiers", policy.announceToAllTiers)
                .put("enableIncomingPex", policy.enableIncomingPex)
                .put("enableOutgoingPex", policy.enableOutgoingPex),
        )
        val trackers = JSONArray()
        snapshot.trackers.forEach { t ->
            trackers.put(
                JSONObject()
                    .put("url", t.url)
                    .put("tier", t.tier)
                    .put("enabled", t.enabled)
                    .put("source", t.source.name),
            )
        }
        root.put("trackers", trackers)
        root.put("ipFilterEnabled", snapshot.ipFilterEnabled)
        val rules = JSONArray()
        snapshot.ipFilterRules.forEach { r ->
            rules.put(
                JSONObject()
                    .put("startIp", r.startIp)
                    .put("endIp", r.endIp)
                    .put("action", r.action.name),
            )
        }
        root.put("ipFilterRules", rules)
        root.put("moveOnCompleteEnabled", snapshot.moveOnCompleteEnabled)
        root.put("moveDestination", snapshot.moveDestination)
        return root.toString()
    }

    private fun decode(raw: String): TorrentSettingsSnapshot {
        val root = JSONObject(raw)
        val policyJson = root.optJSONObject("announcePolicy")
        val policy = if (policyJson == null) {
            TrackerAnnouncePolicy.DEFAULT
        } else {
            TrackerAnnouncePolicy(
                announceToAllTrackers = policyJson.optBoolean("announceToAllTrackers", false),
                announceToAllTiers = policyJson.optBoolean("announceToAllTiers", false),
                enableIncomingPex = policyJson.optBoolean("enableIncomingPex", true),
                enableOutgoingPex = policyJson.optBoolean("enableOutgoingPex", true),
            )
        }
        val trackersJson = root.optJSONArray("trackers") ?: JSONArray()
        val trackers = ArrayList<TrackerConfig>(trackersJson.length())
        for (i in 0 until trackersJson.length()) {
            val item = trackersJson.optJSONObject(i) ?: continue
            val url = item.optString("url", "")
            val parsed = TrackerConfig.parse(
                raw = url,
                tier = item.optInt("tier", 0).coerceIn(0, TorrentSettingsModelConstants.MAX_TRACKER_TIER),
                enabled = item.optBoolean("enabled", true),
                source = com.hyperdm.downloads.torrent.TrackerSource.entries
                    .firstOrNull { it.name == item.optString("source") }
                    ?: com.hyperdm.downloads.torrent.TrackerSource.USER,
            ) ?: continue
            trackers.add(parsed)
        }
        val rulesJson = root.optJSONArray("ipFilterRules") ?: JSONArray()
        val rules = ArrayList<IpFilterRule>(rulesJson.length())
        for (i in 0 until rulesJson.length()) {
            val item = rulesJson.optJSONObject(i) ?: continue
            val startIp = item.optString("startIp", "")
            if (startIp.isBlank()) continue
            val endIp = item.optString("endIp", startIp).ifBlank { startIp }
            val action = IpFilterAction.entries.firstOrNull { it.name == item.optString("action") }
                ?: IpFilterAction.BLOCK
            runCatching {
                rules.add(IpFilterRule(startIp = startIp, endIp = endIp, action = action))
            }
        }
        return TorrentSettingsSnapshot(
            trackers = trackers,
            announcePolicy = policy,
            ipFilterEnabled = root.optBoolean("ipFilterEnabled", false),
            ipFilterRules = rules,
            moveOnCompleteEnabled = root.optBoolean("moveOnCompleteEnabled", false),
            moveDestination = root.optString("moveDestination", ""),
        )
    }

    companion object {
        const val DEFAULT_PREFERENCES_NAME = "hyperdm_torrent_settings"
        private const val KEY_SNAPSHOT = "snapshot_v1"
    }
}

/** Local mirror of the model constant so the store does not depend on a top-level import name. */
private object TorrentSettingsModelConstants {
    const val MAX_TRACKER_TIER = 9
}

/**
 * Fetches a remote tracker list through the shared `:core` HTTP client. No cookies, tab context
 * or credentials are attached; the request carries only the validated list URL. The exception
 * message is fixed text and never includes the URL; [com.hyperdm.downloads.torrent.TrackerManager]
 * maps any failure to a typed `NETWORK_UNAVAILABLE` error.
 */
class HttpTrackerListFetcher(
    private val http: HttpClient,
) : TrackerListFetcher {
    override suspend fun fetch(url: String): String {
        val result = http.probe(RequestContext(url = url), maxBytes = MAX_BYTES)
        if (result.code !in 200..299) throw IOException("Tracker list request failed.")
        val body = result.bytes?.toString(Charsets.UTF_8) ?: throw IOException("Tracker list request failed.")
        return body
    }

    private companion object {
        const val MAX_BYTES = 512L * 1024
    }
}

/**
 * Built-in default public tracker list (one URL per line, merged at tier 0 as `DEFAULT_LIST`).
 * Kept short and protocol-valid; users can replace it with their own list URL.
 */
object BuiltInTorrentDefaultTrackers : TorrentDefaultTrackers {
    private val PUBLIC_TRACKERS: List<String> = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.dler.org:6969/announce",
    )

    override suspend fun load(): List<String> = PUBLIC_TRACKERS
}
