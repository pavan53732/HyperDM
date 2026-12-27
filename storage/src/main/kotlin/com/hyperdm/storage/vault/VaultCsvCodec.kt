package com.hyperdm.storage.vault

import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultSnapshot
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Password-manager CSV formats understood by [VaultCsvCodec].
 *
 * Detection is header-driven and strict: the header row (after stripping a UTF-8 BOM) must match
 * one of the accepted signatures below exactly after trimming each cell and lower-casing it
 * with [Locale.ROOT]. Column order matters. Files whose header matches none of the signatures
 * resolve to [UNKNOWN] (and [VaultCsvCodec.import] throws [VaultCsvError.UnrecognizedFormat]).
 *
 * Accepted headers (as of current exporter releases):
 *
 * | Format | Accepted header(s) |
 * |---|---|
 * | [GOOGLE_PASSWORD_MANAGER] | `name,url,username,password,note` (Chrome 117+ / passwords.google.com) |
 * | [CHROME_LEGACY] | `name,url,username,password` (older Chrome `Login Data` CSV export) |
 * | [FIREFOX] | `url,username,password,httpRealm,formActionOrigin,guid,timeCreated,timeLastUsed,timePasswordChanged` |
 * | [SAFARI] | `Title,URL,Username,Password,Notes` (older Safari) and `Title,URL,Username,Password,Notes,OTPAuth` (newer Safari) |
 * | [BITWARDEN] | `folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp` |
 * | [ONEPASSWORD] | `Title,Url,Username,Password,OTPAuth` and `title,website,username,password,notes` |
 *
 * Precedence (when a header could conceivably match more than one signature): Bitwarden,
 * Firefox, Google Password Manager, Chrome legacy, Safari (with `OTPAuth`, then without),
 * 1Password (`OTPAuth` variant, then `website` variant). In practice the signatures are
 * disjoint once normalised, so there is no silent guessing: an unrecognised header is a typed
 * error rather than a best-effort parse.
 */
enum class VaultCsvFormat {
    /** Google Password Manager (passwords.google.com): `name,url,username,password,note`. */
    GOOGLE_PASSWORD_MANAGER,

    /** Legacy Chrome export: `name,url,username,password` (no notes column). */
    CHROME_LEGACY,

    /** Firefox `logins.csv`: `url,username,password,httpRealm,formActionOrigin,guid,timeCreated,timeLastUsed,timePasswordChanged`. */
    FIREFOX,

    /** Safari Passwords export: `Title,URL,Username,Password,Notes` with optional trailing `OTPAuth`. */
    SAFARI,

    /** Bitwarden CSV vault export: `folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp`. */
    BITWARDEN,

    /**
     * 1Password CSV export. Both the canonical `Title,Url,Username,Password,OTPAuth` header and
     * the `title,website,username,password,notes` variant are accepted.
     */
    ONEPASSWORD,

    /** No accepted header matched, or the input was not parseable as a CSV header. */
    UNKNOWN,
}

/** CSV import limits guarding against oversized or adversarial input. */
data class VaultCsvLimits(
    /** Maximum accepted input length, in UTF-16 code units (Java/Kotlin `String.length`). */
    val maxInputChars: Int = DEFAULT_MAX_INPUT_CHARS,
    /** Maximum accepted data records after the header row, including skipped/blank rows. */
    val maxDataRows: Int = DEFAULT_MAX_DATA_ROWS,
) {
    init {
        require(maxInputChars > 0) { "maxInputChars must be positive." }
        require(maxDataRows >= 0) { "maxDataRows must not be negative." }
    }

    companion object {
        /** 20 MiB expressed as characters (20 * 1024 * 1024). */
        const val DEFAULT_MAX_INPUT_CHARS: Int = 20 * 1024 * 1024

        /** 100,000 data rows. */
        const val DEFAULT_MAX_DATA_ROWS: Int = 100_000

        val Default: VaultCsvLimits = VaultCsvLimits()
    }
}

/** Which limit a [VaultCsvError.TooLarge] refers to. */
enum class VaultCsvLimitKind {
    /** Total input length in characters. */
    INPUT_CHARS,

    /** Number of data records after the header row. */
    DATA_ROWS,
}

/** Why a CSV document could not be parsed at the syntax level. */
enum class VaultCsvMalformedReason {
    /** A quoted field was still open when the input ended. */
    UNTERMINATED_QUOTE,

    /** After a closing quote the next character was not `,`, CR, LF or end of input. */
    UNEXPECTED_CHARACTER_AFTER_QUOTE,

    /** A bare `"` appeared inside an unquoted field. */
    UNESCAPED_QUOTE_IN_UNQUOTED_FIELD,

    /** A NUL (`U+0000`) character appeared anywhere in the input. */
    NUL_CHARACTER,
}

/**
 * Typed fatal errors for CSV import/export. [toString] and messages contain only structural
 * facts (row numbers, reason codes, limits, format names); they never include field values, so
 * safe to log.
 *
 * Contract: [VaultCsvCodec.import] throws a [VaultCsvError] only for document-level problems
 * (empty input, unrecognised header, syntax error, size/row limit, broken id generator).
 * Row-level issues never throw: they are reported as [VaultCsvSkippedRow] or
 * [VaultCsvWarning] in the returned [VaultCsvImportResult].
 */
sealed class VaultCsvError(message: String) : Exception(message) {
    /** Input was empty, whitespace-only, or only a BOM. */
    object EmptyInput : VaultCsvError("CSV input is empty.")

