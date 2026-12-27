package com.hyperdm.browser.userscript

import com.hyperdm.core.userscript.UserscriptHeaderParser
import com.hyperdm.core.userscript.UserscriptManifest
import com.hyperdm.core.userscript.UserscriptParseErrorCode
import com.hyperdm.core.userscript.UserscriptParseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for [ScriptPermissionDiff]: wider-access detection and re-approval signalling
 * for userscript updates (catalog 2.14.4 / 2.14.12).
 */
class ScriptPermissionDiffTest {

    // ---------------------------------------------------------------------------------------
    // Same access / cosmetic changes
    // ---------------------------------------------------------------------------------------

    @Test
    fun identicalManifestsProduceSameAccess() {
        val header = """
            @name Same
            @version 1.0
            @grant GM_getValue
            @match https://example.com/*
            @connect example.com
            @require https://cdn.example.com/lib.js
            @resource data https://example.com/data.json
        """
        val diff = ScriptPermissionDiff.compare(diffManifest(header), diffManifest(header))
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        assertTrue(diff.changes.isEmpty())
        assertFalse(diff.hasChanges)
        assertFalse(diff.approvalRequired)
        assertFalse(diff.isWiderAccess)
        assertFalse(diff.isReducedAccess)
        assertEquals("1.0", diff.previousVersion)
        assertEquals("1.0", diff.updatedVersion)
    }

    @Test
    fun cosmeticChangesDoNotWidenAccess() {
        val old = diffManifest(
            """
            @name Old Name
            @version 1.0
            @description Old description
            @author Author A
            @run-at document-idle
            @grant GM_getValue
            @match https://example.com/*
            """,
        )
        val new = diffManifest(
            """
            @name New Name
            @version 1.1
            @description New description
            @author Author B
            @run-at document-start
            @grant GM_getValue
            @match https://example.com/*
            """,
        )
        val diff = ScriptPermissionDiff.compare(old, new)
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        assertTrue(diff.changes.isEmpty())
        assertFalse(diff.hasChanges)
        assertFalse(diff.approvalRequired)
        assertEquals("1.0", diff.previousVersion)
        assertEquals("1.1", diff.updatedVersion)
    }

    @Test
    fun reorderedAndDuplicateDirectivesProduceSameSnapshot() {
        val old = diffManifest(
            """
            @name Order
            @version 1
            @grant GM_setValue
            @grant GM_getValue
            @match https://example.com/*
            @match https://example.org/*
            @connect example.com
            @connect example.org
            """,
        )
        val new = diffManifest(
            """
            @name Order
            @version 1
            @grant GM_getValue
            @grant GM_setValue
            @grant GM_getValue
            @match https://example.org/*
            @match https://example.com/*
            @match https://example.com/*
            @connect example.org
            @connect example.com
            """,
        )
        assertEquals(ScriptPermissionSnapshot.from(old), ScriptPermissionSnapshot.from(new))
        val diff = ScriptPermissionDiff.compare(old, new)
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        assertTrue(diff.changes.isEmpty())
    }

    @Test
    fun patternsNormalisingToSameAccessAreNoChange() {
        val old = diffManifest(
            """
            @name Casing
            @version 1
            @match https://example.com/*
            """,
        )
        val new = diffManifest(
            """
            @name Casing
            @version 2
            @match HTTPS://Example.COM/*
            """,
        )
        val diff = ScriptPermissionDiff.compare(old, new)
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        assertTrue(diff.changes.isEmpty())
        assertFalse(diff.approvalRequired)
    }

