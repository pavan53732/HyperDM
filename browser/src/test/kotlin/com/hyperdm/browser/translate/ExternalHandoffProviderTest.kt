package com.hyperdm.browser.translate

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalHandoffProviderTest {
    @Test fun `page url sanitizer strips fragment userinfo and sensitive query parameters`() {
        assertEquals(
            "https://example.org/article?page=2&lang=fr",
            ExternalHandoffBuilder.sanitizePageUrl(
                "https://user:pass@example.org/article?page=2&access_token=abc&lang=fr#section",
            ),
        )
        val sanitized = ExternalHandoffBuilder.sanitizePageUrl(
            "https://example.org/p?token=t&auth=a&sig=b&session=s&api_key=k&code=c&state=st&expires=e&policy=p&ticket=ti&x-amz-signature=x&keep=yes",
        )!!
        assertEquals("https://example.org/p?keep=yes", sanitized)
        assertFalse(sanitized.contains("token"))
        assertFalse(sanitized.contains("auth"))
        assertFalse(sanitized.contains("api_key"))
        assertFalse(sanitized.contains("sig"))
        assertFalse(sanitized.contains("session"))
    }

    @Test fun `page url sanitizer keeps benign ports and drops invalid inputs`() {
        assertEquals("http://example.org:8080/a/b", ExternalHandoffBuilder.sanitizePageUrl("http://example.org:8080/a/b"))
        assertEquals("https://example.org/a%20b", ExternalHandoffBuilder.sanitizePageUrl("https://example.org/a%20b"))

        assertNull(ExternalHandoffBuilder.sanitizePageUrl(null))
        assertNull(ExternalHandoffBuilder.sanitizePageUrl(""))
        assertNull(ExternalHandoffBuilder.sanitizePageUrl("   "))
        assertNull(ExternalHandoffBuilder.sanitizePageUrl("ftp://example.org/file"))
        assertNull(ExternalHandoffBuilder.sanitizePageUrl("javascript:alert(1)"))
        assertNull(ExternalHandoffBuilder.sanitizePageUrl("file:///etc/passwd"))
        assertNull(ExternalHandoffBuilder.sanitizePageUrl("https:///no-host"))
        assertNull(ExternalHandoffBuilder.sanitizePageUrl("not a url"))
        assertNull(ExternalHandoffBuilder.sanitizePageUrl("https://example.org:99999/x"))
        assertNull(ExternalHandoffBuilder.sanitizePageUrl("https://example.org/" + "a".repeat(9000)))
    }

    @Test fun `handoff url carries only sanitized page address and bounded language codes`() {
        val handoff = ExternalHandoffBuilder.handoffUrl(
            pageUrl = "https://example.org/a?x=1&token=secret#frag",
            sourceLanguage = "fr",
            targetLanguage = "de",
        )
        assertNotNull(handoff)
        assertEquals(ExternalHandoffBuilder.ALLOWED_HOST, handoff!!.serviceHost)
        assertEquals(ExternalHandoffBuilder.DEFAULT_ENDPOINT, "https://translate.google.com/translate")
        assertTrue(handoff.url.startsWith("https://translate.google.com/translate?"))
        assertTrue(handoff.url.contains("sl=fr"))
        assertTrue(handoff.url.contains("tl=de"))
        assertTrue(handoff.url.contains("u=https%3A%2F%2Fexample.org%2Fa%3Fx%3D1"))
        assertFalse(handoff.url.contains("secret"))
        assertFalse(handoff.url.contains("token"))
        assertFalse(handoff.url.contains("#"))
        assertFalse(handoff.url.contains("user"))
    }

    @Test fun `handoff url falls back to auto source and default target for invalid languages`() {
        val handoff = ExternalHandoffBuilder.handoffUrl("https://example.org/a", "xx", "auto")!!
        assertTrue(handoff.url.contains("sl=auto"))
        assertTrue(handoff.url.contains("tl=en"))
        val nullLanguages = ExternalHandoffBuilder.handoffUrl("https://example.org/a", null, null)!!
        assertTrue(nullLanguages.url.contains("sl=auto"))
        assertTrue(nullLanguages.url.contains("tl=en"))
    }

    @Test fun `handoff url is null without a valid page address`() {
        assertNull(ExternalHandoffBuilder.handoffUrl(null, "fr", "en"))
        assertNull(ExternalHandoffBuilder.handoffUrl("", "fr", "en"))
        assertNull(ExternalHandoffBuilder.handoffUrl("data:text/html,hi", "fr", "en"))
        assertNull(ExternalHandoffBuilder.handoffUrl("chrome://settings", "fr", "en"))
    }

    @Test fun `handoff provider declares free external metadata and rejects unsafe endpoints`() {
        val provider = ExternalHandoffProvider()
        assertEquals("external-handoff", provider.id)
        assertEquals(ProviderCost.FREE, provider.cost)
        assertEquals(ProviderPrivacy.EXTERNAL_HANDOFF, provider.privacy)
        assertFalse(provider.handlesPageText)
        assertFalse(provider.supportsAutoDetectSource)
        assertTrue(provider.displayName.isNotBlank())

        assertTrue(runCatching { ExternalHandoffProvider("http://translate.google.com/translate") }.isFailure)
        assertTrue(runCatching { ExternalHandoffProvider("https://evil.example/translate") }.isFailure)
        assertTrue(runCatching { ExternalHandoffProvider("not a url") }.isFailure)
        assertTrue(runCatching { ExternalHandoffProvider("https://translate.google.com.evil.example/translate") }.isFailure)
    }

    @Test fun `handoff provider returns a sanitized handoff and a typed failure for missing page url`() = runTest {
        val provider = ExternalHandoffProvider()
        assertEquals(ProviderAvailability.Ready, provider.availability())

        val outcome = provider.handoff(
            HandoffRequest(
                pageUrl = "https://example.org/news?session=s&id=7#top",
                sourceLanguage = "fr",
                targetLanguage = "en",
            ),
        )
        val handoff = (outcome as ProviderOutcome.Handoff).handoff
        assertTrue(handoff.url.contains("u=https%3A%2F%2Fexample.org%2Fnews%3Fid%3D7"))
        assertFalse(handoff.url.contains("session"))

        val missing = provider.handoff(HandoffRequest(null, "fr", "en")) as ProviderOutcome.Failed
        assertEquals(TranslationFailureKind.PAGE_UNAVAILABLE, missing.failure.kind)
        assertFalse(missing.failure.retryable)
        assertNull(missing.failure.handoff)
    }

    @Test fun `handoff provider never receives page text and its output contains no page content`() = runTest {
        val secret = "CONFIDENTIAL_PAGE_SENTENCE_12345"
        val registry = TranslationProviderRegistry(listOf(ExternalHandoffProvider()))
        val result = registry.translate(
            TranslationJob(
                sourceLanguage = "fr",
                targetLanguage = "en",
                texts = listOf(secret),
                pageUrl = "https://example.org/private?token=abc",
            ),
        )
        val required = result as TranslationResult.HandoffRequired
        assertFalse(required.handoff.url.contains(secret))
        assertFalse(required.handoff.url.contains("token"))
        assertEquals(listOf(ExternalHandoffProvider.ID), required.attemptedProviderIds)
        // With only a handoff provider, the failure view records that on-device translation is absent.
        assertEquals(TranslationFailureKind.HANDOFF_ONLY, required.failure.kind)
        assertEquals(required.handoff, required.failure.handoff)
        assertFalse(required.failure.retryable)
    }

    @Test fun `handoff provider accepts auto source for a sanitized page`() = runTest {
        val outcome = ExternalHandoffProvider().handoff(
            HandoffRequest("https://example.org/", "auto", "en"),
        )
        val handoff = (outcome as ProviderOutcome.Handoff).handoff
        assertTrue(handoff.url.contains("sl=auto"))
        assertTrue(handoff.url.contains("tl=en"))
    }
}
