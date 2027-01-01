package com.hyperdm.storage.vault

import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultSnapshot
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-encrypted export/import codec for the whole local password vault (catalog `2.13.4`).
 *
 * The codec is a pure JVM/Kotlin component in `:storage`: it consumes the `:core` vault models
 * (`VaultSnapshot`, `VaultFolder`, `VaultEntry`) and has no Android, Room, file-system, or
 * logging dependency. Callers (the vault UI / ViewModel in `:app`) own file I/O, the Storage
 * Access Framework picker, and document naming; a typical export file name is
 * `vault-backup-YYYYMMDD.hdmvault`.
 *
 * ## Envelope format (version 1)
 *
 * All integers are big-endian. The export is a single binary envelope:
 *
 * ```
 * offset  size  field
 * 0       6     magic "HDMVBK" (ASCII)
 * 6       1     envelope format version (1)
 * 7       1     flags (bit 0 set = AES-256-GCM encrypted; this codec always sets 1)
 * 8       4     PBKDF2-HMAC-SHA256 iteration count (uint32, allowed 10_000..2_000_000)
 * 12      16    random salt
 * 28      12    random GCM IV (nonce)
 * 40      n     AES-256-GCM ciphertext followed by the 16-byte authentication tag
 * ```
 *
 * The entire 40-byte header (magic through IV) is passed to AES-GCM as additional authenticated
 * data (AAD), so flipping the version, flags, iteration count, salt, or IV is detected by the
 * GCM tag as well as by the explicit header checks. The key is derived from the password's
 * UTF-8 bytes and the per-export random salt with PBKDF2-HMAC-SHA256 (256-bit key); the
 * password is used verbatim (no trimming, case folding, Unicode normalization, or other
 * normalization). A fresh random salt and IV are drawn from [SecureRandom] on every export, so
 * exporting the same snapshot twice yields different ciphertext.
 *
 * The plaintext is a UTF-8 JSON object written with a dependency-free strict JSON encoder:
 *
 * ```json
 * {
 *   "formatVersion": 1,
 *   "exportedAtEpochMillis": 1700000000000,
 *   "folders": [
 *     {"id": "f1", "name": "Work",
 *      "createdAtEpochMillis": 1, "updatedAtEpochMillis": 2}
 *   ],
 *   "entries": [
 *     {"id": "e1", "site": "example.com", "title": "Example", "username": "u",
 *      "password": "p", "notes": "", "folderId": "f1",
 *      "createdAtEpochMillis": 1, "updatedAtEpochMillis": 2,
 *      "lastUsedAtEpochMillis": null}
 *   ]
 * }
 * ```
 *
 * Payload rules on import (strict, documented deliberately):
 * - Unknown or missing fields at the root or inside folder/entry objects are rejected with
 *   [VaultBackupError.MalformedPayload] / [VaultBackupError.InvalidFolder] /
 *   [VaultBackupError.InvalidEntry]. The format is versioned, so a future incompatible change
 *   bumps the version rather than sneaking extra fields past the reader.
 * - Duplicate JSON object keys, trailing data after the root object, floats/exponents, booleans,
 *   malformed escapes, raw control characters, and nesting deeper than 8 levels are rejected.
 * - A payload `formatVersion` other than 1 yields [VaultBackupError.UnsupportedVersion].
 * - Model invariants are validated before construction: blank folder id/name, blank entry
 *   id/site, wrong field types, and missing fields produce typed `InvalidFolder`/`InvalidEntry`
 *   errors with a fixed reason code — never a raw `IllegalArgumentException`.
 * - Entry and folder order is preserved exactly. Folders without entries are preserved, and an
 *   entry whose `folderId` is set is preserved as-is (including a dangling folder reference,
 *   because the `:core` models do not forbid it; round-tripping preserves snapshot equality).
 *   Duplicate ids are not rejected here either; snapshot equality is preserved and the
 *   persistence layer decides how to merge conflicts on restore.
 * - All strings are preserved verbatim, including empty notes, Unicode, emoji, newlines,
 *   quotes, backslashes, and control characters. The JSON writer escapes surrogate code units
 *   as `\uXXXX`, so the UTF-8 payload never contains raw surrogates and even lone surrogates
 *   round-trip.
 *
 * ## Limits and size guards
 *
 * | Guard | Limit |
 * |---|---|
 * | Envelope bytes | [MAX_ENVELOPE_BYTES] (64 MiB) |
 * | Decrypted payload bytes | [MAX_PLAINTEXT_BYTES] (32 MiB) |
 * | Entries | [MAX_ENTRIES] (200 000) |
 * | Folders | [MAX_FOLDERS] (50 000) |
 * | Characters per string field | [MAX_FIELD_CHARS] (1 048 576) |
 * | PBKDF2 iterations | [MIN_ITERATIONS]..[MAX_ITERATIONS] (10 000..2 000 000) |
 * | Base64 text length | [MAX_BASE64_TEXT_CHARS] |
 *
 * The iteration count is validated from the envelope before any key derivation, so a tampered
 * header cannot trigger an excessive PBKDF2 cost. Envelope size is checked before allocating
 * slices or running crypto. Violations return [VaultBackupError.PayloadTooLarge] or
 * [VaultBackupError.InvalidIterations]. Import never throws on arbitrary byte arrays: every
 * malformed input yields a typed [VaultBackupOutcome.Failure].
 *
 * ## Password policy
 *
 * Export rejects a blank password (empty or whitespace-only) with
 * [VaultBackupError.PasswordRequired] and a password shorter than [MIN_PASSWORD_LENGTH] (8
 * UTF-16 code units, i.e. `String.length`) with [VaultBackupError.WeakPassword]. The password is
 * never trimmed, case-folded, or normalized; only the explicit `isBlank()` and length checks
 * apply. Export therefore never produces an envelope that a future import would refuse as
 * blank/weak. Import rejects a blank password with [VaultBackupError.PasswordRequired] and
 * otherwise attempts decryption: a wrong password (including a short one) yields
 * [VaultBackupError.WrongPasswordOrCorrupt].
 *
 * ## Wrong password vs. tampering
 *
 * AES-GCM is an AEAD: a wrong password and a modified ciphertext/tag/header are
 * cryptographically indistinguishable, so both map to [VaultBackupError.WrongPasswordOrCorrupt].
 * The codec deliberately does not try to tell them apart, and error messages never carry
 * secret material or payload contents.
 *
 * ## Secret hygiene
 *
 * - [VaultBackup], [VaultBackupOutcome], export results and every [VaultBackupError] override
 *   `toString()` so passwords, usernames, notes, entry fields, payload text, and full
 *   ciphertext are never rendered. Errors carry only fixed reason codes and safe numbers
 *   (indices, versions, iteration counts, byte limits).
 * - The codec is stateless between calls: it retains no password, derived key, salt, IV, or
 *   plaintext. Temporary plaintext byte arrays are zeroed after use, and `PBEKeySpec` /
 *   derived key byte arrays are cleared where practical.
 * - Honest JVM caveat: the password and decrypted payload are Kotlin `String`s while in use and
 *   cannot be reliably zeroed in memory (strings are immutable and may be interned/copied).
 *   The codec does no logging and never stores the password. Callers should avoid logging
 *   passwords and should clear input buffers where practical.
 *
 * ## Thread-safety and deterministic testing
 *
 * Instances hold only the injected [SecureRandom], clock, and default iteration count, and
 * create a fresh `Cipher` and key per call, so a single instance may be shared. [random] and
 * [clock] are injectable for deterministic tests ([currentTimeMillis] defaults to
 * `System.currentTimeMillis()`, [defaultIterations] defaults to [DEFAULT_ITERATIONS]).
 *
 * ## UI / file-picker integration (W13-06)
 *
 * ```kotlin
 * val codec = VaultBackupCodec()
 * val snapshot = repository.snapshot()
 * when (val result = codec.export(snapshot, password)) {
 *     is VaultBackupExportResult.Success -> writeBytesToPickedDocument(result.bytes) // SAF
 *     is VaultBackupExportResult.Failure -> showError(result.error.code)
 * }
 * // Restore:
 * when (val outcome = codec.import(readBytesFromPickedDocument(), password)) {
 *     is VaultBackupOutcome.Success -> repository.restore(outcome.backup.snapshot)
 *     is VaultBackupOutcome.Failure -> showError(outcome.error.code)
 * }
 * ```
 * `exportToBase64` / `importFromBase64` provide the same envelope as standard Base64 text for
 * clipboard or text-field flows. The app's "this file is encrypted with your password; keep it
 * safe" warning UX is UI scope. The caller handles file naming and I/O; exported bytes are
 * already ciphertext and safe to hand to a document provider, but should still be stored
 * privately by the user.
 */
