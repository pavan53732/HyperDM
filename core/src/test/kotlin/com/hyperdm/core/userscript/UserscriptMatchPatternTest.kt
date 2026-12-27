package com.hyperdm.core.userscript

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class UserscriptMatchPatternTest {

    private fun pattern(raw: String): UserscriptMatchPattern {
        return when (val result = UserscriptMatchPattern.parse(raw)) {
            is UserscriptMatchPatternResult.Valid -> result.pattern
            is UserscriptMatchPatternResult.Invalid -> throw AssertionError("Expected valid pattern for $raw: ${result.detail}")
        }
    }

    private fun issue(raw: String): UserscriptMatchPatternIssue =
        when (val result = UserscriptMatchPattern.parse(raw)) {
            is UserscriptMatchPatternResult.Valid -> throw AssertionError("Expected invalid pattern for $raw")
            is UserscriptMatchPatternResult.Invalid -> result.issue
        }

    private fun assertMatch(raw: String, vararg urls: String) {
        val compiled = pattern(raw)
        for (url in urls) assertWithMessage("$raw should match $url").that(compiled.matchesUrl(url)).isTrue()
    }

    private fun assertNoMatch(raw: String, vararg urls: String) {
        val compiled = pattern(raw)
        for (url in urls) assertWithMessage("$raw should not match $url").that(compiled.matchesUrl(url)).isFalse()
    }

    @Test
    fun `wildcard scheme host and path matches all http and https urls`() {
        assertMatch(
            "*://*/*",
            "http://example.com/",
            "https://example.com/",
            "https://deep.sub.example.com/a/b?c=d",
            "http://127.0.0.1:8080/x",
            "http://localhost/x",
            "http://[::1]/x",
        )
        assertNoMatch("*://*/*", "ftp://example.com/", "about:blank", "file:///tmp/x", "javascript:alert(1)")
    }

    @Test
    fun `explicit scheme restrictively matches only that scheme`() {
        assertMatch("https://example.com/*", "https://example.com/", "https://example.com/a/b")
        assertNoMatch("https://example.com/*", "http://example.com/", "https://other.com/")
        assertMatch("http://example.com/*", "http://example.com/a")
        assertNoMatch("http://example.com/*", "https://example.com/a")
    }

    @Test
    fun `exact host does not match subdomains or look alikes`() {
        assertNoMatch(
            "https://example.com/*",
            "https://www.example.com/",
            "https://badexample.com/",
            "https://example.com.evil.test/",
        )
    }

    @Test
    fun `wildcard subdomain matches the domain itself and any depth but never look alikes`() {
        assertMatch(
            "*://*.example.com/*",
            "https://example.com/",
            "https://www.example.com/",
            "https://a.b.c.example.com/path",
            "http://example.com:8080/path",
        )
        assertNoMatch(
            "*://*.example.com/*",
            "https://badexample.com/",
            "https://example.com.evil.test/",
            "https://example.org/",
        )
    }

    @Test
    fun `host and scheme are matched case insensitively while path is case sensitive`() {
        assertMatch("HTTPS://EXAMPLE.COM/Path", "https://example.com/Path", "HTTPS://Example.com/Path")
        assertNoMatch("HTTPS://EXAMPLE.COM/Path", "https://example.com/path")
        assertThat(pattern("HTTPS://EXAMPLE.COM/Path").host).isEqualTo("example.com")
        assertThat(pattern("HTTPS://EXAMPLE.COM/Path").path).isEqualTo("/Path")
    }

    @Test
    fun `path star matches across slashes query and ampersands`() {
        assertMatch(
            "https://example.com/app/*",
            "https://example.com/app/",
            "https://example.com/app/a/b/c",
            "https://example.com/app/page?x=1&y=2",
        )
        assertNoMatch("https://example.com/app/*", "https://example.com/app", "https://example.com/other")
    }

    @Test
    fun `path glob with partial segment matches`() {
        assertMatch("https://example.com/foo*", "https://example.com/foo", "https://example.com/foobar", "https://example.com/foo/x")
        assertNoMatch("https://example.com/foo*", "https://example.com/bar", "https://example.com/")
        assertMatch("https://example.com/*.html", "https://example.com/page.html", "https://example.com/a/b.html")
        assertNoMatch("https://example.com/*.html", "https://example.com/page.htm")
    }

    @Test
    fun `query is part of the path input and fragments are ignored`() {
        assertMatch(
            "https://example.com/page?id=*",
            "https://example.com/page?id=42",
            "https://example.com/page?id=42&x=1",
            "https://example.com/page?id=42#section",
        )
        assertNoMatch("https://example.com/page?id=*", "https://example.com/page", "https://example.com/other?id=42")
        assertMatch("https://example.com/page", "https://example.com/page#anchor", "https://example.com/page")
        assertNoMatch("https://example.com/page", "https://example.com/page?x=1")
    }

    @Test
    fun `explicit pattern port must equal the effective url port`() {
        assertMatch("http://example.com:8080/*", "http://example.com:8080/x")
        assertNoMatch("http://example.com:8080/*", "http://example.com/x", "http://example.com:9090/x")
        assertMatch("https://example.com:443/*", "https://example.com/x")
        assertNoMatch("https://example.com:443/*", "https://example.com:8443/x")
    }

    @Test
    fun `pattern without a port matches any port`() {
        assertMatch("http://example.com/*", "http://example.com/x", "http://example.com:8080/x", "http://example.com:1234/x")
        assertMatch("https://example.com/*", "https://example.com:8443/x")
    }

    @Test
    fun `embedded credentials in the page url are ignored for host matching`() {
        assertMatch("https://example.com/secret/*", "https://user:pass@example.com/secret/page")
        assertNoMatch("https://example.com/*", "https://example.com@evil.test/")
    }

    @Test
    fun `ipv6 and localhost hosts are supported`() {
        assertMatch("http://[::1]/*", "http://[::1]/x")
        assertNoMatch("http://[::1]/*", "http://[::2]/x", "http://127.0.0.1/x")
        assertMatch("http://[::1]:8080/*", "http://[::1]:8080/x")
        assertMatch("http://localhost/*", "http://localhost:3000/x")
        assertMatch("http://127.0.0.1/*", "http://127.0.0.1:8080/x")
    }

    @Test
    fun `parsed components are exposed for review`() {
        val parsed = pattern("https://*.example.com:8443/app/*")
        assertThat(parsed.raw).isEqualTo("https://*.example.com:8443/app/*")
        assertThat(parsed.scheme).isEqualTo(UserscriptMatchPattern.Scheme.HTTPS)
        assertThat(parsed.hostKind).isEqualTo(UserscriptMatchPattern.HostKind.SUBDOMAIN)
        assertThat(parsed.host).isEqualTo("example.com")
        assertThat(parsed.port).isEqualTo(8443)
        assertThat(parsed.path).isEqualTo("/app/*")
        assertThat(pattern("*://*/*").hostKind).isEqualTo(UserscriptMatchPattern.HostKind.ANY)
        assertThat(pattern("*://*/*").port).isNull()
    }

    @Test
    fun `malformed patterns report typed issues`() {
        assertThat(issue("")).isEqualTo(UserscriptMatchPatternIssue.EMPTY)
        assertThat(issue("https://example.com/" + "a".repeat(UserscriptLimits.MAX_PATTERN_LENGTH)))
            .isEqualTo(UserscriptMatchPatternIssue.TOO_LONG)
        assertThat(issue("https://example.com/a b")).isEqualTo(UserscriptMatchPatternIssue.INVALID_CHARACTER)
        assertThat(issue("example.com/*")).isEqualTo(UserscriptMatchPatternIssue.MISSING_SCHEME)
        assertThat(issue("://example.com/*")).isEqualTo(UserscriptMatchPatternIssue.MISSING_SCHEME)
        assertThat(issue("1http://example.com/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_SCHEME)
        assertThat(issue("ftp://example.com/*")).isEqualTo(UserscriptMatchPatternIssue.UNSUPPORTED_SCHEME)
        assertThat(issue("file:///*")).isEqualTo(UserscriptMatchPatternIssue.UNSUPPORTED_SCHEME)
        assertThat(issue("chrome://example.com/*")).isEqualTo(UserscriptMatchPatternIssue.UNSUPPORTED_SCHEME)
        assertThat(issue("https:///*")).isEqualTo(UserscriptMatchPatternIssue.MISSING_HOST)
        assertThat(issue("https://example.com")).isEqualTo(UserscriptMatchPatternIssue.MISSING_PATH)
        assertThat(issue("https://example.com?x=1")).isEqualTo(UserscriptMatchPatternIssue.MISSING_PATH)
        assertThat(issue("https://example.com/*#frag")).isEqualTo(UserscriptMatchPatternIssue.FRAGMENT_NOT_ALLOWED)
    }

    @Test
    fun `malformed hosts ports and wildcards report typed issues`() {
        assertThat(issue("https://*foo.com/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_HOST)
        assertThat(issue("https://*./*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_HOST)
        assertThat(issue("https://foo.*.com/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_HOST)
        assertThat(issue("https://-bad.example.com/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_HOST)
        assertThat(issue("https://example..com/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_HOST)
        assertThat(issue("https://user@example.com/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_HOST)
        assertThat(issue("https://example.com:0/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_PORT)
        assertThat(issue("https://example.com:65536/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_PORT)
        assertThat(issue("https://example.com:abc/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_PORT)
        assertThat(issue("https://example.com:/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_PORT)
        assertThat(issue("https://[::1/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_HOST)
        assertThat(issue("https://[zz::1]/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_HOST)
        assertThat(issue("https://example.com:80:90/*")).isEqualTo(UserscriptMatchPatternIssue.INVALID_HOST)
    }
}