    /** The header row matched no accepted format (or did not match the explicitly chosen one). */
    data class UnrecognizedFormat(val columnCount: Int) :
        VaultCsvError("Unrecognized or malformed CSV header ($columnCount columns).")

    /** The document is not RFC 4180-parseable. [row] is the 1-based physical record number. */
    data class MalformedCsv(val row: Int, val reason: VaultCsvMalformedReason) :
        VaultCsvError("Malformed CSV at row $row: ${reason.name}.")

    /** The input exceeded a configured [VaultCsvLimits] guard. */
    data class TooLarge(val kind: VaultCsvLimitKind, val limit: Int) :
        VaultCsvError("CSV input exceeds the ${kind.name} limit of $limit.")

    /** The requested target format cannot represent the vault. */
    data class UnsupportedExportFormat(val format: VaultCsvFormat) :
        VaultCsvError("CSV export is not supported for format ${format.name}.")

    /**
     * The injected id generator returned a blank id or one already used in this import at
     * 1-based data [row].
     */
    data class InvalidGeneratedId(val row: Int) :
        VaultCsvError("Id generator returned a blank or duplicate id at data row $row.")
}

/** Non-fatal note about an imported row. Carries only the 1-based data row and a code. */
enum class VaultCsvWarningCode {
    /** The row had no URL; the entry's `site` was taken from its title instead. */
    SITE_DERIVED_FROM_TITLE,

    /** The row's title was blank and was derived from the site host. */
    TITLE_DERIVED_FROM_SITE,

    /** The username cell was empty/whitespace. The row was still imported. */
    MISSING_USERNAME,

    /** The password cell was empty/whitespace. The row was still imported. */
    MISSING_PASSWORD,

    /** An OTP/TOTP secret was present and was dropped (the vault has no TOTP field). */
    TOTP_NOT_IMPORTED,

    /** Bitwarden `favorite` was truthy; the vault has no favourite flag, so it was dropped. */
    FAVORITE_NOT_IMPORTED,

    /** Bitwarden custom `fields` were present and dropped (never copied into notes). */
    CUSTOM_FIELDS_NOT_IMPORTED,

    /** Bitwarden `login_uri` held several newline-separated URIs; only the first was kept. */
    MULTIPLE_URIS_TRUNCATED,
}

/** A non-fatal warning attached to an imported row. [row] is 1-based among data rows. */
data class VaultCsvWarning(
    val row: Int,
    val code: VaultCsvWarningCode,
) {
    init {
        require(row >= 1) { "Warning row must be 1-based." }
    }
}

/** Why a data row was not imported. [row] is 1-based among data rows. */
enum class VaultCsvSkipReason {
    /** Every field in the record was blank. */
    EMPTY_ROW,

    /** The record had non-blank fields beyond the header width. */
    ROW_WIDTH_MISMATCH,

    /** Bitwarden row whose `type` is not a login (`1`), e.g. note/card/identity. */
    NOT_A_LOGIN,

    /** Both the site URL and the title were blank, so no valid non-blank site exists. */
    MISSING_SITE,
}

/** A data row that was skipped. Carries only the 1-based data row and a reason code. */
data class VaultCsvSkippedRow(
    val row: Int,
    val reason: VaultCsvSkipReason,
) {
    init {
        require(row >= 1) { "Skipped row must be 1-based." }
    }
}

/**
 * Outcome of a successful [VaultCsvCodec.import].
 *
 * Every data row after the header is either imported ([entries]) or listed in [skipped], so
 * `totalRows == importedCount + skipped.size` always holds. [warnings] attach only to imported
 * rows. [entries] use fresh generated ids and folders use deterministic content-derived ids.
 *
 * [toString] intentionally omits entries, folders and all field values so it is safe to log.
 */
data class VaultCsvImportResult(
    val entries: List<VaultEntry>,
    val folders: List<VaultFolder>,
    val format: VaultCsvFormat,
    val warnings: List<VaultCsvWarning>,
    val skipped: List<VaultCsvSkippedRow>,
    val totalRows: Int,
    val importedCount: Int = entries.size,
) {
    init {
        require(importedCount == entries.size) { "importedCount must equal entries.size." }
        require(totalRows == entries.size + skipped.size) {
            "totalRows must equal imported plus skipped rows."
        }
    }

    override fun toString(): String =
        "VaultCsvImportResult(format=${format.name}, importedCount=$importedCount, " +
            "totalRows=$totalRows, folders=${folders.size}, warnings=${warnings.size}, " +
            "skipped=${skipped.size})"
}

/** Losses that occurred while exporting to a format with fewer columns. */
enum class VaultCsvExportWarningCode {
    /** The target format has no folder column; the entry's folder membership was not written. */
    FOLDER_NOT_EXPORTED,

    /** The entry referenced a `folderId` that is not present in the snapshot's folders. */
    UNKNOWN_FOLDER_REFERENCE,
}

/** Export warning for the entry at 1-based [entryIndex] among exported entries. */
data class VaultCsvExportWarning(
    val entryIndex: Int,
    val code: VaultCsvExportWarningCode,
) {
    init {
        require(entryIndex >= 1) { "Export warning entryIndex must be 1-based." }
    }
}

/**
 * Outcome of [VaultCsvCodec.export].
 *
 * **The CSV is plaintext.** [csv] contains every username, password and note in clear text. The
 * caller is responsible for warning the user, picking a secure destination (not world-readable
 * storage, not an untrusted share target) and deleting temporary copies. Encrypted vault backup
 * is a separate concern (W13-05). This codec performs no file I/O; it only builds the String.
 *
 * [toString] redacts [csv] and is safe to log; the data class `equals`/`hashCode` still compare
 * the CSV content, so avoid logging failures that embed whole instances.
 */
