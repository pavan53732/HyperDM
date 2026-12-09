package com.hyperdm.app.browser

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hyperdm.browser.navigation.popup.AdNoticeState
import com.hyperdm.browser.navigation.popup.ApprovalChipState

// ---------------------------------------------------------------------------------------
// Pure model: no Compose types are referenced here. Everything in this section is plain
// Kotlin so it can be unit tested without an Android or Compose runtime.
// ---------------------------------------------------------------------------------------

/** The protection decision a banner represents. */
enum class Kind {
    POPUP_APPROVAL,
    AD_NOTICE,
    HANDOFF,
    EXTERNAL_LAUNCH,
}

/**
 * One protection banner.
 *
 * [host] is always a redacted host, never a full URL: the destination path, query,
 * credentials, and fragment never reach the UI. [message] is ready to display and
 * [primaryLabel] names the affirmative action.
 */
data class ProtectionBanner(
    val kind: Kind,
    val host: String,
    val message: String,
    val primaryLabel: String,
)

/**
 * Builds the protection banner list from the pending browser state.
 *
 * At most one banner per [Kind], ordered by priority:
 * [Kind.POPUP_APPROVAL], [Kind.HANDOFF], [Kind.EXTERNAL_LAUNCH], [Kind.AD_NOTICE].
 * The quiet ad notice is suppressed while an approval (popup or hand-off) is pending,
 * because the approval is the decision that needs attention.
 */
fun bannersFor(
    popupApproval: ApprovalChipState?,
    adNotice: AdNoticeState?,
    handoffHost: String?,
    externalHost: String?,
): List<ProtectionBanner> {
    val popupHost = redactHost(popupApproval?.destinationHost)
    val handoff = redactHost(handoffHost)
    val external = redactHost(externalHost)
    val noticeHost = redactHost(adNotice?.destinationHost)

    val banners = buildList {
        popupHost?.let {
            add(
                ProtectionBanner(
                    kind = Kind.POPUP_APPROVAL,
                    host = it,
                    message = "A popup from $it was blocked.",
                    primaryLabel = "Open anyway",
                ),
            )
        }
        handoff?.let {
            add(
                ProtectionBanner(
                    kind = Kind.HANDOFF,
                    host = it,
                    message = "HyperDM blocked a redirect to $it.",
                    primaryLabel = "Open",
                ),
            )
        }
        external?.let {
            add(
                ProtectionBanner(
                    kind = Kind.EXTERNAL_LAUNCH,
                    host = it,
                    message = "Open $it in another app?",
                    primaryLabel = "Open app",
                ),
            )
        }
        if (popupHost == null && handoff == null) {
            noticeHost?.let {
                add(
                    ProtectionBanner(
                        kind = Kind.AD_NOTICE,
                        host = it,
                        message = "Blocked by ad protection on $it.",
                        primaryLabel = "Proceed",
                    ),
                )
            }
        }
    }
    return banners.distinctBy { it.kind }
}

/**
 * Reduces arbitrary input to a displayable host.
 *
 * Callers normally pass an already-redacted host, but this defensively strips a scheme,
 * user info, port, path, query, and fragment so a full URL can never leak through a
 * banner. Returns null for blank or empty input.
 */
private fun redactHost(raw: String?): String? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return null

    var host = value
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

    // Drop a port for ordinary host names; leave bracketed IPv6 literals untouched.
    if (!host.startsWith("[")) {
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

/** Spoken name for the affirmative action, including the redacted destination host. */
private fun primaryActionLabel(banner: ProtectionBanner): String = when (banner.kind) {
    Kind.POPUP_APPROVAL -> "Open popup from ${banner.host}"
    Kind.HANDOFF -> "Proceed to ${banner.host}"
    Kind.EXTERNAL_LAUNCH -> "Open ${banner.host} in another app"
    Kind.AD_NOTICE -> "Proceed to ${banner.host}"
}

/** Spoken name for the dismiss action, including the redacted destination host. */
private fun dismissActionLabel(banner: ProtectionBanner): String = when (banner.kind) {
    Kind.POPUP_APPROVAL -> "Dismiss popup from ${banner.host}"
    Kind.HANDOFF -> "Dismiss redirect notice for ${banner.host}"
    Kind.EXTERNAL_LAUNCH -> "Dismiss app launch for ${banner.host}"
    Kind.AD_NOTICE -> "Dismiss ad notice for ${banner.host}"
}

/**
 * One protection banner: a container whose role depends on [ProtectionBanner.kind] -
 * tertiary for the quiet ad notice, error for approvals and hand-offs - with an
 * affirmative action and a dismiss action.
 *
 * Layout is 360 dp safe: the message takes the remaining width with a two-line cap and
 * ellipsis, the affirmative action is a compact single-line button, and dismiss is a
 * 48 dp icon button. Both actions keep at least a 48 dp touch target.
 */
@Composable
fun ProtectionBannerRow(
    banner: ProtectionBanner,
    onPrimary: (ProtectionBanner) -> Unit,
    onDismiss: (ProtectionBanner) -> Unit,
) {
    val isNotice = banner.kind == Kind.AD_NOTICE
    val container = if (isNotice) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.errorContainer
    }
    val content = if (isNotice) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(color = container, contentColor = content) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = banner.message,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { onPrimary(banner) },
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics {
                        contentDescription = primaryActionLabel(banner)
                        stateDescription = if (isNotice) {
                            "Ad protection notice"
                        } else {
                            "Awaiting your approval"
                        }
                    },
            ) {
                Text(
                    text = banner.primaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = { onDismiss(banner) },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = dismissActionLabel(banner),
                )
            }
        }
    }
}

/** Renders [banners] in order; an empty list renders nothing. */
@Composable
fun ProtectionBannerColumn(
    banners: List<ProtectionBanner>,
    onPrimary: (ProtectionBanner) -> Unit,
    onDismiss: (ProtectionBanner) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        banners.forEach { banner ->
            ProtectionBannerRow(banner = banner, onPrimary = onPrimary, onDismiss = onDismiss)
        }
    }
}
