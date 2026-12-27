package com.hyperdm.browser.userscript

import com.hyperdm.core.userscript.UserscriptHeaderParser
import com.hyperdm.core.userscript.UserscriptIncludeRule
import com.hyperdm.core.userscript.UserscriptIncludePatternResult
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.core.userscript.UserscriptMatchPattern
import com.hyperdm.core.userscript.UserscriptMatchPatternResult
import com.hyperdm.core.userscript.UserscriptParseError
import com.hyperdm.core.userscript.UserscriptParseResult

/** Overall access direction of a userscript update. */
enum class ScriptAccessLevel {
    /** The updated script asks for no access beyond what the approved version already had. */
    SAME_ACCESS,

    /** The updated script only removes or narrows access; no re-approval is required. */
    REDUCED_ACCESS,

    /** The updated script asks for access the approved version did not have; re-approval is required. */
    WIDER_ACCESS,
}

/**
 * Stable reason codes for individual permission changes between an approved script and an
 * update. The names are part of the storage/UI contract and never change meaning.
 */
enum class ScriptPermissionChangeReason {
    /** A `@grant` name was added (any declared grant, including ones the gate does not support). */
    GRANT_ADDED,

    /** A `@grant` name was removed. */
    GRANT_REMOVED,

    /** A normalised `@match` pattern was added. */
    MATCH_ADDED,

    /** A normalised `@match` pattern was removed. */
    MATCH_REMOVED,

    /** An `@include` rule was added. */
    INCLUDE_ADDED,

    /** An `@include` rule was removed. */
    INCLUDE_REMOVED,

    /** An `@exclude-match` pattern was added. */
    EXCLUDE_MATCH_ADDED,

    /** An `@exclude-match` pattern was removed. */
    EXCLUDE_MATCH_REMOVED,

    /** An `@exclude` rule was added. */
    EXCLUDE_ADDED,

    /** An `@exclude` rule was removed. */
    EXCLUDE_REMOVED,

    /** A normalised `@connect` host rule was added. */
    CONNECT_ADDED,

    /** A normalised `@connect` host rule was removed. */
    CONNECT_REMOVED,

    /** A new remote `@require` URL was added. */
    REQUIRE_ADDED,

    /** A remote `@require` URL was removed. */
    REQUIRE_REMOVED,

    /** The same `@require` URL now carries a different `#sha256=` integrity value (or gained/lost one). */
    REQUIRE_INTEGRITY_CHANGED,

    /** A new remote `@resource` (name/URL pair) was added or its URL changed. */
    RESOURCE_ADDED,

    /** A remote `@resource` (name/URL pair) was removed or its URL changed. */
    RESOURCE_REMOVED,
}

/**
 * One permission change between the approved script snapshot and the update.
 *
 * @param target safe display token: a grant name, a normalised match pattern / include rule
 *   with any query part redacted (`?…`), a canonical `@connect` rule, a redacted URL, or a
 *   resource label. It never contains raw query strings, signed parameters, credentials or
 *   tokens.
 * @param widensAccess true when this individual change grants access that was not available
 *   before (directly, or because it is not covered by an existing rule).
 * @param removesAccess true when this individual change removes access that existed before.
 */
data class ScriptPermissionChange(
    val reason: ScriptPermissionChangeReason,
    val target: String,
    val widensAccess: Boolean,
    val removesAccess: Boolean,
)