class VaultBackupCodec(
    private val secureRandom: SecureRandom = SecureRandom(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val defaultIterations: Int = DEFAULT_ITERATIONS,
) {

    /**
     * Exports [snapshot] as a password-encrypted vault backup envelope.
     *
     * The envelope includes the current [clock] value as `exportedAtEpochMillis`. Returns
     * [VaultBackupExportResult.Failure] for a blank/weak password, out-of-range [iterations],
     * or a snapshot exceeding the documented limits. [iterations] defaults to the codec's
     * configured default ([DEFAULT_ITERATIONS] unless overridden in the constructor).
     */
    fun export(
        snapshot: VaultSnapshot,
        password: String,
        iterations: Int = defaultIterations,
    ): VaultBackupExportResult {
        validatePasswordForExport(password)?.let { return VaultBackupExportResult.Failure(it) }
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            return VaultBackupExportResult.Failure(VaultBackupError.InvalidIterations(iterations.toLong()))
        }
        validateSnapshotForExport(snapshot)?.let { return VaultBackupExportResult.Failure(it) }
        val exportedAtEpochMillis = clock()
        val payloadText = buildPayloadJson(snapshot, exportedAtEpochMillis)
        val plaintext = payloadText.toByteArray(Charsets.UTF_8)
        try {
            if (plaintext.size > MAX_PLAINTEXT_BYTES) {
                return VaultBackupExportResult.Failure(
                    VaultBackupError.PayloadTooLarge(MAX_PLAINTEXT_BYTES, VaultBackupLimit.PLAINTEXT_BYTES),
                )
            }
            val envelope = encryptEnvelope(plaintext, password, iterations)
                ?: return VaultBackupExportResult.Failure(
                    VaultBackupError.PayloadTooLarge(MAX_ENVELOPE_BYTES, VaultBackupLimit.ENVELOPE_BYTES),
                )
            return VaultBackupExportResult.Success(envelope)
        } catch (e: GeneralSecurityException) {
            return VaultBackupExportResult.Failure(VaultBackupError.CryptoUnavailable("encryption_failed"))
        } catch (e: ProviderException) {
            return VaultBackupExportResult.Failure(VaultBackupError.CryptoUnavailable("encryption_failed"))
        } finally {
            plaintext.fill(0)
        }
    }

    /**
     * Convenience form of [export] returning standard Base64 text (no line wrapping) of the
     * same encrypted envelope. The text never contains plaintext vault fields.
     */
    fun exportToBase64(
        snapshot: VaultSnapshot,
        password: String,
        iterations: Int = defaultIterations,
    ): VaultBackupBase64ExportResult {
        return when (val result = export(snapshot, password, iterations)) {
            is VaultBackupExportResult.Success -> VaultBackupBase64ExportResult.Success(
                Base64.getEncoder().encodeToString(result.bytes),
            )
            is VaultBackupExportResult.Failure -> VaultBackupBase64ExportResult.Failure(result.error)
        }
    }

    /**
     * Imports a vault backup envelope produced by [export] (or by a compatible encoder following
     * the documented format) using [password].
     *
     * Never throws for arbitrary byte input; every failure is a typed
     * [VaultBackupOutcome.Failure]. On success the returned [VaultBackup.snapshot] equals the
     * exported snapshot exactly, including entry/folder ordering and all string contents.
     */
    fun import(bytes: ByteArray, password: String): VaultBackupOutcome {
        if (password.isBlank()) return failure(VaultBackupError.PasswordRequired)
        if (bytes.size > MAX_ENVELOPE_BYTES) {
            return failure(
                VaultBackupError.PayloadTooLarge(MAX_ENVELOPE_BYTES, VaultBackupLimit.ENVELOPE_BYTES),
            )
        }
        if (bytes.size < MIN_ENVELOPE_BYTES) return failure(VaultBackupError.Truncated)
        for (i in MAGIC_BYTES.indices) {
            if (bytes[i] != MAGIC_BYTES[i]) {
                return failure(VaultBackupError.MalformedEnvelope("invalid_magic"))
            }
        }
        val version = bytes[VERSION_OFFSET].toInt() and 0xFF
        if (version != FORMAT_VERSION) {
            return failure(VaultBackupError.UnsupportedVersion(version.toLong()))
        }
        val flags = bytes[FLAGS_OFFSET].toInt() and 0xFF
        if (flags != FLAGS_ENCRYPTED) {
            return failure(VaultBackupError.MalformedEnvelope("unsupported_flags"))
        }
        val iterations = readIterations(bytes)
        if (iterations < MIN_ITERATIONS.toLong() || iterations > MAX_ITERATIONS.toLong()) {
            return failure(VaultBackupError.InvalidIterations(iterations))
        }
        val salt = bytes.copyOfRange(SALT_OFFSET, SALT_OFFSET + SALT_BYTES)
        val iv = bytes.copyOfRange(IV_OFFSET, IV_OFFSET + IV_BYTES)
        val aad = bytes.copyOfRange(0, HEADER_SIZE)
        val ciphertextAndTag = bytes.copyOfRange(HEADER_SIZE, bytes.size)

        val plaintext = try {
            decryptPayload(ciphertextAndTag, password, iterations.toInt(), salt, iv, aad)
        } catch (e: AEADBadTagException) {
            return failure(VaultBackupError.WrongPasswordOrCorrupt)
        } catch (e: GeneralSecurityException) {
            return failure(VaultBackupError.WrongPasswordOrCorrupt)
        } catch (e: ProviderException) {
            return failure(VaultBackupError.WrongPasswordOrCorrupt)
        }
        try {
            if (plaintext.size > MAX_PLAINTEXT_BYTES) {
                return failure(
                    VaultBackupError.PayloadTooLarge(MAX_PLAINTEXT_BYTES, VaultBackupLimit.PLAINTEXT_BYTES),
                )
            }
            val payloadText = decodeUtf8Strict(plaintext)
                ?: return failure(VaultBackupError.MalformedPayload("invalid_utf8"))
            val parsed = try {
                VaultBackupJson.parse(payloadText)
            } catch (e: VaultBackupJson.ParseException) {
                return failure(VaultBackupError.MalformedPayload(e.reason))
            }
            return parsePayload(parsed)
        } finally {
            plaintext.fill(0)
        }
    }

    /**
     * Decodes standard Base64 text produced by [exportToBase64] and delegates to [import].
     * Whitespace and invalid Base64 characters are rejected as
     * [VaultBackupError.MalformedEnvelope] (`invalid_base64`).
     */
    fun importFromBase64(text: String, password: String): VaultBackupOutcome {
        if (text.length > MAX_BASE64_TEXT_CHARS) {
            return failure(
                VaultBackupError.PayloadTooLarge(MAX_ENVELOPE_BYTES, VaultBackupLimit.ENVELOPE_BYTES),
            )
        }
        val bytes = try {
            Base64.getDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            return failure(VaultBackupError.MalformedEnvelope("invalid_base64"))
        }
        return import(bytes, password)
    }

    private fun validatePasswordForExport(password: String): VaultBackupError? {
        if (password.isBlank()) return VaultBackupError.PasswordRequired
        if (password.length < MIN_PASSWORD_LENGTH) return VaultBackupError.WeakPassword(MIN_PASSWORD_LENGTH)
        return null
    }

    private fun validateSnapshotForExport(snapshot: VaultSnapshot): VaultBackupError? {
        if (snapshot.folders.size > MAX_FOLDERS) {
            return VaultBackupError.PayloadTooLarge(MAX_FOLDERS, VaultBackupLimit.FOLDER_COUNT)
        }
        if (snapshot.entries.size > MAX_ENTRIES) {
            return VaultBackupError.PayloadTooLarge(MAX_ENTRIES, VaultBackupLimit.ENTRY_COUNT)
        }
        for (folder in snapshot.folders) {
            if (folder.id.length > MAX_FIELD_CHARS || folder.name.length > MAX_FIELD_CHARS) {
                return VaultBackupError.PayloadTooLarge(MAX_FIELD_CHARS, VaultBackupLimit.FIELD_LENGTH)
            }
        }
        for (entry in snapshot.entries) {
            if (entry.id.length > MAX_FIELD_CHARS ||
                entry.site.length > MAX_FIELD_CHARS ||
                entry.title.length > MAX_FIELD_CHARS ||
                entry.username.length > MAX_FIELD_CHARS ||
                entry.password.length > MAX_FIELD_CHARS ||
                entry.notes.length > MAX_FIELD_CHARS ||
                (entry.folderId?.length ?: 0) > MAX_FIELD_CHARS
            ) {
                return VaultBackupError.PayloadTooLarge(MAX_FIELD_CHARS, VaultBackupLimit.FIELD_LENGTH)
            }
        }
        return null
    }

    private fun encryptEnvelope(plaintext: ByteArray, password: String, iterations: Int): ByteArray? {
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val header = ByteArray(HEADER_SIZE)
        System.arraycopy(MAGIC_BYTES, 0, header, 0, MAGIC_BYTES.size)
        header[VERSION_OFFSET] = FORMAT_VERSION.toByte()
        header[FLAGS_OFFSET] = FLAGS_ENCRYPTED.toByte()
        writeIterations(header, iterations)
        System.arraycopy(salt, 0, header, SALT_OFFSET, SALT_BYTES)
        System.arraycopy(iv, 0, header, IV_OFFSET, IV_BYTES)

        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(header)
        val ciphertextAndTag = cipher.doFinal(plaintext)
        val totalSize = HEADER_SIZE + ciphertextAndTag.size
        if (totalSize > MAX_ENVELOPE_BYTES) return null
        val envelope = ByteArray(totalSize)
        System.arraycopy(header, 0, envelope, 0, HEADER_SIZE)
        System.arraycopy(ciphertextAndTag, 0, envelope, HEADER_SIZE, ciphertextAndTag.size)
        return envelope
    }

    private fun decryptPayload(
        ciphertextAndTag: ByteArray,
        password: String,
        iterations: Int,
        salt: ByteArray,
        iv: ByteArray,
        aad: ByteArray,
    ): ByteArray {
        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertextAndTag)
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val passwordChars = password.toCharArray()
        val spec = PBEKeySpec(passwordChars, salt, iterations, KEY_BITS)
        try {
            val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
            val encoded = factory.generateSecret(spec).encoded
            try {
                return SecretKeySpec(encoded, "AES")
            } finally {
                encoded.fill(0)
            }
        } finally {
            spec.clearPassword()
            passwordChars.fill('\u0000')
        }
    }

    private fun parsePayload(root: Any?): VaultBackupOutcome {
        return try {
            VaultBackupOutcome.Success(buildBackup(root))
        } catch (failure: PayloadFailure) {
            VaultBackupOutcome.Failure(failure.error)
        }
    }

    private fun buildBackup(root: Any?): VaultBackup {
        val map = root as? Map<*, *> ?: failPayload("root_not_object")
        if (map.keys.any { it !is String }) failPayload("root_not_object")
        if (missingKeys(map, ROOT_KEYS)) failPayload("missing_root_field")
        if (unknownKeys(map, ROOT_KEYS)) failPayload("unknown_root_field")

        val formatVersion = map["formatVersion"] as? Long ?: failPayload("format_version_type")
        if (formatVersion != FORMAT_VERSION.toLong()) {
            throw PayloadFailure(VaultBackupError.UnsupportedVersion(formatVersion))
        }
        val exportedAtEpochMillis = map["exportedAtEpochMillis"] as? Long
            ?: failPayload("exported_at_type")
        val rawFolders = map["folders"] as? List<*> ?: failPayload("folders_type")
        val rawEntries = map["entries"] as? List<*> ?: failPayload("entries_type")
        if (rawFolders.size > MAX_FOLDERS) {
            throw PayloadFailure(VaultBackupError.PayloadTooLarge(MAX_FOLDERS, VaultBackupLimit.FOLDER_COUNT))
        }
        if (rawEntries.size > MAX_ENTRIES) {
            throw PayloadFailure(VaultBackupError.PayloadTooLarge(MAX_ENTRIES, VaultBackupLimit.ENTRY_COUNT))
        }
        val folders = ArrayList<VaultFolder>(rawFolders.size)
        for (index in rawFolders.indices) folders.add(parseFolder(rawFolders[index], index))
        val entries = ArrayList<VaultEntry>(rawEntries.size)
        for (index in rawEntries.indices) entries.add(parseEntry(rawEntries[index], index))
        return VaultBackup(
            snapshot = VaultSnapshot(entries = entries, folders = folders),
            exportedAtEpochMillis = exportedAtEpochMillis,
            version = formatVersion.toInt(),
        )
    }

    private fun parseFolder(value: Any?, index: Int): VaultFolder {
        val map = value as? Map<*, *> ?: invalidFolder(index, "not_object")
        if (map.keys.any { it !is String }) invalidFolder(index, "not_object")
        if (missingKeys(map, FOLDER_KEYS)) invalidFolder(index, "missing_field")
        if (unknownKeys(map, FOLDER_KEYS)) invalidFolder(index, "unknown_field")
        val id = folderString(map, "id", index, "id_type")
        val name = folderString(map, "name", index, "name_type")
        val createdAt = folderLong(map, "createdAtEpochMillis", index, "created_at_type")
        val updatedAt = folderLong(map, "updatedAtEpochMillis", index, "updated_at_type")
        if (id.isBlank()) invalidFolder(index, "blank_id")
        if (name.isBlank()) invalidFolder(index, "blank_name")
        return try {
            VaultFolder(
                id = id,
                name = name,
                createdAtEpochMillis = createdAt,
                updatedAtEpochMillis = updatedAt,
            )
        } catch (e: IllegalArgumentException) {
            invalidFolder(index, "model_rejected")
        }
    }

    private fun parseEntry(value: Any?, index: Int): VaultEntry {
        val map = value as? Map<*, *> ?: invalidEntry(index, "not_object")
        if (map.keys.any { it !is String }) invalidEntry(index, "not_object")
        if (missingKeys(map, ENTRY_KEYS)) invalidEntry(index, "missing_field")
        if (unknownKeys(map, ENTRY_KEYS)) invalidEntry(index, "unknown_field")
        val id = entryString(map, "id", index, "id_type")
        val site = entryString(map, "site", index, "site_type")
        val title = entryString(map, "title", index, "title_type")
        val username = entryString(map, "username", index, "username_type")
        val password = entryString(map, "password", index, "password_type")
        val notes = entryString(map, "notes", index, "notes_type")
        val folderId = entryNullableString(map, "folderId", index, "folder_id_type")
        val createdAt = entryLong(map, "createdAtEpochMillis", index, "created_at_type")
        val updatedAt = entryLong(map, "updatedAtEpochMillis", index, "updated_at_type")
        val lastUsedAt = entryNullableLong(map, "lastUsedAtEpochMillis", index, "last_used_at_type")
        if (id.isBlank()) invalidEntry(index, "blank_id")
        if (site.isBlank()) invalidEntry(index, "blank_site")
        return try {
            VaultEntry(
                id = id,
                site = site,
                title = title,
                username = username,
                password = password,
                notes = notes,
                folderId = folderId,
                createdAtEpochMillis = createdAt,
                updatedAtEpochMillis = updatedAt,
                lastUsedAtEpochMillis = lastUsedAt,
            )
        } catch (e: IllegalArgumentException) {
            invalidEntry(index, "model_rejected")
        }
    }

    private fun folderString(map: Map<*, *>, key: String, index: Int, reason: String): String {
        val value = map[key] as? String ?: invalidFolder(index, reason)
        enforceFieldLength(value)
        return value
    }

    private fun folderLong(map: Map<*, *>, key: String, index: Int, reason: String): Long {
        return map[key] as? Long ?: invalidFolder(index, reason)
    }

    private fun entryString(map: Map<*, *>, key: String, index: Int, reason: String): String {
        val value = map[key] as? String ?: invalidEntry(index, reason)
        enforceFieldLength(value)
        return value
    }

    private fun entryNullableString(map: Map<*, *>, key: String, index: Int, reason: String): String? {
        if (!map.containsKey(key)) invalidEntry(index, reason)
        val raw = map[key] ?: return null
        val value = raw as? String ?: invalidEntry(index, reason)
        enforceFieldLength(value)
        return value
    }

    private fun entryLong(map: Map<*, *>, key: String, index: Int, reason: String): Long {
        return map[key] as? Long ?: invalidEntry(index, reason)
    }

    private fun entryNullableLong(map: Map<*, *>, key: String, index: Int, reason: String): Long? {
        if (!map.containsKey(key)) invalidEntry(index, reason)
        val raw = map[key] ?: return null
        return raw as? Long ?: invalidEntry(index, reason)
    }

    private fun enforceFieldLength(value: String) {
        if (value.length > MAX_FIELD_CHARS) {
            throw PayloadFailure(
                VaultBackupError.PayloadTooLarge(MAX_FIELD_CHARS, VaultBackupLimit.FIELD_LENGTH),
            )
        }
    }

    private fun missingKeys(map: Map<*, *>, required: Set<String>): Boolean =
        required.any { key -> !map.containsKey(key) }

    private fun unknownKeys(map: Map<*, *>, allowed: Set<String>): Boolean =
        map.keys.any { key -> key !is String || key !in allowed }

    private fun failPayload(reason: String): Nothing =
        throw PayloadFailure(VaultBackupError.MalformedPayload(reason))

    private fun invalidEntry(index: Int, reason: String): Nothing =
        throw PayloadFailure(VaultBackupError.InvalidEntry(index, reason))

    private fun invalidFolder(index: Int, reason: String): Nothing =
        throw PayloadFailure(VaultBackupError.InvalidFolder(index, reason))

    private fun failure(error: VaultBackupError): VaultBackupOutcome =
        VaultBackupOutcome.Failure(error)

    private fun buildPayloadJson(snapshot: VaultSnapshot, exportedAtEpochMillis: Long): String {
        val out = StringBuilder(256 + snapshot.entries.size * 192 + snapshot.folders.size * 96)
        out.append("{\"formatVersion\":").append(FORMAT_VERSION)
        out.append(",\"exportedAtEpochMillis\":").append(exportedAtEpochMillis)
        out.append(",\"folders\":[")
        snapshot.folders.forEachIndexed { index, folder ->
            if (index > 0) out.append(',')
            out.append("{\"id\":")
            VaultBackupJson.appendString(out, folder.id)
            out.append(",\"name\":")
            VaultBackupJson.appendString(out, folder.name)
            out.append(",\"createdAtEpochMillis\":").append(folder.createdAtEpochMillis)
            out.append(",\"updatedAtEpochMillis\":").append(folder.updatedAtEpochMillis)
            out.append('}')
        }
        out.append("],\"entries\":[")
        snapshot.entries.forEachIndexed { index, entry ->
            if (index > 0) out.append(',')
            out.append("{\"id\":")
            VaultBackupJson.appendString(out, entry.id)
            out.append(",\"site\":")
            VaultBackupJson.appendString(out, entry.site)
            out.append(",\"title\":")
            VaultBackupJson.appendString(out, entry.title)
            out.append(",\"username\":")
            VaultBackupJson.appendString(out, entry.username)
            out.append(",\"password\":")
            VaultBackupJson.appendString(out, entry.password)
            out.append(",\"notes\":")
            VaultBackupJson.appendString(out, entry.notes)
            out.append(",\"folderId\":")
            val folderId = entry.folderId
            if (folderId == null) out.append("null") else VaultBackupJson.appendString(out, folderId)
            out.append(",\"createdAtEpochMillis\":").append(entry.createdAtEpochMillis)
            out.append(",\"updatedAtEpochMillis\":").append(entry.updatedAtEpochMillis)
            out.append(",\"lastUsedAtEpochMillis\":")
            val lastUsedAt = entry.lastUsedAtEpochMillis
            if (lastUsedAt == null) {
                out.append("null")
            } else {
                out.append(lastUsedAt)
            }
            out.append('}')
        }
        out.append("]}")
        return out.toString()
    }

    private class PayloadFailure(val error: VaultBackupError) : Exception(error.code)

    private fun decodeUtf8Strict(bytes: ByteArray): String? {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }

    private fun writeIterations(header: ByteArray, value: Int) {
        header[ITERATIONS_OFFSET] = ((value ushr 24) and 0xFF).toByte()
        header[ITERATIONS_OFFSET + 1] = ((value ushr 16) and 0xFF).toByte()
        header[ITERATIONS_OFFSET + 2] = ((value ushr 8) and 0xFF).toByte()
        header[ITERATIONS_OFFSET + 3] = (value and 0xFF).toByte()
    }

    private fun readIterations(bytes: ByteArray): Long {
        return ((bytes[ITERATIONS_OFFSET].toLong() and 0xFF) shl 24) or
            ((bytes[ITERATIONS_OFFSET + 1].toLong() and 0xFF) shl 16) or
            ((bytes[ITERATIONS_OFFSET + 2].toLong() and 0xFF) shl 8) or
            (bytes[ITERATIONS_OFFSET + 3].toLong() and 0xFF)
    }

    companion object {
        /** ASCII magic bytes at the start of every vault backup envelope. */
        const val MAGIC: String = "HDMVBK"

        /** Current envelope and payload format version. */
        const val FORMAT_VERSION: Int = 1

        /** Default PBKDF2-HMAC-SHA256 iteration count, matching `BackupCrypto.DEFAULT_ITERATIONS`. */
        const val DEFAULT_ITERATIONS: Int = 600_000

        /** Smallest accepted iteration count on export and import. */
        const val MIN_ITERATIONS: Int = 10_000

        /** Largest accepted iteration count on export and import (bounds import-side DoS). */
        const val MAX_ITERATIONS: Int = 2_000_000

        /** Minimum non-blank export password length, in UTF-16 code units (`String.length`). */
        const val MIN_PASSWORD_LENGTH: Int = 8

        /** Maximum accepted envelope size in bytes. */
        const val MAX_ENVELOPE_BYTES: Int = 64 * 1024 * 1024

        /** Maximum accepted decrypted payload size in bytes. */
        const val MAX_PLAINTEXT_BYTES: Int = 32 * 1024 * 1024

        /** Maximum number of entries in a snapshot. */
        const val MAX_ENTRIES: Int = 200_000

        /** Maximum number of folders in a snapshot. */
        const val MAX_FOLDERS: Int = 50_000

        /** Maximum length of any single string field (code units). */
        const val MAX_FIELD_CHARS: Int = 1_048_576

        /** Maximum length of Base64 text accepted by [importFromBase64]. */
        const val MAX_BASE64_TEXT_CHARS: Int = ((MAX_ENVELOPE_BYTES + 2) / 3) * 4

        /** Salt length in bytes. */
        const val SALT_BYTES: Int = 16

        /** GCM IV/nonce length in bytes. */
        const val IV_BYTES: Int = 12

        /** AES-GCM authentication tag length in bits (128). */
        const val TAG_BITS: Int = 128

        /** Envelope header size in bytes: magic(6) + version(1) + flags(1) + iterations(4) + salt(16) + IV(12). */
        const val HEADER_SIZE: Int = 40

        /** Smallest valid envelope: header plus the 16-byte GCM tag. */
        const val MIN_ENVELOPE_BYTES: Int = HEADER_SIZE + TAG_BITS / 8

        private const val VERSION_OFFSET = 6
        private const val FLAGS_OFFSET = 7
        private const val ITERATIONS_OFFSET = 8
        private const val SALT_OFFSET = 12
        private const val IV_OFFSET = 28
        private const val FLAGS_ENCRYPTED = 1
        private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
        private const val KEY_BITS = 256
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"

        private val MAGIC_BYTES = MAGIC.toByteArray(Charsets.US_ASCII).also {
            check(it.size == 6) { "MAGIC must be six ASCII bytes" }
        }

        private val ROOT_KEYS = setOf("formatVersion", "exportedAtEpochMillis", "folders", "entries")
        private val FOLDER_KEYS = setOf("id", "name", "createdAtEpochMillis", "updatedAtEpochMillis")
        private val ENTRY_KEYS = setOf(
            "id",
            "site",
            "title",
            "username",
            "password",
            "notes",
            "folderId",
            "createdAtEpochMillis",
            "updatedAtEpochMillis",
            "lastUsedAtEpochMillis",
        )

        /**
         * Cheap header sniff for file-picker flows: true when [bytes] start with the
         * [MAGIC] bytes. Does not run crypto or validate the rest of the envelope.
         */
        fun looksLikeVaultBackup(bytes: ByteArray): Boolean {
            if (bytes.size < MAGIC_BYTES.size) return false
            for (i in MAGIC_BYTES.indices) if (bytes[i] != MAGIC_BYTES[i]) return false
            return true
        }
    }
}

