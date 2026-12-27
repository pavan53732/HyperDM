package com.hyperdm.media.regressions

import com.hyperdm.media.filter.CosmeticRuleParser
import com.hyperdm.media.filter.FilterEditResult
import com.hyperdm.media.filter.FilterRuleMatcher
import com.hyperdm.media.filter.FilterRuleParser
import com.hyperdm.media.filter.FilterSnapshot
import com.hyperdm.media.filter.FilterSubscriptionStore
import com.hyperdm.media.filter.FilterUrl
import com.hyperdm.media.filter.MatchAction
import com.hyperdm.media.filter.MemoryFilterPreferenceStorage
import com.hyperdm.media.filter.request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 15 regression coverage for regex metacharacters in the media filter.
 *
 * Rule globs and request URLs are both user-controlled. A path pattern such as `/ads/(promo`
 * or `/ads/[bracket` must be compiled as literal text (only `*` and `^` are glob operators) and
 * must never surface as a `PatternSyntaxException`; a request URL that a strict `URI` parser
 * rejects must yield "no match" instead of an exception escaping the filter path.
 */
class FilterMetacharRegressionTest {

    @Test
    fun `path patterns with unbalanced parentheses are compiled literally and never throw`() {
        val literal = listOf(
            "/ads/(promo" to "https://ads.example/ads/(promo",
            "/ads/promo)" to "https://ads.example/ads/promo)",
            "/ads/a+b" to "https://ads.example/ads/a+b",
            "/ads/a(b)c" to "https://ads.example/ads/a(b)c",
        )
        for ((pattern, url) in literal) {
            val rule = FilterRuleParser.parseLine("||ads.example^$pattern")
            assertNotNull("rule <$pattern> must parse", rule)
            assertEquals(pattern, rule?.pathPattern)
            val matcher = FilterRuleMatcher(listOf(rule!!))
            assertEquals(
                "literal path <$pattern> must block",
                MatchAction.BLOCK,
                matcher.matchSubresource(url)?.action,
            )
        }

        // A regex interpretation would treat "(promo" as a group and match "/ads/promo" or
        // "/ads/promo)"; the literal glob matches neither.
        val paren = FilterRuleMatcher(FilterRuleParser.parse("||ads.example^/ads/(promo", "Fixture"))
        assertNull(paren.matchSubresource("https://ads.example/ads/promo"))
        assertNull(paren.matchSubresource("https://ads.example/ads/promo)"))
        assertNotNull(paren.matchSubresource("https://ads.example/ads/(promo"))

        // '+' as a regex quantifier would also match "/ads/ab" and "/ads/aaab"; literal does not.
        val plus = FilterRuleMatcher(FilterRuleParser.parse("||ads.example^/ads/a+b", "Fixture"))
        assertNull(plus.matchSubresource("https://ads.example/ads/ab"))
        assertNull(plus.matchSubresource("https://ads.example/ads/aaab"))
        assertNotNull(plus.matchSubresource("https://ads.example/ads/a+b"))
    }

    @Test
    fun `patterns with brackets braces pipes backslashes and carets never throw and malformed urls return no match`() {
        val trickyPaths = listOf(
            "/ads/[bracket",
            "/ads/a]b",
            "/ads/{2}",
            "/ads/a}b",
            "/ads/x|y",
            "/ads/a\\b",
            "/ads/a^b",
        )
        for (path in trickyPaths) {
            val rule = FilterRuleParser.parseLine("||ads.example^$path")
            assertNotNull("rule <$path> must parse", rule)
            assertEquals(path, rule?.pathPattern)
            val matcher = FilterRuleMatcher(listOf(rule!!))
            for (url in listOf("https://ads.example$path", "https://ads.example/probe")) {
                assertNull("request <$url> must yield no match instead of throwing", matcher.matchSubresource(url))
            }
            // The strict URI parser rejects the metacharacter URL, while a plain URL stays valid.
            assertNull(FilterUrl.target("https://ads.example$path"))
            assertNotNull(FilterUrl.target("https://ads.example/probe"))
        }

        val valid = FilterSnapshot(FilterRuleParser.parse("||ads.example^/ads/(promo", "Fixture"))
        assertNotNull(valid.request("https://ads.example/ads/(promo", null, siteEnabled = true))
        assertNull(valid.request("https://ads.example/ads/promo", null, siteEnabled = true))
    }

    @Test
    fun `host patterns with regex metacharacters are rejected instead of compiled`() {
        val rejected = listOf(
            "||ads(ex).example^",
            "||ads[0-9].example^",
            "||ads{a,b}.example^",
            "||ads\\w.example^",
            "||ads|example^",
            "||ads+example^",
            "||ads?example^",
            "0.0.0.0 ads[a].example",
            "0.0.0.0 ad(s).example",
            "ad(s).example",
        )
        for (line in rejected) {
            assertNull("line <$line> must be rejected", FilterRuleParser.parseLine(line, "Fixture"))
        }

        // The allowed host wildcard still works and never throws.
        val wildcard = FilterRuleMatcher(FilterRuleParser.parse("||ads*.example^", "Fixture"))
        assertNotNull(wildcard.matchSubresource("https://ads.example/x"))
        assertNull(wildcard.matchSubresource("https://cdn.other.example/x"))
    }

    @Test
    fun `subscription urls containing regex metacharacters are rejected instead of throwing`() {
        // The add-subscription field accepts arbitrary user text. A URI the strict parser rejects
        // must produce FilterEditResult.Invalid; currently FilterSubscriptionStore.supportedUri
        // catches only IllegalArgumentException while java.net.URI throws URISyntaxException.
        val store = FilterSubscriptionStore(MemoryFilterPreferenceStorage())

        for (uri in listOf(
            "https://rules.invalid/rules [1].txt",
            "https://rules.invalid/list|v2.txt",
            "https://rules.invalid/{version}/list.txt",
            "https://rules.invalid/list^v2.txt",
        )) {
            val result = store.addSubscription("Fixture", uri)
            assertTrue("uri <$uri> must be rejected as invalid", result is FilterEditResult.Invalid)
        }
        assertEquals(1, store.sources.value.size)
    }

    @Test
    fun `cosmetic selectors carrying regex metacharacters stay literal text`() {
        val selector = "div[data-ad='(a|b)+']"
        val rule = CosmeticRuleParser.parse("ads.example##$selector").single()

        assertEquals(selector, rule.selector)
        assertEquals(listOf("ads.example"), rule.domains)
        assertTrue(rule.appliesTo("ads.example"))
        assertTrue(rule.appliesTo("www.ads.example"))
        assertFalse(rule.appliesTo("other.example"))
    }
}
