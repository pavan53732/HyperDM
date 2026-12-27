package com.hyperdm.core.userscript

/**
 * Evaluates whether a script should run on a page URL, combining `@match`, `@include`,
 * `@exclude` and `@exclude-match`.
 *
 * Rules:
 * - A script with no `@match` and no `@include` targets runs nowhere.
 * - A page matches when at least one `@match` or `@include` matches it.
 * - An `@exclude` or `@exclude-match` that matches the page always wins over any inclusion.
 */
class UserscriptSiteMatcher(
    val matchPatterns: List<UserscriptMatchPattern>,
    val includeRules: List<UserscriptIncludeRule>,
    val excludeRules: List<UserscriptIncludeRule>,
    val excludeMatchPatterns: List<UserscriptMatchPattern>,
) {
    /** True when the script declares at least one positive target. */
    val hasIncludeTargets: Boolean
        get() = matchPatterns.isNotEmpty() || includeRules.isNotEmpty()

    /** True when the script declares at least one exclusion. */
    val hasExclusions: Boolean
        get() = excludeRules.isNotEmpty() || excludeMatchPatterns.isNotEmpty()

    /** True when [url] should receive this script. */
    fun matches(url: String): Boolean {
        if (!hasIncludeTargets) return false
        val parsed = UserscriptUrlParser.parseHttp(url) ?: return false
        val included = matchPatterns.any { it.matches(parsed) } || includeRules.any { it.matches(parsed) }
        if (!included) return false
        if (excludeMatchPatterns.any { it.matches(parsed) }) return false
        if (excludeRules.any { it.matches(parsed) }) return false
        return true
    }

    companion object {
        fun from(manifest: UserscriptManifest): UserscriptSiteMatcher = UserscriptSiteMatcher(
            matchPatterns = manifest.matches,
            includeRules = manifest.includeRules,
            excludeRules = manifest.excludeRules,
            excludeMatchPatterns = manifest.excludeMatches,
        )
    }
}

/** Convenience: evaluate [UserscriptSiteMatcher] rules for this manifest against [url]. */
fun UserscriptManifest.matchesUrl(url: String): Boolean = UserscriptSiteMatcher.from(this).matches(url)