/** Quantity/size guard categories for [VaultBackupError.PayloadTooLarge]. */
enum class VaultBackupLimit {
    ENVELOPE_BYTES,
    PLAINTEXT_BYTES,
    FOLDER_COUNT,
    ENTRY_COUNT,
    FIELD_LENGTH,
}

/**
 * Typed vault backup export/import failure. Every subtype renders only fixed reason codes and
 * safe numbers in `toString()`; no password, plaintext entry field, or payload content is ever
 * stored in or rendered by an error.
 */
sealed interface VaultBackupError {
    /** Stable, secret-free machine code suitable for UI error mapping. */
    val code: String

    /** Export attempted with an empty or whitespace-only password. */
    data object PasswordRequired : VaultBackupError {
        override val code: String get() = "password_required"
        override fun toString(): String = "PasswordRequired"
    }

    /** Export attempted with a non-blank password shorter than [minimumLength]. */
    data class WeakPassword(val minimumLength: Int = VaultBackupCodec.MIN_PASSWORD_LENGTH) : VaultBackupError {
        override val code: String get() = "weak_password"
        override fun toString(): String = "WeakPassword(minimumLength=$minimumLength)"
    }

    /** Envelope is shorter than the minimum valid size (header plus GCM tag). */
    data object Truncated : VaultBackupError {
        override val code: String get() = "truncated"
        override fun toString(): String = "Truncated"
    }

