package com.hyperdm.app.protection

import com.hyperdm.browser.protection.ApprovalDisposition
import com.hyperdm.browser.protection.BlockReason

// Pure label formatting for the protection UI. Kept free of Compose dependencies so
// the JVM tests can exercise it directly.

internal fun BlockReason.label(): String = when (this) {
    BlockReason.AD_RULE -> "Ad rule"
    BlockReason.UNWANTED_NAVIGATION -> "Unwanted navigation"
    BlockReason.UNSOLICITED_POPUP -> "Unsolicited popup"
    BlockReason.EXTERNAL_APP_LAUNCH -> "External app launch"
    BlockReason.DRIVE_BY_DOWNLOAD -> "Drive-by download"
}

internal fun ApprovalDisposition.label(): String = when (this) {
    ApprovalDisposition.NEW_TAB -> "opens a new tab"
    ApprovalDisposition.SAME_TAB -> "navigates this tab"
}

internal fun relativeTime(atEpochMs: Long, now: Long = System.currentTimeMillis()): String {
    val seconds = ((now - atEpochMs) / 1000).coerceAtLeast(0)
    return when {
        seconds < 5 -> "just now"
        seconds < 60 -> "${seconds}s ago"
        seconds < 3600 -> "${seconds / 60}m ago"
        else -> "${seconds / 3600}h ago"
    }
}
