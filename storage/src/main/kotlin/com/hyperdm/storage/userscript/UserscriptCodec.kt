package com.hyperdm.storage.userscript

import com.hyperdm.browser.userscript.ScriptAccessLevel
import com.hyperdm.browser.userscript.ScriptPermissionChange
import com.hyperdm.browser.userscript.ScriptPermissionChangeReason
import com.hyperdm.browser.userscript.ScriptPermissionSnapshot
import com.hyperdm.core.userscript.UserscriptLimits
import com.hyperdm.storage.backup.BackupJson

/** Typed result of [UserscriptSnapshotCodec.decode]. */
sealed interface UserscriptSnapshotDecodeResult {
    data class Decoded(val snapshot: ScriptPermissionSnapshot) : UserscriptSnapshotDecodeResult
    data class Invalid(val reason: String) : UserscriptSnapshotDecodeResult
}

/**
 * Pure-JVM JSON codec for the persisted approved [ScriptPermissionSnapshot].
 *
 * Uses the storage module's dependency-free [BackupJson] (no `org.json`, no Android classes), so
 * the format is testable on a plain JVM and identical on Android.
 *
 * Format (`formatVersion` 1):
 * ```json
 * {"formatVersion":1,"version":"1.2.0","grants":["GM_setValue"],"matches":["https://example.com/app/%2A"],
 *  "excludeMatches":[],"includes":[],"excludes":[],"connects":["api.example.com"],
 *  "requires":[],"resources":[]}
 * ```
 *
 * Rules:
 * - Encode canonicalises every list (distinct, lexicographic) and writes keys in a fixed order,
 *   so equal snapshots always produce byte-identical JSON.
 * - Decode is bounded: at most [UserscriptStorageLimits.MAX_SNAPSHOT_ENTRIES_PER_CATEGORY] entries
 *   per list, at most [UserscriptStorageLimits.MAX_SNAPSHOT_TOKEN_LENGTH] characters per token,
 *   nesting depth capped by [BackupJson].
 * - Unknown object keys are ignored (forward compatible). Missing list fields decode as empty
 *   lists; a missing/null `version` decodes as null. A missing, non-integer or unsupported
 *   `formatVersion`, a non-object root, malformed JSON, wrong field types, or a limit violation
 *   returns [UserscriptSnapshotDecodeResult.Invalid] with a stable, log-safe reason.
 * - Decoded lists are re-canonicalised (distinct, sorted); semantic normalisation of patterns
 *   remains [com.hyperdm.browser.userscript.ScriptPermissionDiff]'s responsibility.
 */
object UserscriptSnapshotCodec {

    const val FORMAT_VERSION: Int = 1

    private class CodecFailure(val reason: String) : Exception(reason)

    private fun fail(reason: String): Nothing = throw CodecFailure(reason)

    /** Serializes [snapshot] in canonical form. */
    fun encode(snapshot: ScriptPermissionSnapshot): String {
        val canonical = canonicalize(snapshot)
        val json = linkedMapOf<String, Any?>(
            "formatVersion" to FORMAT_VERSION,
            "version" to canonical.version,
            "grants" to canonical.grants,
            "matches" to canonical.matches,
            "excludeMatches" to canonical.excludeMatches,
            "includes" to canonical.includes,
            "excludes" to canonical.excludes,
            "connects" to canonical.connects,
            "requires" to canonical.requires,
            "resources" to canonical.resources,
        )
        return BackupJson.stringify(json)
    }

    /** Parses and validates a serialized snapshot; never throws for malformed input. */
    fun decode(json: String): UserscriptSnapshotDecodeResult = try {
        UserscriptSnapshotDecodeResult.Decoded(decodeOrThrow(json))
    } catch (failure: CodecFailure) {
        UserscriptSnapshotDecodeResult.Invalid(failure.reason)
    }

    /** Canonical form shared by encode and decode: lists are distinct and lexicographically sorted. */
    fun canonicalize(snapshot: ScriptPermissionSnapshot): ScriptPermissionSnapshot = ScriptPermissionSnapshot(
        version = snapshot.version?.takeIf { it.isNotBlank() },
        grants = snapshot.grants.distinct().sorted(),
        matches = snapshot.matches.distinct().sorted(),
        excludeMatches = snapshot.excludeMatches.distinct().sorted(),
        includes = snapshot.includes.distinct().sorted(),
        excludes = snapshot.excludes.distinct().sorted(),
        connects = snapshot.connects.distinct().sorted(),
        requires = snapshot.requires.distinct().sorted(),
        resources = snapshot.resources.distinct().sorted(),
    )

