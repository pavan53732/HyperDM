package com.hyperdm.browser.protection

/**
 * The protection level applied to the active top-level site of a tab.
 *
 * Standard applies network ad filtering, cosmetic rules, and heuristic overlay
 * neutralization. Relaxed temporarily disables those three for the selected site
 * while unwanted navigation, unsolicited app launches, and drive-by download
 * safeguards remain active (see ARCHITECTURE.md, "Browser sessions and
 * navigation").
 */
enum class ProtectionLevel {
    STANDARD,
    RELAXED,
}
