package com.hyperdm.downloads

/**
 * Sanitized download diagnostics. Off by default; never includes raw URLs, credentials, cookies,
 * or page contents (1DM 2.8.19). Pure, JVM-testable.
 */
object Diagnostics {
    fun enabled(prefsDiagnosticsEnabled: Boolean): Boolean = prefsDiagnosticsEnabled

    fun redactUrl(url: String): String = UrlRedactionHost(url)

    private fun UrlRedactionHost(url: String): String {
        val host = runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "unknown"
        return "$host/…"
    }

    fun sanitizeLine(line: String): String =
        line.replace(Regex("https?://[^\\s]+"), "[redacted-url]")
            .replace(Regex("(?i)(cookie|authorization|token|password)=[^\\s&]+"), "$1=[redacted]")
}