/**
 * Persistable approval snapshot of a script's effective permission surface.
 *
 * The snapshot is derived from a W14-01 [UserscriptManifest] and stores only canonical,
 * sorted, de-duplicated tokens — it is deliberately free of raw URLs with query strings (query
 * parts are still part of the canonical values for exact comparison, and are redacted whenever
 * a [ScriptPermissionChange] is emitted). [ScriptPermissionSnapshot.from] is deterministic, so
 * two manifests with the same access produce equal snapshots regardless of directive order,
 * duplicates or cosmetic metadata. W14-04 can persist this snapshot as the user's approved
 * access baseline; [ScriptPermissionDiff.compare] accepts it directly.
 *
 * Canonical token formats:
 * - [grants]: exact `@grant` names.
 * - [matches] / [excludeMatches]: `scheme://host[:port]/path` where scheme, host and path may
 *   use `*` wildcards (an all-schemes all-hosts all-paths rule, or HTTPS with
 *   `*.example.com` and any path).
 * - [includes] / [excludes]: the include rule raw text for globs, `/source/flags` for regexes.
 * - [connects]: canonical `@connect` rules (`*`, `self`, `example.com`, `*.example.com`).
 * - [requires]: normalised URL, plus `#sha256=<hex>` when an integrity hash is present.
 * - [resources]: `"<name> <url>"`.
 */
data class ScriptPermissionSnapshot(
    val version: String? = null,
    val grants: List<String> = emptyList(),
    val matches: List<String> = emptyList(),
    val excludeMatches: List<String> = emptyList(),
    val includes: List<String> = emptyList(),
    val excludes: List<String> = emptyList(),
    val connects: List<String> = emptyList(),
    val requires: List<String> = emptyList(),
    val resources: List<String> = emptyList(),
) {
    companion object {
        /** Builds the canonical approval snapshot for [manifest]. */
        fun from(manifest: UserscriptManifest): ScriptPermissionSnapshot = ScriptPermissionSnapshot(
            version = manifest.version,
            grants = manifest.grants.names.distinct().sorted(),
            matches = manifest.matches.map { canonicalMatchPattern(it) }.distinct().sorted(),
            excludeMatches = manifest.excludeMatches.map { canonicalMatchPattern(it) }.distinct().sorted(),
            includes = manifest.includeRules.map { canonicalIncludeRule(it) }.distinct().sorted(),
            excludes = manifest.excludeRules.map { canonicalIncludeRule(it) }.distinct().sorted(),
            connects = GmConnectPolicy.from(manifest).rules.map { it.canonical }.distinct().sorted(),
            requires = manifest.requires
                .map { require ->
                    val hash = require.integritySha256
                    if (hash != null) "${require.url}#sha256=$hash" else require.url
                }
                .distinct()
                .sorted(),
            resources = manifest.resources.map { "${it.name} ${it.url}" }.distinct().sorted(),
        )
    }
}

/** Which side of an update produced malformed metadata. */
enum class ScriptManifestSide {
    PREVIOUS,
    UPDATED,
}

/**
 * Typed result of comparing two raw script sources. Malformed headers are reported through
 * W14-01's non-echoing [UserscriptParseError] list instead of throwing.
 */
sealed interface ScriptPermissionDiffResult {
    /** Both sources parsed; the typed access diff is available. */
    data class Evaluated(val diff: ScriptPermissionDiff) : ScriptPermissionDiffResult

    /** At least one source has an invalid metadata header; [errors] never echo raw values. */
    data class Malformed(
        val side: ScriptManifestSide,
        val errors: List<UserscriptParseError>,
    ) : ScriptPermissionDiffResult
}

