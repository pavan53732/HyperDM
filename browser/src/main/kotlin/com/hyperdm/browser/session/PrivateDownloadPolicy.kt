package com.hyperdm.browser.session

/**
 * Policy for durable downloads initiated from a tab.
 *
 * A durable download from a private tab requires an explicit user action; ordinary tabs
 * do not. The download pipeline consults this before queueing a persistent job, so a
 * private-tab session can never create durable output without explicit consent.
 */
object PrivateDownloadPolicy {

    fun durableDownloadAllowed(isPrivate: Boolean, explicitUserAction: Boolean): Boolean =
        !isPrivate || explicitUserAction
}
