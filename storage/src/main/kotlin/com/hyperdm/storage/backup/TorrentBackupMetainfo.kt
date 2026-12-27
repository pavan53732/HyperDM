package com.hyperdm.storage.backup

import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentPathPolicy
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Pure-JVM bencode reader for `.torrent` metainfo, used only to verify restored torrent bytes
 * (catalog 2.10.2 / 2.18.6). It extracts the canonical info hash (v1 SHA-1, v2 SHA-256 of the
 * bencoded `info` dictionary), the piece geometry and the file layout with sizes so
 * [TorrentBackupAdapter] never trusts payload-provided sizes blindly.
 *
 * No error message produced here contains raw torrent bytes, a tracker URL or a file path.
 */
internal class TorrentMetainfoException(
    val reason: TorrentBackupErrorCode,
    message: String,
) : Exception(message)

internal data class DecodedTorrentFile(val path: String, val sizeBytes: Long)

internal data class DecodedTorrentMetainfo(
    val infoHash: TorrentInfoHash,
    val pieceSizeBytes: Long,
    val pieceCount: Int,
    val files: List<DecodedTorrentFile>,
    val totalLengthBytes: Long,
)

internal object TorrentMetainfoDecoder {

    private const val MAX_DEPTH = 32
    private const val MAX_FILES = 100_000

    fun decode(bytes: ByteArray): DecodedTorrentMetainfo {
        if (bytes.isEmpty()) fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file is empty.")
        val reader = BencodeReader(bytes)
        val root = reader.readValue(0)
        if (reader.position != bytes.size) {
            fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file has trailing bytes after bencode data.")
        }
        val rootDict = root.value as? BDict
            ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file root is not a bencode dictionary.")
        val info = rootDict.entries["info"] as? BDict
            ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file has no info dictionary.")
        val infoSpan = rootDict.spans["info"]
            ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file has no info bytes.")
        val rawInfo = bytes.copyOfRange(infoSpan.first, infoSpan.last + 1)

        val pieceLength = (info.entries["piece length"] as? BInteger)?.value
            ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file has no piece length.")
        if (pieceLength <= 0L) {
            fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent piece length is not positive.")
        }

        val metaVersion = (info.entries["meta version"] as? BInteger)?.value
        if (metaVersion != null && metaVersion != 2L) {
            fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo version is not supported.")
        }
        val isV2 = metaVersion == 2L

        val pieces = (info.entries["pieces"] as? BBytes)?.value
        if (pieces != null && (pieces.isEmpty() || pieces.size % 20 != 0)) {
            fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent pieces are malformed.")
        }

        val hasV1Layout = info.entries.containsKey("length") || info.entries.containsKey("files")
        if (hasV1Layout && pieces == null) {
            fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "A v1 torrent requires piece hashes.")
        }
        if (!hasV1Layout && !isV2) {
            fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file lists no files.")
        }

        val files: List<DecodedTorrentFile> = if (hasV1Layout) {
            parseV1Files(info)
        } else {
            parseV2FileTree(info)
        }
        if (files.isEmpty()) {
            fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file lists no files.")
        }