/**
 * Typed permission diff for a script update (catalog 2.14.4 / 2.14.12).
 *
 * Given the approved baseline (manifest or stored [ScriptPermissionSnapshot]) and the updated
 * manifest, [compare] lists every permission-relevant change with a stable reason code and
 * classifies the update:
 * - [ScriptAccessLevel.WIDER_ACCESS] when any change widens access — an added grant (even an
 *   unsupported one, because it is a new permission request), an added `@match`/`@include` rule
 *   not already covered by the approved rules, an added `@connect` host not already covered, a
 *   removed exclusion, a new remote `@require` URL, a new/changed `@resource` URL. Only in this
 *   case is [approvalRequired] true (2.14.12 "wider-access review").
 * - [ScriptAccessLevel.REDUCED_ACCESS] when nothing widens and something is removed or narrowed
 *   (removed grants/patterns/hosts/requires/resources, added exclusions).
 * - [ScriptAccessLevel.SAME_ACCESS] otherwise, including cosmetic metadata changes, directive
 *   reordering, duplicates and patterns that normalise to the same access.
 *
 * Coverage rules used to avoid false widening:
 * - Match patterns: an added pattern is covered when an approved pattern already covers it
 *   (scheme `*` covers http/https, no port covers any port, `*` host covers all hosts,
 *   `*.domain` covers the domain and subdomains, path glob covers the target path). A removed
 *   pattern still re-covered by a remaining rule does not reduce access.
 * - `@connect`: an added rule is covered by an approved rule with at least its scope. A
 *   declared `@connect *` never covers anything because it is denied by default policy.
 * - `@include` globs/regexes and `@exclude` rules are compared by normalised rule text (no glob
 *   subsumption), except that a global catch-all (`*` include/exclude glob or an all-schemes,
 *   all-hosts, all-paths exclude-match) covers every URL.
 *
 * The diff is pure, deterministic (fixed category order, then lexicographic within a category)
 * and never emits raw URLs with query strings: display tokens are redacted with `?…` / `#…`.
 */
