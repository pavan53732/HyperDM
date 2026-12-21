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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.app.ui.resolve
import com.hyperdm.browser.permissions.PermissionKind
import com.hyperdm.browser.permissions.PermissionPrompt

// ---------------------------------------------------------------------------------------
// Pure model: no Compose or Android types are referenced here, so it can be unit tested
// as an ordinary JVM test.
// ---------------------------------------------------------------------------------------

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
fun promptText(kind: PermissionKind, host: String): UiText {
    val site: Any = displayHost(host) ?: UiText.of(R.string.permission_this_site)
    val template = when (kind) {
        PermissionKind.AUTOPLAY_AUDIBLE -> R.string.permission_prompt_autoplay_audio
        PermissionKind.AUTOPLAY_INAUDIBLE -> R.string.permission_prompt_autoplay_media
        PermissionKind.GEOLOCATION -> R.string.permission_prompt_location
        PermissionKind.NOTIFICATIONS -> R.string.permission_prompt_notifications
        PermissionKind.PERSISTENT_STORAGE -> R.string.permission_prompt_storage
        PermissionKind.MEDIA_KEY_SYSTEM_ACCESS -> R.string.permission_prompt_protected_media
        PermissionKind.TRACKING -> R.string.permission_prompt_tracking
        PermissionKind.STORAGE_ACCESS -> R.string.permission_prompt_storage_access
        PermissionKind.XR -> R.string.permission_prompt_xr
        PermissionKind.CAMERA -> R.string.permission_prompt_camera
        PermissionKind.MICROPHONE -> R.string.permission_prompt_microphone
        PermissionKind.SCREEN_CAPTURE -> R.string.permission_prompt_screen_capture
        PermissionKind.AUDIO_CAPTURE -> R.string.permission_prompt_audio_capture
        PermissionKind.MEDIA_CAPTURE -> R.string.permission_prompt_media_capture
        PermissionKind.UNKNOWN -> R.string.permission_prompt_unknown
    }
    return UiText.of(template, site)
}

/**
 * Reduces arbitrary input to a displayable host.
 *
 * Callers normally pass the already-redacted host carried by [PermissionPrompt], but
 * this defensively strips everything that is not the host so a full URL can never reach
 * the UI. Returns null for blank input, which the caller renders as "this site".
 */
private fun displayHost(raw: String): String? {
    var host = raw.trim()
    if (host.isEmpty()) return null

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
    return host.ifBlank { null }
}

// ---------------------------------------------------------------------------------------
// Compose UI
// ---------------------------------------------------------------------------------------

/** Spoken name for the capability, used in button content descriptions. */
private fun permissionName(kind: PermissionKind): UiText = when (kind) {
    PermissionKind.AUTOPLAY_AUDIBLE,
    PermissionKind.AUTOPLAY_INAUDIBLE,
    -> UiText.of(R.string.permission_name_autoplay)

    PermissionKind.GEOLOCATION -> UiText.of(R.string.permission_name_location)
    PermissionKind.NOTIFICATIONS -> UiText.of(R.string.permission_name_notifications)
    PermissionKind.PERSISTENT_STORAGE -> UiText.of(R.string.permission_name_persistent_storage)
    PermissionKind.MEDIA_KEY_SYSTEM_ACCESS -> UiText.of(R.string.permission_name_protected_media)
    PermissionKind.TRACKING -> UiText.of(R.string.permission_name_tracking)
    PermissionKind.STORAGE_ACCESS -> UiText.of(R.string.permission_name_storage_access)
    PermissionKind.XR -> UiText.of(R.string.permission_name_xr)
    PermissionKind.CAMERA -> UiText.of(R.string.permission_name_camera)
    PermissionKind.MICROPHONE -> UiText.of(R.string.permission_name_microphone)
    PermissionKind.SCREEN_CAPTURE -> UiText.of(R.string.permission_name_screen_capture)
    PermissionKind.AUDIO_CAPTURE -> UiText.of(R.string.permission_name_audio_capture)
    PermissionKind.MEDIA_CAPTURE -> UiText.of(R.string.permission_name_media_capture)
    PermissionKind.UNKNOWN -> UiText.of(R.string.permission_name_unknown)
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
    val capability = permissionName(prompt.kind).resolve()
    val allowLabel = stringResource(R.string.permission_allow_for, capability, prompt.host)
    val denyLabel = stringResource(R.string.permission_deny_for, capability, prompt.host)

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
                text = promptText(prompt.kind, prompt.host).resolve(),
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
                    Text(stringResource(R.string.permission_deny))
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onAllow(prompt.id) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = allowLabel },
                ) {
                    Text(stringResource(R.string.permission_allow))
                }
            }
        }
    }
}
