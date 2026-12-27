package com.hyperdm.app.features.torrent

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Upper bound for a `.torrent` file accepted from the document picker (32 MiB). */
const val MAX_TORRENT_FILE_BYTES: Int = 32 * 1024 * 1024

/**
 * Reads a `.torrent` file from [input] into memory, refusing anything larger than [maxBytes].
 * Returns null when the stream exceeds the bound so the caller reports a typed error instead of
 * buffering an arbitrary file. Never closes [input]; the caller owns the stream.
 */
fun readTorrentBytes(input: InputStream, maxBytes: Int = MAX_TORRENT_FILE_BYTES): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}
