package com.hyperdm.app.features.pageresources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrFallbackModelTest {

    private fun parsed(raw: String): QrParsedLink {
        val result = parseQrLink(raw)
        assertTrue("expected valid for <$raw>, was $result", result is QrParseResult.Valid)
        return (result as QrParseResult.Valid).link
    }

    private fun errorOf(raw: String): QrLinkError {
        val result = parseQrLink(raw)
        assertTrue("expected invalid for <$raw>, was $result", result is QrParseResult.Invalid)
        return (result as QrParseResult.Invalid).error
    }

    // --- Parsing: valid input ---

    @Test
    fun `empty and invisible-only inputs map to Empty`() {
        assertEquals(QrParseResult.Empty, parseQrLink(""))
        assertEquals(QrParseResult.Empty, parseQrLink("   \n\t "))
        assertEquals(QrParseResult.Empty, parseQrLink("\u200B\uFEFF\u200D \u2060"))
    }

    @Test
    fun `http and https links are normalized`() {
        assertEquals(
            QrParsedLink(url = "https://example.com", host = "example.com"),
            parsed("https://example.com"),
        )
        assertEquals(
            QrParsedLink(url = "https://example.com/Path?A=1", host = "example.com"),
            parsed("HTTPS://Example.COM/Path?A=1#frag"),
        )
        assertEquals(
            QrParsedLink(url = "http://127.0.0.1:8080/x?y=1", host = "127.0.0.1"),
            parsed("http://127.0.0.1:8080/x?y=1"),
        )
        assertEquals(
            QrParsedLink(url = "https://example.com?q=1", host = "example.com"),
            parsed("https://example.com?q=1"),
        )
        assertEquals(
            QrParsedLink(url = "https://example.com:8443/p", host = "example.com"),
            parsed("https://example.com:8443/p"),
        )
    }

    @Test
    fun `surrounding whitespace and zero-width characters are stripped`() {
        assertEquals(
            "https://example.com/path",
            parsed("  \t https://example.com/path \r\n ").url,
        )
        assertEquals(
            QrParsedLink(url = "https://example.com/path", host = "example.com"),
            parsed("https://exa\u200Bmple.com/p\uFEFFath\u2060"),
        )
        assertEquals(
            QrParsedLink(url = "https://example.com/path", host = "example.com"),
            parsed("\uFEFFhttps://example.com/path\u200E"),
        )
    }

    @Test
    fun `credentials and fragments are dropped when rebuilding the url`() {
        val link = parsed("https://user:secret@example.com/private?x=1#section")

        assertEquals("https://example.com/private?x=1", link.url)
        assertEquals("example.com", link.host)
    }

    // --- Parsing: rejection ---

    @Test
    fun `unsupported schemes are rejected`() {
        for (raw in listOf(
            "javascript:alert(1)",
            "file:///etc/passwd",
            "intent://scan/#Intent;scheme=zxing;end",
            "data:text/html,<script>alert(1)</script>",
            "about:blank",
            "content://com.example.provider/x",
            "ftp://example.com/file",
        )) {
            assertEquals(raw, QrLinkError.UNSUPPORTED_SCHEME, errorOf(raw))
        }
    }

    @Test
    fun `bare hosts and scheme-relative urls are rejected as missing scheme`() {
        for (raw in listOf(
            "example.com/path",
            "www.example.com",
            "//example.com/path",
            "/relative/path",
        )) {
            assertEquals(raw, QrLinkError.MISSING_SCHEME, errorOf(raw))
        }
    }

    @Test
    fun `http urls without a host are rejected`() {
        assertEquals(QrLinkError.MISSING_HOST, errorOf("https:/example.com"))
        assertEquals(QrLinkError.MISSING_HOST, errorOf("http:/example.com/path"))
        // An empty authority does not parse into a usable host either way.
        val emptyAuthority = parseQrLink("https:///path")
        assertTrue(
            emptyAuthority == QrParseResult.Invalid(QrLinkError.MISSING_HOST) ||
                emptyAuthority == QrParseResult.Invalid(QrLinkError.MALFORMED),
        )
    }

    @Test
    fun `malformed urls and embedded whitespace or control characters are rejected`() {
        assertEquals(QrLinkError.MALFORMED, errorOf("https://exa mple.com/"))
        assertEquals(QrLinkError.MALFORMED, errorOf("https://example.com/a\u0000b"))
        assertEquals(QrLinkError.MALFORMED, errorOf("https://example.com/%zz"))
        assertEquals(QrLinkError.MALFORMED, errorOf("https://example.com:0/"))
        assertEquals(QrLinkError.MALFORMED, errorOf("https://example.com:70000/"))
    }

    @Test
    fun `length caps reject oversized raw and normalized input`() {
        assertEquals(
            QrLinkError.TOO_LONG,
            errorOf("a".repeat(QR_MAX_RAW_INPUT_LENGTH + 1)),
        )
        // Under the raw cap but over the normalized URL cap.
        val overNormalized = "https://example.com/" + "a".repeat(QR_MAX_URL_LENGTH)
        assertTrue(overNormalized.length < QR_MAX_RAW_INPUT_LENGTH)
        assertEquals(QrLinkError.TOO_LONG, errorOf(overNormalized))
    }

    // --- State machine ---

    private val parsedExample = QrParsedLink("https://example.com/path", "example.com")

    @Test
    fun `input changes map to Empty Invalid and Ready`() {
        val empty = QrFallbackUiState.Empty

        assertEquals(empty, QrFallbackStates.onInput(empty, ""))
        assertEquals(empty, QrFallbackStates.onInput(empty, "\u200B "))

        val invalid = QrFallbackStates.onInput(empty, "javascript:alert(1)")
        assertEquals(QrFallbackUiState.Invalid(QrLinkError.UNSUPPORTED_SCHEME), invalid)

        val ready = QrFallbackStates.onInput(invalid, "  https://Example.com/path#frag ")
        assertEquals(QrFallbackUiState.Ready(parsedExample), ready)

        // Clearing the field returns to Empty.
        assertEquals(empty, QrFallbackStates.onInput(ready, "   "))
    }

    @Test
    fun `requestOpen only opens a Ready link and locks the state while Loading`() {
        val ready = QrFallbackUiState.Ready(parsedExample)
        val request = QrFallbackStates.requestOpen(ready)

        assertEquals(QrFallbackUiState.Loading(parsedExample), request.state)
        assertEquals("https://example.com/path", request.urlToOpen)

        // A second tap while Loading is ignored.
        val second = QrFallbackStates.requestOpen(request.state)
        assertEquals(request.state, second.state)
        assertNull(second.urlToOpen)

        // Input changes are ignored while Loading.
        assertEquals(
            request.state,
            QrFallbackStates.onInput(request.state, "https://other.test/"),
        )

        // Invalid and Empty states cannot open.
        val invalid = QrFallbackUiState.Invalid(QrLinkError.MALFORMED)
        val invalidRequest = QrFallbackStates.requestOpen(invalid)
        assertEquals(invalid, invalidRequest.state)
        assertNull(invalidRequest.urlToOpen)

        val emptyRequest = QrFallbackStates.requestOpen(QrFallbackUiState.Empty)
        assertEquals(QrFallbackUiState.Empty, emptyRequest.state)
        assertNull(emptyRequest.urlToOpen)
    }

    @Test
    fun `cancelOpen restores Ready only from Loading`() {
        val ready = QrFallbackUiState.Ready(parsedExample)
        val loading = QrFallbackUiState.Loading(parsedExample)
        val invalid = QrFallbackUiState.Invalid(QrLinkError.MISSING_HOST)

        assertEquals(ready, QrFallbackStates.cancelOpen(loading))
        assertEquals(ready, QrFallbackStates.cancelOpen(ready))
        assertEquals(QrFallbackUiState.Empty, QrFallbackStates.cancelOpen(QrFallbackUiState.Empty))
        assertEquals(invalid, QrFallbackStates.cancelOpen(invalid))
    }
}
