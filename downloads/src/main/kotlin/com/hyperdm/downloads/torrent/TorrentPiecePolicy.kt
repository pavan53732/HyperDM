package com.hyperdm.downloads.torrent

/**
 * Pure-Kotlin piece and file priority policy for the real torrent engine (W11-02; catalog
 * 2.10.4 file selection, 2.10.5 live per-file priority, 2.10.6 first/last piece priority,
 * 2.10.12 sequential mode).
 *
 * This file never imports an engine type: [TorrentEngineAdapter] translates the plans computed
 * here into the engine's own priority enums, and [TorrentBoundaryPriorityPolicy] supplies the
 * 2.10.6 inputs. Everything is deterministic: the same inputs always produce the same plan in
 * the same ascending order, so the engine is never handed a reshuffled priority list.
 */

/**
 * One torrent file placed on the torrent's byte axis with the priority it was given.
 *
 * [startByte] is the file's offset from the start of the torrent payload. The engine adapter
 * fills it from the engine's file storage (which accounts for pad files); the pure
 * [TorrentPiecePolicy.contiguousSpans] helper derives the same layout from file sizes alone for
 * torrents without pad files.
 */
data class TorrentFileSpan(
    val fileIndex: Int,
    val startByte: Long,
    val sizeBytes: Long,
    val priority: TorrentPriority,
) {
    init {
        require(fileIndex >= 0) { "File index must not be negative" }
        require(startByte >= 0L) { "File offset must not be negative" }
        require(sizeBytes >= 0L) { "File size must not be negative" }
    }

    /** Offset just past the file's last byte. */
    val endByteExclusive: Long get() = startByte + sizeBytes

    val isEmpty: Boolean get() = sizeBytes == 0L

    /** True when the file's priority asks the engine to download it. */
    val isSelected: Boolean get() = priority != TorrentPriority.SKIP
}

/**
 * Deterministic per-piece priority plan for one torrent.
 *
 * [piecePriorities] has exactly [pieceCount] entries in ascending piece order. A piece is
 * [TorrentPriority.SKIP] when no selected file touches it; otherwise it carries the highest
 * priority any selected file overlapping it requested, raised to the boundary priority when
 * 2.10.6 targets it.
 *
 * [boundaryPieceIndices] lists, in ascending order, the boundary-targeted pieces that are part
 * of the selected data. A boundary target that only covers skipped files is left at
 * [TorrentPriority.SKIP] and is not listed here: first/last piece priority must never widen the
 * user's file selection.
 */
data class TorrentPiecePlan(
    val pieceCount: Int,
    val pieceSizeBytes: Long,
    val sequential: Boolean,
    val piecePriorities: List<TorrentPriority>,
    val boundaryPieceIndices: Set<Int>,
) {
    init {
        require(pieceCount >= 0) { "Piece count must not be negative" }
        require(pieceSizeBytes >= 0L) { "Piece size must not be negative" }
        require(pieceCount == 0 || pieceSizeBytes > 0L) {
            "A torrent with pieces must have a positive piece size"
        }
        require(piecePriorities.size == pieceCount) {
            "A plan needs one priority per piece"
        }
        require(boundaryPieceIndices.all { it in 0 until pieceCount }) {
            "Boundary piece indices must stay inside the piece range"
        }
    }

    val hasPieces: Boolean get() = pieceCount > 0

    /** Number of pieces the engine is asked to download. */
    val selectedPieceCount: Int get() = piecePriorities.count { it != TorrentPriority.SKIP }

    /** Priority of [pieceIndex]; throws when the index is outside the plan. */
    fun priorityOf(pieceIndex: Int): TorrentPriority {
        require(pieceIndex in 0 until pieceCount) { "Piece index out of range: $pieceIndex" }
        return piecePriorities[pieceIndex]
    }

    /** Ascending piece index to priority, for the engine's priority array. */
    fun priorityMap(): Map<Int, TorrentPriority> {
        val map = LinkedHashMap<Int, TorrentPriority>(pieceCount)
        piecePriorities.forEachIndexed { index, priority -> map[index] = priority }
        return map
    }
}