data class VaultCsvExportResult(
    val csv: String,
    val entryCount: Int,
    val warnings: List<VaultCsvExportWarning> = emptyList(),
) {
    override fun toString(): String =
        "VaultCsvExportResult(entryCount=$entryCount, warnings=${warnings.size}, csv=<redacted>)"
}

/**
 * Pure-Kotlin, dependency-free CSV import/export codec for HyperDM's password vault
 * (catalog 2.13.4, worker W13-04). Works on plain JVM unit tests and Android alike; it has no
 * file, network, Android or JSON dependencies.
 *
 * ## CSV syntax (RFC 4180, implemented here)
 * - Quoted fields: `"..."`, with embedded commas, CR, LF and CRLF preserved verbatim, and `""`
 *   decoding to one `"`. Quote all fields on export.
 * - Record terminators: CRLF, LF or CR; the final record may omit a terminator.
 * - A single leading UTF-8 BOM (`U+FEFF`) is stripped on read.
 * - Trailing CR/LF-only lines are ignored. Blank records between data rows are counted in
 *   [VaultCsvImportResult.totalRows] and skipped with [VaultCsvSkipReason.EMPTY_ROW].
 * - Rows shorter than the header are padded with empty strings (common when exporters trim
 *   trailing empty columns). Rows longer than the header are accepted only when every extra
 *   field is blank; otherwise the row is skipped with [VaultCsvSkipReason.ROW_WIDTH_MISMATCH].
 * - Structural errors are fatal and typed: unterminated quote, characters after a closing
 *   quote, a bare quote in an unquoted field, NUL characters ([VaultCsvError.MalformedCsv]),
 *   input over [VaultCsvLimits.maxInputChars] or records over [VaultCsvLimits.maxDataRows]
 *   ([VaultCsvError.TooLarge]). No raw exception escapes for attacker-controlled input.
 * - Password/username/notes/title values are preserved verbatim (no trimming). Site URLs,
 *   folder names and Bitwarden's `type`/`favorite` are trimmed.
 *
 * ## Import mapping (documented rules)
 * - `site` comes from `url` (Chrome/Google/Firefox/Safari), `website` (1Password `website`
 *   variant) or the first newline-separated entry of Bitwarden `login_uri`; it is kept as
 *   written (bare host or full URL) and only trimmed. Bitwarden `login_uri` with more than one
 *   non-blank line keeps the first and emits [VaultCsvWarningCode.MULTIPLE_URIS_TRUNCATED].
 * - If the URL cell is blank the title is used as `site` with
 *   [VaultCsvWarningCode.SITE_DERIVED_FROM_TITLE]. If both are blank the row is skipped with
 *   [VaultCsvSkipReason.MISSING_SITE] (this preserves `VaultEntry`'s non-blank `site`
 *   invariant and avoids inventing a fake site that autofill could match).
 * - `title` comes from `name`/`title` verbatim; when blank it becomes the site's host label
 *   (e.g. `sub.example.com`, or the bare site when no host can be extracted) and emits
 *   [VaultCsvWarningCode.TITLE_DERIVED_FROM_SITE] only for formats that have a title column.
 *   Firefox has no title column, so its title is always derived from the host without warning.
 * - `username`/`password`/`notes` are mapped verbatim; blank ones emit
 *   [VaultCsvWarningCode.MISSING_USERNAME]/[VaultCsvWarningCode.MISSING_PASSWORD] but the row
 *   is still imported (partial rows are preserved).
 * - Bitwarden `folder` (trimmed, non-blank) creates/dedupes a [VaultFolder] per exact name and
 *   assigns `folderId` for **imported** rows only (skipped rows never create folders). Folder
 *   ids are deterministic: `csv-folder-` + SHA-256 hex of the name.
 *   Other formats have no folder/column mapping (1Password tags are not in the accepted
 *   headers and are not imported). Folder timestamps are 0.
 * - Bitwarden rows whose `type` is not the integer `1` (login) are skipped with
 *   [VaultCsvSkipReason.NOT_A_LOGIN] (types 2/3/4 = note/card/identity, blank or invalid).
 * - TOTP/OTP secrets (Bitwarden `login_totp`, Safari/1Password `OTPAuth`) are **dropped** with
 *   [VaultCsvWarningCode.TOTP_NOT_IMPORTED]. The vault has no TOTP field and the secret is never
 *   copied into notes or into the warning text.
 * - Bitwarden `fields` (custom fields) are dropped with
 *   [VaultCsvWarningCode.CUSTOM_FIELDS_NOT_IMPORTED]; `reprompt` is ignored; `favorite` truthy
 *   (`1`/`true`) emits [VaultCsvWarningCode.FAVORITE_NOT_IMPORTED].
 * - Firefox timestamps (`timeCreated`, `timePasswordChanged`, `timeLastUsed`): a value is used
 *   only when it parses as a Long in [MIN_PLAUSIBLE_EPOCH_MILLIS]..[MAX_PLAUSIBLE_EPOCH_MILLIS]
 *   (2000-01-01 to 2100-01-01 UTC, milliseconds); otherwise it is ignored. `httpRealm`,
 *   `formActionOrigin` and `guid` are ignored. Other formats import timestamps as 0 / null.
 * - Every imported row receives a fresh id from [idGenerator], called once per imported row in
 *   row order (never for skipped rows). A blank or duplicate generated id is a typed
 *   [VaultCsvError.InvalidGeneratedId]. Duplicate logins are all kept (multi-account).
 * - Warnings for one row are emitted in this fixed order: `SITE_DERIVED_FROM_TITLE`,
 *   `TITLE_DERIVED_FROM_SITE`, `MISSING_USERNAME`, `MISSING_PASSWORD`, `TOTP_NOT_IMPORTED`,
 *   `FAVORITE_NOT_IMPORTED`, `CUSTOM_FIELDS_NOT_IMPORTED`, `MULTIPLE_URIS_TRUNCATED`.
 *   Warning and skip `row` numbers are 1-based data rows (first row after the header is 1).
 *
 * ## Export
 * [export] supports [VaultCsvFormat.BITWARDEN] (default; folders, notes, username, password and
 * site round-trip) and [VaultCsvFormat.GOOGLE_PASSWORD_MANAGER] (`name,url,username,password,note`;
 * notes round-trip but folder membership is not representable and emits
 * [VaultCsvExportWarningCode.FOLDER_NOT_EXPORTED]). Bitwarden rows are written with `type=1`,
 * `favorite=0`, `reprompt=0`, empty `fields`/`login_totp`, and folder names looked up from
 * [VaultSnapshot.folders] (missing folder ids emit
 * [VaultCsvExportWarningCode.UNKNOWN_FOLDER_REFERENCE]). Empty folders are not representable in
 * CSV and are not written. All other formats throw [VaultCsvError.UnsupportedExportFormat].
 *
 * Export writes RFC 4180 with CRLF record terminators and quotes **every** field (including
 * headers) so numeric-looking passwords such as `00123` or long digit strings are never
 * reinterpreted by spreadsheet tools. [includeBom] defaults to `false`: plain UTF-8 without a
 * BOM is preferred on Android and is what this importer expects, while callers producing a
 * file for Excel on Windows may pass `true` (a leading `U+FEFF` is prepended; import strips it).
 *
 * CSV round-trip preserves entry content (site, title, username, password, notes, folder
 * name) but not ids (regenerated on import), timestamps/lastUsed, empty folder definitions, or
 * values containing NUL (which the importer rejects as malformed). Exporting is deterministic
 * for a given snapshot: entries are written in snapshot order.
 */