    /** Envelope header is structurally invalid; [reason] is a fixed code such as `invalid_magic`. */
    data class MalformedEnvelope(val reason: String) : VaultBackupError {
        override val code: String get() = "malformed_envelope"
        override fun toString(): String = "MalformedEnvelope(reason=$reason)"
    }

    /** Envelope or payload format version is not supported by this codec. */
    data class UnsupportedVersion(val version: Long) : VaultBackupError {
        override val code: String get() = "unsupported_version"
        override fun toString(): String = "UnsupportedVersion(version=$version)"
    }

    /** Envelope iteration count is outside [VaultBackupCodec.MIN_ITERATIONS]..[VaultBackupCodec.MAX_ITERATIONS]. */
    data class InvalidIterations(val iterations: Long) : VaultBackupError {
        override val code: String get() = "invalid_iterations"
        override fun toString(): String = "InvalidIterations(iterations=$iterations)"
    }

    /**
     * Decryption failed: wrong password, tampered header/ciphertext/tag, or corrupt envelope.
     * AES-GCM makes these cases cryptographically indistinguishable, so the codec deliberately
     * reports a single error for all of them.
     */
    data object WrongPasswordOrCorrupt : VaultBackupError {
        override val code: String get() = "wrong_password_or_corrupt"
        override fun toString(): String = "WrongPasswordOrCorrupt"
    }

