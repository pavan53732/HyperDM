package com.hyperdm.downloads.torrent

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Scoped "remove with files" for torrent jobs (catalog 2.10.11) and leftover `.parts` cleanup
 * (catalog 2.10.12).
 *
 * The scoper computes — from a [TorrentJobState]'s file list — the exact set of files that a
 * torrent job owns inside its save folder, validates every path against [TorrentPathPolicy]
 * plus stricter alias/reserved-name guards, and returns a dry-run [TorrentFileRemovalPlan].
 * [execute] applies that plan and reports one typed [TorrentFileRemovalOutcome] per planned
 * action. It never deletes sibling files, never deletes the save folder itself, never
 * follows a symbolic link or reparse point out of the save folder, and never touches
 * anything outside the save folder.
 *
 * Ownership rules:
 * - Only files of selected [TorrentFileEntry] items are owned. Entries set to
 *   [TorrentPriority.SKIP] are never fetched by the job, so a file that already exists at a
 *   skipped path belongs to the user and is left alone unless [plan] is called with
 *   `includeDeselected = true`.
 * - For each owned file the engine adapter (W11-02) may keep in-progress data in the
 *   sidecar `<file path>.parts` (`PARTIAL_SUFFIX`), either as one regular file or as a
 *   directory that holds only regular files and sub-directories. Those sidecars are owned
 *   by the torrent and are removed with it. A sidecar directory containing a symbolic link
 *   or a special file is refused as a whole.
 * - Directories strictly below the save folder that are ancestors of removed files or
 *   sidecars are removed only when they are empty after the removals. The save folder
 *   itself is never a removal target, so sibling files in it always survive.
 *
 * All functions perform blocking filesystem work; call them from an I/O dispatcher, not
 * from the main thread. Reports carry torrent-relative paths only; callers must not log the
 * absolute save-folder path.
 */
object TorrentFileScoper {
    /** Sidecar suffix for in-progress data kept next to a torrent file inside its save folder. */
    const val PARTIAL_SUFFIX: String = ".parts"

    private const val MAX_RELATIVE_PATH_LENGTH = 1024
    private const val MAX_SEGMENT_LENGTH = 255

    private val WINDOWS_RESERVED_NAMES: Set<String> = buildSet {
        add("CON")
        add("PRN")
        add("AUX")
        add("NUL")
        for (digit in 1..9) {
            add("COM$digit")
            add("LPT$digit")
        }
    }

    /**
     * Builds a dry-run removal plan for one torrent job. [saveRoot] is the resolved local
     * folder that corresponds to [TorrentJobState.saveDirectory]; the scoper never derives a
     * filesystem path from the app-local `saveDirectory` identifier itself.
     *
     * Nothing is modified. Missing files and directories are tolerated and reported as
     * skipped actions; unsafe or escaping paths are reported as refused actions.
     */
    fun plan(
        job: TorrentJobState,
        saveRoot: Path,
        includeDeselected: Boolean = false,
        partialSuffix: String = PARTIAL_SUFFIX,
    ): TorrentFileRemovalPlan {
        requireSafeSuffix(partialSuffix)
        val paths = job.files
            .filter { includeDeselected || it.isSelected }
            .map { it.path }
        return buildPlan(saveRoot, paths, includePartialSidecars = true, partialSuffix = partialSuffix)
    }

    /**
     * Lower-level dry-run entry point for raw torrent-relative paths (for example the path
     * list an engine reports before a [TorrentJobState] snapshot exists). Every path is
     * validated as untrusted input before any filesystem inspection.
     */
    fun planForPaths(
        saveRoot: Path,
        relativePaths: Iterable<String>,
        includePartialSidecars: Boolean = true,
        partialSuffix: String = PARTIAL_SUFFIX,
    ): TorrentFileRemovalPlan {
        requireSafeSuffix(partialSuffix)
        return buildPlan(saveRoot, relativePaths.toList(), includePartialSidecars, partialSuffix)
    }

