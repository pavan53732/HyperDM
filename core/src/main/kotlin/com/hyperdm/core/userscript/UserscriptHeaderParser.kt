package com.hyperdm.core.userscript

/**
 * Parser for the Greasemonkey/Tampermonkey `==UserScript==` … `==/UserScript==` metadata block.
 *
 * Behaviour:
 * - Accepts `//`, `/* … */` and leading-`*` block-comment decoration, optional UTF-8 BOM, and
 *   `\n`, `\r\n` or `\r` line endings. Leading comment lines before the opening marker are allowed
 *   within [UserscriptLimits.MAX_HEADER_SCAN_BYTES].
 * - Directives are `@key value`; keys are matched case-insensitively except a `:locale` suffix
 *   (e.g. `@name:zh-CN`), which is preserved for localised names/descriptions.
 * - Single-valued directives (`@name`, `@namespace`, `@version`, `@description`, `@author`,
 *   `@run-at`, `@updateURL`, `@downloadURL`, `@homepageURL`, `@supportURL`): the first non-empty
 *   value wins; later duplicates produce a [UserscriptParseWarningCode.DUPLICATE_KEY] warning.
 * - Multi-valued directives (`@match`, `@exclude-match`, `@include`, `@exclude`, `@grant`,
 *   `@require`, `@resource`, `@icon`): all values accumulate in order, with exact duplicates
 *   ignored.
 * - Unknown keys are preserved verbatim in [UserscriptManifest.unknownEntries].
 * - `@noframes` is a presence flag; its (optional) value is ignored.
 * - All invalid values produce typed [UserscriptParseError]s with the 1-based physical line number.
 *   Error details never echo raw directive values.
 * - All errors are collected where possible, so an install review can show everything at once.
 */
object UserscriptHeaderParser {
    private const val HEADER_START = "==UserScript=="
    private const val HEADER_END = "==/UserScript=="
    private const val SHA256_PREFIX = "#sha256="

    private val KEY_REGEX = Regex("^[A-Za-z][A-Za-z0-9_-]*(?::[A-Za-z0-9_-]+)?$")
    private val GRANT_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*$")
    private val RESOURCE_NAME_REGEX = Regex("^[A-Za-z0-9_.-]+$")
    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val TOKEN_SPLIT_REGEX = Regex("[,\\s]+")
    private val WHITESPACE_SPLIT_REGEX = Regex("\\s+")

    private val LOCALIZED_KEYS = setOf("name", "description")

    /** Parses a complete script source (or a standalone `.meta.js` header block). */
    fun parse(source: String): UserscriptParseResult {
        if (exceedsScriptLimit(source)) {
            return UserscriptParseResult.Failure(
                listOf(
                    UserscriptParseError(
                        code = UserscriptParseErrorCode.SCRIPT_TOO_LARGE,
                        line = null,
                        key = null,
                        detail = "Script exceeds ${UserscriptLimits.MAX_SCRIPT_BYTES} bytes",
                    ),
                ),
            )
        }

        val reader = LineReader(source)
        var rawLine = reader.next()
        var firstPhysicalLine = true
        var headerLineNumber: Int? = null
        var headerStartRaw = ""
        var preHeaderBytes = 0L

        while (rawLine != null) {
            val cleaned = cleanLine(rawLine, firstPhysicalLine)
            firstPhysicalLine = false
            if (cleaned == HEADER_START) {
                headerLineNumber = reader.lastLineNumber
                headerStartRaw = rawLine
                break
            }
            preHeaderBytes += utf8ByteLength(rawLine) + 1
            if (preHeaderBytes > UserscriptLimits.MAX_HEADER_SCAN_BYTES) {
                return missingHeaderFailure()
            }
            rawLine = reader.next()
        }
        if (headerLineNumber == null) return missingHeaderFailure()

        val errors = mutableListOf<UserscriptParseError>()
        val warnings = mutableListOf<UserscriptParseWarning>()
        val state = HeaderState()

        var headerBytes = utf8ByteLength(headerStartRaw) + 1
        var headerLineCount = 1
        var foundEnd = false
        var headerOverflow = false

        var currentRaw = reader.next()
        while (currentRaw != null) {
            val lineNumber = reader.lastLineNumber
            headerLineCount++
            headerBytes += utf8ByteLength(currentRaw) + 1
            if (headerBytes > UserscriptLimits.MAX_HEADER_BYTES) {
                errors += UserscriptParseError(
                    code = UserscriptParseErrorCode.HEADER_TOO_LARGE,
                    line = lineNumber,
                    key = null,
                    detail = "Metadata header exceeds ${UserscriptLimits.MAX_HEADER_BYTES} bytes",
                )
                headerOverflow = true
                break
            }
            if (headerLineCount > UserscriptLimits.MAX_HEADER_LINES) {
                errors += UserscriptParseError(
                    code = UserscriptParseErrorCode.HEADER_TOO_MANY_LINES,
                    line = lineNumber,
                    key = null,
                    detail = "Metadata header exceeds ${UserscriptLimits.MAX_HEADER_LINES} lines",
                )
                headerOverflow = true
                break
            }

            val cleaned = cleanLine(currentRaw, firstLine = false)
            if (cleaned == HEADER_END) {
                foundEnd = true
                break
            }
            if (cleaned.isNotEmpty()) {
                processDirectiveLine(cleaned, lineNumber, state, errors, warnings)
            }
            currentRaw = reader.next()
        }

        if (!foundEnd && !headerOverflow) {
            errors += UserscriptParseError(
                code = UserscriptParseErrorCode.UNTERMINATED_HEADER,
                line = headerLineNumber,
                key = null,
                detail = "Metadata header has no closing ==/UserScript== marker",
            )
        }

        if (foundEnd && !headerOverflow) {
            if (state.grantNone && state.grantNames.isNotEmpty()) {
                errors += UserscriptParseError(
                    code = UserscriptParseErrorCode.CONTRADICTORY_GRANT,
                    line = state.grantNoneLine ?: headerLineNumber,
                    key = "grant",
                    detail = "@grant none cannot be combined with named GM grants",
                )
            }
            if (!state.nameSeen) {
                errors += UserscriptParseError(
                    code = UserscriptParseErrorCode.MISSING_REQUIRED_KEY,
                    line = headerLineNumber,
                    key = "name",
                    detail = "@name is required",
                )
            }
        }

        if (errors.isNotEmpty()) return UserscriptParseResult.Failure(errors)

        val resolvedName = state.name ?: return UserscriptParseResult.Failure(
            listOf(
                UserscriptParseError(
                    code = UserscriptParseErrorCode.MISSING_REQUIRED_KEY,
                    line = headerLineNumber,
                    key = "name",
                    detail = "@name is required",
                ),
            ),
        )

        val grants = when {
            state.grantNone -> UserscriptGrants(UserscriptGrantMode.NONE)
            state.grantNames.isNotEmpty() -> UserscriptGrants(UserscriptGrantMode.NAMED, state.grantNames.toList())
            else -> UserscriptGrants(UserscriptGrantMode.UNSPECIFIED)
        }

        val manifest = UserscriptManifest(
            name = resolvedName,
            namespace = state.namespace,
            version = state.version,
            description = state.description,
            author = state.author,
            localized = state.localized.toMap(),
            matches = state.matches.toList(),
            includeRules = state.includeRules.toList(),
            excludeRules = state.excludeRules.toList(),
            excludeMatches = state.excludeMatches.toList(),
            grants = grants,
            requires = state.requires.toList(),
            resources = state.resources.toList(),
            runAt = state.runAt ?: UserscriptRunAt.DEFAULT,
            noFrames = state.noFrames,
            icons = state.icons.toList(),
            updateUrl = state.updateUrl,
            downloadUrl = state.downloadUrl,
            homepageUrl = state.homepageUrl,
            supportUrl = state.supportUrl,
            unknownEntries = state.unknownEntries.toList(),
            warnings = warnings.toList(),
        )
        return UserscriptParseResult.Success(manifest)
    }

    private fun missingHeaderFailure(): UserscriptParseResult.Failure = UserscriptParseResult.Failure(
        listOf(
            UserscriptParseError(
                code = UserscriptParseErrorCode.MISSING_HEADER,
                line = null,
                key = null,
                detail = "No ==UserScript== metadata header was found",
            ),
        ),
    )

    private fun cleanLine(raw: String, firstLine: Boolean): String {
        var text = raw
        if (firstLine && text.startsWith("\uFEFF")) text = text.substring(1)
        text = text.trim()
        var blockComment = false
        when {
            text.startsWith("//") -> text = text.substring(2)
            text.startsWith("/*") -> {
                blockComment = true
                text = text.substring(2)
            }

            text.startsWith("*") -> {
                blockComment = true
                text = text.substring(1)
            }
        }
        text = text.trim()
        if (blockComment) {
            while (text.startsWith("*")) text = text.substring(1).trimStart()
            if (text.endsWith("*/")) text = text.substring(0, text.length - 2).trim()
        }
        return text
    }

    private fun processDirectiveLine(
        cleaned: String,
        lineNumber: Int,
        state: HeaderState,
        errors: MutableList<UserscriptParseError>,
        warnings: MutableList<UserscriptParseWarning>,
    ) {
        if (!cleaned.startsWith("@")) {
            errors += UserscriptParseError(
                code = UserscriptParseErrorCode.MALFORMED_LINE,
                line = lineNumber,
                key = null,
                detail = "Metadata line is not an @directive",
            )
            return
        }
        val body = cleaned.substring(1)
        val keyEnd = body.indexOfFirst { it.isWhitespace() }
        val rawKey = if (keyEnd < 0) body else body.substring(0, keyEnd)
        val value = if (keyEnd < 0) "" else body.substring(keyEnd + 1).trim()

        if (rawKey.isEmpty() || !KEY_REGEX.matches(rawKey)) {
            errors += UserscriptParseError(
                code = UserscriptParseErrorCode.INVALID_DIRECTIVE_KEY,
                line = lineNumber,
                key = null,
                detail = "Directive key is malformed",
            )
            return
        }
        if (value.length > UserscriptLimits.MAX_DIRECTIVE_VALUE_LENGTH) {
            errors += UserscriptParseError(
                code = UserscriptParseErrorCode.VALUE_TOO_LONG,
                line = lineNumber,
                key = normalizeKey(rawKey),
                detail = "Directive value exceeds ${UserscriptLimits.MAX_DIRECTIVE_VALUE_LENGTH} characters",
            )
            return
        }

        val key = normalizeKey(rawKey)
        val colonIndex = key.indexOf(':')
        if (colonIndex > 0 && key.substring(0, colonIndex) in LOCALIZED_KEYS) {
            if (value.isNotEmpty() && !state.localized.containsKey(key)) {
                state.localized[key] = value
            }
            return
        }

        when (key) {
            "name" -> {
                state.nameSeen = true
                if (value.isEmpty()) {
                    errors += emptyValueError(lineNumber, "name")
                    return
                }
                if (value.length > UserscriptLimits.MAX_NAME_LENGTH) {
                    errors += UserscriptParseError(
                        code = UserscriptParseErrorCode.VALUE_TOO_LONG,
                        line = lineNumber,
                        key = "name",
                        detail = "@name exceeds ${UserscriptLimits.MAX_NAME_LENGTH} characters",
                    )
                    return
                }
                assignScalar(state, "name", lineNumber, warnings) { state.name = value }
            }

            "namespace" -> if (value.isNotEmpty()) {
                assignScalar(state, "namespace", lineNumber, warnings) { state.namespace = value }
            }

            "version" -> if (value.isNotEmpty()) {
                assignScalar(state, "version", lineNumber, warnings) { state.version = value }
            }

            "description" -> if (value.isNotEmpty()) {
                assignScalar(state, "description", lineNumber, warnings) { state.description = value }
            }

            "author" -> if (value.isNotEmpty()) {
                assignScalar(state, "author", lineNumber, warnings) { state.author = value }
            }

            "run-at" -> {
                if (value.isEmpty()) {
                    errors += emptyValueError(lineNumber, "run-at")
                    return
                }
                val parsed = UserscriptRunAt.fromId(value)
                if (parsed == null) {
                    errors += UserscriptParseError(
                        code = UserscriptParseErrorCode.INVALID_RUN_AT,
                        line = lineNumber,
                        key = "run-at",
                        detail = "@run-at must be document-start, document-body, document-end or document-idle",
                    )
                    return
                }
                assignScalar(state, "run-at", lineNumber, warnings) { state.runAt = parsed }
            }

            "icon" -> {
                if (value.isEmpty()) {
                    errors += emptyValueError(lineNumber, "icon")
                    return
                }
                when (val validated = UserscriptUrlParser.validateMetadataUrl(value)) {
                    is UserscriptUrlValidation.Valid -> if (validated.url !in state.icons) state.icons.add(validated.url)
                    is UserscriptUrlValidation.Invalid -> errors += invalidUrlError(lineNumber, "icon", validated)
                }
            }

            "updateurl" -> assignUrlScalar(state, "updateURL", value, lineNumber, errors, warnings) { state.updateUrl = it }
            "downloadurl" -> assignUrlScalar(state, "downloadURL", value, lineNumber, errors, warnings) { state.downloadUrl = it }
            "homepageurl" -> assignUrlScalar(state, "homepageURL", value, lineNumber, errors, warnings) { state.homepageUrl = it }
            "supporturl" -> assignUrlScalar(state, "supportURL", value, lineNumber, errors, warnings) { state.supportUrl = it }

            "noframes" -> state.noFrames = true

            "match" -> {
                if (value.isEmpty()) {
                    errors += emptyValueError(lineNumber, "match")
                } else {
                    when (val result = UserscriptMatchPattern.parse(value)) {
                        is UserscriptMatchPatternResult.Valid -> {
                            if (state.matchKeys.add(result.pattern.raw)) state.matches.add(result.pattern)
                        }

                        is UserscriptMatchPatternResult.Invalid -> errors += UserscriptParseError(
                            code = UserscriptParseErrorCode.INVALID_MATCH_PATTERN,
                            line = lineNumber,
                            key = "match",
                            detail = result.detail,
                        )
                    }
                }
            }

            "exclude-match" -> {
                if (value.isEmpty()) {
                    errors += emptyValueError(lineNumber, "exclude-match")
                } else {
                    when (val result = UserscriptMatchPattern.parse(value)) {
                        is UserscriptMatchPatternResult.Valid -> {
                            if (state.excludeMatchKeys.add(result.pattern.raw)) state.excludeMatches.add(result.pattern)
                        }

                        is UserscriptMatchPatternResult.Invalid -> errors += UserscriptParseError(
                            code = UserscriptParseErrorCode.INVALID_MATCH_PATTERN,
                            line = lineNumber,
                            key = "exclude-match",
                            detail = result.detail,
                        )
                    }
                }
            }

            "include" -> parseIncludeDirective(state, value, lineNumber, errors, include = true)
            "exclude" -> parseIncludeDirective(state, value, lineNumber, errors, include = false)

            "grant" -> parseGrantDirective(state, value, lineNumber, errors)

            "require" -> parseRequireDirective(state, value, lineNumber, errors)
            "resource" -> parseResourceDirective(state, value, lineNumber, errors)

            else -> state.unknownEntries.add(UserscriptEntry(rawKey, value, lineNumber))
        }
    }

    private fun parseIncludeDirective(
        state: HeaderState,
        value: String,
        lineNumber: Int,
        errors: MutableList<UserscriptParseError>,
        include: Boolean,
    ) {
        val directiveKey = if (include) "include" else "exclude"
        if (value.isEmpty()) {
            errors += emptyValueError(lineNumber, directiveKey)
            return
        }
        when (val result = UserscriptIncludeRule.parse(value)) {
            is UserscriptIncludePatternResult.Valid -> {
                val rule = result.rule
                if (include) {
                    if (state.includeKeys.add(rule.raw)) state.includeRules.add(rule)
                } else {
                    if (state.excludeKeys.add(rule.raw)) state.excludeRules.add(rule)
                }
            }

            is UserscriptIncludePatternResult.Invalid -> {
                val code = if (result.issue == UserscriptIncludePatternIssue.UNSAFE_REGEX) {
                    UserscriptParseErrorCode.UNSAFE_REGEX
                } else {
                    UserscriptParseErrorCode.INVALID_INCLUDE_PATTERN
                }
                errors += UserscriptParseError(
                    code = code,
                    line = lineNumber,
                    key = directiveKey,
                    detail = result.detail,
                )
            }
        }
    }

    private fun parseGrantDirective(
        state: HeaderState,
        value: String,
        lineNumber: Int,
        errors: MutableList<UserscriptParseError>,
    ) {
        if (value.isEmpty()) {
            errors += emptyValueError(lineNumber, "grant")
            return
        }
        val tokens = value.split(TOKEN_SPLIT_REGEX).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            errors += emptyValueError(lineNumber, "grant")
            return
        }
        for (token in tokens) {
            if (token.equals("none", ignoreCase = true)) {
                if (!state.grantNone) {
                    state.grantNone = true
                    state.grantNoneLine = lineNumber
                }
            } else if (!GRANT_REGEX.matches(token)) {
                errors += UserscriptParseError(
                    code = UserscriptParseErrorCode.INVALID_GRANT,
                    line = lineNumber,
                    key = "grant",
                    detail = "@grant token is not a valid GM API name",
                )
            } else {
                state.grantNames.add(token)
            }
        }
    }

    private fun parseRequireDirective(
        state: HeaderState,
        value: String,
        lineNumber: Int,
        errors: MutableList<UserscriptParseError>,
    ) {
        if (value.isEmpty()) {
            errors += emptyValueError(lineNumber, "require")
            return
        }
        if (state.requires.size >= UserscriptLimits.MAX_REQUIRES) {
            errors += UserscriptParseError(
                code = UserscriptParseErrorCode.TOO_MANY_ENTRIES,
                line = lineNumber,
                key = "require",
                detail = "More than ${UserscriptLimits.MAX_REQUIRES} @require entries are not allowed",
            )
            return
        }

        var urlPart = value
        var integrity: String? = null
        val hashIndex = value.indexOf(SHA256_PREFIX)
        if (hashIndex >= 0) {
            urlPart = value.substring(0, hashIndex)
            val hashPart = value.substring(hashIndex + SHA256_PREFIX.length)
            if (!SHA256_REGEX.matches(hashPart)) {
                errors += UserscriptParseError(
                    code = UserscriptParseErrorCode.INVALID_INTEGRITY_HASH,
                    line = lineNumber,
                    key = "require",
                    detail = "@require integrity suffix must be #sha256= followed by 64 hex characters",
                )
                return
            }
            integrity = hashPart.lowercase()
        }

        when (val validated = UserscriptUrlParser.validateMetadataUrl(urlPart)) {
            is UserscriptUrlValidation.Invalid -> errors += invalidUrlError(lineNumber, "require", validated)
            is UserscriptUrlValidation.Valid -> {
                val dedupeKey = validated.url + "#" + (integrity ?: "")
                if (state.requireKeys.add(dedupeKey)) {
                    state.requires.add(UserscriptRequire(validated.url, integrity))
                }
            }
        }
    }

    private fun parseResourceDirective(
        state: HeaderState,
        value: String,
        lineNumber: Int,
        errors: MutableList<UserscriptParseError>,
    ) {
        if (value.isEmpty()) {
            errors += emptyValueError(lineNumber, "resource")
            return
        }
        if (state.resources.size >= UserscriptLimits.MAX_RESOURCES) {
            errors += UserscriptParseError(
                code = UserscriptParseErrorCode.TOO_MANY_ENTRIES,
                line = lineNumber,
                key = "resource",
                detail = "More than ${UserscriptLimits.MAX_RESOURCES} @resource entries are not allowed",
            )
            return
        }
        val tokens = value.split(WHITESPACE_SPLIT_REGEX).filter { it.isNotEmpty() }
        if (tokens.size != 2) {
            errors += UserscriptParseError(
                code = UserscriptParseErrorCode.INVALID_RESOURCE,
                line = lineNumber,
                key = "resource",
                detail = "@resource must have the form '@resource <name> <url>'",
            )
            return
        }
        val resourceName = tokens[0]
        if (!RESOURCE_NAME_REGEX.matches(resourceName)) {
            errors += UserscriptParseError(
                code = UserscriptParseErrorCode.INVALID_RESOURCE,
                line = lineNumber,
                key = "resource",
                detail = "@resource name contains unsupported characters",
            )
            return
        }
        if (resourceName in state.resourceNames) {
            errors += UserscriptParseError(
                code = UserscriptParseErrorCode.DUPLICATE_RESOURCE_NAME,
                line = lineNumber,
                key = "resource",
                detail = "Duplicate @resource name",
            )
            return
        }
        when (val validated = UserscriptUrlParser.validateMetadataUrl(tokens[1])) {
            is UserscriptUrlValidation.Invalid -> errors += invalidUrlError(lineNumber, "resource", validated)
            is UserscriptUrlValidation.Valid -> {
                state.resourceNames.add(resourceName)
                state.resources.add(UserscriptResource(resourceName, validated.url))
            }
        }
    }

    private inline fun assignUrlScalar(
        state: HeaderState,
        displayKey: String,
        value: String,
        lineNumber: Int,
        errors: MutableList<UserscriptParseError>,
        warnings: MutableList<UserscriptParseWarning>,
        assign: (String) -> Unit,
    ) {
        if (value.isEmpty()) {
            errors += emptyValueError(lineNumber, displayKey)
            return
        }
        when (val validated = UserscriptUrlParser.validateMetadataUrl(value)) {
            is UserscriptUrlValidation.Invalid -> errors += invalidUrlError(lineNumber, displayKey, validated)
            is UserscriptUrlValidation.Valid -> assignScalar(state, displayKey, lineNumber, warnings) { assign(validated.url) }
        }
    }

    private inline fun assignScalar(
        state: HeaderState,
        displayKey: String,
        lineNumber: Int,
        warnings: MutableList<UserscriptParseWarning>,
        assign: () -> Unit,
    ) {
        val firstLine = state.scalarSeen[displayKey]
        if (firstLine != null) {
            warnings += UserscriptParseWarning(
                code = UserscriptParseWarningCode.DUPLICATE_KEY,
                line = lineNumber,
                key = displayKey,
                detail = "Duplicate @$displayKey ignored; the value from line $firstLine is kept",
            )
            return
        }
        state.scalarSeen[displayKey] = lineNumber
        assign()
    }

    private fun emptyValueError(lineNumber: Int, key: String): UserscriptParseError = UserscriptParseError(
        code = UserscriptParseErrorCode.EMPTY_VALUE,
        line = lineNumber,
        key = key,
        detail = "@$key requires a value",
    )

    private fun invalidUrlError(
        lineNumber: Int,
        key: String,
        validation: UserscriptUrlValidation.Invalid,
    ): UserscriptParseError = UserscriptParseError(
        code = UserscriptParseErrorCode.INVALID_URL,
        line = lineNumber,
        key = key,
        detail = validation.detail,
    )

    private fun normalizeKey(rawKey: String): String {
        val colonIndex = rawKey.indexOf(':')
        return if (colonIndex < 0) {
            rawKey.lowercase()
        } else {
            rawKey.substring(0, colonIndex).lowercase() + rawKey.substring(colonIndex)
        }
    }

    private class HeaderState {
        var name: String? = null
        var nameSeen = false
        var namespace: String? = null
        var version: String? = null
        var description: String? = null
        var author: String? = null
        val localized = LinkedHashMap<String, String>()
        val matches = mutableListOf<UserscriptMatchPattern>()
        val matchKeys = HashSet<String>()
        val excludeMatches = mutableListOf<UserscriptMatchPattern>()
        val excludeMatchKeys = HashSet<String>()
        val includeRules = mutableListOf<UserscriptIncludeRule>()
        val includeKeys = HashSet<String>()
        val excludeRules = mutableListOf<UserscriptIncludeRule>()
        val excludeKeys = HashSet<String>()
        val grantNames = LinkedHashSet<String>()
        var grantNone = false
        var grantNoneLine: Int? = null
        val requires = mutableListOf<UserscriptRequire>()
        val requireKeys = HashSet<String>()
        val resources = mutableListOf<UserscriptResource>()
        val resourceNames = HashSet<String>()
        var runAt: UserscriptRunAt? = null
        var noFrames = false
        val icons = mutableListOf<String>()
        var updateUrl: String? = null
        var downloadUrl: String? = null
        var homepageUrl: String? = null
        var supportUrl: String? = null
        val scalarSeen = HashMap<String, Int>()
        val unknownEntries = mutableListOf<UserscriptEntry>()
    }

    private class LineReader(private val text: String) {
        private var index = 0

        var lastLineNumber: Int = 0
            private set

        fun next(): String? {
            if (index >= text.length) return null
            val start = index
            while (index < text.length) {
                val c = text[index]
                if (c == '\r' || c == '\n') break
                index++
            }
            val line = text.substring(start, index)
            if (index < text.length) {
                if (text[index] == '\r' && index + 1 < text.length && text[index + 1] == '\n') {
                    index += 2
                } else {
                    index++
                }
            }
            lastLineNumber++
            return line
        }
    }

    private fun exceedsScriptLimit(text: String): Boolean {
        var total = 0L
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val code = c.code
            total += when {
                code < 0x80 -> 1
                code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                    i++
                    4
                }

                else -> 3
            }
            if (total > UserscriptLimits.MAX_SCRIPT_BYTES) return true
            i++
        }
        return false
    }

    private fun utf8ByteLength(text: String): Long {
        var total = 0L
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val code = c.code
            total += when {
                code < 0x80 -> 1
                code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                    i++
                    4
                }

                else -> 3
            }
            i++
        }
        return total
    }
}