/**
 * Pure policy turning HyperDM models into per-file and per-piece priorities.
 *
 * Ranking: `SKIP < LOW < NORMAL < HIGH < MAXIMUM`. Two rules are deliberately conservative:
 * - A piece shared by a skipped file and a selected file follows the selected file.
 * - A piece no selected file touches stays skipped even when 2.10.6 targets it.
 */
object TorrentPiecePolicy {

    /** Position of [priority] on the `SKIP < LOW < NORMAL < HIGH < MAXIMUM` scale. */
    fun rank(priority: TorrentPriority): Int = when (priority) {
        TorrentPriority.SKIP -> 0
        TorrentPriority.LOW -> 1
        TorrentPriority.NORMAL -> 2
        TorrentPriority.HIGH -> 3
        TorrentPriority.MAXIMUM -> 4
    }

    private fun stronger(current: TorrentPriority, candidate: TorrentPriority): TorrentPriority =
        if (rank(candidate) > rank(current)) candidate else current

    /**
     * Maps [priority] onto the engine-neutral `0..7` numeric priority scale used by
     * libtorrent's download priorities: `0` means "do not download", `4` is the library's
     * default priority, and higher numbers are stronger. The mapping is strictly
     * order-preserving on `SKIP < LOW < NORMAL < HIGH < MAXIMUM` and round-trips through
     * [priorityForEngineValue]. No engine type is referenced here; the adapter converts the
     * number to the engine's own enum.
     */
    fun enginePriorityValue(priority: TorrentPriority): Int = when (priority) {
        TorrentPriority.SKIP -> 0
        TorrentPriority.LOW -> 2
        TorrentPriority.NORMAL -> 4
        TorrentPriority.HIGH -> 6
        TorrentPriority.MAXIMUM -> 7
    }

    /** Inverse of [enginePriorityValue]; out-of-range engine values clamp to the nearest end. */
    fun priorityForEngineValue(value: Int): TorrentPriority = when {
        value <= 0 -> TorrentPriority.SKIP
        value <= 3 -> TorrentPriority.LOW
        value == 4 -> TorrentPriority.NORMAL
        value <= 6 -> TorrentPriority.HIGH
        else -> TorrentPriority.MAXIMUM
    }

    /**
     * Places [files] back to back in ascending index order, starting at byte 0. Exact for
     * torrents without pad files; prefer [spansWithOffsets] when the engine reports offsets.
     */
    fun contiguousSpans(files: List<TorrentFileEntry>): List<TorrentFileSpan> {
        var offset = 0L
        val spans = ArrayList<TorrentFileSpan>(files.size)
        for (file in files.sortedBy { it.index }) {
            spans.add(TorrentFileSpan(file.index, offset, file.sizeBytes, file.priority))
            offset += file.sizeBytes
        }
        return spans
    }

    /**
     * Places [files] at the byte offsets reported by the engine in [offsets]. Files missing
     * from [offsets] fall back to the contiguous layout so a partially reported storage never
     * collapses the whole plan.
     */
    fun spansWithOffsets(
        files: List<TorrentFileEntry>,
        offsets: Map<Int, Long>,
    ): List<TorrentFileSpan> {
        val contiguous = contiguousSpans(files).associateBy { it.fileIndex }
        return files.sortedBy { it.index }.map { file ->
            val known = contiguous.getValue(file.index)
            val start = offsets[file.index]?.takeIf { it >= 0L } ?: known.startByte
            TorrentFileSpan(file.index, start, file.sizeBytes, file.priority)
        }
    }