    /**
     * Executes [plan]. Actions are processed in plan order; [isCancelled] is consulted before
     * each action so a cancelled removal stops between files and reports the unprocessed
     * actions in [TorrentFileRemovalReport.remaining]. Every target is re-validated against
     * the live filesystem (save folder identity, ancestor links, target links) immediately
     * before it is removed; a failure never propagates as an exception.
     */
    fun execute(
        plan: TorrentFileRemovalPlan,
        isCancelled: () -> Boolean = { false },
    ): TorrentFileRemovalReport {
        val outcomes = ArrayList<TorrentFileRemovalOutcome>(plan.actions.size)
        var cancelled = false
        var index = 0
        var live: LiveRoot? = null
        while (index < plan.actions.size) {
            if (isCancelled()) {
                cancelled = true
                break
            }
            val action = plan.actions[index]
            val outcome = when (action) {
                is TorrentFileRemovalAction.Skip ->
                    TorrentFileRemovalOutcome.Skipped(action.relativePath, action.reason)
                is TorrentFileRemovalAction.Refuse ->
                    TorrentFileRemovalOutcome.Refused(action.relativePath, action.reason)
                is TorrentFileRemovalAction.DeleteFile -> {
                    if (live == null) live = resolveLiveRoot(plan)
                    deleteFile(live, action)
                }
                is TorrentFileRemovalAction.RemoveEmptyDirectory -> {
                    if (live == null) live = resolveLiveRoot(plan)
                    removeEmptyDirectory(live, action.relativePath)
                }
            }
            outcomes.add(outcome)
            index++
        }
        val remaining = if (cancelled) plan.actions.subList(index, plan.actions.size).toList() else emptyList()
        return TorrentFileRemovalReport(outcomes = outcomes.toList(), cancelled = cancelled, remaining = remaining)
    }

    /** Convenience for `execute(plan(job, saveRoot, ...), isCancelled)`. */
    fun remove(
        job: TorrentJobState,
        saveRoot: Path,
        includeDeselected: Boolean = false,
        partialSuffix: String = PARTIAL_SUFFIX,
        isCancelled: () -> Boolean = { false },
    ): TorrentFileRemovalReport =
        execute(plan(job, saveRoot, includeDeselected, partialSuffix), isCancelled)

    /**
     * True when [path] may be resolved inside a save folder. Extends
     * [TorrentPathPolicy.isSafeRelative] with guards for names that alias other files or
     * cannot be addressed safely on common filesystems (NTFS alternate data streams, `:`,
     * control characters, trailing dots or spaces, Windows reserved device names, and
     * oversized segments).
     */
    internal fun isSafeScopedPath(path: String): Boolean {
        if (!TorrentPathPolicy.isSafeRelative(path)) return false
        if (path.length > MAX_RELATIVE_PATH_LENGTH) return false
        for (segment in path.split('/')) {
            if (segment.length > MAX_SEGMENT_LENGTH) return false
            if (segment.endsWith(".") || segment.endsWith(" ")) return false
            if (':' in segment) return false
            if (segment.any { it.isISOControl() }) return false
            if (isReservedDeviceName(segment)) return false
        }
        return true
    }

    private fun requireSafeSuffix(partialSuffix: String) {
        require(partialSuffix.isNotEmpty()) { "Partial suffix must not be empty" }
        require('/' !in partialSuffix && '\\' !in partialSuffix && '\u0000' !in partialSuffix) {
            "Partial suffix must be a single safe file suffix"
        }
        require(!partialSuffix.endsWith(".") && !partialSuffix.endsWith(" ")) {
            "Partial suffix must not end with a dot or space"
        }
    }

    private fun isReservedDeviceName(segment: String): Boolean {
        val base = segment.substringBefore('.').trimEnd(' ').uppercase()
        return base in WINDOWS_RESERVED_NAMES
    }

    private fun mergeTarget(
        targets: LinkedHashMap<String, TorrentOwnedFileKind>,
        relativePath: String,
        kind: TorrentOwnedFileKind,
    ) {
        val existing = targets[relativePath]
        if (existing == null || (existing == TorrentOwnedFileKind.PARTIAL_FILE && kind == TorrentOwnedFileKind.TORRENT_FILE)) {
            targets[relativePath] = kind
        }
    }

