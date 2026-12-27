package com.hyperdm.core.userscript

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UserscriptHeaderParserTest {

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
        for (line in lines) appendLine("// $line")
        appendLine("// ==/UserScript==")
        appendLine("console.log('body is ignored');")
    }

    @Test
    fun `parses a full greasemonkey header with every supported directive`() {
        val hash = "a".repeat(64)
        val manifest = parseOk(
            header(
                "@name Demo Script",
                "@namespace https://example.com/ns",
                "@version 1.2.3",
                "@description A demo script",
                "@author Someone",
                "@match *://*.example.com/*",
                "@match https://example.org/app/*",
                "@exclude-match https://admin.example.com/*",
                "@include https://other.test/*",
                "@exclude /blocked/",
                "@grant GM_setValue",
                "@grant GM_getValue",
                "@grant GM.xmlHttpRequest",
                "@require https://cdn.example.com/lib.js",
                "@require https://cdn.example.com/lib2.js#sha256=$hash",
                "@resource logo https://cdn.example.com/logo.png",
                "@run-at document-start",
                "@noframes",
                "@icon https://cdn.example.com/icon.png",
                "@updateURL https://example.com/demo.meta.js",
                "@downloadURL https://example.com/demo.user.js",
                "@homepageURL https://example.com/",
                "@supportURL https://example.com/issues",
            ),
        )

        assertThat(manifest.name).isEqualTo("Demo Script")
        assertThat(manifest.namespace).isEqualTo("https://example.com/ns")
        assertThat(manifest.version).isEqualTo("1.2.3")
        assertThat(manifest.description).isEqualTo("A demo script")
        assertThat(manifest.author).isEqualTo("Someone")
        assertThat(manifest.matches).hasSize(2)
        assertThat(manifest.matches[0].raw).isEqualTo("*://*.example.com/*")
        assertThat(manifest.matches[1].raw).isEqualTo("https://example.org/app/*")
        assertThat(manifest.excludeMatches).hasSize(1)
        assertThat(manifest.includeRules.map { it.raw }).containsExactly("https://other.test/*")
        assertThat(manifest.excludeRules.map { it.raw }).containsExactly("/blocked/")
        assertThat(manifest.grants.mode).isEqualTo(UserscriptGrantMode.NAMED)
        assertThat(manifest.grants.names)
            .containsExactly("GM_setValue", "GM_getValue", "GM.xmlHttpRequest").inOrder()
        assertThat(manifest.grants.usesGmApis).isTrue()
        assertThat(manifest.grants.isNone).isFalse()
        assertThat(manifest.requires).hasSize(2)
        assertThat(manifest.requires[0].url).isEqualTo("https://cdn.example.com/lib.js")
        assertThat(manifest.requires[0].integritySha256).isNull()
        assertThat(manifest.requires[1].url).isEqualTo("https://cdn.example.com/lib2.js")
        assertThat(manifest.requires[1].integritySha256).isEqualTo(hash)
        assertThat(manifest.resources).containsExactly(
            UserscriptResource("logo", "https://cdn.example.com/logo.png"),
        )
        assertThat(manifest.runAt).isEqualTo(UserscriptRunAt.DOCUMENT_START)
        assertThat(manifest.noFrames).isTrue()
        assertThat(manifest.icons).containsExactly("https://cdn.example.com/icon.png")
        assertThat(manifest.updateUrl).isEqualTo("https://example.com/demo.meta.js")
        assertThat(manifest.downloadUrl).isEqualTo("https://example.com/demo.user.js")
        assertThat(manifest.homepageUrl).isEqualTo("https://example.com/")
        assertThat(manifest.supportUrl).isEqualTo("https://example.com/issues")
        assertThat(manifest.warnings).isEmpty()
        assertThat(manifest.unknownEntries).isEmpty()
    }

    @Test
    fun `bare marker lines without comment decoration are accepted`() {
        val manifest = parseOk(
            """
            ==UserScript==
            @name Bare
            ==/UserScript==
            """.trimIndent(),
        )
        assertThat(manifest.name).isEqualTo("Bare")
    }

    @Test
    fun `utf8 bom and crlf line endings are handled`() {
        val source = "\uFEFF// ==UserScript==\r\n// @name BOM Script\r\n// @version 0.1\r\n// ==/UserScript==\r\n"
        val manifest = parseOk(source)
        assertThat(manifest.name).isEqualTo("BOM Script")
        assertThat(manifest.version).isEqualTo("0.1")
    }

    @Test
    fun `bom on a bare marker line is handled`() {
        val manifest = parseOk("\uFEFF==UserScript==\n@name BareBOM\n==/UserScript==")
        assertThat(manifest.name).isEqualTo("BareBOM")
    }

    @Test
    fun `cr only line endings are handled`() {
        val manifest = parseOk("// ==UserScript==\r// @name CR Only\r// ==/UserScript==\r")
        assertThat(manifest.name).isEqualTo("CR Only")
    }

    @Test
    fun `leading comments before the header are allowed and line numbers stay physical`() {
        val errors = parseErrors(
            """
            // leading comment
            // another
            // ==UserScript==
            // @name Line Test
            // @match not a pattern
            // ==/UserScript==
            """.trimIndent(),
        )
        assertThat(errors).hasSize(1)
        assertThat(errors[0].code).isEqualTo(UserscriptParseErrorCode.INVALID_MATCH_PATTERN)
        assertThat(errors[0].line).isEqualTo(5)
        assertThat(errors[0].key).isEqualTo("match")
    }

    @Test
    fun `block comment decoration with leading stars is accepted`() {
        val manifest = parseOk(
            """
            /*
            * ==UserScript==
            * @name Starred
            * @description Star block
            * ==/UserScript==
            */
            """.trimIndent(),
        )
        assertThat(manifest.name).isEqualTo("Starred")
        assertThat(manifest.description).isEqualTo("Star block")
    }

    @Test
    fun `single line block comment markers are accepted`() {
        val manifest = parseOk(
            """
            /* ==UserScript== */
            /* @name SlashStar */
            /* ==/UserScript== */
            """.trimIndent(),
        )
        assertThat(manifest.name).isEqualTo("SlashStar")
    }

    @Test
    fun `empty lines inside the header are ignored`() {
        val manifest = parseOk(
            """
            // ==UserScript==
            //
            // @name Spaced

            // @version 1.0
            // ==/UserScript==
            """.trimIndent(),
        )
        assertThat(manifest.name).isEqualTo("Spaced")
        assertThat(manifest.version).isEqualTo("1.0")
    }

    @Test
    fun `non userscript input reports missing header`() {
        val errors = parseErrors("console.log('just a script');\n// @name Nope\n")
        assertThat(errors).hasSize(1)
        assertThat(errors[0].code).isEqualTo(UserscriptParseErrorCode.MISSING_HEADER)
        assertThat(errors[0].line).isNull()
    }

    @Test
    fun `empty input reports missing header`() {
        val errors = parseErrors("")
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.MISSING_HEADER)
    }

    @Test
    fun `oversized scan region before the header reports missing header`() {
        val source = "a".repeat(UserscriptLimits.MAX_HEADER_SCAN_BYTES + 100) +
            "\n// ==UserScript==\n// @name Late\n// ==/UserScript==\n"
        val errors = parseErrors(source)
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.MISSING_HEADER)
    }

    @Test
    fun `unterminated header reports typed error at the start line`() {
        val errors = parseErrors("// ==UserScript==\n// @name No End\n// @version 1.0\n")
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.UNTERMINATED_HEADER)
        assertThat(errors.single().line).isEqualTo(1)
    }

    @Test
    fun `missing name reports missing required key`() {
        val errors = parseErrors(header("@version 1.0", "@description No name"))
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.MISSING_REQUIRED_KEY)
        assertThat(errors.single().key).isEqualTo("name")
        assertThat(errors.single().line).isEqualTo(1)
    }

    @Test
    fun `empty name reports empty value`() {
        val errors = parseErrors(header("@name", "@version 1.0"))
        assertThat(errors.map { it.code }).contains(UserscriptParseErrorCode.EMPTY_VALUE)
        assertThat(errors.first { it.code == UserscriptParseErrorCode.EMPTY_VALUE }.key).isEqualTo("name")
        assertThat(errors.first { it.code == UserscriptParseErrorCode.EMPTY_VALUE }.line).isEqualTo(2)
    }

    @Test
    fun `name is trimmed and internal whitespace is preserved`() {
        val manifest = parseOk(header("@name    My   Script   ", "@version 1.0"))
        assertThat(manifest.name).isEqualTo("My   Script")
    }

    @Test
    fun `name over the length cap is rejected`() {
        val errors = parseErrors(header("@name " + "n".repeat(UserscriptLimits.MAX_NAME_LENGTH + 1)))
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.VALUE_TOO_LONG)
        assertThat(errors.single().key).isEqualTo("name")
    }

    @Test
    fun `directive value over the length cap is rejected`() {
        val errors = parseErrors(
            header(
                "@name Long",
                "@description " + "d".repeat(UserscriptLimits.MAX_DIRECTIVE_VALUE_LENGTH + 1),
            ),
        )
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.VALUE_TOO_LONG)
        assertThat(errors.single().key).isEqualTo("description")
    }

    @Test
    fun `malformed directive line is reported with its line number`() {
        val errors = parseErrors(
            """
            // ==UserScript==
            // @name Fine
            // this is not a directive
            // @version 1.0
            // ==/UserScript==
            """.trimIndent(),
        )
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.MALFORMED_LINE)
        assertThat(errors.single().line).isEqualTo(3)
    }

    @Test
    fun `invalid directive keys are rejected`() {
        for (key in listOf("@", "@1name x", "@-bad x", "@_x y", "@name: x", "@name:a:b x", "@:suffix x")) {
            val errors = parseErrors(header("@name Fine", key))
            assertThat(errors.map { it.code }).contains(UserscriptParseErrorCode.INVALID_DIRECTIVE_KEY)
        }
    }

    @Test
    fun `directive keys are matched case insensitively`() {
        val manifest = parseOk(
            header(
                "@NAME Case Key",
                "@Version 2.0",
                "@DESCRIPTION Desc",
                "@Run-At document-end",
                "@UpdateURL https://example.com/u.meta.js",
            ),
        )
        assertThat(manifest.name).isEqualTo("Case Key")
        assertThat(manifest.version).isEqualTo("2.0")
        assertThat(manifest.description).isEqualTo("Desc")
        assertThat(manifest.runAt).isEqualTo(UserscriptRunAt.DOCUMENT_END)
        assertThat(manifest.updateUrl).isEqualTo("https://example.com/u.meta.js")
    }

    @Test
    fun `duplicate scalar directives keep the first value and emit a warning`() {
        val manifest = parseOk(
            header(
                "@name First",
                "@name Second",
                "@version 1.0",
                "@version 2.0",
                "@author Ada",
                "@author Grace",
            ),
        )
        assertThat(manifest.name).isEqualTo("First")
        assertThat(manifest.version).isEqualTo("1.0")
        assertThat(manifest.author).isEqualTo("Ada")
        assertThat(manifest.warnings.map { it.code }).containsExactly(
            UserscriptParseWarningCode.DUPLICATE_KEY,
            UserscriptParseWarningCode.DUPLICATE_KEY,
            UserscriptParseWarningCode.DUPLICATE_KEY,
        )
        assertThat(manifest.warnings.map { it.key }).containsExactly("name", "version", "author").inOrder()
        assertThat(manifest.warnings.map { it.line }).containsExactly(3, 5, 7).inOrder()
    }

    @Test
    fun `empty optional scalar directives are ignored without error`() {
        val manifest = parseOk(
            header(
                "@name Optional",
                "@namespace",
                "@version",
                "@description",
                "@author",
            ),
        )
        assertThat(manifest.namespace).isNull()
        assertThat(manifest.version).isNull()
        assertThat(manifest.description).isNull()
        assertThat(manifest.author).isNull()
        assertThat(manifest.warnings).isEmpty()
    }

    @Test
    fun `multiple match values accumulate in order and exact duplicates are dropped`() {
        val manifest = parseOk(
            header(
                "@name Multi",
                "@match *://a.test/*",
                "@match *://b.test/*",
                "@match *://a.test/*",
                "@exclude-match *://c.test/*",
                "@exclude-match *://c.test/*",
            ),
        )
        assertThat(manifest.matches.map { it.raw }).containsExactly("*://a.test/*", "*://b.test/*").inOrder()
        assertThat(manifest.excludeMatches.map { it.raw }).containsExactly("*://c.test/*")
    }

    @Test
    fun `localized name and description variants are preserved and do not satisfy name`() {
        val manifest = parseOk(
            header(
                "@name English",
                "@name:zh-CN Chinese",
                "@name:zh-CN Duplicate",
                "@description:fr French",
                "@description:fr Again",
            ),
        )
        assertThat(manifest.name).isEqualTo("English")
        assertThat(manifest.localized).containsExactly(
            "name:zh-CN", "Chinese",
            "description:fr", "French",
        )
        assertThat(manifest.warnings).isEmpty()

        val errors = parseErrors(header("@version 1.0", "@name:zh-CN Only Localised"))
        assertThat(errors.map { it.code }).contains(UserscriptParseErrorCode.MISSING_REQUIRED_KEY)
    }

    @Test
    fun `unknown directives are preserved verbatim with line numbers`() {
        val manifest = parseOk(
            header(
                "@name Known",
                "@Custom-Key some value",
                "@Future:thing 42",
                "@Custom-Key second value",
            ),
        )
        assertThat(manifest.unknownEntries).containsExactly(
            UserscriptEntry("Custom-Key", "some value", 3),
            UserscriptEntry("Future:thing", "42", 4),
            UserscriptEntry("Custom-Key", "second value", 5),
        ).inOrder()
        assertThat(manifest.name).isEqualTo("Known")
    }

    @Test
    fun `run-at accepts case insensitive document phases and rejects unknown phases`() {
        assertThat(parseOk(header("@name R", "@run-at DOCUMENT-START")).runAt)
            .isEqualTo(UserscriptRunAt.DOCUMENT_START)
        assertThat(parseOk(header("@name R", "@run-at document-body")).runAt)
            .isEqualTo(UserscriptRunAt.DOCUMENT_BODY)
        assertThat(parseOk(header("@name R", "@run-at document-end")).runAt)
            .isEqualTo(UserscriptRunAt.DOCUMENT_END)
        assertThat(parseOk(header("@name R", "@run-at document-idle")).runAt)
            .isEqualTo(UserscriptRunAt.DOCUMENT_IDLE)
        assertThat(parseOk(header("@name R")).runAt).isEqualTo(UserscriptRunAt.DOCUMENT_IDLE)

        val errors = parseErrors(header("@name R", "@run-at document-whenever"))
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.INVALID_RUN_AT)
        assertThat(errors.single().key).isEqualTo("run-at")
        assertThat(errors.single().line).isEqualTo(3)

        val emptyErrors = parseErrors(header("@name R", "@run-at"))
        assertThat(emptyErrors.single().code).isEqualTo(UserscriptParseErrorCode.EMPTY_VALUE)
    }

    @Test
    fun `noframes is a presence flag that ignores any value`() {
        assertThat(parseOk(header("@name F")).noFrames).isFalse()
        assertThat(parseOk(header("@name F", "@noframes")).noFrames).isTrue()
        assertThat(parseOk(header("@name F", "@noframes whatever")).noFrames).isTrue()
    }

    @Test
    fun `header size cap is enforced`() {
        val builder = StringBuilder("// ==UserScript==\n// @name Big\n")
        val chunk = "x".repeat(1000)
        repeat(80) { builder.append("// @pad $chunk\n") }
        builder.append("// ==/UserScript==\n")
        val errors = parseErrors(builder.toString())
        assertThat(errors.map { it.code }).containsExactly(UserscriptParseErrorCode.HEADER_TOO_LARGE)
        assertThat(errors.single().line).isNotNull()
    }

    @Test
    fun `header line cap is enforced`() {
        val builder = StringBuilder("// ==UserScript==\n// @name Many\n")
        repeat(UserscriptLimits.MAX_HEADER_LINES + 10) { builder.append("// @unknown $it\n") }
        builder.append("// ==/UserScript==\n")
        val errors = parseErrors(builder.toString())
        assertThat(errors.map { it.code }).containsExactly(UserscriptParseErrorCode.HEADER_TOO_MANY_LINES)
        assertThat(errors.single().line).isEqualTo(UserscriptLimits.MAX_HEADER_LINES + 1)
    }

    @Test
    fun `script size cap is enforced before parsing`() {
        val source = "// ==UserScript==\n// @name Huge\n// ==/UserScript==\n" +
            "a".repeat((UserscriptLimits.MAX_SCRIPT_BYTES + 1).toInt())
        val errors = parseErrors(source)
        assertThat(errors.single().code).isEqualTo(UserscriptParseErrorCode.SCRIPT_TOO_LARGE)
    }

    @Test
    fun `multiple errors are collected together`() {
        val errors = parseErrors(
            """
            // ==UserScript==
            // @name Broken
            // @match nope
            // @run-at later
            // @require javascript:alert(1)
            // @grant bad grant!
            // @resource lonely
            // ==/UserScript==
            """.trimIndent(),
        )
        assertThat(errors.map { it.code }).containsExactly(
            UserscriptParseErrorCode.INVALID_MATCH_PATTERN,
            UserscriptParseErrorCode.INVALID_RUN_AT,
            UserscriptParseErrorCode.INVALID_URL,
            UserscriptParseErrorCode.INVALID_GRANT,
            UserscriptParseErrorCode.INVALID_RESOURCE,
        ).inOrder()
        assertThat(errors.map { it.line }).containsExactly(3, 4, 5, 6, 7).inOrder()
    }
}