    /** A size/quantity guard was exceeded. [limit] is the maximum allowed value. */
    data class PayloadTooLarge(
        val limit: Int,
        val kind: VaultBackupLimit = VaultBackupLimit.ENVELOPE_BYTES,
    ) : VaultBackupError {
        override val code: String get() = "payload_too_large"
        override fun toString(): String = "PayloadTooLarge(limit=$limit, kind=$kind)"
    }

    /** Decrypted payload is not valid strict JSON/schema; [reason] is a fixed, secret-free code. */
    data class MalformedPayload(val reason: String) : VaultBackupError {
        override val code: String get() = "malformed_payload"
        override fun toString(): String = "MalformedPayload(reason=$reason)"
    }

    /** Entry at [index] failed validation; [reason] is a fixed, secret-free code. */
    data class InvalidEntry(val index: Int, val reason: String) : VaultBackupError {
        override val code: String get() = "invalid_entry"
        override fun toString(): String = "InvalidEntry(index=$index, reason=$reason)"
    }

    /** Folder at [index] failed validation; [reason] is a fixed, secret-free code. */
    data class InvalidFolder(val index: Int, val reason: String) : VaultBackupError {
        override val code: String get() = "invalid_folder"
        override fun toString(): String = "InvalidFolder(index=$index, reason=$reason)"
    }