    private fun buildPlan(
        saveRoot: Path,
        rawPaths: List<String>,
        includePartialSidecars: Boolean,
        partialSuffix: String,
    ): TorrentFileRemovalPlan {
        val normalizedRoot = try {
            saveRoot.toAbsolutePath().normalize()
        } catch (_: InvalidPathException) {
            saveRoot
        }
        val canonicalRoot = canonicalDirectoryOrNull(normalizedRoot)

        val invalidActions = ArrayList<TorrentFileRemovalAction>()
        val targets = LinkedHashMap<String, TorrentOwnedFileKind>()
        val seenRaw = HashSet<String>()
        for (raw in rawPaths) {
            if (!seenRaw.add(raw)) continue
            if (!isSafeScopedPath(raw)) {
                invalidActions.add(TorrentFileRemovalAction.Refuse(raw, TorrentFileRefusalReason.UNSAFE_RELATIVE_PATH))
                continue
            }
            mergeTarget(targets, raw, TorrentOwnedFileKind.TORRENT_FILE)
            if (includePartialSidecars) {
                val sidecar = raw + partialSuffix
                if (isSafeScopedPath(sidecar)) {
                    mergeTarget(targets, sidecar, TorrentOwnedFileKind.PARTIAL_FILE)
                } else {
                    invalidActions.add(
                        TorrentFileRemovalAction.Refuse(sidecar, TorrentFileRefusalReason.UNSAFE_RELATIVE_PATH),
                    )
                }
            }
        }

        val classified = ArrayList<TorrentFileRemovalAction>()
        if (canonicalRoot == null) {
            for (relativePath in targets.keys.sorted()) {
                classified.add(
                    TorrentFileRemovalAction.Refuse(relativePath, TorrentFileRefusalReason.SAVE_ROOT_UNAVAILABLE),
                )
            }
            return TorrentFileRemovalPlan(
                saveRoot = normalizedRoot,
                canonicalRoot = null,
                actions = (invalidActions + classified).toList(),
            )
        }

        for (relativePath in targets.keys.sorted()) {
            val kind = targets.getValue(relativePath)
            classified.addAll(planTarget(canonicalRoot, relativePath, kind))
        }

        val pruneCandidates = LinkedHashSet<String>()
        val alreadyPruned = HashSet<String>()
        for (action in classified) {
            when (action) {
                is TorrentFileRemovalAction.DeleteFile -> pruneCandidates.addAll(ancestorDirectories(action.relativePath))
                is TorrentFileRemovalAction.RemoveEmptyDirectory -> {
                    alreadyPruned.add(action.relativePath)
                    pruneCandidates.addAll(ancestorDirectories(action.relativePath))
                }
                else -> Unit
            }
        }
        pruneCandidates.removeAll(alreadyPruned)
        val pruneActions = pruneCandidates
            .sortedWith(compareByDescending<String> { depthOf(it) }.thenByDescending { it })
            .map { TorrentFileRemovalAction.RemoveEmptyDirectory(it) }

        return TorrentFileRemovalPlan(
            saveRoot = normalizedRoot,
            canonicalRoot = canonicalRoot,
            actions = (invalidActions + classified + pruneActions).toList(),
        )
    }

    private fun planTarget(
        root: Path,
        relativePath: String,
        kind: TorrentOwnedFileKind,
    ): List<TorrentFileRemovalAction> {
        return when (val state = inspectPath(root, relativePath)) {
            is PathState.Refused -> listOf(TorrentFileRemovalAction.Refuse(relativePath, state.reason))
            is PathState.Skipped -> listOf(TorrentFileRemovalAction.Skip(relativePath, state.reason))
            PathState.RegularFile -> listOf(TorrentFileRemovalAction.DeleteFile(relativePath, kind))
            PathState.Directory ->
                if (kind == TorrentOwnedFileKind.PARTIAL_FILE) {
                    planPartialDirectory(root, relativePath)
                } else {
                    listOf(TorrentFileRemovalAction.Skip(relativePath, TorrentFileSkipReason.NOT_A_REGULAR_FILE))
                }
        }
    }

