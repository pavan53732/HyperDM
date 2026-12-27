package com.hyperdm.testing.torrent

import java.util.Random

/**
 * Deterministic synthetic content for torrent fixtures.
 *
 * No real files, media, URLs or credentials are read or produced: every byte comes from
 * a fixed `java.util.Random` seed with a synthetic `HDMTRNT1` marker at the start so
 * tests can recognise generated payloads. Output is identical across runs and devices.
 */
object SyntheticTorrentContent {
    /** Marker written at the start of every non-empty generated payload. */
    const val MARKER = "HDMTRNT1"

    /** Fixed default seed; callers normally pass a per-file seed. */
    const val DEFAULT_SEED = 0x48_44_4D_31L

    /**
     * Returns [size] deterministic pseudo-random bytes derived from [seed], with
     * [MARKER] written at the beginning when the payload is large enough.
     */
    fun bytes(size: Int, seed: Long = DEFAULT_SEED): ByteArray {
        require(size >= 0) { "size must be >= 0 (was $size)" }
        val out = ByteArray(size)
        Random(seed).nextBytes(out)
        val marker = MARKER.toByteArray(Charsets.US_ASCII)
        marker.copyInto(out, 0, 0, minOf(marker.size, size))
        return out
    }
}
