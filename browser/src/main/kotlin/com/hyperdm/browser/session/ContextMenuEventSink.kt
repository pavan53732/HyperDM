package com.hyperdm.browser.session

import com.hyperdm.browser.context.ContextMenuTarget

/**
 * Receives long-press context-menu targets from the engine.
 *
 * The engine adapter derives a [ContextMenuTarget] from the platform event and reports it to
 * the tab; the UI reads the tab's state and renders the action list. This mirrors
 * [NavigationEventSink]: the engine never touches the UI directly.
 *
 * Implementations must ignore a target that derives no actions
 * ([ContextMenuTarget.actions] is empty), so a press on a non-link, non-media element raises
 * nothing. A valid target replaces any menu already open for the tab.
 */
interface ContextMenuEventSink {

    /**
     * Publishes [target] for the tab's UI.
     *
     * The target carries raw URIs. Implementations must not log it or put it in a
     * diagnostic string; rows are identified by their action id.
     */
    fun onContextMenu(target: ContextMenuTarget)
}
