package com.hyperdm.core.userscript

/** Stable, typed reasons a userscript metadata block can be rejected. */
enum class UserscriptParseErrorCode {
    /** No `==UserScript==` marker was found near the top of the source. */
    MISSING_HEADER,

    /** A `==UserScript==` marker was found without a matching `==/UserScript==` marker. */
    UNTERMINATED_HEADER,

    /** The metadata block exceeded [UserscriptLimits.MAX_HEADER_BYTES]. */
    HEADER_TOO_LARGE,

    /** The metadata block exceeded [UserscriptLimits.MAX_HEADER_LINES]. */
    HEADER_TOO_MANY_LINES,

    /** The script source exceeded [UserscriptLimits.MAX_SCRIPT_BYTES]. */
    SCRIPT_TOO_LARGE,

    /** A non-empty line inside the metadata block is not an `@directive`. */
    MALFORMED_LINE,

    /** A line started with `@` but the directive key has an unsupported shape. */
    INVALID_DIRECTIVE_KEY,

    /** A required directive (`@name`) is absent. */
    MISSING_REQUIRED_KEY,

    /** A directive that requires a value was written without one. */
    EMPTY_VALUE,

    /** A directive value or `@name` exceeded its length cap. */
    VALUE_TOO_LONG,

    /** `@run-at` is not one of the supported document phases. */
    INVALID_RUN_AT,

    /** An `@match` or `@exclude-match` pattern is not a valid Chrome-style match pattern. */
    INVALID_MATCH_PATTERN,

    /** An `@include` or `@exclude` rule is neither a valid glob nor a valid regex. */
    INVALID_INCLUDE_PATTERN,

    /** A user-supplied regular expression could cause catastrophic backtracking or heavy nesting. */
    UNSAFE_REGEX,

    /** A metadata URL is not a plain absolute `http`/`https` URL. */
    INVALID_URL,

    /** A `@resource` directive is not of the form `@resource <name> <url>`. */
    INVALID_RESOURCE,

    /** Two `@resource` directives share the same resource name. */
    DUPLICATE_RESOURCE_NAME,

    /** `@grant none` was combined with one or more named GM grants. */
    CONTRADICTORY_GRANT,

    /** A `@grant` token has an unsupported shape. */
    INVALID_GRANT,

    /** A per-script list (`@require`, `@resource`) exceeded its cap. */
    TOO_MANY_ENTRIES,

    /** A `@require` integrity suffix is not `#sha256=<64 hex characters>`. */
    INVALID_INTEGRITY_HASH,
}

/**
 * A single metadata parse error.
 *
 * [line] is the 1-based physical line number in the script source when the error is tied to a
 * line. [detail] is a human-readable, log-safe explanation: it never echoes raw directive values
 * (which may contain credentials or signed URLs). [key] is the canonical directive key without the
 * leading `@`, when known.
 */
data class UserscriptParseError(
    val code: UserscriptParseErrorCode,
    val line: Int?,
    val key: String?,
    val detail: String,
)

/** Non-fatal observations recorded while parsing an otherwise acceptable header. */
enum class UserscriptParseWarningCode {
    /** A single-valued directive appeared more than once; the first value is kept. */
    DUPLICATE_KEY,
}

/** A non-fatal parse observation, e.g. a duplicate scalar directive. */
data class UserscriptParseWarning(
    val code: UserscriptParseWarningCode,
    val line: Int,
    val key: String?,
    val detail: String,
)

/** Result of [UserscriptHeaderParser.parse]. */
sealed interface UserscriptParseResult {
    /** Metadata parsed and validated. */
    data class Success(val manifest: UserscriptManifest) : UserscriptParseResult

    /** Metadata is invalid; all collected errors are reported together. */
    data class Failure(val errors: List<UserscriptParseError>) : UserscriptParseResult
}
