package com.hyperdm.app.features.scheduler

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private const val COPY_BUFFER_BYTES = 32 * 1024

/** Counts actual stream bytes, not the provider's possibly missing SIZE metadata. */
internal fun copyPublishedBytes(input: InputStream, output: OutputStream, expectedBytes: Long?): Long {
    if (expectedBytes != null && expectedBytes < 0) throw IOException("Invalid published byte count")
    val buffer = ByteArray(COPY_BUFFER_BYTES)
    var copied = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) continue
        if (read.toLong() > Long.MAX_VALUE - copied ||
            (expectedBytes != null && copied + read > expectedBytes)
        ) throw IOException("The source exceeds its published byte count")
        output.write(buffer, 0, read)
        copied += read
    }
    output.flush()
    if (expectedBytes != null && copied != expectedBytes) {
        throw IOException("The source did not supply every published byte")
    }
    return copied
}

internal enum class SourceDeletion { Document, MediaStore, AppFileProvider, AppPrivate, Unsupported }

/** Provider identity comes from the source URI itself; tree-folder validity is not sufficient. */
internal fun sourceDeletion(
    scheme: String?,
    authority: String? = null,
    document: Boolean = false,
    file: String? = null,
    ownFileProvider: String = "",
    privateRoots: List<String> = emptyList(),
): SourceDeletion {
    if (scheme == "content") {
        if (document) return SourceDeletion.Document
        if (authority == "media") return SourceDeletion.MediaStore
        if (ownFileProvider.isNotBlank() && authority == ownFileProvider) return SourceDeletion.AppFileProvider
        return SourceDeletion.Unsupported
    }
    if (scheme == "file" && file != null) {
        val path = runCatching { File(file).canonicalPath }.getOrNull() ?: return SourceDeletion.Unsupported
        if (privateRoots.any { root ->
            val safeRoot = runCatching { File(root).canonicalPath }.getOrNull() ?: return@any false
            path.startsWith(safeRoot + File.separator) && path != safeRoot
        }) return SourceDeletion.AppPrivate
    }
    return SourceDeletion.Unsupported
}