    @Test
    fun emptyManifestsAreSameAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest("@name Empty"),
            diffManifest("@name Empty"),
        )
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        assertTrue(diff.changes.isEmpty())
        assertFalse(diff.approvalRequired)
    }

    // ---------------------------------------------------------------------------------------
    // @grant diffs
    // ---------------------------------------------------------------------------------------

    @Test
    fun addedGrantWidensAccessAndRequiresApproval() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Grants
                @version 1.0
                @grant GM_getValue
                @match https://example.com/*
                """,
            ),
            diffManifest(
                """
                @name Grants
                @version 2.0
                @grant GM_getValue
                @grant GM_setValue
                @match https://example.com/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertTrue(diff.isWiderAccess)
        assertFalse(diff.isReducedAccess)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.GRANT_ADDED,
                    target = "GM_setValue",
                    widensAccess = true,
                    removesAccess = false,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun removedGrantOnlyReducesAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Grants
                @version 1.0
                @grant GM_getValue
                @grant GM_setValue
                """,
            ),
            diffManifest(
                """
                @name Grants
                @version 2.0
                @grant GM_getValue
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.REDUCED_ACCESS, diff.access)
        assertFalse(diff.approvalRequired)
        assertFalse(diff.isWiderAccess)
        assertTrue(diff.isReducedAccess)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.GRANT_REMOVED,
                    target = "GM_setValue",
                    widensAccess = false,
                    removesAccess = true,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun switchingToGrantNoneReducesAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Grants
                @grant GM_setValue
                """,
            ),
            diffManifest(
                """
                @name Grants
                @grant none
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.REDUCED_ACCESS, diff.access)
        assertFalse(diff.approvalRequired)
        assertEquals(
            listOf(ScriptPermissionChangeReason.GRANT_REMOVED),
            diff.changes.map { it.reason },
        )
        assertEquals("GM_setValue", diff.changes.single().target)
    }

    @Test
    fun addedUnsupportedGrantStillRequiresReview() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Grants
                @grant GM_getValue
                """,
            ),
            diffManifest(
                """
                @name Grants
                @grant GM_getValue
                @grant GM_download
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.GRANT_ADDED,
                    target = "GM_download",
                    widensAccess = true,
                    removesAccess = false,
                ),
            ),
            diff.changes,
        )
    }

    // ---------------------------------------------------------------------------------------
    // @match / @exclude-match diffs
    // ---------------------------------------------------------------------------------------

    @Test
    fun wideningMatchPatternFromExactToWildcardRequiresApproval() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Matches
                @version 1.0
                @match https://example.com/*
                """,
            ),
            diffManifest(
                """
                @name Matches
                @version 2.0
                @match *://*/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.MATCH_ADDED,
                    target = "*://*/*",
                    widensAccess = true,
                    removesAccess = false,
                ),
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.MATCH_REMOVED,
                    target = "https://example.com/*",
                    widensAccess = false,
                    removesAccess = false,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun addedMatchForNewOriginWidensAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                """,
            ),
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                @match https://example.org/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.MATCH_ADDED,
                    target = "https://example.org/*",
                    widensAccess = true,
                    removesAccess = false,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun addedSubdomainMatchCoveredByWildcardHostIsNotWiderAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Matches
                @match https://*.example.com/*
                """,
            ),
            diffManifest(
                """
                @name Matches
                @match https://*.example.com/*
                @match https://api.example.com/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        assertFalse(diff.approvalRequired)
        assertTrue(diff.hasChanges)
        val change = diff.changes.single()
        assertEquals(ScriptPermissionChangeReason.MATCH_ADDED, change.reason)
        assertEquals("https://api.example.com/*", change.target)
        assertFalse(change.widensAccess)
        assertFalse(change.removesAccess)
    }

    @Test
    fun narrowingMatchPatternOnlyReducesAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Matches
                @match *://*/*
                """,
            ),
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.REDUCED_ACCESS, diff.access)
        assertFalse(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.MATCH_ADDED,
                    target = "https://example.com/*",
                    widensAccess = false,
                    removesAccess = false,
                ),
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.MATCH_REMOVED,
                    target = "*://*/*",
                    widensAccess = false,
                    removesAccess = true,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun schemeWideningFromHttpsToAnySchemeIsWiderAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                """,
            ),
            diffManifest(
                """
                @name Matches
                @match *://example.com/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.MATCH_ADDED,
                    target = "*://example.com/*",
                    widensAccess = true,
                    removesAccess = false,
                ),
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.MATCH_REMOVED,
                    target = "https://example.com/*",
                    widensAccess = false,
                    removesAccess = false,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun portConstraintRemovalWidensAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Matches
                @match https://example.com:8443/*
                """,
            ),
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.MATCH_ADDED,
                    target = "https://example.com/*",
                    widensAccess = true,
                    removesAccess = false,
                ),
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.MATCH_REMOVED,
                    target = "https://example.com:8443/*",
                    widensAccess = false,
                    removesAccess = false,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun addedExcludeMatchReducesAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                """,
            ),
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                @exclude-match https://example.com/private/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.REDUCED_ACCESS, diff.access)
        assertFalse(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.EXCLUDE_MATCH_ADDED,
                    target = "https://example.com/private/*",
                    widensAccess = false,
                    removesAccess = true,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun removedExcludeMatchWidensAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                @exclude-match https://example.com/private/*
                """,
            ),
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.EXCLUDE_MATCH_REMOVED,
                    target = "https://example.com/private/*",
                    widensAccess = true,
                    removesAccess = false,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun excludeMatchAlreadyCoveredByExistingExclusionIsNeutral() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                @exclude-match https://example.com/private/*
                """,
            ),
            diffManifest(
                """
                @name Matches
                @match https://example.com/*
                @exclude-match https://example.com/private/*
                @exclude-match https://example.com/private/deep/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        assertFalse(diff.approvalRequired)
        val change = diff.changes.single()
        assertEquals(ScriptPermissionChangeReason.EXCLUDE_MATCH_ADDED, change.reason)
        assertEquals("https://example.com/private/deep/*", change.target)
        assertFalse(change.widensAccess)
        assertFalse(change.removesAccess)
    }

    // ---------------------------------------------------------------------------------------
    // @include / @exclude diffs
    // ---------------------------------------------------------------------------------------

    @Test
    fun addedIncludeGlobWidensAndRemovedIncludeOnlyReduces() {
        val wider = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Includes
                @include https://example.com/a*
                """,
            ),
            diffManifest(
                """
                @name Includes
                @include https://example.com/a*
                @include https://example.com/b*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, wider.access)
        assertTrue(wider.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.INCLUDE_ADDED,
                    target = "https://example.com/b*",
                    widensAccess = true,
                    removesAccess = false,
                ),
            ),
            wider.changes,
        )

        val reduced = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Includes
                @include https://example.com/a*
                @include https://example.com/b*
                """,
            ),
            diffManifest(
                """
                @name Includes
                @include https://example.com/a*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.REDUCED_ACCESS, reduced.access)
        assertFalse(reduced.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.INCLUDE_REMOVED,
                    target = "https://example.com/b*",
                    widensAccess = false,
                    removesAccess = true,
                ),
            ),
            reduced.changes,
        )
    }

    @Test
    fun includeCoveredByGlobalIncludeIsNeutral() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Includes
                @include *
                """,
            ),
            diffManifest(
                """
                @name Includes
                @include *
                @include https://example.com/a*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        assertFalse(diff.approvalRequired)
        val change = diff.changes.single()
        assertEquals(ScriptPermissionChangeReason.INCLUDE_ADDED, change.reason)
        assertFalse(change.widensAccess)
        assertFalse(change.removesAccess)
    }

    @Test
    fun addedIncludeRegexWidensAccess() {
        val regex = "/^https:\\/\\/example\\.com\\//"
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Includes
                @include https://example.com/a*
                """,
            ),
            diffManifest(
                """
                @name Includes
                @include https://example.com/a*
                @include $regex
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        val change = diff.changes.single()
        assertEquals(ScriptPermissionChangeReason.INCLUDE_ADDED, change.reason)
        assertEquals(regex, change.target)
        assertTrue(change.widensAccess)
    }

    @Test
    fun addedExcludeRuleReducesAccessAndRemovedExcludeRuleWidens() {
        val reduced = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Excludes
                @include https://example.com/*
                """,
            ),
            diffManifest(
                """
                @name Excludes
                @include https://example.com/*
                @exclude https://example.com/skip*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.REDUCED_ACCESS, reduced.access)
        assertFalse(reduced.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.EXCLUDE_ADDED,
                    target = "https://example.com/skip*",
                    widensAccess = false,
                    removesAccess = true,
                ),
            ),
            reduced.changes,
        )

        val wider = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Excludes
                @include https://example.com/*
                @exclude https://example.com/skip*
                """,
            ),
            diffManifest(
                """
                @name Excludes
                @include https://example.com/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, wider.access)
        assertTrue(wider.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.EXCLUDE_REMOVED,
                    target = "https://example.com/skip*",
                    widensAccess = true,
                    removesAccess = false,
                ),
            ),
            wider.changes,
        )
    }

    // ---------------------------------------------------------------------------------------
    // @connect diffs
    // ---------------------------------------------------------------------------------------

    @Test
    fun addedConnectHostWidensAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Connects
                @grant GM_xmlhttpRequest
                @connect example.com
                """,
            ),
            diffManifest(
                """
                @name Connects
                @grant GM_xmlhttpRequest
                @connect example.com
                @connect api.example.com
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.CONNECT_ADDED,
                    target = "api.example.com",
                    widensAccess = true,
                    removesAccess = false,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun addedConnectHostCoveredByWildcardSubdomainIsNeutral() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Connects
                @grant GM_xmlhttpRequest
                @connect *.example.com
                """,
            ),
            diffManifest(
                """
                @name Connects
                @grant GM_xmlhttpRequest
                @connect *.example.com
                @connect api.example.com
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        assertFalse(diff.approvalRequired)
        val change = diff.changes.single()
        assertEquals(ScriptPermissionChangeReason.CONNECT_ADDED, change.reason)
        assertFalse(change.widensAccess)
        assertFalse(change.removesAccess)
    }

    @Test
    fun removedConnectHostOnlyReducesAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Connects
                @grant GM_xmlhttpRequest
                @connect example.com
                @connect api.example.com
                """,
            ),
            diffManifest(
                """
                @name Connects
                @grant GM_xmlhttpRequest
                @connect example.com
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.REDUCED_ACCESS, diff.access)
        assertFalse(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.CONNECT_REMOVED,
                    target = "api.example.com",
                    widensAccess = false,
                    removesAccess = true,
                ),
            ),
            diff.changes,
        )
    }

    @Test
    fun removedConnectHostStillCoveredByWildcardIsNeutral() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Connects
                @grant GM_xmlhttpRequest
                @connect *.example.com
                @connect api.example.com
                """,
            ),
            diffManifest(
                """
                @name Connects
                @grant GM_xmlhttpRequest
                @connect *.example.com
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        val change = diff.changes.single()
        assertEquals(ScriptPermissionChangeReason.CONNECT_REMOVED, change.reason)
        assertEquals("api.example.com", change.target)
        assertFalse(change.removesAccess)
    }

    @Test
    fun wildcardConnectRequestWidensAccessAndRequiresApproval() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Connects
                @grant GM_xmlhttpRequest
                @connect example.com
                """,
            ),
            diffManifest(
                """
                @name Connects
                @grant GM_xmlhttpRequest
                @connect example.com
                @connect *
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        val change = diff.changes.single()
        assertEquals(ScriptPermissionChangeReason.CONNECT_ADDED, change.reason)
        assertEquals("*", change.target)
        assertTrue(change.widensAccess)
    }

    // ---------------------------------------------------------------------------------------
    // @require / @resource diffs
    // ---------------------------------------------------------------------------------------

    @Test
    fun addedRequireWidensAccessAndRemovedRequireOnlyReduces() {
        val wider = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Requires
                @version 1.0
                @match https://example.com/*
                """,
            ),
            diffManifest(
                """
                @name Requires
                @version 2.0
                @match https://example.com/*
                @require https://cdn.example.com/lib.js
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, wider.access)
        assertTrue(wider.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.REQUIRE_ADDED,
                    target = "https://cdn.example.com/lib.js",
                    widensAccess = true,
                    removesAccess = false,
                ),
            ),
            wider.changes,
        )

        val reduced = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Requires
                @match https://example.com/*
                @require https://cdn.example.com/lib.js
                """,
            ),
            diffManifest(
                """
                @name Requires
                @match https://example.com/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.REDUCED_ACCESS, reduced.access)
        assertFalse(reduced.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.REQUIRE_REMOVED,
                    target = "https://cdn.example.com/lib.js",
                    widensAccess = false,
                    removesAccess = true,
                ),
            ),
            reduced.changes,
        )
    }

    @Test
    fun requireUrlWithQueryIsRedactedInDescription() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Requires
                @match https://example.com/*
                """,
            ),
            diffManifest(
                """
                @name Requires
                @match https://example.com/*
                @require https://cdn.example.com/lib.js?token=secret123
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        val change = diff.changes.single()
        assertEquals(ScriptPermissionChangeReason.REQUIRE_ADDED, change.reason)
        assertEquals("https://cdn.example.com/lib.js?…", change.target)
        assertFalse(change.target.contains("secret123"))
        assertFalse(change.target.contains("token="))
    }

    @Test
    fun requireIntegrityChangeIsNeutralButReported() {
        val hash = "a".repeat(64)
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Requires
                @require https://cdn.example.com/lib.js
                """,
            ),
            diffManifest(
                """
                @name Requires
                @require https://cdn.example.com/lib.js#sha256=$hash
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.SAME_ACCESS, diff.access)
        assertFalse(diff.approvalRequired)
        assertTrue(diff.hasChanges)
        val change = diff.changes.single()
        assertEquals(ScriptPermissionChangeReason.REQUIRE_INTEGRITY_CHANGED, change.reason)
        assertEquals("https://cdn.example.com/lib.js", change.target)
        assertFalse(change.widensAccess)
        assertFalse(change.removesAccess)
    }

    @Test
    fun addedResourceWidensAndRemovedResourceOnlyReduces() {
        val wider = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Resources
                @match https://example.com/*
                """,
            ),
            diffManifest(
                """
                @name Resources
                @match https://example.com/*
                @resource data https://example.com/data.json
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, wider.access)
        assertTrue(wider.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.RESOURCE_ADDED,
                    target = "data → https://example.com/data.json",
                    widensAccess = true,
                    removesAccess = false,
                ),
            ),
            wider.changes,
        )

        val reduced = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Resources
                @match https://example.com/*
                @resource data https://example.com/data.json
                """,
            ),
            diffManifest(
                """
                @name Resources
                @match https://example.com/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.REDUCED_ACCESS, reduced.access)
        assertFalse(reduced.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.RESOURCE_REMOVED,
                    target = "data → https://example.com/data.json",
                    widensAccess = false,
                    removesAccess = true,
                ),
            ),
            reduced.changes,
        )
    }

    @Test
    fun changedResourceUrlReplacesOldEntryAndWidensAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Resources
                @resource data https://example.com/a.json
                """,
            ),
            diffManifest(
                """
                @name Resources
                @resource data https://example.com/b.json
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertEquals(
            listOf(
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.RESOURCE_ADDED,
                    target = "data → https://example.com/b.json",
                    widensAccess = true,
                    removesAccess = false,
                ),
                ScriptPermissionChange(
                    reason = ScriptPermissionChangeReason.RESOURCE_REMOVED,
                    target = "data → https://example.com/a.json",
                    widensAccess = false,
                    removesAccess = true,
                ),
            ),
            diff.changes,
        )
    }

    // ---------------------------------------------------------------------------------------
    // Classification, ordering and snapshot handling
    // ---------------------------------------------------------------------------------------

    @Test
    fun mixedWideningAndReducingChangesClassifyAsWiderAccess() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name Mix
                @version 1.0
                @grant GM_getValue
                @match https://example.com/*
                """,
            ),
            diffManifest(
                """
                @name Mix
                @version 2.0
                @grant GM_setValue
                @match https://other.example/*
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertTrue(diff.isWiderAccess)
        assertFalse(diff.isReducedAccess)
        assertEquals("1.0", diff.previousVersion)
        assertEquals("2.0", diff.updatedVersion)
        assertEquals(
            listOf(
                ScriptPermissionChange(ScriptPermissionChangeReason.GRANT_ADDED, "GM_setValue", true, false),
                ScriptPermissionChange(ScriptPermissionChangeReason.GRANT_REMOVED, "GM_getValue", false, true),
                ScriptPermissionChange(ScriptPermissionChangeReason.MATCH_ADDED, "https://other.example/*", true, false),
                ScriptPermissionChange(ScriptPermissionChangeReason.MATCH_REMOVED, "https://example.com/*", false, true),
            ),
            diff.changes,
        )
    }

    @Test
    fun changesAreOrderedDeterministicallyByCategory() {
        val diff = ScriptPermissionDiff.compare(
            diffManifest(
                """
                @name All
                @version 1
                @grant GM_getValue
                @match https://old.example/*
                @include https://old.example/a*
                @exclude-match https://old.example/private/*
                @exclude https://old.example/skip*
                @connect old.example
                @require https://old.example/lib.js
                @resource r1 https://old.example/r1.json
                """,
            ),
            diffManifest(
                """
                @name All
                @version 2
                @grant GM_getValue
                @grant GM_setValue
                @match https://old.example/*
                @match https://new.example/*
                @include https://old.example/a*
                @include https://new.example/a*
                @exclude-match https://old.example/private/*
                @exclude https://old.example/skip*
                @exclude https://new.example/skip*
                @connect old.example
                @connect new.example
                @require https://old.example/lib.js
                @require https://new.example/lib.js
                @resource r1 https://old.example/r1.json
                @resource r2 https://new.example/r2.json
                """,
            ),
        )
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertEquals(
            listOf(
                ScriptPermissionChangeReason.GRANT_ADDED,
                ScriptPermissionChangeReason.MATCH_ADDED,
                ScriptPermissionChangeReason.INCLUDE_ADDED,
                ScriptPermissionChangeReason.EXCLUDE_ADDED,
                ScriptPermissionChangeReason.CONNECT_ADDED,
                ScriptPermissionChangeReason.REQUIRE_ADDED,
                ScriptPermissionChangeReason.RESOURCE_ADDED,
            ),
            diff.changes.map { it.reason },
        )
        assertEquals(
            listOf(
                "GM_setValue",
                "https://new.example/*",
                "https://new.example/a*",
                "https://new.example/skip*",
                "new.example",
                "https://new.example/lib.js",
                "r2 → https://new.example/r2.json",
            ),
            diff.changes.map { it.target },
        )
        // Reversing old and new yields a deterministic, different classification.
        val allNew = diffManifest(
            """
            @name All
            @version 2
            @grant GM_getValue
            @grant GM_setValue
            @match https://old.example/*
            @match https://new.example/*
            @include https://old.example/a*
            @include https://new.example/a*
            @exclude-match https://old.example/private/*
            @exclude https://old.example/skip*
            @exclude https://new.example/skip*
            @connect old.example
            @connect new.example
            @require https://old.example/lib.js
            @require https://new.example/lib.js
            @resource r1 https://old.example/r1.json
            @resource r2 https://new.example/r2.json
            """,
        )
        val allOld = diffManifest(
            """
            @name All
            @version 1
            @grant GM_getValue
            @match https://old.example/*
            @include https://old.example/a*
            @exclude-match https://old.example/private/*
            @exclude https://old.example/skip*
            @connect old.example
            @require https://old.example/lib.js
            @resource r1 https://old.example/r1.json
            """,
        )
        val reversed = ScriptPermissionDiff.compare(allNew, allOld)
        assertNotEquals(diff.changes, reversed.changes)
        assertEquals(
            listOf(
                ScriptPermissionChangeReason.GRANT_REMOVED,
                ScriptPermissionChangeReason.MATCH_REMOVED,
                ScriptPermissionChangeReason.INCLUDE_REMOVED,
                ScriptPermissionChangeReason.EXCLUDE_REMOVED,
                ScriptPermissionChangeReason.CONNECT_REMOVED,
                ScriptPermissionChangeReason.REQUIRE_REMOVED,
                ScriptPermissionChangeReason.RESOURCE_REMOVED,
            ).sorted(),
            reversed.changes.map { it.reason }.sorted(),
        )
    }

    @Test
    fun compareAcceptsStoredApprovalSnapshot() {
        val old = diffManifest(
            """
            @name Snapshot
            @version 1.0
            @grant GM_getValue
            @match https://example.com/*
            """,
        )
        val new = diffManifest(
            """
            @name Snapshot
            @version 2.0
            @grant GM_getValue
            @grant GM_setValue
            @match https://example.com/*
            """,
        )
        val snapshot = ScriptPermissionSnapshot.from(old)
        assertEquals("1.0", snapshot.version)
        val fromSnapshot = ScriptPermissionDiff.compare(snapshot, new)
        val fromManifest = ScriptPermissionDiff.compare(old, new)
        assertEquals(fromManifest, fromSnapshot)
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, fromSnapshot.access)
        assertEquals("1.0", fromSnapshot.previousVersion)
        assertEquals("2.0", fromSnapshot.updatedVersion)

        // A snapshot compared with itself has no changes.
        val self = ScriptPermissionDiff.compare(snapshot, snapshot)
        assertEquals(ScriptAccessLevel.SAME_ACCESS, self.access)
        assertTrue(self.changes.isEmpty())
    }

    @Test
    fun snapshotFromManifestIsCanonicalAndOrderIndependent() {
        val a = diffManifest(
            """
            @name Snap
            @version 1
            @grant GM_setValue
            @grant GM_getValue
            @match https://b.example/*
            @match https://a.example/*
            @include https://z.example/*
            @include https://a.example/*
            @exclude https://z.example/skip*
            @exclude-match https://z.example/private/*
            @connect z.example
            @connect a.example
            @require https://z.example/r.js
            @require https://a.example/r.js
            @resource b https://example.com/b
            @resource a https://example.com/a
            """,
        )
        val b = diffManifest(
            """
            @name Snap
            @version 1
            @resource a https://example.com/a
            @resource b https://example.com/b
            @require https://a.example/r.js
            @require https://z.example/r.js
            @connect a.example
            @connect z.example
            @include https://a.example/*
            @include https://z.example/*
            @exclude-match https://z.example/private/*
            @exclude https://z.example/skip*
            @match https://a.example/*
            @match https://b.example/*
            @grant GM_getValue
            @grant GM_setValue
            """,
        )
        val snapshotA = ScriptPermissionSnapshot.from(a)
        val snapshotB = ScriptPermissionSnapshot.from(b)
        assertEquals(snapshotA, snapshotB)
        assertEquals(listOf("GM_getValue", "GM_setValue"), snapshotA.grants)
        assertEquals(listOf("https://a.example/*", "https://b.example/*"), snapshotA.matches)
        assertEquals(listOf("https://a.example/*", "https://z.example/*"), snapshotA.includes)
        assertEquals(listOf("a.example", "z.example"), snapshotA.connects)
        assertEquals(
            listOf("https://a.example/r.js", "https://z.example/r.js"),
            snapshotA.requires,
        )
        assertEquals(
            listOf("a https://example.com/a", "b https://example.com/b"),
            snapshotA.resources,
        )
        assertTrue(ScriptPermissionDiff.compare(a, b).changes.isEmpty())
    }

    // ---------------------------------------------------------------------------------------
    // Raw-source entry point and malformed input
    // ---------------------------------------------------------------------------------------

    @Test
    fun evaluateUpdateParsesSourcesAndComparesThem() {
        val previousSource = diffSource(
            """
            @name Source
            @version 1.0
            @match https://example.com/*
            """,
        )
        val updatedSource = diffSource(
            """
            @name Source
            @version 2.0
            @match *://*/*
            """,
        )
        val result = ScriptPermissionDiff.evaluateUpdate(previousSource, updatedSource)
        assertTrue(result is ScriptPermissionDiffResult.Evaluated)
        val diff = (result as ScriptPermissionDiffResult.Evaluated).diff
        assertEquals(ScriptAccessLevel.WIDER_ACCESS, diff.access)
        assertTrue(diff.approvalRequired)
        assertEquals("1.0", diff.previousVersion)
        assertEquals("2.0", diff.updatedVersion)

        val same = ScriptPermissionDiff.evaluateUpdate(previousSource, previousSource)
        assertEquals(
            ScriptAccessLevel.SAME_ACCESS,
            (same as ScriptPermissionDiffResult.Evaluated).diff.access,
        )
    }

    @Test
    fun malformedUpdatedHeaderIsReportedNotThrown() {
        val previousSource = diffSource(
            """
            @name Valid
            @grant GM_getValue
            """,
        )
        val updatedSource = "// ==UserScript==\n// @grant GM_setValue\n// ==/UserScript==\n"
        val result = ScriptPermissionDiff.evaluateUpdate(previousSource, updatedSource)
        assertTrue(result is ScriptPermissionDiffResult.Malformed)
        val malformed = result as ScriptPermissionDiffResult.Malformed
        assertEquals(ScriptManifestSide.UPDATED, malformed.side)
        assertTrue(malformed.errors.any { it.code == UserscriptParseErrorCode.MISSING_REQUIRED_KEY })
    }

    @Test
    fun malformedPreviousHeaderIsReported() {
        val previousSource = "plain script with no metadata header\n"
        val updatedSource = diffSource(
            """
            @name Valid
            @grant GM_setValue
            """,
        )
        val result = ScriptPermissionDiff.evaluateUpdate(previousSource, updatedSource)
        val malformed = result as ScriptPermissionDiffResult.Malformed
        assertEquals(ScriptManifestSide.PREVIOUS, malformed.side)
        assertTrue(malformed.errors.any { it.code == UserscriptParseErrorCode.MISSING_HEADER })
    }

    @Test
    fun malformedHeaderErrorsDoNotEchoSecrets() {
        val previousSource = diffSource(
            """
            @name Valid
            @match https://example.com/*
            """,
        )
        val updatedSource = diffSource(
            """
            @name Update
            @require https://user:super-secret-token@example.com/lib.js
            """,
        )
        val result = ScriptPermissionDiff.evaluateUpdate(previousSource, updatedSource)
        val malformed = result as ScriptPermissionDiffResult.Malformed
        assertEquals(ScriptManifestSide.UPDATED, malformed.side)
        assertTrue(malformed.errors.isNotEmpty())
        for (error in malformed.errors) {
            assertFalse(error.detail.contains("super-secret-token"))
            assertFalse(error.detail.contains("user:"))
        }
    }

    @Test
    fun invalidMatchPatternOnUpdatedSideIsReportedAsMalformed() {
        val previousSource = diffSource(
            """
            @name Valid
            @match https://example.com/*
            """,
        )
        val updatedSource = diffSource(
            """
            @name Update
            @match ftp://example.com/*
            """,
        )
        val malformed = ScriptPermissionDiff.evaluateUpdate(previousSource, updatedSource)
            as ScriptPermissionDiffResult.Malformed
        assertEquals(ScriptManifestSide.UPDATED, malformed.side)
        assertTrue(malformed.errors.any { it.code == UserscriptParseErrorCode.INVALID_MATCH_PATTERN })
    }
}

private fun diffSource(header: String): String {
    val lines = header.trimIndent().trim().lines().map { it.trim() }.filter { it.isNotEmpty() }
    return buildString {
        append("// ==UserScript==\n")
        for (line in lines) {
            append("// ").append(line).append('\n')
        }
        append("// ==/UserScript==\n")
    }
}

private fun diffManifest(header: String): UserscriptManifest {
    val source = diffSource(header)
    return when (val result = UserscriptHeaderParser.parse(source)) {
        is UserscriptParseResult.Success -> result.manifest
        is UserscriptParseResult.Failure ->
            error("Test header did not parse: " + result.errors.joinToString { it.code.name + ":" + it.detail })
    }
}