data class ScriptPermissionDiff(
    val previousVersion: String?,
    val updatedVersion: String?,
    val access: ScriptAccessLevel,
    val changes: List<ScriptPermissionChange>,
) {
    /** True exactly when the update widens access and needs explicit user re-approval. */
    val approvalRequired: Boolean
        get() = access == ScriptAccessLevel.WIDER_ACCESS

    /** True when the update widens access. */
    val isWiderAccess: Boolean
        get() = access == ScriptAccessLevel.WIDER_ACCESS

    /** True when the update narrows access without widening it. */
    val isReducedAccess: Boolean
        get() = access == ScriptAccessLevel.REDUCED_ACCESS

    /** True when any permission-relevant change was recorded (possibly neutral/informational). */
    val hasChanges: Boolean
        get() = changes.isNotEmpty()

    companion object {
        /**
         * Compares an approved snapshot with an updated snapshot.
         *
         * Inputs are normalised first (patterns/rules/hosts to their canonical tokens, lists to
         * distinct sorted sets), so declaration order and duplicates never produce changes.
         */
        fun compare(previous: ScriptPermissionSnapshot, updated: ScriptPermissionSnapshot): ScriptPermissionDiff {
            val old = previous.normalized()
            val new = updated.normalized()
            val changes = mutableListOf<ScriptPermissionChange>()

            appendGrantChanges(old, new, changes)
            appendPatternChanges(
                oldKeys = old.matches,
                newKeys = new.matches,
                addedReason = ScriptPermissionChangeReason.MATCH_ADDED,
                removedReason = ScriptPermissionChangeReason.MATCH_REMOVED,
                changes = changes,
            )
            appendIncludeChanges(old, new, changes)
            appendExcludeMatchChanges(old, new, changes)
            appendExcludeRuleChanges(old, new, changes)
            appendConnectChanges(old, new, changes)
            appendRequireChanges(old, new, changes)
            appendResourceChanges(old, new, changes)

            val widens = changes.any { it.widensAccess }
            val narrows = changes.any { it.removesAccess }
            val access = when {
                widens -> ScriptAccessLevel.WIDER_ACCESS
                narrows -> ScriptAccessLevel.REDUCED_ACCESS
                else -> ScriptAccessLevel.SAME_ACCESS
            }
            return ScriptPermissionDiff(
                previousVersion = previous.version,
                updatedVersion = updated.version,
                access = access,
                changes = changes.toList(),
            )
        }

        /** Compares a stored approval snapshot with an updated parsed manifest. */
        fun compare(previous: ScriptPermissionSnapshot, updated: UserscriptManifest): ScriptPermissionDiff =
            compare(previous, ScriptPermissionSnapshot.from(updated))

        /** Compares two parsed manifests. */
        fun compare(previous: UserscriptManifest, updated: UserscriptManifest): ScriptPermissionDiff =
            compare(ScriptPermissionSnapshot.from(previous), ScriptPermissionSnapshot.from(updated))

        /**
         * Parses both raw script sources with W14-01's [UserscriptHeaderParser] and compares
         * them. A malformed header on either side returns
         * [ScriptPermissionDiffResult.Malformed] with the typed parse errors instead of throwing.
         */
        fun evaluateUpdate(previousSource: String, updatedSource: String): ScriptPermissionDiffResult {
            val previousManifest = when (val parsed = UserscriptHeaderParser.parse(previousSource)) {
                is UserscriptParseResult.Success -> parsed.manifest
                is UserscriptParseResult.Failure -> return ScriptPermissionDiffResult.Malformed(
                    side = ScriptManifestSide.PREVIOUS,
                    errors = parsed.errors,
                )
            }
            val updatedManifest = when (val parsed = UserscriptHeaderParser.parse(updatedSource)) {
                is UserscriptParseResult.Success -> parsed.manifest
                is UserscriptParseResult.Failure -> return ScriptPermissionDiffResult.Malformed(
                    side = ScriptManifestSide.UPDATED,
                    errors = parsed.errors,
                )
            }
            return ScriptPermissionDiffResult.Evaluated(compare(previousManifest, updatedManifest))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Diff implementation
// ---------------------------------------------------------------------------------------------

private fun ScriptPermissionSnapshot.normalized(): ScriptPermissionSnapshot = ScriptPermissionSnapshot(
    version = version,
    grants = grants.map { it }.distinct().sorted(),
    matches = matches.map { normalizeMatchKey(it) }.distinct().sorted(),
    excludeMatches = excludeMatches.map { normalizeMatchKey(it) }.distinct().sorted(),
    includes = includes.map { normalizeIncludeKey(it) }.distinct().sorted(),
    excludes = excludes.map { normalizeIncludeKey(it) }.distinct().sorted(),
    connects = connects.map { normalizeConnectKey(it) }.distinct().sorted(),
    requires = requires.map { normalizeRequireKey(it) }.distinct().sorted(),
    resources = resources.map { normalizeResourceKey(it) }.distinct().sorted(),
)

private fun normalizeMatchKey(key: String): String {
    val parsed = UserscriptMatchPattern.parse(key) as? UserscriptMatchPatternResult.Valid ?: return key
    return canonicalMatchPattern(parsed.pattern)
}

private fun normalizeIncludeKey(key: String): String {
    val parsed = UserscriptIncludeRule.parse(key) as? UserscriptIncludePatternResult.Valid ?: return key
    return canonicalIncludeRule(parsed.rule)
}

private fun normalizeConnectKey(key: String): String = parseConnectRule(key)?.canonical ?: key

private fun normalizeRequireKey(key: String): String {
    val (url, hash) = splitRequireKey(key)
    return if (hash != null) "$url#sha256=$hash" else url
}

private fun normalizeResourceKey(key: String): String {
    val space = key.indexOf(' ')
    if (space <= 0 || space == key.lastIndex) return key
    return "${key.substring(0, space)} ${key.substring(space + 1)}"
}

private fun appendGrantChanges(
    old: ScriptPermissionSnapshot,
    new: ScriptPermissionSnapshot,
    changes: MutableList<ScriptPermissionChange>,
) {
    val added = (new.grants.toSet() - old.grants.toSet()).sorted()
    val removed = (old.grants.toSet() - new.grants.toSet()).sorted()
    for (name in added) {
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.GRANT_ADDED,
            target = name,
            widensAccess = true,
            removesAccess = false,
        )
    }
    for (name in removed) {
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.GRANT_REMOVED,
            target = name,
            widensAccess = false,
            removesAccess = true,
        )
    }
}

private fun appendPatternChanges(
    oldKeys: List<String>,
    newKeys: List<String>,
    addedReason: ScriptPermissionChangeReason,
    removedReason: ScriptPermissionChangeReason,
    changes: MutableList<ScriptPermissionChange>,
) {
    val oldSet = oldKeys.toSet()
    val newSet = newKeys.toSet()
    val oldParsed = oldKeys.mapNotNull { parseMatchKey(it) }
    val newParsed = newKeys.mapNotNull { parseMatchKey(it) }

    for (key in (newSet - oldSet).sorted()) {
        val target = parseMatchKey(key)
        val covered = target != null && oldParsed.any { patternCovers(it, target) }
        changes += ScriptPermissionChange(
            reason = addedReason,
            target = redactPatternForDisplay(key),
            widensAccess = !covered,
            removesAccess = false,
        )
    }
    for (key in (oldSet - newSet).sorted()) {
        val target = parseMatchKey(key)
        val reCovered = target != null && newParsed.any { patternCovers(it, target) }
        changes += ScriptPermissionChange(
            reason = removedReason,
            target = redactPatternForDisplay(key),
            widensAccess = false,
            removesAccess = !reCovered,
        )
    }
}

private fun appendIncludeChanges(
    old: ScriptPermissionSnapshot,
    new: ScriptPermissionSnapshot,
    changes: MutableList<ScriptPermissionChange>,
) {
    val oldSet = old.includes.toSet()
    val newSet = new.includes.toSet()
    val oldGlobal = oldSet.any { it == "*" }
    val newGlobal = newSet.any { it == "*" }
    for (key in (newSet - oldSet).sorted()) {
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.INCLUDE_ADDED,
            target = redactPatternForDisplay(key),
            widensAccess = !oldGlobal,
            removesAccess = false,
        )
    }
    for (key in (oldSet - newSet).sorted()) {
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.INCLUDE_REMOVED,
            target = redactPatternForDisplay(key),
            widensAccess = false,
            removesAccess = !newGlobal,
        )
    }
}

