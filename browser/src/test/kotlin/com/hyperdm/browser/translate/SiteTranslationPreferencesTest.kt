package com.hyperdm.browser.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteTranslationPreferencesTest {
    @Test fun `host extraction accepts only http and https urls`() {
        assertEquals("example.com", TranslationSites.hostFromUrl("https://Example.COM/path?q=1#frag"))
        assertEquals("example.com", TranslationSites.hostFromUrl("http://example.com"))
        assertEquals("example.com", TranslationSites.hostFromUrl("https://example.com."))
        assertNull(TranslationSites.hostFromUrl("javascript:alert(1)"))
        assertNull(TranslationSites.hostFromUrl("file:///etc/hosts"))
        assertNull(TranslationSites.hostFromUrl("about:blank"))
        assertNull(TranslationSites.hostFromUrl("data:text/html,hi"))
        assertNull(TranslationSites.hostFromUrl(""))
        assertNull(TranslationSites.hostFromUrl(null))
        assertNull(TranslationSites.hostFromUrl("https://example.com/" + "a".repeat(9000)))
    }

    @Test fun `host normalization rejects ports paths credentials and whitespace`() {
        assertEquals("example.com", TranslationSites.normalizeHost("  Example.com  "))
        assertEquals("sub.example.com", TranslationSites.normalizeHost("sub.example.com"))
        assertNull(TranslationSites.normalizeHost("example.com:443"))
        assertNull(TranslationSites.normalizeHost("example.com/path"))
        assertNull(TranslationSites.normalizeHost("user@example.com"))
        assertNull(TranslationSites.normalizeHost("exa mple.com"))
        assertNull(TranslationSites.normalizeHost("example..com"))
        assertNull(TranslationSites.normalizeHost(".example.com"))
        assertNull(TranslationSites.normalizeHost(""))
        assertNull(TranslationSites.normalizeHost(null))
    }

    @Test fun `preferences are stored per host and missing hosts return the default`() {
        val prefs = InMemorySiteTranslationPreferences()
        assertEquals(SiteTranslationPreference.DEFAULT, prefs.get("example.com"))
        assertEquals(AutoTranslateMode.OFF, prefs.get("example.com").mode)

        val stored = SiteTranslationPreference(
            mode = AutoTranslateMode.ALWAYS,
            sourceLanguage = "fr",
            targetLanguage = "en",
        )
        assertTrue(prefs.set("Example.com", stored))
        assertEquals(stored, prefs.get("example.com"))
        assertEquals(stored, prefs.get("EXAMPLE.COM."))
        assertEquals(SiteTranslationPreference.DEFAULT, prefs.get("other.example"))

        assertTrue(prefs.remove("example.com"))
        assertEquals(SiteTranslationPreference.DEFAULT, prefs.get("example.com"))
        assertFalse(prefs.remove("example.com"))
        assertFalse(prefs.set("bad host", stored))
        assertFalse(prefs.set("example.com:8080", stored))
    }

    @Test fun `stored preferences sanitize invalid language codes`() {
        val prefs = InMemorySiteTranslationPreferences()
        prefs.set(
            "example.com",
            SiteTranslationPreference(
                mode = AutoTranslateMode.ASK,
                sourceLanguage = "not a language",
                targetLanguage = "xx",
            ),
        )
        val stored = prefs.get("example.com")
        assertEquals(AutoTranslateMode.ASK, stored.mode)
        assertEquals(TranslationLanguages.AUTO, stored.sourceLanguage)
        assertEquals("en", stored.targetLanguage)

        prefs.set(
            "example.org",
            SiteTranslationPreference(sourceLanguage = "auto", targetLanguage = "zh-CN"),
        )
        assertEquals("auto", prefs.get("example.org").sourceLanguage)
        assertEquals("zh", prefs.get("example.org").targetLanguage)
    }

    @Test fun `initial map is sanitized and invalid hosts are skipped`() {
        val prefs = InMemorySiteTranslationPreferences(
            mapOf(
                "Example.com" to SiteTranslationPreference(AutoTranslateMode.ALWAYS, "fr", "en"),
                "bad host" to SiteTranslationPreference(AutoTranslateMode.ALWAYS, "fr", "en"),
            ),
        )
        assertEquals(AutoTranslateMode.ALWAYS, prefs.get("example.com").mode)
        assertEquals(setOf("example.com"), prefs.snapshot().keys)
    }

    @Test fun `auto translate off never translates`() {
        val preference = SiteTranslationPreference(mode = AutoTranslateMode.OFF, targetLanguage = "en")
        assertEquals(
            AutoTranslateDecision.DoNotTranslate,
            AutoTranslatePolicy.decide(pageLanguage = "fr", preference = preference),
        )
    }

    @Test fun `auto translate ask prompts when the page language differs from the target`() {
        val preference = SiteTranslationPreference(mode = AutoTranslateMode.ASK, targetLanguage = "en")
        assertEquals(
            AutoTranslateDecision.Prompt("en"),
            AutoTranslatePolicy.decide(pageLanguage = "fr", preference = preference),
        )
        assertEquals(
            AutoTranslateDecision.DoNotTranslate,
            AutoTranslatePolicy.decide(pageLanguage = "en", preference = preference),
        )
    }

    @Test fun `auto translate always starts translation with the detected source language`() {
        val preference = SiteTranslationPreference(mode = AutoTranslateMode.ALWAYS, targetLanguage = "en")
        val decision = AutoTranslatePolicy.decide(pageLanguage = "de-DE", preference = preference)
        assertEquals(AutoTranslateDecision.Translate("de", "en"), decision)
    }

    @Test fun `an explicit source language overrides the detected page language`() {
        val preference = SiteTranslationPreference(
            mode = AutoTranslateMode.ALWAYS,
            sourceLanguage = "es",
            targetLanguage = "en",
        )
        assertEquals(
            AutoTranslateDecision.Translate("es", "en"),
            AutoTranslatePolicy.decide(pageLanguage = "fr", preference = preference),
        )
        // Explicit source equal to target needs no translation even if the page looks different.
        val same = SiteTranslationPreference(
            mode = AutoTranslateMode.ALWAYS,
            sourceLanguage = "en",
            targetLanguage = "en",
        )
        assertEquals(
            AutoTranslateDecision.DoNotTranslate,
            AutoTranslatePolicy.decide(pageLanguage = "fr", preference = same),
        )
    }

    @Test fun `missing and unsupported page languages are never auto translated`() {
        val preference = SiteTranslationPreference(mode = AutoTranslateMode.ALWAYS, targetLanguage = "en")
        assertEquals(
            AutoTranslateDecision.DoNotTranslate,
            AutoTranslatePolicy.decide(pageLanguage = null, preference = preference),
        )
        assertEquals(
            AutoTranslateDecision.DoNotTranslate,
            AutoTranslatePolicy.decide(pageLanguage = "auto", preference = preference),
        )
        assertEquals(
            AutoTranslateDecision.DoNotTranslate,
            AutoTranslatePolicy.decide(pageLanguage = "xx", preference = preference),
        )
    }

    @Test fun `invalid target falls back to the default target language`() {
        val preference = SiteTranslationPreference(
            mode = AutoTranslateMode.ALWAYS,
            sourceLanguage = "auto",
            targetLanguage = "not-a-target",
        )
        assertEquals(
            AutoTranslateDecision.Translate("fr", "en"),
            AutoTranslatePolicy.decide(pageLanguage = "fr", preference = preference),
        )
    }

    @Test fun `language aliases work in auto translate decisions`() {
        val preference = SiteTranslationPreference(mode = AutoTranslateMode.ALWAYS, targetLanguage = "en")
        assertEquals(
            AutoTranslateDecision.Translate("zh", "en"),
            AutoTranslatePolicy.decide(pageLanguage = "zh-CN", preference = preference),
        )
        assertEquals(
            AutoTranslateDecision.Translate("iw", "en"),
            AutoTranslatePolicy.decide(pageLanguage = "he", preference = preference),
        )
    }

    @Test fun `on device language allowlist matches the supported model metadata`() {
        assertEquals(59, TranslationLanguages.ON_DEVICE.size)
        assertTrue("en" in TranslationLanguages.ON_DEVICE)
        assertTrue("fr" in TranslationLanguages.ON_DEVICE)
        assertTrue("zh" in TranslationLanguages.ON_DEVICE)
        assertTrue("iw" in TranslationLanguages.ON_DEVICE)
        assertFalse(TranslationLanguages.AUTO in TranslationLanguages.ON_DEVICE)
    }
}
