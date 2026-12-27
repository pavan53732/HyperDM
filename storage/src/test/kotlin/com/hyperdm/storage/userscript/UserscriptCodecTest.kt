package com.hyperdm.storage.userscript

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.userscript.ScriptAccessLevel
import com.hyperdm.browser.userscript.ScriptPermissionChange
import com.hyperdm.browser.userscript.ScriptPermissionChangeReason
import com.hyperdm.browser.userscript.ScriptPermissionSnapshot
import com.hyperdm.core.userscript.UserscriptLimits
import org.junit.Test

class UserscriptCodecTest {

    private val snapshot = ScriptPermissionSnapshot(
        version = "1.2.0",
        grants = listOf("GM_setValue", "GM_getValue", "GM_setValue"),
        matches = listOf("https://example.com/*", "https://a.example.com/*"),
        excludeMatches = listOf("https://example.com/private/*"),
        includes = listOf("/^https?://example\\.org//"),
        excludes = listOf("https://example.com/logout*"),
        connects = listOf("api.example.com", "*"),
        requires = listOf("https://cdn.example.com/lib.js#sha256=abc"),
        resources = listOf("logo https://cdn.example.com/logo.png", "style https://cdn.example.com/s.css"),
    )

    private val canonical = UserscriptSnapshotCodec.canonicalize(snapshot)

    // ---- snapshot codec ----

    @Test
    fun encodeCanonicalisesListsAndOrdersKeysDeterministically() {
        val json = UserscriptSnapshotCodec.encode(snapshot)
        assertThat(json).startsWith("{\"formatVersion\":1,\"version\":\"1.2.0\",\"grants\":[")
        assertThat(json).contains("\"grants\":[\"GM_getValue\",\"GM_setValue\"]")
        assertThat(json).contains("\"connects\":[\"*\",\"api.example.com\"]")
        // Encoding the same snapshot twice is byte-identical.
        assertThat(UserscriptSnapshotCodec.encode(snapshot)).isEqualTo(json)
        assertThat(UserscriptSnapshotCodec.encode(canonical)).isEqualTo(json)
    }

    @Test
    fun encodeDecodeRoundTripPreservesCanonicalSnapshot() {
        val json = UserscriptSnapshotCodec.encode(snapshot)
        val decoded = UserscriptSnapshotCodec.decode(json)
        assertThat(decoded).isInstanceOf(UserscriptSnapshotDecodeResult.Decoded::class.java)
        val restored = (decoded as UserscriptSnapshotDecodeResult.Decoded).snapshot
        assertThat(restored).isEqualTo(canonical)
        assertThat(restored.grants).containsExactly("GM_getValue", "GM_setValue").inOrder()
        assertThat(restored.matches).hasSize(2)
        assertThat(restored.excludeMatches).containsExactly("https://example.com/private/*")
        assertThat(restored.includes).hasSize(1)
        assertThat(restored.excludes).hasSize(1)
        assertThat(restored.connects).containsExactly("*", "api.example.com").inOrder()
        assertThat(restored.requires).hasSize(1)
        assertThat(restored.resources).hasSize(2)
        // Re-encoding the decoded value is stable.
        assertThat(UserscriptSnapshotCodec.encode(restored)).isEqualTo(json)
    }

    @Test
    fun decodeIgnoresUnknownKeysAndAcceptsMissingFields() {
        val json = "{\"formatVersion\":1,\"futureField\":{\"nested\":[1,2,3]},\"grants\":[\"GM_setValue\"]}"
        val decoded = UserscriptSnapshotCodec.decode(json)
        assertThat(decoded).isInstanceOf(UserscriptSnapshotDecodeResult.Decoded::class.java)
        val restored = (decoded as UserscriptSnapshotDecodeResult.Decoded).snapshot
        assertThat(restored.version).isNull()
        assertThat(restored.grants).containsExactly("GM_setValue")
        assertThat(restored.matches).isEmpty()
        assertThat(restored.excludeMatches).isEmpty()
        assertThat(restored.includes).isEmpty()
        assertThat(restored.excludes).isEmpty()
        assertThat(restored.connects).isEmpty()
        assertThat(restored.requires).isEmpty()
        assertThat(restored.resources).isEmpty()
    }

    @Test
    fun decodeAcceptsNullVersionAndBlankVersionAsAbsent() {
        for (raw in listOf("null", "\"\"", "\"   \"")) {
            val decoded = UserscriptSnapshotCodec.decode("{\"formatVersion\":1,\"version\":$raw}")
            assertThat(decoded).isInstanceOf(UserscriptSnapshotDecodeResult.Decoded::class.java)
            assertThat((decoded as UserscriptSnapshotDecodeResult.Decoded).snapshot.version).isNull()
        }
    }