    /**
     * Builds the per-piece plan for [pieceCount] pieces of [pieceSizeBytes] bytes.
     *
     * [boundary] supplies the 2.10.6 first/last piece targets; [sequential] is carried into the
     * plan so the adapter can set the engine's sequential flag (2.10.12) from the same value.
     */
    fun plan(
        pieceCount: Int,
        pieceSizeBytes: Long,
        spans: List<TorrentFileSpan>,
        boundary: TorrentBoundaryPriorityPolicy = TorrentBoundaryPriorityPolicy(),
        sequential: Boolean = false,
    ): TorrentPiecePlan {
        require(pieceCount >= 0) { "Piece count must not be negative" }
        require(pieceSizeBytes >= 0L) { "Piece size must not be negative" }
        require(pieceCount == 0 || pieceSizeBytes > 0L) {
            "A torrent with pieces must have a positive piece size"
        }
        val priorities = MutableList(pieceCount) { TorrentPriority.SKIP }
        if (pieceCount > 0) {
            for (span in spans) {
                if (span.isEmpty || !span.isSelected) continue
                val firstPiece = span.startByte / pieceSizeBytes
                if (firstPiece >= pieceCount) continue
                val lastPiece = (span.endByteExclusive - 1L) / pieceSizeBytes
                val from = firstPiece.toInt().coerceAtLeast(0)
                val to = lastPiece.coerceAtMost(pieceCount - 1L).toInt()
                for (piece in from..to) {
                    priorities[piece] = stronger(priorities[piece], span.priority)
                }
            }
        }
        val boundaryIndices = sortedSetOf<Int>()
        for (piece in boundary.prioritizedPieceIndices(pieceCount)) {
            val current = priorities[piece]
            if (current == TorrentPriority.SKIP) continue
            priorities[piece] = stronger(current, boundary.priority)
            boundaryIndices.add(piece)
        }
        return TorrentPiecePlan(
            pieceCount = pieceCount,
            pieceSizeBytes = pieceSizeBytes,
            sequential = sequential,
            piecePriorities = priorities.toList(),
            boundaryPieceIndices = boundaryIndices,
        )
    }

    /**
     * Convenience overload for [TorrentFileEntry] lists: applies [TorrentFileEntry.priority]
     * (pass files that already carry updated priorities, e.g. from [applyFilePriorities]) and
     * lays them out with [offsets] when the engine reported them, else contiguously.
     */
    fun plan(
        files: List<TorrentFileEntry>,
        pieceCount: Int,
        pieceSizeBytes: Long,
        boundary: TorrentBoundaryPriorityPolicy = TorrentBoundaryPriorityPolicy(),
        sequential: Boolean = false,
        offsets: Map<Int, Long>? = null,
    ): TorrentPiecePlan {
        val spans = if (offsets == null) contiguousSpans(files) else spansWithOffsets(files, offsets)
        return plan(pieceCount, pieceSizeBytes, spans, boundary, sequential)
    }

    /**
     * Returns [TorrentError] `INVALID_FILE_INDEX` when [priorities] names a negative index or an
     * index not present in [files]; null when every key can be applied.
     */
    fun validateFilePriorities(
        files: List<TorrentFileEntry>,
        priorities: Map<Int, TorrentPriority>,
    ): TorrentError? {
        val known = files.mapTo(HashSet()) { it.index }
        if (priorities.keys.any { it < 0 || it !in known }) {
            return TorrentError(
                TorrentErrorCode.INVALID_FILE_INDEX,
                "The selected file does not exist.",
            )
        }
        return null
    }

    /**
     * Applies [priorities] to [files]. Indices missing from [priorities] keep their current
     * priority; the input order is preserved. Call [validateFilePriorities] first when the
     * indices come from untrusted input.
     */
    fun applyFilePriorities(
        files: List<TorrentFileEntry>,
        priorities: Map<Int, TorrentPriority>,
    ): List<TorrentFileEntry> = files.map { file ->
        val next = priorities[file.index]
        if (next == null || next == file.priority) file else file.copy(priority = next)
    }

    /** Deterministic ascending order of a priority map, for stable engine calls and tests. */
    fun orderedPriorities(priorities: Map<Int, TorrentPriority>): List<Pair<Int, TorrentPriority>> =
        priorities.entries.sortedBy { it.key }.map { it.key to it.value }
}

/**
 * Deterministic job queue order for `TorrentEngine.observeJobs`: ascending
 * [TorrentJobState.addedAt], then ascending [TorrentJobState.id].
 */
object TorrentJobOrder {
    private val comparator: Comparator<TorrentJobState> =
        compareBy<TorrentJobState> { it.addedAt }.thenBy { it.id }

    fun sorted(jobs: List<TorrentJobState>): List<TorrentJobState> = jobs.sortedWith(comparator)
}
