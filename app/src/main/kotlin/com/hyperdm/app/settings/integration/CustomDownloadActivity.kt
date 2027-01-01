package com.hyperdm.app.settings.integration

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.hyperdm.app.MainActivity
import com.hyperdm.app.PendingDestination
import com.hyperdm.app.R
import com.hyperdm.app.downloads.PendingEditorRequest
import com.hyperdm.app.features.downloadeditor.DownloadEditorOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.Locale

/**
 * Entry point for `1dmdownload://` and `idmdownload://` VIEW intents (2.23.2, W17).
 *
 * Kept separate from `MainActivity` so custom schemes route straight into download handling
 * without touching shared browser navigation. Honors `force_editor`; otherwise queues the
 * validated items with their headers and opens the Downloads list.
 */
class CustomDownloadActivity : ComponentActivity() {

    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handled = savedInstanceState?.getBoolean(STATE_HANDLED, false) ?: false
        if (!handled) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handled = false
        handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_HANDLED, handled)
        super.onSaveInstanceState(outState)
    }

    private fun handleIntent(source: Intent) {
        handled = true
        val result = CustomDownloadIntentParser.parse(
            action = source.action,
            dataUri = source.dataString,
            extras = readIntentExtrasSafely(source),
        )
        val request = result.request
        if (request == null) {
            val message = when (result.rejection) {
                CustomDownloadParseResult.RejectionReason.UNSUPPORTED_SCHEME ->
                    R.string.w10_intent_err_scheme
                else -> R.string.w10_intent_err_no_urls
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            finish()
            return
        }

        // Drop loopback/link-local/private-network targets before anything is enqueued.
        val safeItems = CustomDownloadSecurityGuard.filterSafeItems(request.items)
        if (safeItems.isEmpty()) {
            Toast.makeText(this, R.string.w10_intent_err_no_urls, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val safeRequest = request.copy(items = safeItems)

        if (safeRequest.forceEditor) {
            PendingEditorRequest.accept(
                url = safeRequest.urls.joinToString("\n"),
                origin = DownloadEditorOrigin.BROWSER,
            )
            openDownloads(null)
            return
        }

        val firstHost = runCatching { URI(safeItems.first().url).host }
            .getOrNull()
            .orEmpty()
        AlertDialog.Builder(this)
            .setTitle(R.string.w10_intent_confirm_title)
            .setMessage(getString(R.string.w10_intent_confirm_message, safeItems.size, firstHost))
            .setNegativeButton(R.string.w10_intent_confirm_cancel) { _, _ -> finish() }
            .setPositiveButton(R.string.w10_intent_confirm_download) { _, _ ->
                enqueueConfirmed(safeRequest)
            }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun enqueueConfirmed(request: CustomDownloadRequest) {
        lifecycleScope.launch {
            val (enqueued, failed) = withContext(Dispatchers.IO) {
                enqueueCustomDownloads(applicationContext, request)
            }
            if (enqueued > 0) {
                val text = if (failed == 0) {
                    getString(R.string.w10_intent_enqueued, enqueued)
                } else {
                    getString(R.string.w10_intent_enqueued_partial, enqueued, failed)
                }
                openDownloads(text)
            } else {
                Toast.makeText(
                    this@CustomDownloadActivity,
                    R.string.w10_intent_enqueue_failed,
                    Toast.LENGTH_LONG,
                ).show()
                finish()
            }
        }
    }

    private fun openDownloads(toast: String?) {
        if (!toast.isNullOrBlank()) {
            Toast.makeText(this, toast, Toast.LENGTH_LONG).show()
        }
        PendingDestination.set(DESTINATION_DOWNLOADS)
        val launch = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(launch) }
        finish()
    }

    private companion object {
        const val STATE_HANDLED = "w10_custom_intent_handled"
        const val DESTINATION_DOWNLOADS = "downloads"
    }
}

/**
 * Rejects download targets that point at the device or its local network, so a hostile
 * `1dmdownload://` intent cannot make HyperDM issue requests to loopback, link-local or
 * private-range hosts (SSRF).
 *
 * Purely syntactic: no DNS resolution is performed, so a public hostname that resolves to a
 * private address is not caught here. Callers that need that guarantee must re-check the
 * resolved address at connect time.
 */
internal object CustomDownloadSecurityGuard {

    fun isSafePublicDownloadUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme ?: return false
        if (!scheme.equals("http", true) && !scheme.equals("https", true)) return false
        val host = uri.host?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return isSafeHost(host)
    }

    fun filterSafeItems(items: List<CustomDownloadItem>): List<CustomDownloadItem> =
        items.filter { isSafePublicDownloadUrl(it.url) }

    private fun isSafeHost(rawHost: String): Boolean {
        val host = rawHost
            .removePrefix("[")
            .removeSuffix("]")
            .trimEnd('.')
            .lowercase(Locale.ROOT)
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".localhost")) return false
        if (host == "local" || host.endsWith(".local")) return false
        if (host.contains(':')) return isSafeIpv6(host)
        return isSafeIpv4OrHostName(host)
    }

    /** Returns true for public IPv4 literals and for ordinary host names. */
    private fun isSafeIpv4OrHostName(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return true
        val octets = parts.map { it.toIntOrNull() ?: return true }
        if (octets.any { it !in 0..255 }) return true
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 0 -> false
            a == 10 -> false
            a == 127 -> false
            a == 169 && b == 254 -> false
            a == 172 && b in 16..31 -> false
            a == 192 && b == 168 -> false
            a >= 224 -> false
            else -> true
        }
    }

    private fun isSafeIpv6(host: String): Boolean {
        val normalized = host.substringBefore('%')
        if (normalized == "::" || normalized == "::1") return false
        if (normalized == "0:0:0:0:0:0:0:1") return false
        if (normalized.startsWith("::ffff:")) {
            return isSafeIpv4OrHostName(normalized.removePrefix("::ffff:"))
        }
        val firstGroup = normalized.substringBefore(':').ifEmpty { "0" }
        val first = firstGroup.toIntOrNull(16) ?: return false
        // fc00::/7 unique-local
        if ((first and 0xFE00) == 0xFC00) return false
        // fe80::/10 link-local
        if ((first and 0xFFC0) == 0xFE80) return false
        return true
    }
}