private fun appendExcludeMatchChanges(
    old: ScriptPermissionSnapshot,
    new: ScriptPermissionSnapshot,
    changes: MutableList<ScriptPermissionChange>,
) {
    val oldSet = old.excludeMatches.toSet()
    val newSet = new.excludeMatches.toSet()
    val oldParsed = oldSet.mapNotNull { parseMatchKey(it) }
    val newParsed = newSet.mapNotNull { parseMatchKey(it) }
    val oldGlobal = oldParsed.any { isGlobalMatchPattern(it) } || old.excludes.any { it == "*" }
    val newGlobal = newParsed.any { isGlobalMatchPattern(it) } || new.excludes.any { it == "*" }

    for (key in (newSet - oldSet).sorted()) {
        val target = parseMatchKey(key)
        val alreadyExcluded = oldGlobal || (target != null && oldParsed.any { patternCovers(it, target) })
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.EXCLUDE_MATCH_ADDED,
            target = redactPatternForDisplay(key),
            widensAccess = false,
            removesAccess = !alreadyExcluded,
        )
    }
    for (key in (oldSet - newSet).sorted()) {
        val target = parseMatchKey(key)
        val stillExcluded = newGlobal || (target != null && newParsed.any { patternCovers(it, target) })
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.EXCLUDE_MATCH_REMOVED,
            target = redactPatternForDisplay(key),
            widensAccess = !stillExcluded,
            removesAccess = false,
        )
    }
}

private fun appendExcludeRuleChanges(
    old: ScriptPermissionSnapshot,
    new: ScriptPermissionSnapshot,
    changes: MutableList<ScriptPermissionChange>,
) {
    val oldSet = old.excludes.toSet()
    val newSet = new.excludes.toSet()
    val oldGlobal = oldSet.any { it == "*" } || old.excludeMatches.any { isGlobalMatchKey(it) }
    val newGlobal = newSet.any { it == "*" } || new.excludeMatches.any { isGlobalMatchKey(it) }

    for (key in (newSet - oldSet).sorted()) {
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.EXCLUDE_ADDED,
            target = redactPatternForDisplay(key),
            widensAccess = false,
            removesAccess = !oldGlobal,
        )
    }
    for (key in (oldSet - newSet).sorted()) {
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.EXCLUDE_REMOVED,
            target = redactPatternForDisplay(key),
            widensAccess = !newGlobal,
            removesAccess = false,
        )
    }
}

