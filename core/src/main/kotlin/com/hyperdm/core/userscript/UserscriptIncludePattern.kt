package com.hyperdm.core.userscript

/** Why an `@include` / `@exclude` rule was rejected. */
enum class UserscriptIncludePatternIssue {
    EMPTY,
    TOO_LONG,
    INVALID_CHARACTER,
    INVALID_REGEX_FLAGS,
    INVALID_REGEX,
    UNSAFE_REGEX,
}

/** Result of parsing a single Greasemonkey-style `@include` / `@exclude` rule. */
sealed interface UserscriptIncludePatternResult {
    data class Valid(val rule: UserscriptIncludeRule) : UserscriptIncludePatternResult
    data class Invalid(val issue: UserscriptIncludePatternIssue, val detail: String) : UserscriptIncludePatternResult
}

/**
 * A Greasemonkey-style `@include` / `@exclude` rule.
 *
 * Two forms are supported:
 * - glob: the whole URL is matched against [raw], where `*` matches any sequence of characters
 *   (including `/`, `?` and `&`). Every other character, including `?`, is literal.
 * - regex: `/pattern/flags`, matched anywhere in the URL with JavaScript `RegExp.test` semantics.
 *   Flags: `i`, `m`, `s`. Regex rules are screened by [UserscriptRegex.compile] and reject
 *   catastrophic or invalid patterns with a typed error.
 *
 * Both forms are matched against the normalised URL (scheme and host lowercased, credentials
 * stripped, fragment preserved) so the same page URL matches consistently regardless of input
 * casing.
 */
class UserscriptIncludeRule private constructor(
    val raw: String,
    val kind: Kind,
    val regexSource: String?,
    val regexFlags: String?,
    private val regex: UserscriptRegex?,
) {
    enum class Kind { GLOB, REGEX }

    /** True when [url] is an `http`/`https` URL matched by this rule. */
    fun matches(url: String): Boolean {
        val parsed = UserscriptUrlParser.parseHttp(url) ?: return false
        return matches(parsed)
    }

    internal fun matches(url: ParsedHttpUrl): Boolean {
        val target = url.normalized
        return when (kind) {
            Kind.GLOB -> UserscriptGlobMatcher.matches(raw, target)
            Kind.REGEX -> regex?.containsMatch(target) ?: false
        }
    }

    override fun toString(): String = raw

    companion object {
        fun parse(raw: String): UserscriptIncludePatternResult {
            if (raw.isEmpty()) return invalid(UserscriptIncludePatternIssue.EMPTY, "Include pattern is empty")
            if (raw.length > UserscriptLimits.MAX_PATTERN_LENGTH) {
                return invalid(
                    UserscriptIncludePatternIssue.TOO_LONG,
                    "Include pattern exceeds ${UserscriptLimits.MAX_PATTERN_LENGTH} characters",
                )
            }

            val closingDelimiter = if (raw.startsWith("/")) findClosingSlash(raw) else -1
            if (closingDelimiter > 0) {
                val source = raw.substring(1, closingDelimiter)
                val flags = raw.substring(closingDelimiter + 1)
                return when (val result = UserscriptRegex.compile(source, flags)) {
                    is UserscriptRegexResult.Valid -> UserscriptIncludePatternResult.Valid(
                        UserscriptIncludeRule(
                            raw = raw,
                            kind = Kind.REGEX,
                            regexSource = source,
                            regexFlags = result.regex.flags,
                            regex = result.regex,
                        ),
                    )

                    is UserscriptRegexResult.Invalid -> invalid(mapRegexIssue(result.issue), result.detail)
                }
            }

            if (raw.any { it.isWhitespace() || it.isISOControl() || it == '\uFEFF' }) {
                return invalid(UserscriptIncludePatternIssue.INVALID_CHARACTER, "Include pattern contains whitespace or control characters")
            }
            return UserscriptIncludePatternResult.Valid(
                UserscriptIncludeRule(
                    raw = raw,
                    kind = Kind.GLOB,
                    regexSource = null,
                    regexFlags = null,
                    regex = null,
                ),
            )
        }

        private fun findClosingSlash(raw: String): Int {
            var i = 1
            while (i < raw.length) {
                when (raw[i]) {
                    '\\' -> i += 2
                    '/' -> return i
                    else -> i++
                }
            }
            return -1
        }

        private fun mapRegexIssue(issue: UserscriptRegexIssue): UserscriptIncludePatternIssue = when (issue) {
            UserscriptRegexIssue.TOO_LONG -> UserscriptIncludePatternIssue.TOO_LONG
            UserscriptRegexIssue.INVALID_FLAGS -> UserscriptIncludePatternIssue.INVALID_REGEX_FLAGS
            UserscriptRegexIssue.UNSAFE_BACKREFERENCE,
            UserscriptRegexIssue.UNSAFE_NESTED_QUANTIFIER,
            UserscriptRegexIssue.UNSAFE_QUANTIFIER_BOUND,
            UserscriptRegexIssue.UNSAFE_NESTING,
            -> UserscriptIncludePatternIssue.UNSAFE_REGEX

            UserscriptRegexIssue.EMPTY,
            UserscriptRegexIssue.SYNTAX,
            -> UserscriptIncludePatternIssue.INVALID_REGEX
        }

        private fun invalid(issue: UserscriptIncludePatternIssue, detail: String): UserscriptIncludePatternResult.Invalid =
            UserscriptIncludePatternResult.Invalid(issue, detail)
    }
}

/**
 * Wildcard matching for match-pattern paths and include globs: only `*` is special and matches any
 * sequence of characters (possibly empty). The algorithm is iterative with single-star
 * backtracking so it cannot blow up on adversarial patterns.
 */
internal object UserscriptGlobMatcher {
    fun matches(pattern: String, text: String): Boolean {
        var p = 0
        var t = 0
        var star = -1
        var matchStart = 0
        while (t < text.length) {
            if (p < pattern.length && pattern[p] == '*') {
                star = p
                matchStart = t
                p++
            } else if (p < pattern.length && pattern[p] == text[t]) {
                p++
                t++
            } else if (star >= 0) {
                p = star + 1
                matchStart++
                t = matchStart
            } else {
                return false
            }
        }
        while (p < pattern.length && pattern[p] == '*') p++
        return p == pattern.length
    }
}