    /**
     * A `.parts` sidecar directory is owned by the torrent only while it contains nothing
     * but regular files and real sub-directories. Any symbolic link, special file or
     * unreadable entry refuses the whole sidecar so nothing inside it is removed.
     */
    private fun planPartialDirectory(root: Path, relativePath: String): List<TorrentFileRemovalAction> {
        val sidecar = root.resolve(relativePath).normalize()
        val filePaths = ArrayList<String>()
        val directoryPaths = ArrayList<String>()
        var symbolicLinkFound = false
        var unsupportedEntryFound = false
        try {
            Files.walkFileTree(
                sidecar,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isSymbolicLink) {
                            symbolicLinkFound = true
                            return FileVisitResult.TERMINATE
                        }
                        if (dir != sidecar) directoryPaths.add(toRelative(root, dir))
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isSymbolicLink) {
                            symbolicLinkFound = true
                            return FileVisitResult.TERMINATE
                        }
                        if (!attrs.isRegularFile) {
                            unsupportedEntryFound = true
                            return FileVisitResult.TERMINATE
                        }
                        filePaths.add(toRelative(root, file))
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                        unsupportedEntryFound = true
                        return FileVisitResult.TERMINATE
                    }
                },
            )
        } catch (_: IOException) {
            unsupportedEntryFound = true
        } catch (_: SecurityException) {
            return listOf(TorrentFileRemovalAction.Refuse(relativePath, TorrentFileRefusalReason.PERMISSION_DENIED))
        }

        if (symbolicLinkFound) {
            return listOf(TorrentFileRemovalAction.Refuse(relativePath, TorrentFileRefusalReason.SYMLINK_ESCAPE))
        }
        if (unsupportedEntryFound) {
            return listOf(TorrentFileRemovalAction.Skip(relativePath, TorrentFileSkipReason.NOT_A_REGULAR_FILE))
        }

        val actions = ArrayList<TorrentFileRemovalAction>()
        for (file in filePaths.sorted()) {
            actions.add(TorrentFileRemovalAction.DeleteFile(file, TorrentOwnedFileKind.PARTIAL_FILE))
        }
        val directories = (directoryPaths + relativePath)
            .distinct()
            .sortedWith(compareByDescending<String> { depthOf(it) }.thenByDescending { it })
        for (directory in directories) {
            actions.add(TorrentFileRemovalAction.RemoveEmptyDirectory(directory))
        }
        return actions
    }

    private sealed interface PathState {
        data class Refused(val reason: TorrentFileRefusalReason) : PathState
        data class Skipped(val reason: TorrentFileSkipReason) : PathState
        data object RegularFile : PathState
        data object Directory : PathState
    }

    /**
     * Inspects one relative path inside [root] without following links. [root] must already
     * be the canonical (real) save folder.
     */
    private fun inspectPath(root: Path, relativePath: String): PathState {
        if (!isSafeScopedPath(relativePath)) return PathState.Refused(TorrentFileRefusalReason.UNSAFE_RELATIVE_PATH)
        val target = resolveInside(root, relativePath)
            ?: return PathState.Refused(TorrentFileRefusalReason.OUTSIDE_SAVE_ROOT)
        ancestorBlocker(root, target, relativePath)?.let { return it }

        val exists = try {
            Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        } catch (_: SecurityException) {
            return PathState.Refused(TorrentFileRefusalReason.PERMISSION_DENIED)
        }
        if (!exists) return PathState.Skipped(TorrentFileSkipReason.NOT_FOUND)

        val isLink = try {
            Files.isSymbolicLink(target)
        } catch (_: SecurityException) {
            return PathState.Refused(TorrentFileRefusalReason.PERMISSION_DENIED)
        }
        if (isLink) return PathState.Refused(TorrentFileRefusalReason.SYMLINK_ESCAPE)

        return try {
            when {
                Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) -> PathState.Directory
                Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) -> PathState.RegularFile
                else -> PathState.Skipped(TorrentFileSkipReason.NOT_A_REGULAR_FILE)
            }
        } catch (_: SecurityException) {
            PathState.Refused(TorrentFileRefusalReason.PERMISSION_DENIED)
        }
    }

    /**
     * Resolves a validated relative path inside [root], checking the lexical containment
     * guard. Returns null when the resolved path would be the root itself or outside it.
     */
    private fun resolveInside(root: Path, relativePath: String): Path? {
        val target = try {
            root.resolve(relativePath).normalize()
        } catch (_: InvalidPathException) {
            return null
        }
        if (target == root || !target.startsWith(root)) return null
        return target
    }

    /**
     * Verifies that every directory between [root] and [target] exists as a real directory
     * (not a symbolic link, junction or mount point that resolves outside [root]). Returns
     * the blocking state, or null when the ancestor chain is safe.
     */
    private fun ancestorBlocker(root: Path, target: Path, relativePath: String): PathState? {
        val relative = root.relativize(target)
        val segmentCount = relative.nameCount
        if (segmentCount <= 1) return null
        var current = root
        for (index in 0 until segmentCount - 1) {
            current = current.resolve(relative.getName(index).toString())
            val exists = try {
                Files.exists(current, LinkOption.NOFOLLOW_LINKS)
            } catch (_: SecurityException) {
                return PathState.Refused(TorrentFileRefusalReason.PERMISSION_DENIED)
            }
            if (!exists) return PathState.Skipped(TorrentFileSkipReason.NOT_FOUND)
            val isLink = try {
                Files.isSymbolicLink(current)
            } catch (_: SecurityException) {
                return PathState.Refused(TorrentFileRefusalReason.PERMISSION_DENIED)
            }
            if (isLink) return PathState.Refused(TorrentFileRefusalReason.SYMLINK_ESCAPE)
            val isDirectory = try {
                Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)
            } catch (_: SecurityException) {
                return PathState.Refused(TorrentFileRefusalReason.PERMISSION_DENIED)
            }
            if (!isDirectory) return PathState.Skipped(TorrentFileSkipReason.NOT_FOUND)
            val real = try {
                current.toRealPath()
            } catch (_: IOException) {
                return PathState.Skipped(TorrentFileSkipReason.NOT_FOUND)
            } catch (_: SecurityException) {
                return PathState.Refused(TorrentFileRefusalReason.PERMISSION_DENIED)
            }
            if (real == root || !real.startsWith(root)) {
                return PathState.Refused(TorrentFileRefusalReason.SYMLINK_ESCAPE)
            }
        }
        return null
    }

    private sealed interface LiveRoot {
        data class Ready(val root: Path) : LiveRoot
        data class Unavailable(val reason: TorrentFileRefusalReason) : LiveRoot
    }

    /**
     * Re-resolves the save folder at execution time. The folder must still exist, still be a
     * directory, and resolve to the same real directory the plan was computed against; a
     * swapped folder or link is refused instead of deleting somewhere unexpected.
     */
    private fun resolveLiveRoot(plan: TorrentFileRemovalPlan): LiveRoot {
        val expected = plan.canonicalRoot ?: return LiveRoot.Unavailable(TorrentFileRefusalReason.SAVE_ROOT_UNAVAILABLE)
        val probe = try {
            plan.saveRoot.toAbsolutePath().normalize()
        } catch (_: InvalidPathException) {
            return LiveRoot.Unavailable(TorrentFileRefusalReason.SAVE_ROOT_UNAVAILABLE)
        }
        return try {
            if (!Files.isDirectory(probe)) {
                LiveRoot.Unavailable(TorrentFileRefusalReason.SAVE_ROOT_UNAVAILABLE)
            } else {
                val real = probe.toRealPath()
                when {
                    real != expected -> LiveRoot.Unavailable(TorrentFileRefusalReason.SAVE_ROOT_CHANGED)
                    !Files.isDirectory(real) -> LiveRoot.Unavailable(TorrentFileRefusalReason.SAVE_ROOT_UNAVAILABLE)
                    else -> LiveRoot.Ready(real)
                }
            }
        } catch (_: IOException) {
            LiveRoot.Unavailable(TorrentFileRefusalReason.SAVE_ROOT_UNAVAILABLE)
        } catch (_: SecurityException) {
            LiveRoot.Unavailable(TorrentFileRefusalReason.PERMISSION_DENIED)
        }
    }

    private fun deleteFile(
        live: LiveRoot,
        action: TorrentFileRemovalAction.DeleteFile,
    ): TorrentFileRemovalOutcome {
        if (live !is LiveRoot.Ready) {
            val reason = (live as LiveRoot.Unavailable).reason
            return TorrentFileRemovalOutcome.Refused(action.relativePath, reason)
        }
        val root = live.root
        return when (val state = inspectPath(root, action.relativePath)) {
            is PathState.Refused -> TorrentFileRemovalOutcome.Refused(action.relativePath, state.reason)
            is PathState.Skipped -> TorrentFileRemovalOutcome.Skipped(action.relativePath, state.reason)
            PathState.Directory ->
                TorrentFileRemovalOutcome.Skipped(action.relativePath, TorrentFileSkipReason.NOT_A_REGULAR_FILE)
            PathState.RegularFile -> {
                val target = resolveInside(root, action.relativePath)
                if (target == null) {
                    TorrentFileRemovalOutcome.Refused(
                        action.relativePath,
                        TorrentFileRefusalReason.OUTSIDE_SAVE_ROOT,
                    )
                } else {
                    try {
                        Files.delete(target)
                        TorrentFileRemovalOutcome.Removed(action.relativePath, action.kind)
                    } catch (_: NoSuchFileException) {
                        TorrentFileRemovalOutcome.Skipped(action.relativePath, TorrentFileSkipReason.NOT_FOUND)
                    } catch (_: DirectoryNotEmptyException) {
                        TorrentFileRemovalOutcome.Skipped(
                            action.relativePath,
                            TorrentFileSkipReason.NOT_A_REGULAR_FILE,
                        )
                    } catch (_: AccessDeniedException) {
                        TorrentFileRemovalOutcome.Failed(action.relativePath, removalPermissionError())
                    } catch (_: SecurityException) {
                        TorrentFileRemovalOutcome.Failed(action.relativePath, removalPermissionError())
                    } catch (_: IOException) {
                        TorrentFileRemovalOutcome.Failed(action.relativePath, removalStorageError())
                    }
                }
            }
        }
    }

    private fun removeEmptyDirectory(live: LiveRoot, relativePath: String): TorrentFileRemovalOutcome {
        if (live !is LiveRoot.Ready) {
            val reason = (live as LiveRoot.Unavailable).reason
            return TorrentFileRemovalOutcome.Refused(relativePath, reason)
        }
        val root = live.root
        return when (val state = inspectPath(root, relativePath)) {
            is PathState.Refused -> TorrentFileRemovalOutcome.Refused(relativePath, state.reason)
            is PathState.Skipped -> TorrentFileRemovalOutcome.Skipped(relativePath, state.reason)
            PathState.RegularFile ->
                TorrentFileRemovalOutcome.Skipped(relativePath, TorrentFileSkipReason.NOT_A_REGULAR_FILE)
            PathState.Directory -> {
                val target = resolveInside(root, relativePath)
                if (target == null) {
                    TorrentFileRemovalOutcome.Refused(relativePath, TorrentFileRefusalReason.OUTSIDE_SAVE_ROOT)
                } else {
                    try {
                        Files.delete(target)
                        TorrentFileRemovalOutcome.RemovedDirectory(relativePath)
                    } catch (_: DirectoryNotEmptyException) {
                        TorrentFileRemovalOutcome.Skipped(relativePath, TorrentFileSkipReason.DIRECTORY_NOT_EMPTY)
                    } catch (_: NoSuchFileException) {
                        TorrentFileRemovalOutcome.Skipped(relativePath, TorrentFileSkipReason.NOT_FOUND)
                    } catch (_: AccessDeniedException) {
                        TorrentFileRemovalOutcome.Failed(relativePath, removalPermissionError())
                    } catch (_: SecurityException) {
                        TorrentFileRemovalOutcome.Failed(relativePath, removalPermissionError())
                    } catch (_: IOException) {
                        TorrentFileRemovalOutcome.Failed(relativePath, removalStorageError())
                    }
                }
            }
        }
    }

    private fun removalPermissionError(): TorrentError =
        TorrentError(TorrentErrorCode.PERMISSION_DENIED, "The torrent file could not be removed.")

    private fun removalStorageError(): TorrentError =
        TorrentError(TorrentErrorCode.STORAGE_ERROR, "The torrent file could not be removed.", retryable = true)

    private fun canonicalDirectoryOrNull(path: Path): Path? {
        return try {
            if (!Files.isDirectory(path)) null else path.toRealPath()
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: InvalidPathException) {
            null
        }
    }

    private fun ancestorDirectories(relativePath: String): List<String> {
        val segments = relativePath.split('/')
        if (segments.size <= 1) return emptyList()
        val result = ArrayList<String>(segments.size - 1)
        var current = ""
        for (index in 0 until segments.size - 1) {
            current = if (index == 0) segments[index] else "$current/${segments[index]}"
            result.add(current)
        }
        return result
    }

    private fun depthOf(relativePath: String): Int = relativePath.count { it == '/' } + 1

    private fun toRelative(root: Path, path: Path): String = root.relativize(path).joinToString("/")
}

