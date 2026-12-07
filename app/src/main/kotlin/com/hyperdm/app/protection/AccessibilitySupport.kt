package com.hyperdm.app.protection

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.hyperdm.browser.protection.AccessibilityInfo
import com.hyperdm.browser.protection.ApprovalTimeoutPolicy

/**
 * Platform glue mapping an Android Context to the protection layer's pure
 * [AccessibilityInfo] inputs.
 *
 * On API 29+ the accessible recommended timeout is read from
 * [AccessibilityManager.getRecommendedTimeoutMillis] with `FLAG_CONTENT_TEXT` and
 * `FLAG_CONTENT_CONTROLS`, per ARCHITECTURE.md. Below API 29 the state machine
 * falls back to the 8s base (or no expiry when accessibility is enabled).
 */
object AccessibilitySupport {

    fun infoFor(context: Context): AccessibilityInfo {
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val enabled = manager?.isEnabled == true ||
            Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0,
            ) == 1
        val recommended = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            manager?.getRecommendedTimeoutMillis(
                AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS,
                ApprovalTimeoutPolicy.BASE_TIMEOUT_MS.toInt(),
            )?.toLong()
        } else {
            null
        }
        return AccessibilityInfo(accessibleTimeoutMillis = recommended, accessibilityEnabled = enabled)
    }
}