        var totalLength = 0L
        for (file in files) {
            totalLength = try {
                Math.addExact(totalLength, file.sizeBytes)
            } catch (_: ArithmeticException) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent size overflows.")
            }
        }

        val pieceCount: Int = if (pieces != null) {
            pieces.size / 20
        } else {
            // BEP 52 pure-v2 torrents hash pieces per file; each file contributes ceil(size / piece length).
            var count = 0L
            for (file in files) {
                count += if (file.sizeBytes == 0L) 0L else (file.sizeBytes - 1) / pieceLength + 1
                if (count > Int.MAX_VALUE) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent piece count overflows.")
                }
            }
            count.toInt()
        }

        val v1Hash = if (hasV1Layout) sha1Hex(rawInfo) else null
        val v2Hash = if (isV2) sha256Hex(rawInfo) else null
        if (v1Hash == null && v2Hash == null) {
            fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file has no usable info hash.")
        }
        val infoHash = TorrentInfoHash(v1 = v1Hash, v2 = v2Hash)

        return DecodedTorrentMetainfo(
            infoHash = infoHash,
            pieceSizeBytes = pieceLength,
            pieceCount = pieceCount,
            files = files,
            totalLengthBytes = totalLength,
        )
    }

    private fun parseV1Files(info: BDict): List<DecodedTorrentFile> {
        if (info.entries.containsKey("length")) {
            val length = (info.entries["length"] as? BInteger)?.value
                ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent length is malformed.")
            if (length < 0L) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file length is negative.")
            }
            val name = utf8String(info, "name.utf-8", "name")
                ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file has no name.")
            if (!TorrentPathPolicy.isSafeRelative(name)) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file name is not a safe relative path.")
            }
            return listOf(DecodedTorrentFile(path = name, sizeBytes = length))
        }

        val list = (info.entries["files"] as? BList)?.items
            ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file list is malformed.")
        if (list.size > MAX_FILES) {
            fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent lists too many files.")
        }
        val result = ArrayList<DecodedTorrentFile>(list.size)
        val seenPaths = HashSet<String>()
        for (item in list) {
            val fileDict = item as? BDict
                ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file entry is malformed.")
            if (isPadFile(fileDict)) continue
            val length = (fileDict.entries["length"] as? BInteger)?.value
                ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file entry has no length.")
            if (length < 0L) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file length is negative.")
            }
            val rawSegments = (fileDict.entries["path.utf-8"] ?: fileDict.entries["path"]) as? BList
                ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file entry has no path.")
            if (rawSegments.items.isEmpty()) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file entry has an empty path.")
            }
            val parts = rawSegments.items.map { segment ->
                val raw = (segment as? BBytes)?.value
                    ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file path segment is malformed.")
                val decoded = String(raw, StandardCharsets.UTF_8)
                if (decoded.isEmpty() || decoded == "." || decoded == ".." ||
                    decoded.contains('/') || decoded.contains('\\') || decoded.contains('\u0000')
                ) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file path is not a safe relative path.")
                }
                decoded
            }
            val path = parts.joinToString("/")
            if (!TorrentPathPolicy.isSafeRelative(path)) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file path is not a safe relative path.")
            }
            if (!seenPaths.add(path)) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file list repeats a path.")
            }
            result += DecodedTorrentFile(path = path, sizeBytes = length)
        }
        return result
    }

    private fun parseV2FileTree(info: BDict): List<DecodedTorrentFile> {
        val tree = info.entries["file tree"] as? BDict
            ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file has no file tree.")
        val result = ArrayList<DecodedTorrentFile>()
        val seenPaths = HashSet<String>()
        walkFileTree(tree, emptyList(), 0, result, seenPaths)
        return result
    }

    private fun walkFileTree(
        node: BDict,
        prefix: List<String>,
        depth: Int,
        result: MutableList<DecodedTorrentFile>,
        seenPaths: MutableSet<String>,
    ) {
        if (depth > MAX_DEPTH) {
            fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file tree is nested too deeply.")
        }
        for ((key, value) in node.entries) {
            val child = value as? BDict
                ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file tree entry is malformed.")
            if (key.isEmpty()) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file tree has an empty path component.")
            }
            if (key == "." || key == ".." || key.contains('/') || key.contains('\\') || key.contains('\u0000')) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file path is not a safe relative path.")
            }
            val attributes = child.entries[""] as? BDict
            if (attributes != null) {
                if (isPadFile(attributes)) continue
                val length = (attributes.entries["length"] as? BInteger)?.value
                    ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file tree entry has no length.")
                if (length < 0L) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file length is negative.")
                }
                val path = (prefix + key).joinToString("/")
                if (!TorrentPathPolicy.isSafeRelative(path)) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file path is not a safe relative path.")
                }
                if (result.size >= MAX_FILES) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent lists too many files.")
                }
                if (!seenPaths.add(path)) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent file tree repeats a path.")
                }
                result += DecodedTorrentFile(path = path, sizeBytes = length)
            } else {
                if (result.size >= MAX_FILES) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent lists too many files.")
                }
                walkFileTree(child, prefix + key, depth + 1, result, seenPaths)
            }
        }
    }

    /** BEP 47 pad files (`attr` contains `p`) are alignment filler and are not real job files. */
    private fun isPadFile(dict: BDict): Boolean {
        val attr = (dict.entries["attr"] as? BBytes)?.value ?: return false
        return attr.any { it == 'p'.code.toByte() }
    }

    private fun utf8String(dict: BDict, vararg keys: String): String? {
        for (key in keys) {
            val raw = (dict.entries[key] as? BBytes)?.value ?: continue
            return String(raw, StandardCharsets.UTF_8)
        }
        return null
    }

    private sealed interface BValue
    private class BInteger(val value: Long) : BValue
    private class BBytes(val value: ByteArray) : BValue
    private class BList(val items: List<BValue>) : BValue
    private class BDict(
        val entries: Map<String, BValue>,
        /** Raw byte span of each value inside the source array, used for the `info` dictionary. */
        val spans: Map<String, IntRange>,
    ) : BValue

    private class ParsedValue(val value: BValue, val end: Int)

    private class BencodeReader(private val bytes: ByteArray) {
        var position: Int = 0
            private set

        fun readValue(depth: Int): ParsedValue {
            if (depth > MAX_DEPTH) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo is nested too deeply.")
            }
            if (position >= bytes.size) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo is truncated.")
            }
            return when (val marker = bytes[position].toInt() and 0xFF) {
                'i'.code -> readInteger()
                'l'.code -> readList(depth)
                'd'.code -> readDict(depth)
                in '0'.code..'9'.code -> readBytes()
                else -> fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo has an invalid token.")
            }
        }

        private fun readInteger(): ParsedValue {
            position++ // 'i'
            val negative = position < bytes.size && bytes[position] == '-'.code.toByte()
            if (negative) position++
            val digitStart = position
            while (position < bytes.size && bytes[position] in '0'.code.toByte()..'9'.code.toByte()) position++
            if (position == digitStart || position >= bytes.size || bytes[position] != 'e'.code.toByte()) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo has a malformed integer.")
            }
            val digits = String(bytes, digitStart, position - digitStart, StandardCharsets.US_ASCII)
            if (digits.length > 1 && digits[0] == '0') {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo has a malformed integer.")
            }
            if (negative && digits == "0") {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo has a malformed integer.")
            }
            val text = if (negative) "-$digits" else digits
            val value = text.toLongOrNull()
                ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo integer is out of range.")
            position++ // 'e'
            return ParsedValue(BInteger(value), position)
        }

        private fun readBytes(): ParsedValue {
            val lengthStart = position
            while (position < bytes.size && bytes[position] in '0'.code.toByte()..'9'.code.toByte()) position++
            val digitCount = position - lengthStart
            if (digitCount == 0 || position >= bytes.size || bytes[position] != ':'.code.toByte()) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo has a malformed byte string.")
            }
            val lengthText = String(bytes, lengthStart, digitCount, StandardCharsets.US_ASCII)
            if (lengthText.length > 1 && lengthText[0] == '0') {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo has a malformed byte string length.")
            }
            val length = lengthText.toLongOrNull()
                ?: fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo byte string length is out of range.")
            if (length < 0L || length > Int.MAX_VALUE) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo byte string length is out of range.")
            }
            position++ // ':'
            val remaining = (bytes.size - position).toLong()
            if (length > remaining) {
                fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo is truncated.")
            }
            val data = bytes.copyOfRange(position, position + length.toInt())
            position += length.toInt()
            return ParsedValue(BBytes(data), position)
        }

        private fun readList(depth: Int): ParsedValue {
            position++ // 'l'
            val items = ArrayList<BValue>()
            while (true) {
                if (position >= bytes.size) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo is truncated.")
                }
                if (bytes[position] == 'e'.code.toByte()) {
                    position++
                    return ParsedValue(BList(items), position)
                }
                items += readValue(depth + 1).value
            }
        }

        private fun readDict(depth: Int): ParsedValue {
            position++ // 'd'
            val entries = LinkedHashMap<String, BValue>()
            val spans = LinkedHashMap<String, IntRange>()
            while (true) {
                if (position >= bytes.size) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo is truncated.")
                }
                if (bytes[position] == 'e'.code.toByte()) {
                    position++
                    return ParsedValue(BDict(entries, spans), position)
                }
                if (bytes[position] !in '0'.code.toByte()..'9'.code.toByte()) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo dictionary key is malformed.")
                }
                val keyParsed = readBytes()
                val key = String((keyParsed.value as BBytes).value, StandardCharsets.UTF_8)
                if (entries.containsKey(key)) {
                    fail(TorrentBackupErrorCode.TORRENT_DECODE_FAILED, "Torrent metainfo repeats a dictionary key.")
                }
                val valueStart = position
                val valueParsed = readValue(depth + 1)
                entries[key] = valueParsed.value
                spans[key] = valueStart until valueParsed.end
            }
        }
    }

    private fun fail(reason: TorrentBackupErrorCode, message: String): Nothing =
        throw TorrentMetainfoException(reason, message)
}

private val HEX_DIGITS = "0123456789abcdef"

internal fun sha1Hex(bytes: ByteArray): String = digestHex("SHA-1", bytes)

internal fun sha256Hex(bytes: ByteArray): String = digestHex("SHA-256", bytes)

private fun digestHex(algorithm: String, bytes: ByteArray): String {
    val digest = MessageDigest.getInstance(algorithm).digest(bytes)
    val out = StringBuilder(digest.size * 2)
    for (byte in digest) {
        val value = byte.toInt() and 0xFF
        out.append(HEX_DIGITS[value ushr 4]).append(HEX_DIGITS[value and 0x0F])
    }
    return out.toString()
}
