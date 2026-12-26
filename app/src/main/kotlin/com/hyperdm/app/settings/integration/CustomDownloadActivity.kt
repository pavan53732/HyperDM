package com.hyperdm.app.settings.integration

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

        if (request.forceEditor) {
            PendingEditorRequest.accept(
                url = request.urls.joinToString("\n"),
                origin = DownloadEditorOrigin.BROWSER,
            )
            openDownloads(null)
            return
        }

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
