package com.hyperdm.downloads.torrent

import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemNotFoundException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 2.10.7 auto-save of `.torrent` metainfo, implemented as the W11-01 [TorrentMetainfoSink].
 *
 * The sink writes only when [TorrentAutoSavePolicy.isActive] (off by default) and the policy
 * carries a non-blank folder. It uses plain `java.io` / `java.nio.file` so it runs unchanged
 * on the JVM and on Android API 26+. Names are sanitized by [TorrentAutoSaveNaming], writes
 * are atomic (temp file in the same folder, then rename), and every failure is returned as
 * [TorrentMetainfoSinkResult.Failed] — the torrent transfer itself is never affected.
 *
 * Folder resolution is pluggable through [TorrentAutoSaveDirectoryResolver]. The default
 * resolver understands `file:` URIs and absolute local paths. SAF `content://` tree URIs
 * cannot be written through `java.nio.file`; the `:app` layer supplies a resolver for its
 * app-local folder identifiers or installs a ContentResolver-backed [TorrentMetainfoSink]
 * for SAF folders (see the W11-04 handoff report). Neither the metainfo bytes nor the folder
 * URI / absolute path are logged by this class.
 */
class TorrentAutoSave(
    private val directoryResolver: TorrentAutoSaveDirectoryResolver = TorrentAutoSaveDirectoryResolver.LOCAL_PATHS,
    private val conflictPolicy: TorrentAutoSaveConflictPolicy = TorrentAutoSaveConflictPolicy.KEEP_BOTH,
    private val maxNameAttempts: Int = MAX_NAME_ATTEMPTS,
) : TorrentMetainfoSink {
    init {
        require(maxNameAttempts >= 1) { "At least one auto-save name attempt is required" }
    }

    override suspend fun save(
        suggestedFileName: String,
        infoHash: TorrentInfoHash,
        torrentBytes: ByteArray,
        policy: TorrentAutoSavePolicy,
    ): TorrentMetainfoSinkResult = withContext(Dispatchers.IO) {
        try {
            saveBlocking(suggestedFileName, infoHash, torrentBytes, policy)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: SecurityException) {
            permissionDenied()
        } catch (_: IOException) {
            storageError()
        }
    }

    private fun saveBlocking(
        suggestedFileName: String,
        infoHash: TorrentInfoHash,
        torrentBytes: ByteArray,
        policy: TorrentAutoSavePolicy,
    ): TorrentMetainfoSinkResult {
        if (!policy.isActive) return TorrentMetainfoSinkResult.Disabled
        val folderUri = policy.folderUri ?: return TorrentMetainfoSinkResult.Disabled

        if (torrentBytes.isEmpty()) {
            return TorrentMetainfoSinkResult.Failed(
                TorrentError(TorrentErrorCode.INVALID_TORRENT_FILE, "Torrent metadata is empty."),
            )
        }
        if (torrentBytes.size > MAX_TORRENT_BYTES) {
            return TorrentMetainfoSinkResult.Failed(
                TorrentError(TorrentErrorCode.INVALID_TORRENT_FILE, "Torrent metadata is too large to auto-save."),
            )
        }

        val resolved = try {
            directoryResolver.resolve(folderUri)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        } ?: return folderUnavailable()

        val directory = try {
            val normalized = resolved.toAbsolutePath().normalize()
            if (!Files.isDirectory(normalized)) return folderUnavailable()
            normalized.toRealPath()
        } catch (_: IOException) {
            return folderUnavailable()
        } catch (_: SecurityException) {
            return permissionDenied()
        }
        if (!Files.isDirectory(directory)) return folderUnavailable()
        val writable = try {
            Files.isWritable(directory)
        } catch (_: SecurityException) {
            false
        }
        if (!writable) return permissionDenied()

        val fileName = TorrentAutoSaveNaming.sanitize(suggestedFileName, infoHash)
        val baseName = fileName.removeSuffix(TorrentAutoSaveNaming.EXTENSION)
        val extension = TorrentAutoSaveNaming.EXTENSION

        return try {
            when (conflictPolicy) {
                TorrentAutoSaveConflictPolicy.OVERWRITE -> {
                    val target = directory.resolve(fileName).normalize()
                    if (target.parent != directory) return invalidName()
                    if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                        return TorrentMetainfoSinkResult.Failed(
                            TorrentError(TorrentErrorCode.STORAGE_ERROR, "The auto-save destination is a folder."),
                        )
                    }
                    writeAtomically(directory, target, torrentBytes, replaceExisting = true)
                    TorrentMetainfoSinkResult.Saved
                }

                TorrentAutoSaveConflictPolicy.KEEP_BOTH -> {
                    var saved: TorrentMetainfoSinkResult? = null
                    for (attempt in 1..maxNameAttempts) {
                        val candidateName = if (attempt == 1) fileName else "$baseName ($attempt)$extension"
                        val target = directory.resolve(candidateName).normalize()
                        if (target.parent != directory) return invalidName()
                        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                            if (hasSameContent(target, torrentBytes)) {
                                saved = TorrentMetainfoSinkResult.Saved
                                break
                            }
                            continue
                        }
                        try {
                            writeAtomically(directory, target, torrentBytes, replaceExisting = false)
                            saved = TorrentMetainfoSinkResult.Saved
                            break
                        } catch (_: FileAlreadyExistsException) {
                            if (hasSameContent(target, torrentBytes)) {
                                saved = TorrentMetainfoSinkResult.Saved
                                break
                            }
                        }
                    }
                    saved ?: TorrentMetainfoSinkResult.Failed(
                        TorrentError(
                            TorrentErrorCode.STORAGE_ERROR,
                            "No free file name is available in the auto-save folder.",
                        ),
                    )
                }

                TorrentAutoSaveConflictPolicy.SKIP_EXISTING -> {
                    val target = directory.resolve(fileName).normalize()
                    if (target.parent != directory) return invalidName()
                    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                        if (hasSameContent(target, torrentBytes)) {
                            TorrentMetainfoSinkResult.Saved
                        } else {
                            TorrentMetainfoSinkResult.Failed(
                                TorrentError(
                                    TorrentErrorCode.STORAGE_ERROR,
                                    "A different file already exists in the auto-save folder.",
                                ),
                            )
                        }
                    } else {
                        try {
                            writeAtomically(directory, target, torrentBytes, replaceExisting = false)
                            TorrentMetainfoSinkResult.Saved
                        } catch (_: FileAlreadyExistsException) {
                            if (hasSameContent(target, torrentBytes)) {
                                TorrentMetainfoSinkResult.Saved
                            } else {
                                TorrentMetainfoSinkResult.Failed(
                                    TorrentError(
                                        TorrentErrorCode.STORAGE_ERROR,
                                        "A different file already exists in the auto-save folder.",
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        } catch (_: AccessDeniedException) {
            permissionDenied()
        } catch (_: SecurityException) {
            permissionDenied()
        } catch (_: IOException) {
            storageError()
        }
    }

    /**
     * Writes [bytes] to a temporary file in [directory], flushes it to the device, then
     * renames it onto [target]. The temporary file is removed on failure. The temporary
     * name never ends in `.torrent`, so an interrupted write can never be mistaken for a
     * saved metainfo file.
     */
    private fun writeAtomically(directory: Path, target: Path, bytes: ByteArray, replaceExisting: Boolean) {
        val temp = Files.createTempFile(directory, TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX)
        var moved = false
        try {
            FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            try {
                if (replaceExisting) {
                    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } else {
                    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
                }
            } catch (_: AtomicMoveNotSupportedException) {
                if (replaceExisting) {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
                } else {
                    Files.move(temp, target)
                }
            }
            moved = true
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temp)
                } catch (_: IOException) {
                    // Best effort cleanup; the original failure is reported to the caller.
                } catch (_: SecurityException) {
                    // Best effort cleanup; the original failure is reported to the caller.
                }
            }
        }
    }

    private fun hasSameContent(path: Path, bytes: ByteArray): Boolean {
        return try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false
            if (Files.size(path) != bytes.size.toLong()) return false
            Files.readAllBytes(path).contentEquals(bytes)
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun folderUnavailable(): TorrentMetainfoSinkResult = TorrentMetainfoSinkResult.Failed(
        TorrentError(TorrentErrorCode.STORAGE_ERROR, "The auto-save folder is not available."),
    )

    private fun invalidName(): TorrentMetainfoSinkResult = TorrentMetainfoSinkResult.Failed(
        TorrentError(TorrentErrorCode.STORAGE_ERROR, "The auto-save file name is not valid."),
    )

    private fun permissionDenied(): TorrentMetainfoSinkResult = TorrentMetainfoSinkResult.Failed(
        TorrentError(TorrentErrorCode.PERMISSION_DENIED, "The auto-save folder cannot be written."),
    )

    private fun storageError(): TorrentMetainfoSinkResult = TorrentMetainfoSinkResult.Failed(
        TorrentError(TorrentErrorCode.STORAGE_ERROR, "The torrent file could not be saved.", retryable = true),
    )

    companion object {
        /** Largest metainfo payload accepted for auto-save; real `.torrent` files are far smaller. */
        const val MAX_TORRENT_BYTES: Int = 8 * 1024 * 1024

        /** Number of `Name (n).torrent` candidates tried before a collision is reported. */
        const val MAX_NAME_ATTEMPTS: Int = 500

        private const val TEMP_FILE_PREFIX = ".hyperdm-autosave-"
        private const val TEMP_FILE_SUFFIX = ".tmp"
    }
}

/**
 * How [TorrentAutoSave] handles a `.torrent` file that already exists at the destination.
 * In every mode an existing file with byte-identical content is treated as already saved.
 */
enum class TorrentAutoSaveConflictPolicy {
    /** Replace an existing file with different content atomically. */
    OVERWRITE,

    /** Keep the existing file and save the new metainfo as `Name (2).torrent`, `Name (3).torrent`, … */
    KEEP_BOTH,

    /** Keep the existing file; report a typed failure when its content differs. */
    SKIP_EXISTING,
}

/**
 * Maps [TorrentAutoSavePolicy.folderUri] to a local directory that [TorrentAutoSave] can write
 * with `java.nio.file`. Implementations must not log the URI or the returned path; return
 * null when the URI cannot be mapped by this process.
 */
fun interface TorrentAutoSaveDirectoryResolver {
    fun resolve(folderUri: String): Path?

    companion object {
        /**
         * Resolver for plain local folders: a well-formed `file:` URI without an authority,
         * or an absolute local filesystem path. SAF `content://` tree URIs and app-local
         * identifiers return null so the sink reports a typed failure instead of guessing a
         * filesystem location.
         */
        val LOCAL_PATHS: TorrentAutoSaveDirectoryResolver = TorrentAutoSaveDirectoryResolver { folderUri ->
            val trimmed = folderUri.trim()
            if (trimmed.isEmpty()) return@TorrentAutoSaveDirectoryResolver null
            val uri = try {
                URI(trimmed)
            } catch (_: URISyntaxException) {
                null
            }
            try {
                when (uri?.scheme?.lowercase()) {
                    null -> Paths.get(trimmed).takeIf { it.isAbsolute }
                    "file" -> {
                        if (!uri.isAbsolute || uri.authority != null) null else Paths.get(uri)
                    }
                    else -> null
                }
            } catch (_: InvalidPathException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: FileSystemNotFoundException) {
                null
            }
        }
    }
}

/**
 * Safe file naming for auto-saved `.torrent` files (2.10.7). A torrent display name is
 * untrusted input: it may contain path separators, traversal segments, control characters,
 * Windows device names or be arbitrarily long. [sanitize] always returns a single file name
 * component that ends in `.torrent`, contains no `/`, `\`, `:`, control character, or `..`
 * dot run, is not a Windows reserved device name, and falls back to a hash-derived name when
 * nothing usable remains.
 */
object TorrentAutoSaveNaming {
    const val EXTENSION: String = ".torrent"

    /** Longest base name (before the extension) kept from the torrent title. */
    const val MAX_BASE_LENGTH: Int = 96

    private const val FALLBACK_PREFIX = "torrent-"
    private const val FALLBACK_HASH_LENGTH = 16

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
     * Builds a safe `*.torrent` file name from [suggestedName]. [infoHash] only contributes
     * a deterministic fallback (`torrent-<first 16 hex>.torrent`) when [suggestedName] has no
     * usable characters.
     */
    fun sanitize(
        suggestedName: String,
        infoHash: TorrentInfoHash,
        maxBaseLength: Int = MAX_BASE_LENGTH,
    ): String {
        require(maxBaseLength >= FALLBACK_PREFIX.length + FALLBACK_HASH_LENGTH) {
            "Auto-save name budget is too small"
        }
        val fallbackBase = FALLBACK_PREFIX + (infoHash.v1 ?: infoHash.v2.orEmpty()).take(FALLBACK_HASH_LENGTH)
        var base = stripTorrentExtensions(suggestedName)
        base = collapseToSafeCharacters(base)
        if (base.isEmpty()) base = fallbackBase
        if (isReservedDeviceName(base)) base = "_$base"
        base = truncateCodePoints(base, maxBaseLength)
        base = base.trimEnd('.', ' ')
        if (base.isEmpty() || base.all { it == '_' || it == '.' }) base = fallbackBase
        return base + EXTENSION
    }

    private fun stripTorrentExtensions(raw: String): String {
        var value = raw.trim()
        while (value.endsWith(EXTENSION, ignoreCase = true)) {
            value = value.dropLast(EXTENSION.length).trimEnd()
        }
        return value
    }

    private fun collapseToSafeCharacters(raw: String): String {
        val out = StringBuilder(raw.length)
        var lastWasSpace = false
        var lastWasDot = false
        for (ch in raw) {
            val mapped: Char? = when {
                ch == '.' -> if (lastWasDot) null else '.'
                ch.isLetterOrDigit() -> ch
                ch == ' ' || ch == '_' || ch == '-' || ch == '(' || ch == ')' || ch == '[' || ch == ']' ||
                    ch == '+' || ch == ',' || ch == '&' || ch == '\'' -> ch
                ch.isWhitespace() -> ' '
                else -> '_'
            }
            if (mapped == null) continue
            if (mapped == ' ') {
                if (lastWasSpace || out.isEmpty()) {
                    lastWasDot = false
                    continue
                }
                lastWasSpace = true
                lastWasDot = false
                out.append(mapped)
                continue
            }
            lastWasSpace = false
            lastWasDot = mapped == '.'
            out.append(mapped)
        }
        return out.toString().trim('.', ' ')
    }

    private fun isReservedDeviceName(base: String): Boolean {
        val head = base.substringBefore('.').trimEnd(' ').uppercase()
        return head in WINDOWS_RESERVED_NAMES
    }

    private fun truncateCodePoints(value: String, maxCodePoints: Int): String {
        val codePoints = value.codePointCount(0, value.length)
        if (codePoints <= maxCodePoints) return value
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints))
    }
}
