package com.hyperdm.browser.manage

/**
 * Snapshot produced by an explicit confirm action.
 */
data class ConfirmedBatch(
    val ids: List<String>,
    val confirmedAtEpochMs: Long,
)

/**
 * Bounded multi-select for links/downloads.
 *
 * Rules (acceptance "Batch direct-media list"):
 * - Selection is capped at [DEFAULT_BATCH_CAP] (20) rows. At the cap a new row is refused and
 *   existing rows stay selected; the user must deselect before selecting another.
 * - Selecting rows sends no request; nothing here ever downloads or probes.
 * - [confirm] is the explicit user confirmation: it snapshots the current selection. The
 *   snapshot is review-only; confirmation alone does not enqueue anything.
 * - [retainOnly] narrows selection to rows that succeeded review (failed/unchecked rows drop out
 *   of the selection).
 */
class BatchSelection(
    private val cap: Int = DEFAULT_BATCH_CAP,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val selected = LinkedHashSet<String>()

    val selectedIds: Set<String> get() = selected.toSet()
    val count: Int get() = selected.size
    val isAtCap: Boolean get() = selected.size >= cap

    /** Selects [id]; returns false (and changes nothing) when the selection is at cap. */
    fun select(id: String): Boolean {
        if (selected.size >= cap) return false
        return selected.add(id)
    }

    fun deselect(id: String): Boolean = selected.remove(id)

    fun toggle(id: String): Boolean = if (!selected.remove(id)) select(id) else false

    /** Explicit confirmation: snapshots the current selection. Does not enqueue anything. */
    fun confirm(): ConfirmedBatch = ConfirmedBatch(selected.toList(), clock())

    /** Keeps only [ids] (post-review cleanup of failed/unchecked rows). */
    fun retainOnly(ids: Collection<String>) {
        selected.retainAll(ids)
    }

    fun clear() {
        selected.clear()
    }

    companion object {
        const val DEFAULT_BATCH_CAP = 20
    }
}
