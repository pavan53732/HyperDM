package com.hyperdm.core.userscript

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class UserscriptGrantAndDependencyTest {

    private fun parseOk(source: String): UserscriptManifest = when (val result = UserscriptHeaderParser.parse(source)) {
        is UserscriptParseResult.Success -> result.manifest
        is UserscriptParseResult.Failure -> throw AssertionError("Expected success but got ${result.errors}")
    }

    private fun parseErrors(source: String): List<UserscriptParseError> =
        when (val result = UserscriptHeaderParser.parse(source)) {
            is UserscriptParseResult.Success -> throw AssertionError("Expected failure but parsed $result")
            is UserscriptParseResult.Failure -> result.errors
        }

    private fun header(vararg lines: String): String = buildString {
        appendLine("// ==UserScript==")
        appendLine("// @name Grants")
        for (line in lines) appendLine("// $line")
        appendLine("// ==/UserScript==")
    }

    // --- @grant -------------------------------------------------------------

    @Test
    fun `absent grant is unspecified and exposes no gm apis`() {
        val manifest = parseOk(header())
        assertThat(manifest.grants.mode).isEqualTo(UserscriptGrantMode.UNSPECIFIED)
        assertThat(manifest.grants.names).isEmpty()
        assertThat(manifest.grants.usesGmApis).isFalse()
        assertThat(manifest.grants.isNone).isTrue()
    }

    @Test
    fun `grant none resolves to none mode`() {
        val manifest = parseOk(header("@grant none"))
        assertThat(manifest.grants.mode).isEqualTo(UserscriptGrantMode.NONE)
        assertThat(manifest.grants.names).isEmpty()
        assertThat(manifest.grants.isNone).isTrue()
        assertThat(manifest.grants.usesGmApis).isFalse()
    }

    @Test
    fun `grant none is case insensitive and repeatable`() {
        val manifest = parseOk(header("@grant NONE", "@grant None"))
        assertThat(manifest.grants.mode).isEqualTo(UserscriptGrantMode.NONE)
    }

    @Test
    fun `named grants accumulate in declaration order without duplicates`() {
        val manifest = parseOk(
            header(
                "@grant GM_setValue",
                "@grant GM_getValue",
                "@grant GM_setValue",
                "@grant GM.deleteValue",
                "@grant unsafeWindow",
                "@grant window.close",
            ),
        )
        assertThat(manifest.grants.mode).isEqualTo(UserscriptGrantMode.NAMED)
        assertThat(manifest.grants.names).containsExactly(
            "GM_setValue",
            "GM_getValue",
            "GM.deleteValue",
            "unsafeWindow",
            "window.close",
        ).inOrder()
        assertThat(manifest.grants.usesGmApis).isTrue()
        assertThat(manifest.grants.isNone).isFalse()
    }

    @Test
    fun `multiple grant tokens on one line are split on comma or whitespace`() {
        val manifest = parseOk(header("@grant GM_setValue GM_getValue, GM_xmlhttpRequest"))
        assertThat(manifest.grants.names)
            .containsExactly("GM_setValue", "GM_getValue", "GM_xmlhttpRequest").inOrder()
    }

    @Test
    fun `grant none combined with named grants is contradictory`() {
        val errors = parseErrors(header("@grant none", "@grant GM_setValue"))
        assertThat(errors.map { it.code }).containsExactly(UserscriptParseErrorCode.CONTRADICTORY_GRANT)
        assertThat(errors.single().key).isEqualTo("grant")
        assertThat(errors.single().line).isEqualTo(3)

        val sameLine = parseErrors(header("@grant none, GM_setValue"))
        assertThat(sameLine.map { it.code }).containsExactly(UserscriptParseErrorCode.CONTRADICTORY_GRANT)
        assertThat(sameLine.single().line).isEqualTo(3)
    }

    @Test
    fun `malformed grant tokens and empty grant values are rejected`() {
        for (bad in listOf("@grant 123abc", "@grant GM_setValue()", "@grant -gm", "@grant GM..set", "@grant a-b")) {
            val errors = parseErrors(header(bad))
            assertWithMessage("errors for $bad").that(errors.map { it.code }).contains(UserscriptParseErrorCode.INVALID_GRANT)
            assertThat(errors.first { it.code == UserscriptParseErrorCode.INVALID_GRANT }.key).isEqualTo("grant")
            assertThat(errors.first { it.code == UserscriptParseErrorCode.INVALID_GRANT }.line).isEqualTo(3)
        }

        val empty = parseErrors(header("@grant"))
        assertThat(empty.single().code).isEqualTo(UserscriptParseErrorCode.EMPTY_VALUE)
    }

    @Test
    fun `grants model exposes helpers consistently`() {
        val named = UserscriptGrants(UserscriptGrantMode.NAMED, listOf("GM_setValue"))
        assertThat(named.usesGmApis).isTrue()
        assertThat(named.isNone).isFalse()
        assertThat(UserscriptGrants(UserscriptGrantMode.NONE).isNone).isTrue()
        assertThat(UserscriptGrants(UserscriptGrantMode.UNSPECIFIED).usesGmApis).isFalse()
    }

    // --- @require -----------------------------------------------------------

    @Test
    fun `require entries are parsed in order with normalised urls`() {
        val manifest = parseOk(
            header(
                "@require https://cdn.example.com/lib.js",
                "@require HTTPS://CDN.Example.com/Other.js",
                "@require http://cdn.example.com:8080/third.js",
            ),
        )
        assertThat(manifest.requires.map { it.url }).containsExactly(
            "https://cdn.example.com/lib.js",
            "https://cdn.example.com/Other.js",
            "http://cdn.example.com:8080/third.js",
        ).inOrder()
        assertThat(manifest.requires.map { it.integritySha256 }).containsExactly(null, null, null).inOrder()
    }

    @Test
    fun `require sha256 integrity suffix is extracted and lowercased`() {
        val upper = "ABCDEF0123456789".repeat(4)
        val manifest = parseOk(
            header(
                "@require https://cdn.example.com/lib.js#sha256=$upper",
            ),
        )
        assertThat(manifest.requires.single().url).isEqualTo("https://cdn.example.com/lib.js")
        assertThat(manifest.requires.single().integritySha256).isEqualTo(upper.lowercase())
    }

    @Test
    fun `require integrity suffix must be 64 hex characters`() {
        for (suffix in listOf("abc", "z".repeat(64), "a".repeat(63), "a".repeat(65), "SHA256:" + "a".repeat(64))) {
            val errors = parseErrors(header("@require https://cdn.example.com/lib.js#sha256=$suffix"))
            assertWithMessage("suffix $suffix").that(errors.map { it.code })
                .contains(UserscriptParseErrorCode.INVALID_INTEGRITY_HASH)
            assertThat(errors.first { it.code == UserscriptParseErrorCode.INVALID_INTEGRITY_HASH }.key).isEqualTo("require")
        }
    }

    @Test
    fun `require deduplicates identical url and hash but keeps differing hashes`() {
        val hash = "a".repeat(64)
        val manifest = parseOk(
            header(
                "@require https://cdn.example.com/lib.js",
                "@require https://cdn.example.com/lib.js",
                "@require https://cdn.example.com/lib.js#sha256=$hash",
                "@require https://cdn.example.com/lib.js#sha256=$hash",
            ),
        )
        assertThat(manifest.requires).hasSize(2)
        assertThat(manifest.requires[0].integritySha256).isNull()
        assertThat(manifest.requires[1].integritySha256).isEqualTo(hash)
    }

    @Test
    fun `require rejects invalid urls and empty values`() {
        val errors = parseErrors(
            header(
                "@require ftp://cdn.example.com/lib.js",
                "@require https://user:secret@cdn.example.com/lib.js",
                "@require https://",
                "@require",
            ),
        )
        assertThat(errors.map { it.code }).containsExactly(
            UserscriptParseErrorCode.INVALID_URL,
            UserscriptParseErrorCode.INVALID_URL,
            UserscriptParseErrorCode.INVALID_URL,
            UserscriptParseErrorCode.EMPTY_VALUE,
        ).inOrder()
        // Error details must never echo the raw credential-bearing URL.
        assertThat(errors[1].detail).doesNotContain("secret")
        assertThat(errors[1].detail).doesNotContain("user")
    }

    @Test
    fun `require cap is enforced`() {
        val lines = (0 until UserscriptLimits.MAX_REQUIRES).map { "@require https://cdn.example.com/$it.js" }
        assertThat(parseOk(header(*lines.toTypedArray())).requires).hasSize(UserscriptLimits.MAX_REQUIRES)

        val tooMany = header(*(lines + "@require https://cdn.example.com/extra.js").toTypedArray())
        val errors = parseErrors(tooMany)
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.TOO_MANY_ENTRIES)
        assertThat(errors.single().key).isEqualTo("require")
    }

    // --- @resource ----------------------------------------------------------

    @Test
    fun `resource entries are parsed with name and normalised url`() {
        val manifest = parseOk(
            header(
                "@resource logo https://cdn.example.com/logo.png",
                "@resource style.css  https://CDN.Example.com/style.css",
                "@resource data-v1.2_x HTTPS://cdn.example.com/data.json",
            ),
        )
        assertThat(manifest.resources).containsExactly(
            UserscriptResource("logo", "https://cdn.example.com/logo.png"),
            UserscriptResource("style.css", "https://cdn.example.com/style.css"),
            UserscriptResource("data-v1.2_x", "https://cdn.example.com/data.json"),
        ).inOrder()
    }

    @Test
    fun `resource duplicates and malformed forms are rejected`() {
        val duplicate = parseErrors(
            header(
                "@resource logo https://cdn.example.com/logo.png",
                "@resource logo https://cdn.example.com/other.png",
            ),
        )
        assertThat(duplicate.map { it.code }).containsExactly(UserscriptParseErrorCode.DUPLICATE_RESOURCE_NAME)
        assertThat(duplicate.single().line).isEqualTo(4)

        val malformed = parseErrors(
            header(
                "@resource onlyname",
                "@resource a b c",
                "@resource bad/name https://cdn.example.com/a.png",
                "@resource",
            ),
        )
        assertThat(malformed.map { it.code }).containsExactly(
            UserscriptParseErrorCode.INVALID_RESOURCE,
            UserscriptParseErrorCode.INVALID_RESOURCE,
            UserscriptParseErrorCode.INVALID_RESOURCE,
            UserscriptParseErrorCode.EMPTY_VALUE,
        ).inOrder()
    }

    @Test
    fun `resource rejects invalid url`() {
        val errors = parseErrors(header("@resource logo not-a-url"))
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.INVALID_URL)
        assertThat(errors.single().key).isEqualTo("resource")
    }

    @Test
    fun `resource cap is enforced`() {
        val lines = (0 until UserscriptLimits.MAX_RESOURCES).map {
            "@resource res$it https://cdn.example.com/$it.png"
        }
        assertThat(parseOk(header(*lines.toTypedArray())).resources).hasSize(UserscriptLimits.MAX_RESOURCES)

        val tooMany = header(*(lines + "@resource overflow https://cdn.example.com/x.png").toTypedArray())
        val errors = parseErrors(tooMany)
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.TOO_MANY_ENTRIES)
        assertThat(errors.single().key).isEqualTo("resource")
    }

    // --- metadata URLs ------------------------------------------------------

    @Test
    fun `metadata url directives normalise and reject invalid urls`() {
        val manifest = parseOk(
            header(
                "@icon https://CDN.Example.com/icon.png",
                "@icon https://cdn.example.com/icon.png",
                "@icon http://cdn.example.com/other.png",
                "@updateURL HTTPS://Example.com/updates.meta.js",
                "@downloadURL https://example.com/script.user.js",
                "@homepageURL https://example.com",
                "@supportURL https://example.com/support",
            ),
        )
        assertThat(manifest.icons).containsExactly(
            "https://cdn.example.com/icon.png",
            "http://cdn.example.com/other.png",
        ).inOrder()
        assertThat(manifest.updateUrl).isEqualTo("https://example.com/updates.meta.js")
        assertThat(manifest.downloadUrl).isEqualTo("https://example.com/script.user.js")
        assertThat(manifest.homepageUrl).isEqualTo("https://example.com/")
        assertThat(manifest.supportUrl).isEqualTo("https://example.com/support")
    }

    @Test
    fun `empty or invalid metadata urls are rejected per directive`() {
        val errors = parseErrors(
            header(
                "@icon",
                "@updateURL javascript:alert(1)",
                "@downloadURL https://example.com/a b.js",
                "@homepageURL ftp://example.com/",
                "@supportURL https://user:pass@example.com/",
            ),
        )
        assertThat(errors.map { it.code }).containsExactly(
            UserscriptParseErrorCode.EMPTY_VALUE,
            UserscriptParseErrorCode.INVALID_URL,
            UserscriptParseErrorCode.INVALID_URL,
            UserscriptParseErrorCode.INVALID_URL,
            UserscriptParseErrorCode.INVALID_URL,
        ).inOrder()
        assertThat(errors.map { it.key }).containsExactly("icon", "updateURL", "downloadURL", "homepageURL", "supportURL").inOrder()
        assertThat(errors.map { it.line }).containsExactly(3, 4, 5, 6, 7).inOrder()
    }

    @Test
    fun `url validator reports typed issues`() {
        fun issueOf(raw: String): UserscriptUrlIssue = when (val result = UserscriptUrlParser.validateMetadataUrl(raw)) {
            is UserscriptUrlValidation.Valid -> throw AssertionError("Expected invalid url: $raw")
            is UserscriptUrlValidation.Invalid -> result.issue
        }

        assertThat(issueOf("")).isEqualTo(UserscriptUrlIssue.EMPTY)
        assertThat(issueOf("https://example.com/" + "a".repeat(UserscriptLimits.MAX_URL_LENGTH)))
            .isEqualTo(UserscriptUrlIssue.TOO_LONG)
        assertThat(issueOf("https://example.com/a b")).isEqualTo(UserscriptUrlIssue.WHITESPACE_OR_CONTROL)
        assertThat(issueOf("https://example.com/a\\b")).isEqualTo(UserscriptUrlIssue.MALFORMED)
        assertThat(issueOf("example.com/a")).isEqualTo(UserscriptUrlIssue.MISSING_SCHEME)
        assertThat(issueOf("1https://example.com/")).isEqualTo(UserscriptUrlIssue.MISSING_SCHEME)
        assertThat(issueOf("ftp://example.com/")).isEqualTo(UserscriptUrlIssue.UNSUPPORTED_SCHEME)
        assertThat(issueOf("https:///path")).isEqualTo(UserscriptUrlIssue.MISSING_HOST)
        assertThat(issueOf("https://-bad.example.com/")).isEqualTo(UserscriptUrlIssue.INVALID_HOST)
        assertThat(issueOf("https://example..com/")).isEqualTo(UserscriptUrlIssue.INVALID_HOST)
        assertThat(issueOf("https://example.com:0/")).isEqualTo(UserscriptUrlIssue.INVALID_PORT)
        assertThat(issueOf("https://example.com:70000/")).isEqualTo(UserscriptUrlIssue.INVALID_PORT)
        assertThat(issueOf("https://example.com:abc/")).isEqualTo(UserscriptUrlIssue.INVALID_PORT)
        assertThat(issueOf("https://user@example.com/")).isEqualTo(UserscriptUrlIssue.CREDENTIALS_NOT_ALLOWED)

        val valid = UserscriptUrlParser.validateMetadataUrl("HTTP://Example.COM:8080/a?b=1#c")
        assertThat(valid).isEqualTo(
            UserscriptUrlValidation.Valid("http://example.com:8080/a?b=1#c", "http", "example.com"),
        )
    }
}
