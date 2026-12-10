package com.hyperdm.app.settings.site

import com.google.common.truth.Truth.assertThat
import com.hyperdm.browser.manage.SavedPopupException
import com.hyperdm.browser.manage.SiteControlState
import com.hyperdm.browser.manage.SiteControlStore
import com.hyperdm.browser.manage.normalizeOrigin
import com.hyperdm.browser.protection.ProtectionLevel
import com.hyperdm.browser.protection.RelaxationRecord
import com.hyperdm.browser.protection.SiteKey
import org.junit.Test

/**
 * Plain JUnit tests for the pure site-controls formatting model. No Compose or Android
 * classes are loaded.
 */
class SiteControlsModelTest {

    // ------------------------------------------------------------------ empty state

    @Test
    fun `empty inputs produce the empty state`() {
        val model = siteControlsModel(
            overrides = emptyList(),
            exceptions = emptyList(),
            relaxation = null,
            nowMs = 0L,
        )

        assertThat(model.isEmpty).isTrue()
        assertThat(model.overrideCount).isEqualTo(0)
        assertThat(model.exceptionCount).isEqualTo(0)
        assertThat(model.overrides).isEmpty()
        assertThat(model.exceptions).isEmpty()
        assertThat(model.relaxation).isNull()
    }

    // ----------------------------------------------------------------------- counts

    @Test
    fun `counts and non-empty state reflect saved entries`() {
        val model = siteControlsModel(
            overrides = listOf(
                SiteControlState(SiteKey("a.example")),
                SiteControlState(SiteKey("b.example")).copy(networkFilteringEnabled = false),
            ),
            exceptions = listOf(
                SavedPopupException(SiteKey("a.example"), "https://login.example.com"),
            ),
            relaxation = null,
            nowMs = 0L,
        )

        assertThat(model.isEmpty).isFalse()
        assertThat(model.overrideCount).isEqualTo(2)
        assertThat(model.exceptionCount).isEqualTo(1)
    }

    // ------------------------------------------------------------- toggle summaries

    @Test
    fun `toggle summary describes each combination`() {
        assertThat(toggleSummary(true, true, true)).isEqualTo("All protections on")
        assertThat(toggleSummary(false, false, false)).isEqualTo("All protections off")
        assertThat(toggleSummary(true, true, false))
            .isEqualTo("On: network filtering, cosmetic rules")
        assertThat(toggleSummary(false, true, false)).isEqualTo("On: cosmetic rules")
        assertThat(toggleSummary(false, false, true)).isEqualTo("On: overlay neutralization")
    }

    @Test
    fun `site rows redact the key and describe level and toggles`() {
        val state = SiteControlState(
            site = SiteKey("https://user:secret@example.com:8443/path?q=1"),
            protectionLevel = ProtectionLevel.RELAXED,
            networkFilteringEnabled = true,
            cosmeticRulesEnabled = false,
            overlayNeutralizationEnabled = true,
        )

        val row = siteControlsModel(listOf(state), emptyList(), null, nowMs = 0L).overrides.single()

        assertThat(row.siteLabel).isEqualTo("example.com")
        assertThat(row.levelLabel).isEqualTo("Protection relaxed")
        assertThat(row.toggleSummary).isEqualTo("On: network filtering, overlay neutralization")
        assertThat(row.siteLabel).doesNotContain("secret")
        assertThat(row.siteLabel).doesNotContain("/")
    }

    @Test
    fun `standard site rows are labelled standard`() {
        val row = siteControlsModel(
            listOf(SiteControlState(SiteKey("example.com"))),
            emptyList(),
            null,
            nowMs = 0L,
        ).overrides.single()

        assertThat(row.levelLabel).isEqualTo("Standard protection")
        assertThat(row.relaxed).isFalse()
        assertThat(row.toggleSummary).isEqualTo("All protections on")
    }

    // ------------------------------------------------------------- exception labels

