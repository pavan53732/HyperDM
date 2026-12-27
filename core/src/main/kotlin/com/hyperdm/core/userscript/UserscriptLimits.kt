package com.hyperdm.core.userscript

/**
 * Hard caps applied while parsing and matching userscript metadata.
 *
 * The parser is deliberately bounded so a hostile or corrupt script header cannot exhaust memory
 * or CPU in the install review or update-check paths. Values are measured in UTF-8 bytes unless
 * the name says otherwise.
 */
object UserscriptLimits {
    /** Maximum size of the `==UserScript==` … `==/UserScript==` block, including markers. */
    const val MAX_HEADER_BYTES: Int = 64 * 1024

    /** Maximum number of raw bytes scanned before the opening `==UserScript==` marker. */
    const val MAX_HEADER_SCAN_BYTES: Int = 64 * 1024

    /** Maximum number of physical lines inside the metadata block. */
    const val MAX_HEADER_LINES: Int = 512

    /** Maximum size of a script source considered for install/update. */
    const val MAX_SCRIPT_BYTES: Long = 5L * 1024 * 1024

    /** Maximum length of a single directive value. */
    const val MAX_DIRECTIVE_VALUE_LENGTH: Int = 4096

    /** Maximum length of `@name`. */
    const val MAX_NAME_LENGTH: Int = 256

    /** Maximum length of a metadata URL (`@require`, `@resource`, `@updateURL`, …). */
    const val MAX_URL_LENGTH: Int = 4096

    /** Maximum length of an `@match` / glob `@include` pattern. */
    const val MAX_PATTERN_LENGTH: Int = 2048

    /** Maximum length of a `/regex/` `@include` / `@exclude` source. */
    const val MAX_REGEX_LENGTH: Int = 1024

    /** Maximum repetition bound (`{m,n}`) accepted in a user-supplied regular expression. */
    const val MAX_QUANTIFIER_BOUND: Int = 1000

    /** Maximum nesting depth of groups accepted in a user-supplied regular expression. */
    const val MAX_REGEX_GROUP_DEPTH: Int = 32

    /** Maximum number of `@require` entries per script. */
    const val MAX_REQUIRES: Int = 64

    /** Maximum number of `@resource` entries per script. */
    const val MAX_RESOURCES: Int = 64

    /** Wall-clock budget for a single user-regex match attempt (defence in depth). */
    const val REGEX_MATCH_BUDGET_NANOS: Long = 25_000_000L
}