object VaultCsvCodec {

    /** Earliest timestamp treated as plausible Firefox epoch milliseconds (2000-01-01 UTC). */
    const val MIN_PLAUSIBLE_EPOCH_MILLIS: Long = 946_684_800_000L

    /** Latest timestamp treated as plausible Firefox epoch milliseconds (2100-01-01 UTC). */
    const val MAX_PLAUSIBLE_EPOCH_MILLIS: Long = 4_102_444_800_000L

    private const val BOM: Char = '\uFEFF'
    private const val FOLDER_ID_PREFIX: String = "csv-folder-"

    private val BITWARDEN_HEADER = listOf(
        "folder", "favorite", "type", "name", "notes", "fields", "reprompt",
        "login_uri", "login_username", "login_password", "login_totp",
    )
    private val FIREFOX_HEADER = listOf(
        "url", "username", "password", "httprealm", "formactionorigin", "guid",
        "timecreated", "timelastused", "timepasswordchanged",
    )
    private val GOOGLE_PASSWORD_MANAGER_HEADER = listOf(
        "name", "url", "username", "password", "note",
    )
    private val CHROME_LEGACY_HEADER = listOf(
        "name", "url", "username", "password",
    )
    private val SAFARI_HEADER = listOf("title", "url", "username", "password", "notes")
    private val SAFARI_OTP_HEADER = listOf("title", "url", "username", "password", "notes", "otpauth")
    private val ONEPASSWORD_HEADER = listOf("title", "url", "username", "password", "otpauth")
    private val ONEPASSWORD_WEBSITE_HEADER = listOf("title", "website", "username", "password", "notes")

    /**
     * Accepted normalised header signatures in documented precedence order.
     * Header cells are trimmed and lower-cased with [Locale.ROOT] before comparison.
     */
    private val ACCEPTED_HEADERS: List<Pair<VaultCsvFormat, List<String>>> = listOf(
        VaultCsvFormat.BITWARDEN to BITWARDEN_HEADER,
        VaultCsvFormat.FIREFOX to FIREFOX_HEADER,
        VaultCsvFormat.GOOGLE_PASSWORD_MANAGER to GOOGLE_PASSWORD_MANAGER_HEADER,
        VaultCsvFormat.CHROME_LEGACY to CHROME_LEGACY_HEADER,
        VaultCsvFormat.SAFARI to SAFARI_OTP_HEADER,
        VaultCsvFormat.SAFARI to SAFARI_HEADER,
        VaultCsvFormat.ONEPASSWORD to ONEPASSWORD_HEADER,
        VaultCsvFormat.ONEPASSWORD to ONEPASSWORD_WEBSITE_HEADER,
    )

    /**
     * Detects the CSV format from a header row or from a whole CSV document.
     *
     * Only the first record is inspected (leading UTF-8 BOM stripped; cells trimmed and
     * lower-cased with [Locale.ROOT]). This function never throws: empty, blank, unparseable or
     * unrecognised input returns [VaultCsvFormat.UNKNOWN].
     */
    fun detectFormat(headerOrText: String): VaultCsvFormat {
        val stripped = stripBom(headerOrText)
        if (stripped.isBlank()) return VaultCsvFormat.UNKNOWN
        return try {
            val reader = CsvRecordReader(stripped)
            val first = reader.nextRecord() ?: return VaultCsvFormat.UNKNOWN
            matchFormat(normalizeHeader(first)) ?: VaultCsvFormat.UNKNOWN
        } catch (_: VaultCsvError) {
            VaultCsvFormat.UNKNOWN
        }
    }