    @Test
    fun decodeReordersAndDeduplicatesLists() {
        val json = "{\"formatVersion\":1,\"matches\":[\"https://b.example.com/*\",\"https://a.example.com/*\",\"https://a.example.com/*\"]}"
        val restored = (UserscriptSnapshotCodec.decode(json) as UserscriptSnapshotDecodeResult.Decoded).snapshot
        assertThat(restored.matches)
            .containsExactly("https://a.example.com/*", "https://b.example.com/*").inOrder()
    }

    @Test
    fun decodeRejectsMalformedAndUnsupportedInput() {
        val invalidInputs = listOf(
            "",
            "not json",
            "{",
            "[]",
            "\"string\"",
            "42",
            "null",
            "{}",
            "{\"formatVersion\":\"1\"}",
            "{\"formatVersion\":2}",
            "{\"formatVersion\":0}",
            "{\"formatVersion\":1.5}",
            "{\"formatVersion\":1,\"version\":5}",
            "{\"formatVersion\":1,\"grants\":\"GM_setValue\"}",
            "{\"formatVersion\":1,\"grants\":[1,2]}",
            "{\"formatVersion\":1,\"matches\":[null]}",
            "{\"formatVersion\":1,\"grants\":{}}",
        )
        for (input in invalidInputs) {
            val result = UserscriptSnapshotCodec.decode(input)
            assertThat(result).isInstanceOf(UserscriptSnapshotDecodeResult.Invalid::class.java)
            assertThat((result as UserscriptSnapshotDecodeResult.Invalid).reason).isNotEmpty()
        }
    }

    @Test
    fun decodeEnforcesEntryAndTokenBounds() {
        val tooMany = (0..UserscriptStorageLimits.MAX_SNAPSHOT_ENTRIES_PER_CATEGORY)
            .joinToString(",", prefix = "[", postfix = "]") { "\"g$it\"" }
        val tooManyResult = UserscriptSnapshotCodec.decode("{\"formatVersion\":1,\"grants\":$tooMany}")
        assertThat(tooManyResult).isInstanceOf(UserscriptSnapshotDecodeResult.Invalid::class.java)

        val atLimit = (0 until UserscriptStorageLimits.MAX_SNAPSHOT_ENTRIES_PER_CATEGORY)
            .joinToString(",", prefix = "[", postfix = "]") { "\"g$it\"" }
        assertThat(UserscriptSnapshotCodec.decode("{\"formatVersion\":1,\"grants\":$atLimit}"))
            .isInstanceOf(UserscriptSnapshotDecodeResult.Decoded::class.java)

        val longToken = "t".repeat(UserscriptStorageLimits.MAX_SNAPSHOT_TOKEN_LENGTH + 1)
        val longResult = UserscriptSnapshotCodec.decode("{\"formatVersion\":1,\"grants\":[\"$longToken\"]}")
        assertThat(longResult).isInstanceOf(UserscriptSnapshotDecodeResult.Invalid::class.java)
    }

    // ---- pending update codec ----

    private val pending = PendingUserscriptUpdate(
        availableVersion = "2.0.0",
        source = UserscriptFixtures.scriptSource(version = "2.0.0", grants = listOf("GM_setValue", "GM_getValue")),
        detectedAtEpochMs = UserscriptFixtures.T0 + 123,
        access = ScriptAccessLevel.WIDER_ACCESS,
        changes = listOf(
            ScriptPermissionChange(ScriptPermissionChangeReason.GRANT_ADDED, "GM_getValue", widensAccess = true, removesAccess = false),
            ScriptPermissionChange(ScriptPermissionChangeReason.MATCH_ADDED, "https://api.example.com/*?…", widensAccess = true, removesAccess = false),
        ),
    )

    @Test
    fun pendingUpdateRoundTrip() {
        val json = UserscriptPendingUpdateCodec.encode(pending)
        assertThat(json).contains("\"formatVersion\":1")
        assertThat(json).contains("\"access\":\"WIDER_ACCESS\"")
        val decoded = UserscriptPendingUpdateCodec.decode(json)
        assertThat(decoded).isInstanceOf(UserscriptPendingUpdateDecodeResult.Decoded::class.java)
        assertThat((decoded as UserscriptPendingUpdateDecodeResult.Decoded).update).isEqualTo(pending)
        assertThat(decoded.update.approvalRequired).isTrue()
        assertThat(UserscriptPendingUpdateCodec.encode(decoded.update)).isEqualTo(json)
    }

