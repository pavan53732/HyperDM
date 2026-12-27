package com.hyperdm.testing.torrent

import java.security.MessageDigest

/**
 * BEP 52 (BitTorrent v2) merkle tree construction used by the synthetic v2 / hybrid
 * fixtures.
 *
 * Structure implemented here:
 *  - Files are split into pieces of `piece length` (a power of two >= 16 KiB), starting
 *    at the beginning of each file.
 *  - Each piece is split into 16 KiB blocks; the final block of a piece is zero-padded
 *    to 16 KiB before hashing.
 *  - The hash of a piece is the merkle root over its block hashes.
 *  - A file's `pieces root` is the merkle root over its piece hashes.
 *  - A file larger than one piece carries a `piece layers` entry mapping its pieces
 *    root (lowercase hex) to the concatenated 32-byte piece hashes.
 *  - A merkle root pads the leaf list to the next power of two with all-zero 32-byte
 *    hashes, then hashes pairs with SHA-256 up to a single root.
 *
 * Caveat: this module cannot run a real BitTorrent v2 engine in JVM-only checks, so the
 * v2 trees are self-consistent and validated against this documented construction, not
 * cross-checked against libtorrent. v1 (SHA-1) fixtures do not depend on this object.
 * Any v2/hybrid fixture that turns out to disagree with the chosen engine should be
 * corrected here in one place.
 */
object TorrentMerkleTree {
    /** BEP 52 block size for merkle leaves. */
    const val BLOCK_SIZE = 16_384

    /** SHA-256 digest size. */
    const val HASH_SIZE = 32

    /** The all-zero hash used to pad tree levels to a power of two. */
    val ZERO_HASH: ByteArray = ByteArray(HASH_SIZE)

    /**
     * Computes the merkle root over [leafHashes], padding the leaf count to the next
     * power of two with [ZERO_HASH]. An empty list yields [ZERO_HASH].
     */
    fun root(leafHashes: List<ByteArray>): ByteArray {
        for (leaf in leafHashes) {
            require(leaf.size == HASH_SIZE) { "merkle leaves must be $HASH_SIZE bytes (was ${leaf.size})" }
        }
        if (leafHashes.isEmpty()) return ZERO_HASH.copyOf()
        var target = 1
        while (target < leafHashes.size) target = target shl 1
        var level = ArrayList<ByteArray>(target)
        for (leaf in leafHashes) level.add(leaf.copyOf())
        while (level.size < target) level.add(ZERO_HASH.copyOf())
        val digest = MessageDigest.getInstance("SHA-256")
        while (level.size > 1) {
            val next = ArrayList<ByteArray>(level.size / 2)
            var i = 0
            while (i < level.size) {
                digest.reset()
                digest.update(level[i])
                digest.update(level[i + 1])
                next.add(digest.digest())
                i += 2
            }
            level = next
        }
        return level[0]
    }

    /**
     * Splits [fileData] into pieces of [pieceLength] and returns the merkle root of
     * each piece (the piece hashes stored in a v2 `piece layers` entry). An empty file
     * yields no pieces.
     */
    fun pieceHashes(fileData: ByteArray, pieceLength: Int): List<ByteArray> {
        require(pieceLength >= BLOCK_SIZE && pieceLength and (pieceLength - 1) == 0) {
            "v2 piece length must be a power of two >= $BLOCK_SIZE (was $pieceLength)"
        }
        if (fileData.isEmpty()) return emptyList()
        val out = ArrayList<ByteArray>()
        var offset = 0
        while (offset < fileData.size) {
            val end = minOf(offset + pieceLength, fileData.size)
            out.add(pieceHash(fileData, offset, end))
            offset = end
        }
        return out
    }

    /** The file's `pieces root`: merkle root over its piece hashes. */
    fun piecesRoot(fileData: ByteArray, pieceLength: Int): ByteArray =
        root(pieceHashes(fileData, pieceLength))

    /** Concatenated 32-byte piece hashes, the value stored in `piece layers`. */
    fun pieceLayerBytes(fileData: ByteArray, pieceLength: Int): ByteArray {
        val hashes = pieceHashes(fileData, pieceLength)
        val out = ByteArray(hashes.size * HASH_SIZE)
        for (i in hashes.indices) {
            hashes[i].copyInto(out, i * HASH_SIZE)
        }
        return out
    }

    private fun pieceHash(data: ByteArray, start: Int, end: Int): ByteArray {
        val blocks = ArrayList<ByteArray>()
        var pos = start
        while (pos < end) {
            val blockEnd = minOf(pos + BLOCK_SIZE, end)
            val block = ByteArray(BLOCK_SIZE) // zero-filled, so the last block is zero-padded
            System.arraycopy(data, pos, block, 0, blockEnd - pos)
            blocks.add(TorrentHashes.sha256(block))
            pos = blockEnd
        }
        return root(blocks)
    }
}
