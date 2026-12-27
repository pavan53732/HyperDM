package com.hyperdm.core.userscript

/** A raw metadata line preserved verbatim for unknown or future directives. */
data class UserscriptEntry(
    /** Directive key without the leading `@`, in its original spelling. */
    val key: String,
    val value: String,
    /** 1-based physical line number in the script source. */
    val line: Int,
)

/**
 * A `@require` dependency.
 *
 * [url] is the normalised absolute `http`/`https` URL with any `#sha256=` suffix removed.
 * [integritySha256] is the lowercase hex digest from a `#sha256=<hex>` suffix, when present.
 */
data class UserscriptRequire(
    val url: String,
    val integritySha256: String? = null,
)

/** A `@resource` entry: a named external asset the script may reference through GM APIs. */
data class UserscriptResource(
    val name: String,
    val url: String,
)

/** Document phase at which the script should be injected (`@run-at`). */
enum class UserscriptRunAt(val id: String) {
    DOCUMENT_START("document-start"),
    DOCUMENT_BODY("document-body"),
    DOCUMENT_END("document-end"),
    DOCUMENT_IDLE("document-idle"),
    ;

    companion object {
        /** Default when `@run-at` is absent; matches Tampermonkey's default. */
        val DEFAULT: UserscriptRunAt = DOCUMENT_IDLE

        /** Parses an `@run-at` value case-insensitively, or `null` when unsupported. */
        fun fromId(raw: String): UserscriptRunAt? =
            entries.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) }
    }
}

/** How the script's `@grant` list resolved. */
enum class UserscriptGrantMode {
    /** Explicit `@grant none`: no GM API may be exposed. */
    NONE,

    /** At least one named GM API was requested. */
    NAMED,

    /** No `@grant` directive was present; treated as no GM API (least privilege). */
    UNSPECIFIED,
}

/**
 * Normalised `@grant` permission list.
 *
 * [names] preserves declaration order, de-duplicated, with the exact API spelling (`GM_setValue`,
 * `GM.setValue`, `unsafeWindow`, `window.close`, …). The allowlist policy itself lives in the GM
 * permission gate; this model only normalises and validates the metadata.
 */
data class UserscriptGrants(
    val mode: UserscriptGrantMode,
    val names: List<String> = emptyList(),
) {
    /** True when the script explicitly requested named GM APIs. */
    val usesGmApis: Boolean
        get() = mode == UserscriptGrantMode.NAMED && names.isNotEmpty()

    /** True when no GM API is available (`@grant none` or no `@grant` at all). */
    val isNone: Boolean
        get() = !usesGmApis

    init {
        require(mode != UserscriptGrantMode.NAMED || names.isNotEmpty()) {
            "NAMED grant mode requires at least one grant name"
        }
    }
}

/**
 * Validated userscript metadata parsed from the `==UserScript==` … `==/UserScript==` block.
 *
 * This is a pure metadata model: it holds no executable script body and performs no injection or
 * GM API exposure. URLs are normalised absolute `http`/`https` URLs.
 */
data class UserscriptManifest(
    val name: String,
    val namespace: String? = null,
    val version: String? = null,
    val description: String? = null,
    val author: String? = null,
    /** Localised `@name:<locale>` / `@description:<locale>` values keyed by directive key. */
    val localized: Map<String, String> = emptyMap(),
    val matches: List<UserscriptMatchPattern> = emptyList(),
    val includeRules: List<UserscriptIncludeRule> = emptyList(),
    val excludeRules: List<UserscriptIncludeRule> = emptyList(),
    val excludeMatches: List<UserscriptMatchPattern> = emptyList(),
    val grants: UserscriptGrants = UserscriptGrants(UserscriptGrantMode.UNSPECIFIED),
    val requires: List<UserscriptRequire> = emptyList(),
    val resources: List<UserscriptResource> = emptyList(),
    val runAt: UserscriptRunAt = UserscriptRunAt.DEFAULT,
    val noFrames: Boolean = false,
    /** Validated `@icon` URLs in declaration order, de-duplicated. */
    val icons: List<String> = emptyList(),
    val updateUrl: String? = null,
    val downloadUrl: String? = null,
    val homepageUrl: String? = null,
    val supportUrl: String? = null,
    /** Unknown directives preserved for forward compatibility and review UI. */
    val unknownEntries: List<UserscriptEntry> = emptyList(),
    val warnings: List<UserscriptParseWarning> = emptyList(),
)