    @Test
    fun `exception label names only redacted hosts`() {
        val label = popupExceptionLabel(
            sourceSite = "https://shop.example.com/login",
            destinationOrigin = "https://user:secret@ads.example.com:8443/pixel?x=1",
        )

        assertThat(label).isEqualTo("Allow popups to ads.example.com from shop.example.com")
        assertThat(label).doesNotContain("secret")
        assertThat(label).doesNotContain("?")
        assertThat(label).doesNotContain("/")
    }

    @Test
    fun `exception rows keep raw keys for revoke but render only hosts`() {
        val exception = SavedPopupException(
            sourceSite = SiteKey("shop.example.com"),
            destinationOrigin = "https://login.example.com",
        )

        val row = siteControlsModel(emptyList(), listOf(exception), null, nowMs = 0L).exceptions.single()

        assertThat(row.sourceSite).isEqualTo("shop.example.com")
        assertThat(row.destinationOrigin).isEqualTo("https://login.example.com")
        assertThat(row.sourceLabel).isEqualTo("shop.example.com")
        assertThat(row.destinationLabel).isEqualTo("login.example.com")
        assertThat(row.label).isEqualTo("Allow popups to login.example.com from shop.example.com")
    }

    // ----------------------------------------------------------- relaxation labels

    @Test
    fun `relaxation label counts down, expires, and handles non-expiring records`() {
        assertThat(relaxationRemainingLabel(expiresAtEpochMs = 600_000L, nowMs = 0L))
            .isEqualTo("expires in 10m 0s")
        assertThat(relaxationRemainingLabel(expiresAtEpochMs = 600_000L, nowMs = 65_000L))
            .isEqualTo("expires in 8m 55s")
        // A sub-second remainder rounds up instead of showing "0m 0s" while active.
        assertThat(relaxationRemainingLabel(expiresAtEpochMs = 600_000L, nowMs = 599_500L))
            .isEqualTo("expires in 0m 1s")
        assertThat(relaxationRemainingLabel(expiresAtEpochMs = 600_000L, nowMs = 600_000L))
            .isEqualTo("expired")
        assertThat(relaxationRemainingLabel(expiresAtEpochMs = 0L, nowMs = 123_456L))
            .isEqualTo("until you leave the site")
    }

    @Test
    fun `relaxation row carries the redacted site and remaining time`() {
        val record = RelaxationRecord(
            site = SiteKey("https://user:secret@example.com/path"),
            previousLevel = ProtectionLevel.STANDARD,
            relaxedAtEpochMs = 0L,
            expiresAtEpochMs = 600_000L,
        )

        val model = siteControlsModel(emptyList(), emptyList(), record, nowMs = 60_000L)

        assertThat(model.isEmpty).isFalse()
        assertThat(model.relaxation!!.siteLabel).isEqualTo("example.com")
        assertThat(model.relaxation!!.remainingLabel).isEqualTo("expires in 9m 0s")
    }

    // ------------------------------------------------------------ origin + store

    @Test
    fun `origin normalization keeps scheme host and non-default port only`() {
        assertThat(normalizeOrigin("HTTPS://User:pass@Example.COM:443/path?q=1"))
            .isEqualTo("https://example.com")
        assertThat(normalizeOrigin("http://example.com:8080/x"))
            .isEqualTo("http://example.com:8080")
        assertThat(normalizeOrigin("https://example.com"))
            .isEqualTo("https://example.com")

        assertThat(normalizeOrigin("ftp://example.com")).isNull()
        assertThat(normalizeOrigin("example.com")).isNull()
        assertThat(normalizeOrigin("https://example.com:99999")).isNull()
    }

    @Test
    fun `saved exceptions normalize on save and revoke by origin`() {
        val store = SiteControlStore()

        val saved = store.savePopupException(
            SiteKey("shop.example.com"),
            "https://login.example.com:443/oauth?next=1",
        )

        assertThat(saved)
            .isEqualTo(SavedPopupException(SiteKey("shop.example.com"), "https://login.example.com"))
        assertThat(store.savedPopupExceptions()).containsExactly(saved)
        assertThat(store.revokePopupException(SiteKey("shop.example.com"), "https://login.example.com"))
            .isTrue()
        assertThat(store.savedPopupExceptions()).isEmpty()
    }
}