    /**
     * Parses a password-manager CSV export into vault entries and folders.
     *
     * @param csvText raw CSV text (UTF-8 decoded by the caller). A single leading BOM is
     *   stripped. The CSV is plaintext; do not log it.
     * @param format `null` (default) auto-detects from the header; an explicit format bypasses
     *   auto-detection but the header must still match one of that format's accepted headers.
     *   Passing [VaultCsvFormat.UNKNOWN] is always [VaultCsvError.UnrecognizedFormat].
     * @param idGenerator produces an id per imported row, in row order. Defaults to random
     *   `UUID` strings; tests can inject a deterministic counter. Blank or duplicate ids throw
     *   [VaultCsvError.InvalidGeneratedId].
     * @param limits input-size and row-count guards.
     * @throws VaultCsvError.EmptyInput when the input is empty/blank.
     * @throws VaultCsvError.TooLarge when the input exceeds [limits].
     * @throws VaultCsvError.MalformedCsv on a structural CSV syntax error (fatal for the file).
     * @throws VaultCsvError.UnrecognizedFormat when the header is not accepted.
     * @throws VaultCsvError.InvalidGeneratedId when [idGenerator] misbehaves.
     *
     * Row-level problems (blank rows, Bitwarden non-login rows, missing site, extra columns,
     * missing username/password, dropped TOTP/custom fields/favourite) do not throw; they are
     * reported in [VaultCsvImportResult.skipped] and [VaultCsvImportResult.warnings].
     */
    fun import(
        csvText: String,
        format: VaultCsvFormat? = null,
        idGenerator: () -> String = { UUID.randomUUID().toString() },
        limits: VaultCsvLimits = VaultCsvLimits.Default,
    ): VaultCsvImportResult {
        if (csvText.length > limits.maxInputChars) {
            throw VaultCsvError.TooLarge(VaultCsvLimitKind.INPUT_CHARS, limits.maxInputChars)
        }
        val stripped = stripBom(csvText)
        if (stripped.isBlank()) throw VaultCsvError.EmptyInput
        // Ignore trailing CR/LF-only lines without touching spaces that may belong to a field.
        val body = stripped.trimEnd('\r', '\n')
        if (body.isBlank()) throw VaultCsvError.EmptyInput

        val reader = CsvRecordReader(body)
        val headerRecord = reader.nextRecord() ?: throw VaultCsvError.EmptyInput
        val normalizedHeader = normalizeHeader(headerRecord)
        val resolvedFormat: VaultCsvFormat = when {
            format == null -> matchFormat(normalizedHeader)
                ?: throw VaultCsvError.UnrecognizedFormat(headerRecord.size)
            format == VaultCsvFormat.UNKNOWN ->
                throw VaultCsvError.UnrecognizedFormat(headerRecord.size)
            isAcceptedFor(format, normalizedHeader) -> format
            else -> throw VaultCsvError.UnrecognizedFormat(headerRecord.size)
        }

        val columnIndex = HashMap<String, Int>(normalizedHeader.size)
        for (index in normalizedHeader.indices) columnIndex[normalizedHeader[index]] = index
        val headerWidth = headerRecord.size

        val entries = ArrayList<VaultEntry>()
        val folders = ArrayList<VaultFolder>()
        val foldersByName = LinkedHashMap<String, VaultFolder>()
        val warnings = ArrayList<VaultCsvWarning>()
        val skipped = ArrayList<VaultCsvSkippedRow>()
        val seenIds = HashSet<String>()
        var totalRows = 0

        while (true) {
            val record = reader.nextRecord() ?: break
            totalRows++
            if (totalRows > limits.maxDataRows) {
                throw VaultCsvError.TooLarge(VaultCsvLimitKind.DATA_ROWS, limits.maxDataRows)
            }
            val rowNumber = totalRows
            if (record.all { it.isBlank() }) {
                skipped.add(VaultCsvSkippedRow(rowNumber, VaultCsvSkipReason.EMPTY_ROW))
                continue
            }
            if (record.size > headerWidth &&
                record.subList(headerWidth, record.size).any { it.isNotBlank() }
            ) {
                skipped.add(VaultCsvSkippedRow(rowNumber, VaultCsvSkipReason.ROW_WIDTH_MISMATCH))
                continue
            }

            val parsed = parseRow(resolvedFormat, record, columnIndex)
            if (parsed.skipReason != null) {
                skipped.add(VaultCsvSkippedRow(rowNumber, parsed.skipReason))
                continue
            }

            var site = parsed.siteRaw.trim()
            val siteFromTitle = site.isEmpty()
            if (siteFromTitle) site = parsed.titleRaw.trim()
            if (site.isEmpty()) {
                skipped.add(VaultCsvSkippedRow(rowNumber, VaultCsvSkipReason.MISSING_SITE))
                continue
            }

            if (siteFromTitle) warnings.add(VaultCsvWarning(rowNumber, VaultCsvWarningCode.SITE_DERIVED_FROM_TITLE))

            var title = parsed.titleRaw
            if (title.isBlank()) {
                title = derivedTitle(site)
                if (parsed.titleColumnPresent) {
                    warnings.add(VaultCsvWarning(rowNumber, VaultCsvWarningCode.TITLE_DERIVED_FROM_SITE))
                }
            }

            if (parsed.username.isBlank()) {
                warnings.add(VaultCsvWarning(rowNumber, VaultCsvWarningCode.MISSING_USERNAME))
            }
            if (parsed.password.isBlank()) {
                warnings.add(VaultCsvWarning(rowNumber, VaultCsvWarningCode.MISSING_PASSWORD))
            }
            if (parsed.totpPresent) {
                warnings.add(VaultCsvWarning(rowNumber, VaultCsvWarningCode.TOTP_NOT_IMPORTED))
            }
            if (parsed.favoriteTrue) {
                warnings.add(VaultCsvWarning(rowNumber, VaultCsvWarningCode.FAVORITE_NOT_IMPORTED))
            }
            if (parsed.customFieldsPresent) {
                warnings.add(VaultCsvWarning(rowNumber, VaultCsvWarningCode.CUSTOM_FIELDS_NOT_IMPORTED))
            }
            if (parsed.multipleUriLines) {
                warnings.add(VaultCsvWarning(rowNumber, VaultCsvWarningCode.MULTIPLE_URIS_TRUNCATED))
            }

            val folderId: String? = parsed.folderName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
                val existing = foldersByName[name]
                if (existing != null) {
                    existing.id
                } else {
                    val created = VaultFolder(id = folderIdForName(name), name = name)
                    foldersByName[name] = created
                    folders.add(created)
                    created.id
                }
            }

            val entryId = idGenerator()
            if (entryId.isBlank() || !seenIds.add(entryId)) {
                throw VaultCsvError.InvalidGeneratedId(rowNumber)
            }

            val createdAt = parsed.createdAtEpochMillis
            entries.add(
                VaultEntry(
                    id = entryId,
                    site = site,
                    title = title,
                    username = parsed.username,
                    password = parsed.password,
                    notes = parsed.notes,
                    folderId = folderId,
                    createdAtEpochMillis = createdAt,
                    updatedAtEpochMillis = parsed.updatedAtEpochMillis ?: createdAt,
                    lastUsedAtEpochMillis = parsed.lastUsedAtEpochMillis,
                ),
            )
        }