/** What an owned torrent file is inside the save folder. */
enum class TorrentOwnedFileKind {
    /** A file listed by the torrent's metainfo for a selected torrent file entry. */
    TORRENT_FILE,

    /** A `.parts` sidecar (a file or a directory of partial files) holding in-progress data. */
    PARTIAL_FILE,
}

/** Why an owned path was left in place without error. */
enum class TorrentFileSkipReason {
    /** Nothing exists at the path (already removed, or never written). */
    NOT_FOUND,

    /** A directory or special file occupies the path of an owned file or sidecar child. */
    NOT_A_REGULAR_FILE,

    /** An empty-directory prune was skipped because the directory still holds other entries. */
    DIRECTORY_NOT_EMPTY,
}

/** Why a planned removal was refused by policy before touching the filesystem. */
enum class TorrentFileRefusalReason {
    /** The relative path is absolute, has a drive letter, backslash, NUL, traversal or alias. */
    UNSAFE_RELATIVE_PATH,

    /** The resolved path is the save folder itself or lies outside it. */
    OUTSIDE_SAVE_ROOT,

    /** The target or one of its parent directories is a symbolic link / reparse point. */
    SYMLINK_ESCAPE,

    /** The save folder does not exist or is not a directory. */
    SAVE_ROOT_UNAVAILABLE,