private fun appendConnectChanges(
    old: ScriptPermissionSnapshot,
    new: ScriptPermissionSnapshot,
    changes: MutableList<ScriptPermissionChange>,
) {
    val oldSet = old.connects.toSet()
    val newSet = new.connects.toSet()
    val oldRules = oldSet.mapNotNull { parseConnectRule(it) }
    val newRules = newSet.mapNotNull { parseConnectRule(it) }

    for (key in (newSet - oldSet).sorted()) {
        val rule = parseConnectRule(key)
        val covered = rule != null && oldRules.any { connectCovers(it, rule) }
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.CONNECT_ADDED,
            target = key,
            widensAccess = !covered,
            removesAccess = false,
        )
    }
    for (key in (oldSet - newSet).sorted()) {
        val rule = parseConnectRule(key)
        val reCovered = rule != null && newRules.any { connectCovers(it, rule) }
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.CONNECT_REMOVED,
            target = key,
            widensAccess = false,
            removesAccess = !reCovered,
        )
    }
}

private fun appendRequireChanges(
    old: ScriptPermissionSnapshot,
    new: ScriptPermissionSnapshot,
    changes: MutableList<ScriptPermissionChange>,
) {
    val oldByUrl = requireHashes(old.requires)
    val newByUrl = requireHashes(new.requires)
    val oldUrls = oldByUrl.keys
    val newUrls = newByUrl.keys

    for (url in (newUrls - oldUrls).sorted()) {
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.REQUIRE_ADDED,
            target = redactUrlForDisplay(url),
            widensAccess = true,
            removesAccess = false,
        )
    }
    for (url in (oldUrls - newUrls).sorted()) {
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.REQUIRE_REMOVED,
            target = redactUrlForDisplay(url),
            widensAccess = false,
            removesAccess = true,
        )
    }
    for (url in (oldUrls intersect newUrls).sorted()) {
        if (oldByUrl.getValue(url) != newByUrl.getValue(url)) {
            changes += ScriptPermissionChange(
                reason = ScriptPermissionChangeReason.REQUIRE_INTEGRITY_CHANGED,
                target = redactUrlForDisplay(url),
                widensAccess = false,
                removesAccess = false,
            )
        }
    }
}