        return VaultCsvImportResult(
            entries = entries,
            folders = folders,
            format = resolvedFormat,
            warnings = warnings,
            skipped = skipped,
            totalRows = totalRows,
            importedCount = entries.size,
        )
    }

    /**
     * Exports [snapshot] as an RFC 4180 CSV importable by the target format's original app or
     * by [import].
     *
     * Supported targets: [VaultCsvFormat.BITWARDEN] (default) and
     * [VaultCsvFormat.GOOGLE_PASSWORD_MANAGER]. Every other format throws
     * [VaultCsvError.UnsupportedExportFormat].
     *
     * @param includeBom prepend a UTF-8 BOM (`U+FEFF`). Defaults to `false` (plain UTF-8, Android
     *   preferred); pass `true` for Excel on Windows with non-ASCII data.
     * @return the CSV text plus entry count and any representational-loss warnings. The CSV is
     *   **plaintext**; see [VaultCsvExportResult].
     */
    fun export(
        snapshot: VaultSnapshot,
        format: VaultCsvFormat = VaultCsvFormat.BITWARDEN,
        includeBom: Boolean = false,
    ): VaultCsvExportResult {
        val folderNamesById = HashMap<String, String>(snapshot.folders.size)
        for (folder in snapshot.folders) folderNamesById[folder.id] = folder.name

        val warnings = ArrayList<VaultCsvExportWarning>()
        val header: List<String>
        val rows = ArrayList<List<String>>(snapshot.entries.size)

        when (format) {
            VaultCsvFormat.BITWARDEN -> {
                header = BITWARDEN_HEADER
                snapshot.entries.forEachIndexed { index, entry ->
                    val entryIndex = index + 1
                    val folderId = entry.folderId
                    val folderName = when {
                        folderId == null -> ""
                        folderNamesById.containsKey(folderId) -> folderNamesById.getValue(folderId)
                        else -> {
                            warnings.add(
                                VaultCsvExportWarning(
                                    entryIndex,
                                    VaultCsvExportWarningCode.UNKNOWN_FOLDER_REFERENCE,
                                ),
                            )
                            ""
                        }
                    }
                    rows.add(
                        listOf(
                            folderName,
                            "0",
                            "1",
                            entry.title,
                            entry.notes,
                            "",
                            "0",
                            entry.site,
                            entry.username,
                            entry.password,
                            "",
                        ),
                    )
                }
            }
            VaultCsvFormat.GOOGLE_PASSWORD_MANAGER -> {
                header = GOOGLE_PASSWORD_MANAGER_HEADER
                snapshot.entries.forEachIndexed { index, entry ->
                    if (entry.folderId != null) {
                        warnings.add(
                            VaultCsvExportWarning(
                                index + 1,
                                VaultCsvExportWarningCode.FOLDER_NOT_EXPORTED,
                            ),
                        )
                    }
                    rows.add(
                        listOf(
                            entry.title,
                            entry.site,
                            entry.username,
                            entry.password,
                            entry.notes,
                        ),
                    )
                }
            }
            else -> throw VaultCsvError.UnsupportedExportFormat(format)
        }

        val csv = buildCsv(header, rows, includeBom)
        return VaultCsvExportResult(csv = csv, entryCount = rows.size, warnings = warnings)
    }

    // ---------------------------------------------------------------------------------------
    // Row mapping
    // ---------------------------------------------------------------------------------------

    private class ParsedRow(
        val siteRaw: String,
        val titleRaw: String,
        val username: String,
        val password: String,
        val notes: String,
        val folderName: String? = null,
        val totpPresent: Boolean = false,
        val favoriteTrue: Boolean = false,
        val customFieldsPresent: Boolean = false,
        val multipleUriLines: Boolean = false,
        val createdAtEpochMillis: Long = 0L,
        val updatedAtEpochMillis: Long? = null,
        val lastUsedAtEpochMillis: Long? = null,
        val titleColumnPresent: Boolean = true,
        val skipReason: VaultCsvSkipReason? = null,
    )

    private fun parseRow(
        format: VaultCsvFormat,
        record: List<String>,
        columnIndex: Map<String, Int>,
    ): ParsedRow {
        fun field(name: String): String {
            val index = columnIndex[name] ?: return ""
            return if (index < record.size) record[index] else ""
        }

        return when (format) {
            VaultCsvFormat.GOOGLE_PASSWORD_MANAGER -> ParsedRow(
                siteRaw = field("url").trim(),
                titleRaw = field("name"),
                username = field("username"),
                password = field("password"),
                notes = field("note"),
            )
            VaultCsvFormat.CHROME_LEGACY -> ParsedRow(
                siteRaw = field("url").trim(),
                titleRaw = field("name"),
                username = field("username"),
                password = field("password"),
                notes = "",
            )
            VaultCsvFormat.FIREFOX -> {
                val created = parseEpochMillis(field("timecreated")) ?: 0L
                val changed = parseEpochMillis(field("timepasswordchanged"))
                val lastUsed = parseEpochMillis(field("timelastused"))
                ParsedRow(
                    siteRaw = field("url").trim(),
                    titleRaw = "",
                    username = field("username"),
                    password = field("password"),
                    notes = "",
                    createdAtEpochMillis = created,
                    updatedAtEpochMillis = changed ?: created,
                    lastUsedAtEpochMillis = lastUsed,
                    titleColumnPresent = false,
                )
            }
            VaultCsvFormat.SAFARI -> ParsedRow(
                siteRaw = field("url").trim(),
                titleRaw = field("title"),
                username = field("username"),
                password = field("password"),
                notes = field("notes"),
                totpPresent = columnIndex.containsKey("otpauth") && field("otpauth").isNotBlank(),
            )
            VaultCsvFormat.BITWARDEN -> {
                if (field("type").trim().toIntOrNull() != 1) {
                    return ParsedRow(
                        siteRaw = "",
                        titleRaw = "",
                        username = "",
                        password = "",
                        notes = "",
                        skipReason = VaultCsvSkipReason.NOT_A_LOGIN,
                    )
                }
                val uriLines = field("login_uri")
                    .split('\n', '\r')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val favoriteRaw = field("favorite").trim().lowercase(Locale.ROOT)
                ParsedRow(
                    siteRaw = uriLines.firstOrNull().orEmpty(),
                    titleRaw = field("name"),
                    username = field("login_username"),
                    password = field("login_password"),
                    notes = field("notes"),
                    folderName = field("folder").trim().ifEmpty { null },
                    totpPresent = field("login_totp").isNotBlank(),
                    favoriteTrue = favoriteRaw == "1" || favoriteRaw == "true",
                    customFieldsPresent = field("fields").isNotBlank(),
                    multipleUriLines = uriLines.size > 1,
                )
            }
            VaultCsvFormat.ONEPASSWORD -> {
                if (columnIndex.containsKey("website")) {
                    ParsedRow(
                        siteRaw = field("website").trim(),
                        titleRaw = field("title"),
                        username = field("username"),
                        password = field("password"),
                        notes = field("notes"),
                    )
                } else {
                    ParsedRow(
                        siteRaw = field("url").trim(),
                        titleRaw = field("title"),
                        username = field("username"),
                        password = field("password"),
                        notes = "",
                        totpPresent = field("otpauth").isNotBlank(),
                    )
                }
            }
            VaultCsvFormat.UNKNOWN -> throw VaultCsvError.UnrecognizedFormat(record.size)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Header handling
    // ---------------------------------------------------------------------------------------

    private fun normalizeHeader(record: List<String>): List<String> =
        record.mapIndexed { index, cell ->
            val withoutBom = if (index == 0) stripBom(cell) else cell
            withoutBom.trim().lowercase(Locale.ROOT)
        }

    private fun matchFormat(normalizedHeader: List<String>): VaultCsvFormat? {
        for ((format, signature) in ACCEPTED_HEADERS) {
            if (normalizedHeader == signature) return format
        }
        return null
    }

    private fun isAcceptedFor(format: VaultCsvFormat, normalizedHeader: List<String>): Boolean =
        ACCEPTED_HEADERS.any { (candidate, signature) ->
            candidate == format && normalizedHeader == signature
        }

    // ---------------------------------------------------------------------------------------
    // Value helpers
    // ---------------------------------------------------------------------------------------

    private fun stripBom(text: String): String =
        if (text.isNotEmpty() && text[0] == BOM) text.substring(1) else text

    /**
     * Best-effort host label for a site or URL, used only for the title fallback. Never throws
     * and never returns a label containing a scheme, path, query, fragment, credentials or port.
     */
    private fun siteLabel(site: String): String {
        var value = site.trim()
        if (value.isEmpty()) return ""
        val schemeIndex = value.indexOf("://")
        if (schemeIndex >= 0) value = value.substring(schemeIndex + 3)
        var end = value.length
        for (index in value.indices) {
            val ch = value[index]
            if (ch == '/' || ch == '\\' || ch == '?' || ch == '#') {
                end = index
                break
            }
        }
        value = value.substring(0, end)
        val at = value.lastIndexOf('@')
        if (at >= 0) value = value.substring(at + 1)
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            return if (close >= 0) value.substring(0, close + 1) else value.trim()
        }
        val colon = value.lastIndexOf(':')
        if (colon >= 0 && colon < value.length - 1) {
            val afterColon = value.substring(colon + 1)
            if (afterColon.all { it.isDigit() }) value = value.substring(0, colon)
        }
        return value.trim()
    }

    private fun derivedTitle(site: String): String {
        val label = siteLabel(site)
        return if (label.isBlank()) site.trim() else label
    }

    private fun parseEpochMillis(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val value = trimmed.toLongOrNull() ?: return null
        return if (value in MIN_PLAUSIBLE_EPOCH_MILLIS..MAX_PLAUSIBLE_EPOCH_MILLIS) value else null
    }

    private fun folderIdForName(name: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(name.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        val chars = CharArray(digest.size * 2)
        for (index in digest.indices) {
            val value = digest[index].toInt() and 0xFF
            chars[index * 2] = hex[value ushr 4]
            chars[index * 2 + 1] = hex[value and 0x0F]
        }
        return FOLDER_ID_PREFIX + String(chars)
    }

    // ---------------------------------------------------------------------------------------
    // RFC 4180 writer
    // ---------------------------------------------------------------------------------------

    private fun buildCsv(header: List<String>, rows: List<List<String>>, includeBom: Boolean): String {
        val builder = StringBuilder()
        if (includeBom) builder.append(BOM)
        appendRecord(builder, header)
        for (row in rows) appendRecord(builder, row)
        return builder.toString()
    }

    private fun appendRecord(builder: StringBuilder, fields: List<String>) {
        for (index in fields.indices) {
            if (index > 0) builder.append(',')
            appendField(builder, fields[index])
        }
        builder.append("\r\n")
    }

    private fun appendField(builder: StringBuilder, value: String) {
        builder.append('"')
        for (ch in value) {
            if (ch == '"') builder.append("\"\"") else builder.append(ch)
        }
        builder.append('"')
    }

    // ---------------------------------------------------------------------------------------
    // RFC 4180 reader
    // ---------------------------------------------------------------------------------------

    /**
     * Streaming RFC 4180 reader over a String. Returns raw field values (no trimming). Throws
     * only typed [VaultCsvError.MalformedCsv] for syntax errors; row limits are enforced by the
     * caller, which counts records as it consumes them.
     */
    private class CsvRecordReader(private val text: String) {
        private var pos: Int = 0
        private var physicalRow: Int = 0

        fun nextRecord(): List<String>? {
            if (pos >= text.length) return null
            physicalRow++
            val fields = ArrayList<String>()
            while (true) {
                if (pos >= text.length) {
                    // A trailing comma before EOF starts one more (empty) field.
                    fields.add("")
                    return fields
                }
                when (text[pos]) {
                    '"' -> {
                        fields.add(readQuotedField())
                        if (pos >= text.length) return fields
                        when (text[pos]) {
                            ',' -> pos++
                            '\r' -> {
                                pos++
                                if (pos < text.length && text[pos] == '\n') pos++
                                return fields
                            }
                            '\n' -> {
                                pos++
                                return fields
                            }
                            '\u0000' -> throw malformed(VaultCsvMalformedReason.NUL_CHARACTER)
                            else -> throw malformed(VaultCsvMalformedReason.UNEXPECTED_CHARACTER_AFTER_QUOTE)
                        }
                    }
                    else -> {
                        fields.add(readUnquotedField())
                        if (pos >= text.length) return fields
                        when (text[pos]) {
                            ',' -> pos++
                            '\r' -> {
                                pos++
                                if (pos < text.length && text[pos] == '\n') pos++
                                return fields
                            }
                            '\n' -> {
                                pos++
                                return fields
                            }
                            '\u0000' -> throw malformed(VaultCsvMalformedReason.NUL_CHARACTER)
                            // readUnquotedField only stops at delimiters or throws, so this is
                            // unreachable for well-formed scanner state.
                            else -> throw malformed(VaultCsvMalformedReason.UNEXPECTED_CHARACTER_AFTER_QUOTE)
                        }
                    }
                }
            }
        }

        private fun readQuotedField(): String {
            pos++ // opening quote
            val builder = StringBuilder()
            while (true) {
                if (pos >= text.length) throw malformed(VaultCsvMalformedReason.UNTERMINATED_QUOTE)
                when (val ch = text[pos]) {
                    '"' -> {
                        if (pos + 1 < text.length && text[pos + 1] == '"') {
                            builder.append('"')
                            pos += 2
                        } else {
                            pos++
                            return builder.toString()
                        }
                    }
                    '\u0000' -> throw malformed(VaultCsvMalformedReason.NUL_CHARACTER)
                    else -> {
                        builder.append(ch)
                        pos++
                    }
                }
            }
        }

        private fun readUnquotedField(): String {
            val start = pos
            while (pos < text.length) {
                when (val ch = text[pos]) {
                    ',', '\r', '\n' -> break
                    '"' -> throw malformed(VaultCsvMalformedReason.UNESCAPED_QUOTE_IN_UNQUOTED_FIELD)
                    '\u0000' -> throw malformed(VaultCsvMalformedReason.NUL_CHARACTER)
                    else -> pos++
                }
            }
            return text.substring(start, pos)
        }

        private fun malformed(reason: VaultCsvMalformedReason): VaultCsvError.MalformedCsv =
            VaultCsvError.MalformedCsv(physicalRow, reason)
    }
}