    /** The save folder resolved to a different real directory than the plan was built for. */
    SAVE_ROOT_CHANGED,

    /** The filesystem denied access while inspecting the path. */
    PERMISSION_DENIED,
}

/** One step of a dry-run scoped removal plan. */
sealed interface TorrentFileRemovalAction {
    /** Torrent-relative path, `/` separated; never an absolute path. */
    val relativePath: String

    /** Remove one owned regular file. */
    data class DeleteFile(
        override val relativePath: String,
        val kind: TorrentOwnedFileKind,
    ) : TorrentFileRemovalAction

    /** Remove an owned directory, but only when it is empty at execution time. */
    data class RemoveEmptyDirectory(override val relativePath: String) : TorrentFileRemovalAction

    /** Leave the path untouched; reported with [reason]. */
    data class Skip(
        override val relativePath: String,
        val reason: TorrentFileSkipReason,
    ) : TorrentFileRemovalAction

    /** Refuse the path by policy; nothing is inspected further or removed. */
    data class Refuse(
        override val relativePath: String,
        val reason: TorrentFileRefusalReason,
    ) : TorrentFileRemovalAction
}

/**
 * Dry-run result of [TorrentFileScoper.plan] / [TorrentFileScoper.planForPaths]: exactly
 * which torrent-owned files would be deleted, which empty directories would be pruned,
 * and which paths would be skipped or refused. Executing the plan re-validates everything.
 */
