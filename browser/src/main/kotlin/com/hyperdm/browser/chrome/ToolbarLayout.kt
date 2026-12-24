package com.hyperdm.browser.chrome

/** One cluster of the browser toolbar row. */
enum class ToolbarSlot {
    /** Back / Forward / Home navigation actions. */
    NAVIGATION,

    /** The address pill. */
    ADDRESS,

    /** Tab chip, download entry and overflow. */
    ACTIONS,
}

/** Side the action cluster is aligned to. */
enum class ActionAlignment {
    START,
    END,
}

/**
 * Deterministic toolbar layout for the address-bar position and one-hand mode.
 *
 * - [AddressBarPosition.TOP] with [OneHandMode.OFF]: navigation, address, actions (end).
 * - [AddressBarPosition.BOTTOM] reverses the order so the tab chip / drawer entry leads on the
 *   start edge (1DM's bottom-bar drawer ordering).
 * - [OneHandMode.LEFT] / [RIGHT] pin the action cluster to the thumb side regardless of bar
 *   position.
 */
data class ToolbarLayout(
    val position: AddressBarPosition,
    val oneHand: OneHandMode,
    val slots: List<ToolbarSlot>,
    val actionAlignment: ActionAlignment,
) {
    val isBottom: Boolean get() = position == AddressBarPosition.BOTTOM
}

fun toolbarLayout(
    position: AddressBarPosition,
    oneHand: OneHandMode,
): ToolbarLayout {
    val actionsAtStart = when (oneHand) {
        OneHandMode.LEFT -> true
        OneHandMode.RIGHT -> false
        OneHandMode.OFF -> position == AddressBarPosition.BOTTOM
    }
    val slots = if (actionsAtStart) {
        listOf(ToolbarSlot.ACTIONS, ToolbarSlot.ADDRESS, ToolbarSlot.NAVIGATION)
    } else {
        listOf(ToolbarSlot.NAVIGATION, ToolbarSlot.ADDRESS, ToolbarSlot.ACTIONS)
    }
    return ToolbarLayout(
        position = position,
        oneHand = oneHand,
        slots = slots,
        actionAlignment = if (actionsAtStart) ActionAlignment.START else ActionAlignment.END,
    )
}

/**
 * Tab-drawer ordering: when the address bar sits at the bottom, the drawer list is reversed so
 * the top of the list meets the bottom bar (1DM's reversed tab/bookmark drawer order).
 */
fun reverseTabDrawerOrder(position: AddressBarPosition): Boolean =
    position == AddressBarPosition.BOTTOM