private fun appendResourceChanges(
    old: ScriptPermissionSnapshot,
    new: ScriptPermissionSnapshot,
    changes: MutableList<ScriptPermissionChange>,
) {
    val oldMap = resourceMap(old.resources)
    val newMap = resourceMap(new.resources)
    val added = mutableListOf<Pair<String, String>>()
    val removed = mutableListOf<Pair<String, String>>()
    for ((name, url) in newMap) {
        val oldUrl = oldMap[name]
        if (oldUrl == null || oldUrl != url) added += name to url
    }
    for ((name, url) in oldMap) {
        val newUrl = newMap[name]
        if (newUrl == null || newUrl != url) removed += name to url
    }
    added.sortWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
    removed.sortWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
    for ((name, url) in added) {
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.RESOURCE_ADDED,
            target = "$name → ${redactUrlForDisplay(url)}",
            widensAccess = true,
            removesAccess = false,
        )
    }
    for ((name, url) in removed) {
        changes += ScriptPermissionChange(
            reason = ScriptPermissionChangeReason.RESOURCE_REMOVED,
            target = "$name → ${redactUrlForDisplay(url)}",
            widensAccess = false,
            removesAccess = true,
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Coverage helpers
// ---------------------------------------------------------------------------------------------

private fun parseMatchKey(key: String): UserscriptMatchPattern? =
    (UserscriptMatchPattern.parse(key) as? UserscriptMatchPatternResult.Valid)?.pattern

private fun isGlobalMatchPattern(pattern: UserscriptMatchPattern): Boolean =
    pattern.scheme == UserscriptMatchPattern.Scheme.ANY &&
        pattern.hostKind == UserscriptMatchPattern.HostKind.ANY &&
        pattern.port == null &&
        pattern.path == "/*"

private fun isGlobalMatchKey(key: String): Boolean = parseMatchKey(key)?.let(::isGlobalMatchPattern) ?: false

/**
 * True when [cover] matches every URL that [target] matches (conservative: returns false when
 * containment cannot be proven, so an unproven addition is treated as wider access).
 */
private fun patternCovers(cover: UserscriptMatchPattern, target: UserscriptMatchPattern): Boolean {
    val schemeOk = when (cover.scheme) {
        UserscriptMatchPattern.Scheme.ANY -> true
        else -> cover.scheme == target.scheme
    }
    if (!schemeOk) return false

    if (cover.port != null && cover.port != target.port) return false

    val hostOk = when (cover.hostKind) {
        UserscriptMatchPattern.HostKind.ANY -> true
        UserscriptMatchPattern.HostKind.EXACT ->
            target.hostKind == UserscriptMatchPattern.HostKind.EXACT && target.host == cover.host

        UserscriptMatchPattern.HostKind.SUBDOMAIN -> when (target.hostKind) {
            UserscriptMatchPattern.HostKind.ANY -> false
            UserscriptMatchPattern.HostKind.EXACT,
            UserscriptMatchPattern.HostKind.SUBDOMAIN,
            -> target.host == cover.host || target.host.endsWith(".${cover.host}")
        }
    }
    if (!hostOk) return false

    if (cover.path == target.path) return true
    if (cover.path == "/*") return true
    if (target.path == "/*") return false
    if ('*' !in target.path) return globMatches(cover.path, target.path)
    // Target itself is a glob: only a trailing-star prefix cover is provably wider.
    val starIndex = cover.path.indexOf('*')
    if (starIndex >= 0 && starIndex == cover.path.lastIndex) {
        val prefix = cover.path.dropLast(1)
        return '*' !in prefix && target.path.startsWith(prefix)
    }
    return false
}

/** True when [cover] grants at least the hosts [target] grants. */
private fun connectCovers(cover: GmConnectRule, target: GmConnectRule): Boolean {
    if (cover == target) return true
    return when (cover) {
        // `@connect *` is denied by default policy and never counted as prior coverage.
        GmConnectRule.WildcardAll -> false
        GmConnectRule.SelfOrigin -> false // equal case handled above
        is GmConnectRule.Host -> target is GmConnectRule.Host && target.host == cover.host
        is GmConnectRule.Subdomain -> when (target) {
            is GmConnectRule.Host -> target.host == cover.domain || target.host.endsWith(".${cover.domain}")
            is GmConnectRule.Subdomain -> target.domain == cover.domain || target.domain.endsWith(".${cover.domain}")
            else -> false
        }
    }
}

private fun splitRequireKey(key: String): Pair<String, String?> {
    val marker = "#sha256="
    val index = key.lastIndexOf(marker)
    if (index > 0 && key.length == index + marker.length + 64) {
        return key.substring(0, index) to key.substring(index + marker.length)
    }
    return key to null
}

private fun requireHashes(requires: List<String>): Map<String, Set<String?>> {
    val result = LinkedHashMap<String, MutableSet<String?>>()
    for (key in requires) {
        val (url, hash) = splitRequireKey(key)
        result.getOrPut(url) { mutableSetOf() }.add(hash)
    }
    return result
}

private fun resourceMap(resources: List<String>): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    for (key in resources) {
        val space = key.indexOf(' ')
        if (space <= 0) continue
        result[key.substring(0, space)] = key.substring(space + 1)
    }
    return result
}

/**
 * Iterative `*`-glob matcher over literal characters, with single-star backtracking so it
 * cannot blow up on adversarial patterns. Used only for containment checks on already-normalised
 * match-pattern paths, never on untrusted page input.
 */
private fun globMatches(pattern: String, text: String): Boolean {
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
