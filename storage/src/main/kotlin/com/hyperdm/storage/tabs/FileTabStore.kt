package com.hyperdm.storage.tabs

import com.hyperdm.browser.session.TabMetadata
import com.hyperdm.browser.session.TabStore
import com.hyperdm.browser.tabs.TabMetadataCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * File-backed [TabStore] for ordinary tab metadata.
 *
 * Saves are atomic: the encoded content is written and flushed to a temporary file in the
 * target directory, then renamed over [file], so a reader never observes a half-written
 * file and a crash leaves either the old or the new content. Loads read at most
 * [TabMetadataCodec.MAX_ENCODED_CHARS] bytes and return an empty list for a missing,
 * unreadable, or undecodable file instead of throwing.
 *
 * The class holds no mutable state, so it is safe for serial use from one coroutine (and
 * concurrent saves cannot corrupt the file thanks to the atomic rename; the last writer
 * wins). File work runs on [Dispatchers.IO].
 */
class FileTabStore(private val file: File) : TabStore {

    override suspend fun saveOrdinaryTabs(metadata: List<TabMetadata>) {
        withContext(Dispatchers.IO) {
            val ordinary = metadata
                .filterNot { it.isPrivate }
                .take(TabMetadataCodec.MAX_ENTRIES)
            writeAtomically(TabMetadataCodec.encode(ordinary))
        }
    }

    override suspend fun loadOrdinaryTabs(): List<TabMetadata> = withContext(Dispatchers.IO) {
        val bytes = readBounded() ?: return@withContext emptyList()
        runCatching {
            TabMetadataCodec.decode(String(bytes, StandardCharsets.UTF_8))
        }.getOrDefault(emptyList())
    }

    private fun writeAtomically(content: String) {
        val parent = file.absoluteFile.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Cannot create tab store directory: $parent")
        }
        // File.createTempFile requires a prefix of at least three characters.
        val prefix = "${file.name}.".padEnd(3, '_')
        val temp = File.createTempFile(prefix, ".tmp", parent)
        try {
            temp.outputStream().use { out ->
                out.write(content.toByteArray(StandardCharsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            moveReplacing(temp, file)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun moveReplacing(source: File, target: File) {
        val sourcePath = source.toPath()
        val targetPath = target.toPath()
        try {
            Files.move(
                sourcePath,
                targetPath,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(sourcePath, targetPath, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Reads at most [TabMetadataCodec.MAX_ENCODED_CHARS] bytes, or null when unreadable. */
    private fun readBounded(): ByteArray? {
        val limit = TabMetadataCodec.MAX_ENCODED_CHARS
        return try {
            if (!file.isFile) return null
            FileInputStream(file).use { input ->
                val output = ByteArrayOutputStream(minOf(limit, DEFAULT_BUFFER_SIZE))
                val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
                var remaining = limit
                while (remaining > 0) {
                    val read = input.read(chunk, 0, minOf(chunk.size, remaining))
                    if (read < 0) break
                    output.write(chunk, 0, read)
                    remaining -= read
                }
                output.toByteArray()
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private companion object {
        const val DEFAULT_BUFFER_SIZE = 8 * 1024
    }
}