data class TorrentFileRemovalPlan(
    /** Normalized absolute save folder the plan was computed for. Do not log it. */
    val saveRoot: Path,
    /** Real (link-free) save folder path, or null when the folder was unavailable at plan time. */
    val canonicalRoot: Path?,
    /** Ordered actions: refusals, per-target classification, then deepest-first directory prunes. */
    val actions: List<TorrentFileRemovalAction>,
) {
    val filesToDelete: List<TorrentFileRemovalAction.DeleteFile>
        get() = actions.filterIsInstance<TorrentFileRemovalAction.DeleteFile>()

    val directoriesToPrune: List<TorrentFileRemovalAction.RemoveEmptyDirectory>
        get() = actions.filterIsInstance<TorrentFileRemovalAction.RemoveEmptyDirectory>()

    val skipped: List<TorrentFileRemovalAction.Skip>
        get() = actions.filterIsInstance<TorrentFileRemovalAction.Skip>()

    val refused: List<TorrentFileRemovalAction.Refuse>
        get() = actions.filterIsInstance<TorrentFileRemovalAction.Refuse>()

    /** True when the plan contains at least one file deletion or directory prune. */
    val hasRemovals: Boolean
        get() = actions.any {
            it is TorrentFileRemovalAction.DeleteFile || it is TorrentFileRemovalAction.RemoveEmptyDirectory
        }
}

