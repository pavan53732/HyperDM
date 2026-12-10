package com.hyperdm.app.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hyperdm.browser.permissions.PermissionKind
import com.hyperdm.browser.permissions.PermissionPrompt

// ---------------------------------------------------------------------------------------
// Pure model: no Compose or Android types are referenced here, so it can be unit tested
// as an ordinary JVM test.
// ---------------------------------------------------------------------------------------

/** Shown when a prompt carries no usable host. */
private const val UNKNOWN_HOST = "this site"

/**
 * True for capabilities that expose the person, their device, or their surroundings:
 * location and every capture kind (camera, microphone, screen, tab audio, generic media).
 *
 * Autoplay is deliberately not sensitive: it is granted silently and never held for a
 * decision. Other capabilities are still worth confirming, but they are not "sensitive"
 * in the sense that drives the error-colored, high-attention UI.
 */
fun isSensitive(kind: PermissionKind): Boolean = when (kind) {
    PermissionKind.GEOLOCATION,
    PermissionKind.CAMERA,
    PermissionKind.MICROPHONE,
    PermissionKind.SCREEN_CAPTURE,
    PermissionKind.AUDIO_CAPTURE,
    PermissionKind.MEDIA_CAPTURE,
    -> true

    else -> false
}

/**
 * A short, human-readable question for [kind], naming [host].
 *
 * [host] is reduced to a bare host first - scheme, user info, port, path, query, and
 * fragment are dropped - so a full URL passed by mistake can never leak credentials,
 * signed parameters, or page paths into the UI. An unusable host reads as "this site".
 */
fun promptText(kind: PermissionKind, host: String): String {
    val site = displayHost(host)
    return when (kind) {
        PermissionKind.AUTOPLAY_AUDIBLE -> "Allow $site to play audio automatically?"
        PermissionKind.AUTOPLAY_INAUDIBLE -> "Allow $site to play media automatically?"
        PermissionKind.GEOLOCATION -> "Allow $site to use your location?"
        PermissionKind.NOTIFICATIONS -> "Allow $site to send you notifications?"
        PermissionKind.PERSISTENT_STORAGE -> "Allow $site to store data on this device?"
        PermissionKind.MEDIA_KEY_SYSTEM_ACCESS ->
            "Allow $site to use protected media playback?"

        PermissionKind.TRACKING -> "Allow $site to track your activity across sites?"
        PermissionKind.STORAGE_ACCESS -> "Allow $site to access storage in this browser?"
        PermissionKind.XR -> "Allow $site to use virtual or augmented reality?"
        PermissionKind.CAMERA -> "Allow $site to use your camera?"
        PermissionKind.MICROPHONE -> "Allow $site to use your microphone?"
        PermissionKind.SCREEN_CAPTURE -> "Allow $site to capture your screen?"
        PermissionKind.AUDIO_CAPTURE -> "Allow $site to capture audio from this tab?"
        PermissionKind.MEDIA_CAPTURE -> "Allow $site to use your camera or microphone?"
        PermissionKind.UNKNOWN -> "Allow $site to use a browser feature?"
    }
}

/**
 * Reduces arbitrary input to a displayable host.
 *
 * Callers normally pass the already-redacted host carried by [PermissionPrompt], but
 * this defensively strips everything that is not the host so a full URL can never reach
 * the UI. Returns [UNKNOWN_HOST] for blank input.
 */
private fun displayHost(raw: String): String {
    var host = raw.trim()
    if (host.isEmpty()) return UNKNOWN_HOST

    val scheme = host.indexOf("://")
    if (scheme >= 0) {
        host = host.substring(scheme + 3)
    } else if (host.startsWith("//")) {
        host = host.substring(2)
    }
    host = host.substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('@')

    if (host.startsWith("[")) {
        // Keep a bracketed IPv6 literal, dropping any port after the closing bracket.
        val close = host.indexOf(']')
        if (close >= 0) host = host.substring(0, close + 1)
    } else {
        val colon = host.indexOf(':')
        if (colon > 0 && colon == host.lastIndexOf(':')) {
            host = host.substring(0, colon)
        }
    }
    return host.ifBlank { UNKNOWN_HOST }
}

// ---------------------------------------------------------------------------------------
// Compose UI
// ---------------------------------------------------------------------------------------

/** Spoken name for the capability, used in button content descriptions. */
private fun permissionName(kind: PermissionKind): String = when (kind) {
    PermissionKind.AUTOPLAY_AUDIBLE,
    PermissionKind.AUTOPLAY_INAUDIBLE,
    -> "autoplay"

    PermissionKind.GEOLOCATION -> "location"
    PermissionKind.NOTIFICATIONS -> "notifications"
    PermissionKind.PERSISTENT_STORAGE -> "persistent storage"
    PermissionKind.MEDIA_KEY_SYSTEM_ACCESS -> "protected media playback"
    PermissionKind.TRACKING -> "cross-site tracking"
    PermissionKind.STORAGE_ACCESS -> "storage access"
    PermissionKind.XR -> "virtual and augmented reality"
    PermissionKind.CAMERA -> "camera"
    PermissionKind.MICROPHONE -> "microphone"
    PermissionKind.SCREEN_CAPTURE -> "screen capture"
    PermissionKind.AUDIO_CAPTURE -> "audio capture"
    PermissionKind.MEDIA_CAPTURE -> "camera and microphone"
    PermissionKind.UNKNOWN -> "browser feature"
}

/**
 * One held permission request, or nothing when [prompt] is null.
 *
 * Sensitive capabilities ([isSensitive]) use the error container so the request reads as
 * a privacy decision; everything else uses the quieter tertiary container. Both actions
 * keep at least a 48 dp touch target and carry a content description naming the
 * capability and the requesting host.
 */
@Composable
fun PermissionPromptBanner(
    prompt: PermissionPrompt?,
    onAllow: (Long) -> Unit,
    onDeny: (Long) -> Unit,
) {
    if (prompt == null) return

    val sensitive = isSensitive(prompt.kind)
    val container = if (sensitive) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }
    val content = if (sensitive) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onTertiaryContainer
    }
    val capability = permissionName(prompt.kind)
    val allowLabel = "Allow $capability for ${prompt.host}"
    val denyLabel = "Don't allow $capability for ${prompt.host}"

    Surface(
        color = container,
        contentColor = content,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text = prompt.host,
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = promptText(prompt.kind, prompt.host),
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = { onDeny(prompt.id) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = denyLabel },
                ) {
                    Text("Don't allow")
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onAllow(prompt.id) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = allowLabel },
                ) {
                    Text("Allow")
                }
            }
        }
    }
}
