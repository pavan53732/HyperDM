package com.hyperdm.core.vault

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class VaultDomainMatcherTest {

    private val matcher = VaultDomainMatcher.Default

    private fun entry(
        id: String,
        site: String,
        title: String = id,
        lastUsed: Long? = null,
    ) = VaultEntry(
        id = id,
        site = site,
        title = title,
        username = "user-$id",
        password = "secret-$id",
        lastUsedAtEpochMillis = lastUsed,
    )

    @Test
    fun `host normalizes schemes credentials ports paths and fragments`() {
        val cases = mapOf(
            "https://www.example.com:8443/path?q=1#frag" to "www.example.com",
            "HTTP://Example.COM/" to "example.com",
            "https://user:pass@example.com/login" to "example.com",
            "example.com" to "example.com",
            "example.com:8080/path" to "example.com",
            "example.com?x=1" to "example.com",
            "https://example.com." to "example.com",
            "http://127.0.0.1:8080/" to "127.0.0.1",
            "localhost" to "localhost",
            "localhost:3000" to "localhost",
            "https://[2001:DB8::1]:8443/x" to "[2001:db8::1]",
            "[::1]:8080" to "[::1]",
            "https://bücher.example/" to "xn--bcher-kva.example",
            "xn--bcher-kva.example" to "xn--bcher-kva.example",
        )
        cases.forEach { (input, expected) ->
            assertThat(matcher.host(input)).isEqualTo(expected)
        }
    }

    @Test
    fun `host rejects unsupported schemes malformed hosts and spoofing shapes`() {
        val rejected = listOf(
            "",
            "   ",
            "https://",
            "https:///evil.com",
            "javascript:alert(1)",
            "mailto:user@example.com",
            "ftp://example.com",
            "data:text/html,<b>",
            "https://exa mple.com/",
            "https://-bad.example/",
            "https://exa_mple.com/",
            "https://999.1.1.1/",
            "http://256.0.0.1/",
            "https://example.com:0/",
            "https://example.com:65536/",
            "https://example.com:abc/",
            "https://example.com:/",
            "example.com:abc",
            "user:pass@example.com",
            "2001:db8::1",
            "https://[::1/",
            "https://[not-hex]/",
            "https://[::1]junk/",
        )
        rejected.forEach { input ->
            assertThat(matcher.host(input)).isNull()
        }
    }

    @Test
    fun `host resolves browser-like authority before userinfo and after backslash`() {
        assertThat(matcher.host("https://evil.com\\@example.com/")).isEqualTo("evil.com")
        assertThat(matcher.host("https://example.com@evil.com/")).isEqualTo("evil.com")
    }

    @Test
    fun `siteKey returns registrable domain or exact host fallback`() {
        val cases = mapOf(
            "https://www.example.com" to "example.com",
            "https://a.b.example.co.uk" to "example.co.uk",
            "https://example.co.uk" to "example.co.uk",
            "https://co.uk" to "co.uk",
            "https://www.co.uk" to "www.co.uk",
            "https://foo.github.io" to "foo.github.io",
            "https://a.b.foo.github.io" to "foo.github.io",
            "https://github.io" to "github.io",
            "http://192.168.1.10" to "192.168.1.10",
            "https://[::1]" to "[::1]",
            "localhost" to "localhost",
            "http://intranet/" to "intranet",
            "https://www.bücher.example" to "xn--bcher-kva.example",
        )
        cases.forEach { (input, expected) ->
            assertThat(matcher.siteKey(input)).isEqualTo(expected)
        }
        assertThat(matcher.siteKey("not a host")).isNull()
        assertThat(matcher.siteKey("javascript:alert(1)")).isNull()
    }

    @Test
    fun `matches same host and subdomains under registrable-domain policy`() {
        assertThat(matcher.matches("example.com", "https://example.com/login")).isTrue()
        assertThat(matcher.matches("example.com", "https://www.example.com/")).isTrue()
        assertThat(matcher.matches("www.example.com", "https://example.com/")).isTrue()
        assertThat(matcher.matches("https://www.example.com/login?next=1", "http://www.example.com/"))
            .isTrue()
        assertThat(matcher.matches("https://www.example.com/login", "https://login.example.com/"))
            .isTrue()
        assertThat(matcher.matchKind("example.com", "https://example.com/"))
            .isEqualTo(VaultMatchKind.EXACT_HOST)
        assertThat(matcher.matchKind("www.example.com", "https://example.com/"))
            .isEqualTo(VaultMatchKind.REGISTRABLE_DOMAIN)
    }

    @Test
    fun `matches rejects suffix confusion lookalikes and unrelated hosts`() {
        assertThat(matcher.matches("example.com", "https://notexample.com/")).isFalse()
        assertThat(matcher.matches("example.com", "https://example.com.evil.com/")).isFalse()
        assertThat(matcher.matches("example.com", "https://evil-example.com/")).isFalse()
        assertThat(matcher.matches("example.com", "https://other-example.com/")).isFalse()
        assertThat(matcher.matches("example.com", "https://example.org/")).isFalse()
        assertThat(matcher.matchKind("example.com", "https://other.com/")).isNull()
    }

    @Test
    fun `ports are ignored for matching but malformed ports are rejected`() {
        assertThat(matcher.matches("example.com", "https://example.com:8443/")).isTrue()
        assertThat(matcher.matches("https://example.com:8443/login", "http://example.com:9000/"))
            .isTrue()
        assertThat(matcher.isWebUrl("https://example.com:8443/")).isTrue()
        assertThat(matcher.isWebUrl("https://example.com:abc/")).isFalse()
    }

    @Test
    fun `exact-host policy blocks subdomain fan-out`() {
        assertThat(matcher.matches("accounts.example.com", "https://example.com/")).isTrue()
        assertThat(
            matcher.matches(
                "accounts.example.com",
                "https://example.com/",
                VaultMatchPolicy.EXACT_HOST,
            ),
        ).isFalse()
        assertThat(
            matcher.matches(
                "accounts.example.com",
                "https://accounts.example.com/signin",
                VaultMatchPolicy.EXACT_HOST,
            ),
        ).isTrue()
        assertThat(
            matcher.matches("example.com", "https://sub.example.com/", VaultMatchPolicy.EXACT_HOST),
        ).isFalse()
    }

    @Test
    fun `IP literals and localhost only match identical hosts`() {
        assertThat(matcher.matches("192.168.1.10", "http://192.168.1.10:8080/")).isTrue()
        assertThat(matcher.matches("192.168.1.10", "http://192.168.1.11/")).isFalse()
        // A naive last-two-labels fallback would collapse these to "3.4" and false-match.
        assertThat(matcher.matches("1.2.3.4", "http://9.9.3.4/")).isFalse()
        assertThat(matcher.matches("[::1]", "http://[::1]:8080/")).isTrue()
        assertThat(matcher.matches("[::1]", "http://[::2]/")).isFalse()
        assertThat(matcher.matches("localhost", "http://localhost:3000/")).isTrue()
        assertThat(matcher.matches("localhost", "http://sub.localhost/")).isFalse()
        assertThat(matcher.matches("intranet", "http://sub.intranet/")).isFalse()
    }

    @Test
    fun `IDN hostnames match in unicode and punycode form`() {
        assertThat(matcher.matches("bücher.example", "https://www.bücher.example/")).isTrue()
        assertThat(matcher.matches("xn--bcher-kva.example", "https://bücher.example/")).isTrue()
        assertThat(matcher.matches("bücher.example", "https://bucher.example/")).isFalse()
        assertThat(matcher.matchKind("xn--bcher-kva.example", "https://bücher.example/"))
            .isEqualTo(VaultMatchKind.EXACT_HOST)
    }

    @Test
    fun `non-web page URLs and invalid stored sites never match`() {
        assertThat(matcher.matches("example.com", "javascript:alert(1)")).isFalse()
        assertThat(matcher.matches("example.com", "ftp://example.com/")).isFalse()
        assertThat(matcher.matches("example.com", "about:blank")).isFalse()
        assertThat(matcher.matches("example.com", "example.com")).isFalse()
        assertThat(matcher.matches("example.com", "")).isFalse()
        assertThat(matcher.matches("", "https://example.com/")).isFalse()
        assertThat(matcher.matches("not a host", "https://example.com/")).isFalse()
        assertThat(matcher.matches("ftp://example.com", "https://example.com/")).isFalse()
        assertThat(matcher.isWebUrl("https://example.com/")).isTrue()
        assertThat(matcher.isWebUrl("http://example.com/")).isTrue()
        assertThat(matcher.isWebUrl("javascript:alert(1)")).isFalse()
        assertThat(matcher.isWebUrl("example.com")).isFalse()
    }

    @Test
    fun `userinfo and backslash spoofing cannot borrow another host identity`() {
        assertThat(matcher.matches("evil.com", "https://example.com@evil.com/")).isTrue()
        assertThat(matcher.matches("example.com", "https://example.com@evil.com/")).isFalse()
        assertThat(matcher.matches("evil.com", "https://evil.com\\@example.com/")).isTrue()
        assertThat(matcher.matches("example.com", "https://evil.com\\@example.com/")).isFalse()
    }

    @Test
    fun `shared hosting suffixes stay isolated while unlisted suffixes show the documented limit`() {
        assertThat(matcher.matches("alice.github.io", "https://bob.github.io/")).isFalse()
        assertThat(matcher.matches("alice.github.io", "https://alice.github.io/repo")).isTrue()

        // Honest limitation: an unlisted hosting suffix collapses to its last two labels.
        assertThat(matcher.matches("alice.examplehosting.com", "https://bob.examplehosting.com/"))
            .isTrue()
        val hardened = VaultDomainMatcher(extraMultiPartSuffixes = setOf("examplehosting.com"))
        assertThat(hardened.siteKey("alice.examplehosting.com")).isEqualTo("alice.examplehosting.com")
        assertThat(hardened.matches("alice.examplehosting.com", "https://bob.examplehosting.com/"))
            .isFalse()
        assertThat(hardened.matches("alice.examplehosting.com", "https://alice.examplehosting.com/"))
            .isTrue()
    }

    @Test
    fun `extra suffixes are validated`() {
        assertThrows(IllegalArgumentException::class.java) {
            VaultDomainMatcher(extraMultiPartSuffixes = setOf(""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VaultDomainMatcher(extraMultiPartSuffixes = setOf("bad suffix"))
        }
        assertThat(VaultDomainMatcher(extraMultiPartSuffixes = setOf("ExampleHosting.COM."))
            .siteKey("a.examplehosting.com")).isEqualTo("a.examplehosting.com")
    }

    @Test
    fun `matchEntries ranks exact host first then most recent then title and id`() {
        val entries = listOf(
            entry("sub", site = "www.example.com", title = "W", lastUsed = 99L),
            entry("exact-recent", site = "example.com", title = "Recent", lastUsed = 10L),
            entry("exact-titled", site = "https://example.com:8443/login", title = "A", lastUsed = null),
            entry("exact-tie", site = "https://example.com/account", title = "Z", lastUsed = 10L),
            entry("other", site = "notexample.com", title = "Other"),
            entry("ip", site = "192.168.1.10", title = "Router"),
        )

        val matches = matcher.matchEntries(entries, "https://example.com/account")

        assertThat(matches.map { it.entry.id }).containsExactly(
            "exact-recent",
            "exact-tie",
            "exact-titled",
            "sub",
        ).inOrder()
        assertThat(matches.map { it.kind }).containsExactly(
            VaultMatchKind.EXACT_HOST,
            VaultMatchKind.EXACT_HOST,
            VaultMatchKind.EXACT_HOST,
            VaultMatchKind.REGISTRABLE_DOMAIN,
        ).inOrder()

        val exactOnly = matcher.matchEntries(
            entries,
            "https://example.com/account",
            VaultMatchPolicy.EXACT_HOST,
        )
        assertThat(exactOnly.map { it.entry.id }).containsExactly(
            "exact-recent",
            "exact-tie",
            "exact-titled",
        ).inOrder()
    }

    @Test
    fun `matchEntries returns empty for non-web or invalid page URLs`() {
        val entries = listOf(entry("e1", site = "example.com"))
        assertThat(matcher.matchEntries(entries, "javascript:alert(1)")).isEmpty()
        assertThat(matcher.matchEntries(entries, "about:blank")).isEmpty()
        assertThat(matcher.matchEntries(entries, "")).isEmpty()
        assertThat(matcher.matchEntries(emptyList(), "https://example.com/")).isEmpty()
    }

    @Test
    fun `VaultSiteMatch toString inherits entry redaction`() {
        val match = VaultSiteMatch(entry("e1", site = "example.com"), VaultMatchKind.EXACT_HOST)
        assertThat(match.toString()).doesNotContain("secret-e1")
        assertThat(match.toString()).doesNotContain("user-e1")
        assertThat(match.toString()).contains("EXACT_HOST")
    }
}
