package com.hyperdm.media.regressions

import com.hyperdm.media.filter.CosmeticRule
import com.hyperdm.media.filter.CosmeticRuleParser
import com.hyperdm.media.filter.FilterRuleMatcher
import com.hyperdm.media.filter.FilterRuleParser
import com.hyperdm.media.filter.FilterUrl
import com.hyperdm.media.filter.MatchAction
import com.hyperdm.media.filter.ResourceType
import com.hyperdm.media.filter.SyntheticFilterRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Wave 15 regression coverage for Turkish casing (`tr-TR`) in the media filter pipeline.
 *
 * Host and path normalization, rule-option parsing, cosmetic domain folding, and rule matching
 * must be locale independent. A default-locale fold (`lowercase(Locale.getDefault())`) maps
 * ASCII `I` to dotless `ı` and `İ` to plain `i`, so `INDIR`, `FILTRE`, and `İNDİR` would
 * normalize differently on a Turkish phone than on the reference JVM. Every case runs the real
 * parser/normalizer/matcher once under `Locale("tr", "TR")` and once under `Locale.US` and pins
 * the exact result, so a locale-sensitive fold fails in one of the two runs.
 */
class FilterLocaleCasingRegressionTest {

    private val turkish = Locale.forLanguageTag("tr-TR")