    /** Platform crypto provider failed unexpectedly (environment problem, not input data). */
    data class CryptoUnavailable(val reason: String) : VaultBackupError {
        override val code: String get() = "crypto_unavailable"
        override fun toString(): String = "CryptoUnavailable(reason=$reason)"
    }
}

/**
 * Decrypted vault backup. [toString] is redacted to counts and metadata only: function bodies
 * (entry fields, notes, usernames, passwords) are never rendered.
 */
data class VaultBackup(
    val snapshot: VaultSnapshot,
    val exportedAtEpochMillis: Long,
    val version: Int,
) {
    override fun toString(): String =
        "VaultBackup(version=$version, exportedAtEpochMillis=$exportedAtEpochMillis, " +
            "folders=${snapshot.folders.size}, entries=${snapshot.entries.size})"
}

/** Result of [VaultBackupCodec.import] / [VaultBackupCodec.importFromBase64]. */
sealed interface VaultBackupOutcome {
    /** Decryption, parsing, and validation succeeded. */
    data class Success(val backup: VaultBackup) : VaultBackupOutcome {
        override fun toString(): String = "Success($backup)"
    }

    /** Typed failure; never carries secret material. */
    data class Failure(val error: VaultBackupError) : VaultBackupOutcome {
        override fun toString(): String = "Failure($error)"
    }
}

/** Result of [VaultBackupCodec.export]: raw encrypted envelope bytes or a typed failure. */
sealed interface VaultBackupExportResult {
    /** Encrypted envelope bytes; safe to write to a file or document provider. */
    class Success(val bytes: ByteArray) : VaultBackupExportResult {
        override fun toString(): String = "Success(bytes=${bytes.size})"
    }

    /** Typed failure; never carries secret material. */
    data class Failure(val error: VaultBackupError) : VaultBackupExportResult
}

/** Result of [VaultBackupCodec.exportToBase64]: Base64 text of the encrypted envelope or failure. */
sealed interface VaultBackupBase64ExportResult {
    /** Standard Base64 text of the encrypted envelope (no line wrapping). */
    class Success(val text: String) : VaultBackupBase64ExportResult {
        override fun toString(): String = "Success(textLength=${text.length})"
    }

    /** Typed failure; never carries secret material. */
    data class Failure(val error: VaultBackupError) : VaultBackupBase64ExportResult
}