    @Test
    fun pendingUpdateDecodesMissingOptionalFields() {
        val json = "{\"formatVersion\":1,\"source\":\"// ==UserScript==\\n// ==/UserScript==\",\"detectedAtEpochMs\":5,\"access\":\"WIDER_ACCESS\"}"
        val decoded = UserscriptPendingUpdateCodec.decode(json)
        assertThat(decoded).isInstanceOf(UserscriptPendingUpdateDecodeResult.Decoded::class.java)
        val update = (decoded as UserscriptPendingUpdateDecodeResult.Decoded).update
        assertThat(update.availableVersion).isNull()
        assertThat(update.changes).isEmpty()
        assertThat(update.detectedAtEpochMs).isEqualTo(5L)
        assertThat(update.access).isEqualTo(ScriptAccessLevel.WIDER_ACCESS)
    }

    @Test
    fun pendingUpdateIgnoresUnknownKeys() {
        val json = UserscriptPendingUpdateCodec.encode(pending).dropLast(1) + ",\"extra\":{\"a\":1}}"
        assertThat(UserscriptPendingUpdateCodec.decode(json))
            .isInstanceOf(UserscriptPendingUpdateDecodeResult.Decoded::class.java)
    }

    @Test
    fun pendingUpdateRejectsMalformedInput() {
        val validSource = "// ==UserScript==\\n// ==/UserScript=="
        val invalidInputs = listOf(
            "",
            "nope",
            "[]",
            "{}",
            "{\"formatVersion\":2,\"source\":\"$validSource\",\"detectedAtEpochMs\":1,\"access\":\"WIDER_ACCESS\"}",
            "{\"formatVersion\":1,\"detectedAtEpochMs\":1,\"access\":\"WIDER_ACCESS\"}",
            "{\"formatVersion\":1,\"source\":\"\",\"detectedAtEpochMs\":1,\"access\":\"WIDER_ACCESS\"}",
            "{\"formatVersion\":1,\"source\":5,\"detectedAtEpochMs\":1,\"access\":\"WIDER_ACCESS\"}",
            "{\"formatVersion\":1,\"source\":\"$validSource\",\"access\":\"WIDER_ACCESS\"}",
            "{\"formatVersion\":1,\"source\":\"$validSource\",\"detectedAtEpochMs\":1}",
            "{\"formatVersion\":1,\"source\":\"$validSource\",\"detectedAtEpochMs\":1,\"access\":\"MAYBE\"}",
            "{\"formatVersion\":1,\"source\":\"$validSource\",\"detectedAtEpochMs\":1,\"access\":\"WIDER_ACCESS\",\"availableVersion\":7}",
            "{\"formatVersion\":1,\"source\":\"$validSource\",\"detectedAtEpochMs\":1,\"access\":\"WIDER_ACCESS\",\"changes\":{}}",
            "{\"formatVersion\":1,\"source\":\"$validSource\",\"detectedAtEpochMs\":1,\"access\":\"WIDER_ACCESS\",\"changes\":[{\"reason\":\"NOPE\",\"target\":\"x\",\"widensAccess\":true,\"removesAccess\":false}]}",
            "{\"formatVersion\":1,\"source\":\"$validSource\",\"detectedAtEpochMs\":1,\"access\":\"WIDER_ACCESS\",\"changes\":[{\"reason\":\"GRANT_ADDED\",\"target\":\"x\",\"widensAccess\":true}]}",
        )
        for (input in invalidInputs) {
            val result = UserscriptPendingUpdateCodec.decode(input)
            assertThat(result).isInstanceOf(UserscriptPendingUpdateDecodeResult.Invalid::class.java)
            assertThat((result as UserscriptPendingUpdateDecodeResult.Invalid).reason).isNotEmpty()
        }
    }

    @Test
    fun pendingUpdateRejectsSourceOverScriptByteLimit() {
        val huge = "x".repeat((UserscriptLimits.MAX_SCRIPT_BYTES + 1).toInt())
        val json = "{\"formatVersion\":1,\"source\":\"$huge\",\"detectedAtEpochMs\":1,\"access\":\"WIDER_ACCESS\"}"
        assertThat(UserscriptPendingUpdateCodec.decode(json))
            .isInstanceOf(UserscriptPendingUpdateDecodeResult.Invalid::class.java)
    }

    @Test
    fun pendingUpdateRejectsTooManyChanges() {
        val changes = (0..UserscriptStorageLimits.MAX_PENDING_CHANGES).joinToString(",") {
            "{\"reason\":\"GRANT_ADDED\",\"target\":\"g$it\",\"widensAccess\":true,\"removesAccess\":false}"
        }
        val json = "{\"formatVersion\":1,\"source\":\"// ==UserScript==\",\"detectedAtEpochMs\":1," +
            "\"access\":\"WIDER_ACCESS\",\"changes\":[$changes]}"
        assertThat(UserscriptPendingUpdateCodec.decode(json))
            .isInstanceOf(UserscriptPendingUpdateDecodeResult.Invalid::class.java)
    }
}
