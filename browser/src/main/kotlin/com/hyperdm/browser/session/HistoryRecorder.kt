package com.hyperdm.browser.session

/**
 * Records committed visits for ordinary tabs.
 *
 * The registry passes its recorder to tabs at creation; private tabs never invoke it, so
 * private browsing creates no history entries. The history milestone in `:browser`
 * implements this interface.
 */
fun interface HistoryRecorder {

    fun recordCommittedVisit(tab: TabSession, url: String)
}