    private fun decodeOrThrow(json: String): ScriptPermissionSnapshot {
        val root = parseJson(json)
        val map = root as? Map<*, *> ?: fail("root is not an object")
        val format = integerOrNull(map["formatVersion"]) ?: fail("missing or invalid formatVersion")
        if (format != FORMAT_VERSION.toLong()) fail("unsupported formatVersion")
        val version = when (val raw = map["version"]) {
            null -> null
            is String -> raw.takeIf { it.isNotBlank() }
            else -> fail("version is not a string")
        }
        return canonicalize(
            ScriptPermissionSnapshot(
                version = version,
                grants = readStringList(map, "grants"),
                matches = readStringList(map, "matches"),
                excludeMatches = readStringList(map, "excludeMatches"),
                includes = readStringList(map, "includes"),
                excludes = readStringList(map, "excludes"),
                connects = readStringList(map, "connects"),
                requires = readStringList(map, "requires"),
                resources = readStringList(map, "resources"),
            ),
        )
    }

    private fun readStringList(map: Map<*, *>, key: String): List<String> {
        if (!map.containsKey(key)) return emptyList()
        val raw = map[key] ?: return emptyList()
        val list = raw as? List<*> ?: return fail("$key is not an array")
        if (list.size > UserscriptStorageLimits.MAX_SNAPSHOT_ENTRIES_PER_CATEGORY) {
            fail("$key exceeds entry limit")
        }
        return list.map { item ->
            val token = item as? String ?: fail("$key contains a non-string entry")
            if (token.length > UserscriptStorageLimits.MAX_SNAPSHOT_TOKEN_LENGTH) {
                fail("$key entry exceeds token length limit")
            }
            token
        }
    }

    private fun parseJson(json: String): Any? = try {
        BackupJson.parse(json)
    } catch (_: BackupJson.ParseException) {
        fail("malformed JSON")
    } catch (_: IllegalArgumentException) {
        fail("malformed JSON")
    }

    private fun integerOrNull(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        is Short -> value.toLong()
        is Byte -> value.toLong()
        else -> null
    }
}

/** Typed result of [UserscriptPendingUpdateCodec.decode]. */
sealed interface UserscriptPendingUpdateDecodeResult {
    data class Decoded(val update: PendingUserscriptUpdate) : UserscriptPendingUpdateDecodeResult
    data class Invalid(val reason: String) : UserscriptPendingUpdateDecodeResult
}

/**
 * Pure-JVM JSON codec for [PendingUserscriptUpdate] (wider-access update awaiting approval).
 *
 * Format (`formatVersion` 1):
 * ```json
 * {"formatVersion":1,"availableVersion":"2.0.0","source":"// ==UserScript==...",
 *  "detectedAtEpochMs":1700000000000,"access":"WIDER_ACCESS",
 *  "changes":[{"reason":"GRANT_ADDED","target":"GM_xmlhttpRequest","widensAccess":true,"removesAccess":false}]}
 * ```
 *
 * Validation: `formatVersion` must be [FORMAT_VERSION]; `source` must be a non-empty string no
 * larger than [UserscriptLimits.MAX_SCRIPT_BYTES] UTF-8 bytes; `detectedAtEpochMs` must be an
 * integer; `access` and every change `reason` must be known enum names; at most
 * [UserscriptStorageLimits.MAX_PENDING_CHANGES] changes are accepted; unknown keys are ignored.
 * Missing optional fields (`availableVersion`, `changes`) decode as null/empty. Any malformed
 * input returns [UserscriptPendingUpdateDecodeResult.Invalid] and the store then treats the
 * pending update as absent (never auto-applied).
 */
object UserscriptPendingUpdateCodec {

    const val FORMAT_VERSION: Int = 1

    private class CodecFailure(val reason: String) : Exception(reason)

    private fun fail(reason: String): Nothing = throw CodecFailure(reason)