/** Typed outcome of one planned action. Torrent-relative paths only. */
sealed interface TorrentFileRemovalOutcome {
    val relativePath: String

    data class Removed(
        override val relativePath: String,
        val kind: TorrentOwnedFileKind,
    ) : TorrentFileRemovalOutcome

    data class RemovedDirectory(override val relativePath: String) : TorrentFileRemovalOutcome

    data class Skipped(
        override val relativePath: String,
        val reason: TorrentFileSkipReason,
    ) : TorrentFileRemovalOutcome

    data class Refused(
        override val relativePath: String,
        val reason: TorrentFileRefusalReason,
    ) : TorrentFileRemovalOutcome

    data class Failed(
        override val relativePath: String,
        val error: TorrentError,
    ) : TorrentFileRemovalOutcome
}

/** Result of executing a [TorrentFileRemovalPlan]. */
data class TorrentFileRemovalReport(
    /** One outcome per processed action, in plan order. */
    val outcomes: List<TorrentFileRemovalOutcome>,
    /** True when [isCancelled] stopped execution before every action was processed. */
    val cancelled: Boolean,
    /** Actions not processed because execution was cancelled; empty otherwise. */
    val remaining: List<TorrentFileRemovalAction>,
) {
    val removedFiles: List<TorrentFileRemovalOutcome.Removed>
        get() = outcomes.filterIsInstance<TorrentFileRemovalOutcome.Removed>()

    val removedDirectories: List<TorrentFileRemovalOutcome.RemovedDirectory>
        get() = outcomes.filterIsInstance<TorrentFileRemovalOutcome.RemovedDirectory>()

    val skipped: List<TorrentFileRemovalOutcome.Skipped>
        get() = outcomes.filterIsInstance<TorrentFileRemovalOutcome.Skipped>()

    val refused: List<TorrentFileRemovalOutcome.Refused>
        get() = outcomes.filterIsInstance<TorrentFileRemovalOutcome.Refused>()

    val failed: List<TorrentFileRemovalOutcome.Failed>
        get() = outcomes.filterIsInstance<TorrentFileRemovalOutcome.Failed>()

    val removedFileCount: Int get() = removedFiles.size
    val removedDirectoryCount: Int get() = removedDirectories.size
    val hasFailures: Boolean get() = failed.isNotEmpty()

    /** True when every planned action was processed and none ended in [TorrentFileRemovalOutcome.Failed]. */
    val isComplete: Boolean get() = !cancelled && remaining.isEmpty() && failed.isEmpty()
}
