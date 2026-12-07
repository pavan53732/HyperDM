package com.hyperdm.browser.protection

/** Where the blocked request wanted to go. */
enum class ApprovalDisposition {

    /** The request asked for a fresh tab. */
    NEW_TAB,

    /** The request asked to navigate the current tab. */
    SAME_TAB,
}