    /** Serializes [PendingUserscriptUpdate] in deterministic field order. */
    fun encode(update: PendingUserscriptUpdate): String {
        val json = linkedMapOf<String, Any?>(
            "formatVersion" to FORMAT_VERSION,
            "availableVersion" to update.availableVersion,
            "source" to update.source,
            "detectedAtEpochMs" to update.detectedAtEpochMs,
            "access" to update.access.name,
            "changes" to update.changes.map { change ->
                linkedMapOf<String, Any?>(
                    "reason" to change.reason.name,
                    "target" to change.target,
                    "widensAccess" to change.widensAccess,
                    "removesAccess" to change.removesAccess,
                )
            },
        )
        return BackupJson.stringify(json)
    }

    /** Parses and validates a serialized pending update; never throws for malformed input. */
    fun decode(json: String): UserscriptPendingUpdateDecodeResult = try {
        UserscriptPendingUpdateDecodeResult.Decoded(decodeOrThrow(json))
    } catch (failure: CodecFailure) {
        UserscriptPendingUpdateDecodeResult.Invalid(failure.reason)
    }

    private fun decodeOrThrow(json: String): PendingUserscriptUpdate {
        val root = parseJson(json)
        val map = root as? Map<*, *> ?: fail("root is not an object")
        val format = integerOrNull(map["formatVersion"]) ?: fail("missing or invalid formatVersion")
        if (format != FORMAT_VERSION.toLong()) fail("unsupported formatVersion")

        val availableVersion = when (val raw = map["availableVersion"]) {
            null -> null
            is String -> raw.takeIf { it.isNotBlank() }
            else -> fail("availableVersion is not a string")
        }

        val source = (map["source"] as? String) ?: fail("missing or invalid source")
        if (source.isEmpty()) fail("empty source")
        if (utf8ByteLength(source) > UserscriptLimits.MAX_SCRIPT_BYTES) fail("source exceeds script size limit")

        val detectedAt = integerOrNull(map["detectedAtEpochMs"]) ?: fail("missing or invalid detectedAtEpochMs")

        val accessName = (map["access"] as? String) ?: fail("missing or invalid access")
        val access = ScriptAccessLevel.entries.firstOrNull { it.name == accessName }
            ?: fail("unknown access level")

        val changes = readChanges(map)

        return PendingUserscriptUpdate(
            availableVersion = availableVersion,
            source = source,
            detectedAtEpochMs = detectedAt,
            access = access,
            changes = changes,
        )
    }

    private fun readChanges(map: Map<*, *>): List<ScriptPermissionChange> {
        if (!map.containsKey("changes")) return emptyList()
        val raw = map["changes"] ?: return emptyList()
        val list = raw as? List<*> ?: fail("changes is not an array")
        if (list.size > UserscriptStorageLimits.MAX_PENDING_CHANGES) fail("changes exceeds entry limit")
        return list.map { item ->
            val entry = item as? Map<*, *> ?: fail("change is not an object")
            val reasonName = (entry["reason"] as? String) ?: fail("change reason missing")
            val reason = ScriptPermissionChangeReason.entries.firstOrNull { it.name == reasonName }
                ?: fail("unknown change reason")
            val target = (entry["target"] as? String) ?: fail("change target missing")
            if (target.length > UserscriptStorageLimits.MAX_SNAPSHOT_TOKEN_LENGTH) {
                fail("change target exceeds length limit")
            }
            val widens = entry["widensAccess"] as? Boolean ?: fail("change widensAccess missing")
            val removes = entry["removesAccess"] as? Boolean ?: fail("change removesAccess missing")
            ScriptPermissionChange(
                reason = reason,
                target = target,
                widensAccess = widens,
                removesAccess = removes,
            )
        }
    }

    private fun parseJson(json: String): Any? = try {
        BackupJson.parse(json)
    } catch (_: BackupJson.ParseException) {
        fail("malformed JSON")
    } catch (_: IllegalArgumentException) {
        fail("malformed JSON")
    }

    private fun integerOrNull(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        is Short -> value.toLong()
        is Byte -> value.toLong()
        else -> null
    }

    private fun utf8ByteLength(text: String): Long = text.toByteArray(Charsets.UTF_8).size.toLong()
}
