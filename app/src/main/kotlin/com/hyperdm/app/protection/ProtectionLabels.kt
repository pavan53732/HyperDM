package com.hyperdm.app.protection

import com.hyperdm.app.R
import com.hyperdm.app.ui.UiText
import com.hyperdm.browser.protection.ApprovalDisposition
import com.hyperdm.browser.protection.BlockReason

// Pure label formatting for the protection UI. Kept free of Compose dependencies so
// the JVM tests can exercise it directly; the strings themselves live in resources.

internal fun BlockReason.label(): UiText = when (this) {
    BlockReason.AD_RULE, BlockReason.FILTER_RULE -> UiText.of(R.string.protection_reason_ad_rule)
    BlockReason.UNWANTED_NAVIGATION, BlockReason.NETWORK_REQUEST -> UiText.of(R.string.protection_reason_unwanted_navigation)
    BlockReason.UNSOLICITED_POPUP -> UiText.of(R.string.protection_reason_unsolicited_popup)
    BlockReason.EXTERNAL_APP_LAUNCH -> UiText.of(R.string.protection_reason_external_launch)
    BlockReason.DRIVE_BY_DOWNLOAD -> UiText.of(R.string.protection_reason_drive_by)
}

internal fun ApprovalDisposition.label(): UiText = when (this) {
    ApprovalDisposition.NEW_TAB -> UiText.of(R.string.protection_disposition_new_tab)
    ApprovalDisposition.SAME_TAB -> UiText.of(R.string.protection_disposition_same_tab)
}

internal fun relativeTime(atEpochMs: Long, now: Long = System.currentTimeMillis()): UiText {
    val seconds = ((now - atEpochMs) / 1000).coerceAtLeast(0)
    return when {
        seconds < 5 -> UiText.of(R.string.protection_just_now)
        seconds < 60 -> UiText.of(R.string.protection_seconds_ago, seconds)
        seconds < 3600 -> UiText.of(R.string.protection_minutes_ago, seconds / 60)
        else -> UiText.of(R.string.protection_hours_ago, seconds / 3600)
    }
}