    private fun <T> withLocale(locale: Locale, block: () -> T): T {
        val previous = Locale.getDefault()
        Locale.setDefault(locale)
        try {
            return block()
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `url target lowercases ascii capital I host and path identically under Turkish locale`() {
        val raw = "https://INDIR.EXAMPLE.COM/INDIR/File"
        val underTurkish = withLocale(turkish) { FilterUrl.target(raw) }
        val underDefault = withLocale(Locale.US) { FilterUrl.target(raw) }

        assertEquals(FilterUrl.Target(host = "indir.example.com", path = "/indir/file"), underTurkish)
        assertEquals(underDefault, underTurkish)
    }

    @Test
    fun `url target lowercases FILTRE host identically under Turkish locale`() {
        val raw = "https://FILTRE.EXAMPLE/indir"
        val underTurkish = withLocale(turkish) { FilterUrl.target(raw) }
        val underDefault = withLocale(Locale.US) { FilterUrl.target(raw) }

        assertEquals(FilterUrl.Target(host = "filtre.example", path = "/indir"), underTurkish)
        assertEquals(underDefault, underTurkish)
    }

    @Test
    fun `url target folds the Turkish dotted capital I path identically under both locales`() {
        val raw = "https://ornek.example/İNDİR"
        val underTurkish = withLocale(turkish) { FilterUrl.target(raw) }
        val underDefault = withLocale(Locale.US) { FilterUrl.target(raw) }

        assertNotNull(underTurkish)
        assertEquals("ornek.example", underTurkish?.host)
        assertEquals(underDefault, underTurkish)
        // Turkish-locale folding would produce "/indir"; the invariant fold keeps the combining dot.
        assertEquals("/i\u0307ndi\u0307r", underTurkish?.path)
    }

    @Test
    fun `rule option keys with ascii capital I are still recognised under Turkish locale`() {
        val line = "||indir.example^/indir\$DOMAIN=PUBLISHER.example,THIRD-PARTY,IMAGE"
        val underTurkish = withLocale(turkish) { FilterRuleParser.parseLine(line, "Fixture") }
        val underDefault = withLocale(Locale.US) { FilterRuleParser.parseLine(line, "Fixture") }

        assertNotNull(underTurkish)
        assertEquals(underDefault, underTurkish)
        assertEquals("indir.example", underTurkish?.hostPattern)
        assertEquals("/indir", underTurkish?.pathPattern)
        // "IMAGE" under a Turkish fold would become "ımage" and fall back to OTHER.
        assertEquals(ResourceType.IMAGE, underTurkish?.requestType)
        // "THIRD-PARTY" under a Turkish fold would become "thırd-party" and be dropped.
        assertTrue(underTurkish?.thirdPartyOnly == true)
        // "DOMAIN=" under a Turkish fold would become "domaın=" and the scope would be lost.
        // Option keys and the DOMAIN= values are folded to lowercase by the parser.
        assertEquals(listOf("publisher.example"), underTurkish?.domains)
        assertEquals(listOf("publisher.example"), underDefault?.domains)
    }

    @Test
    fun `host and path matching returns the same decisions under Turkish and default locale`() {
        val rules = FilterRuleParser.parse(
            """
            ||indir.example^
            @@||indir.example^/allowed
            ||ads.example^/indir*
            """.trimIndent(),
            "Fixture",
        )
        val matcher = FilterRuleMatcher(rules)
        val urls = listOf(
            "https://INDIR.EXAMPLE/indir/file",
            "https://INDIR.EXAMPLE/Allowed",
            "https://ADS.EXAMPLE/INDIR/file",
            "https://ADS.EXAMPLE/INDIR",
            "https://OTHER.EXAMPLE/indir",
        )
        val underTurkish = withLocale(turkish) { urls.map { matcher.matchSubresource(it)?.action } }
        val underDefault = withLocale(Locale.US) { urls.map { matcher.matchSubresource(it)?.action } }

        assertEquals(underDefault, underTurkish)
        assertEquals(
            listOf(
                MatchAction.BLOCK,
                MatchAction.ALLOW,
                MatchAction.BLOCK,
                MatchAction.BLOCK,
                null,
            ),
            underTurkish,
        )
    }

    @Test
    fun `turkish dotted title path matching is identical under both locales`() {
        val matcher = FilterRuleMatcher(FilterRuleParser.parse("||ornek.example^/İNDİR", "Fixture"))
        val url = "https://ORNEK.EXAMPLE/İNDİR"
        val underTurkish = withLocale(turkish) { matcher.matchSubresource(url) }
        val underDefault = withLocale(Locale.US) { matcher.matchSubresource(url) }

        assertEquals(underDefault, underTurkish)
    }

    @Test
    fun `cosmetic rule domain folding and host matching survive the Turkish locale`() {
        val rule: CosmeticRule = withLocale(turkish) {
            CosmeticRuleParser.parse("INDIR.EXAMPLE.COM##.advert").single()
        }

        assertEquals(listOf("indir.example.com"), rule.domains)
        assertEquals(".advert", rule.selector)
        assertTrue(withLocale(turkish) { rule.appliesTo("indir.example.com") })
        assertTrue(withLocale(turkish) { rule.appliesTo("WWW.INDIR.EXAMPLE.COM") })
        assertTrue(withLocale(Locale.US) { rule.appliesTo("WWW.INDIR.EXAMPLE.COM") })
        assertFalse(withLocale(turkish) { rule.appliesTo("INDIR.EXAMPLE.ORG") })
    }

    @Test
    fun `cosmetic selector with brackets is kept literally under Turkish locale`() {
        val rules = withLocale(turkish) { CosmeticRuleParser.parse("indir.example##img[data-ad]") }
        val rule = rules.single()

        assertEquals("img[data-ad]", rule.selector)
        assertTrue(rule.appliesTo("indir.example"))
        assertTrue(rules == CosmeticRuleParser.parse("indir.example##img[data-ad]"))
    }

    @Test
    fun `synthetic fixture ruleset matches the same uppercase request under Turkish locale`() {
        val matcher = FilterRuleMatcher(SyntheticFilterRules.rules)
        val adUrl = "https://CDN.MEDIA.TEST/ADS/FILL.JS"
        val mediaUrl = "https://CDN.MEDIA.TEST/MEDIA/CLIP.MP4"

        val underTurkish = withLocale(turkish) { matcher.matchSubresource(adUrl)?.action }
        val underDefault = withLocale(Locale.US) { matcher.matchSubresource(adUrl)?.action }

        assertEquals(MatchAction.BLOCK, underDefault)
        assertEquals(MatchAction.BLOCK, underTurkish)
        assertNull(withLocale(turkish) { matcher.matchSubresource(mediaUrl) })
        assertNull(withLocale(Locale.US) { matcher.matchSubresource(mediaUrl) })
    }
}
