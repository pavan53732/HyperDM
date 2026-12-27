package com.hyperdm.storage.vault

import com.google.common.truth.Truth.assertThat
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultSnapshot
import org.junit.Test

class VaultCsvCodecTest {

    private val googleHeader = "name,url,username,password,note"
    private val chromeHeader = "name,url,username,password"
    private val firefoxHeader =
        "url,username,password,httpRealm,formActionOrigin,guid,timeCreated,timeLastUsed,timePasswordChanged"
    private val safariHeader = "Title,URL,Username,Password,Notes"
    private val safariOtpHeader = "Title,URL,Username,Password,Notes,OTPAuth"
    private val bitwardenHeader =
        "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp"
    private val onePasswordHeader = "Title,Url,Username,Password,OTPAuth"
    private val onePasswordWebsiteHeader = "title,website,username,password,notes"

    private fun sequentialIds(): () -> String {
        var next = 0
        return { "id-${++next}" }
    }

    private fun row(vararg fields: String): String =
        fields.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }

    private inline fun <reified T : Throwable> expectThrows(block: () -> Unit): T {
        try {
            block()
        } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError(
                "Expected ${T::class.java.name} but got ${t.javaClass.name}: $t",
                t,
            )
        }
        throw AssertionError("Expected ${T::class.java.name} to be thrown")
    }

    private data class EntryContent(
        val site: String,
        val title: String,
        val username: String,
        val password: String,
        val notes: String,
        val folderName: String?,
    )

    private fun contentOf(entry: VaultEntry, folders: List<VaultFolder>): EntryContent =
        EntryContent(
            site = entry.site,
            title = entry.title,
            username = entry.username,
            password = entry.password,
            notes = entry.notes,
            folderName = entry.folderId?.let { id -> folders.firstOrNull { it.id == id }?.name },
        )

    // ---------------------------------------------------------------------------------------
    // Format detection
    // ---------------------------------------------------------------------------------------

    @Test
    fun detectFormat_recognizesAllSixFormatsAndBothChromeVariants() {
        assertThat(VaultCsvCodec.detectFormat(googleHeader))
            .isEqualTo(VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        assertThat(VaultCsvCodec.detectFormat(chromeHeader))
            .isEqualTo(VaultCsvFormat.CHROME_LEGACY)
        assertThat(VaultCsvCodec.detectFormat(firefoxHeader))
            .isEqualTo(VaultCsvFormat.FIREFOX)
        assertThat(VaultCsvCodec.detectFormat(safariHeader))
            .isEqualTo(VaultCsvFormat.SAFARI)
        assertThat(VaultCsvCodec.detectFormat(safariOtpHeader))
            .isEqualTo(VaultCsvFormat.SAFARI)
        assertThat(VaultCsvCodec.detectFormat(bitwardenHeader))
            .isEqualTo(VaultCsvFormat.BITWARDEN)
        assertThat(VaultCsvCodec.detectFormat(onePasswordHeader))
            .isEqualTo(VaultCsvFormat.ONEPASSWORD)
        assertThat(VaultCsvCodec.detectFormat(onePasswordWebsiteHeader))
            .isEqualTo(VaultCsvFormat.ONEPASSWORD)
    }

    @Test
    fun detectFormat_fromFullDocumentWithBomQuotedHeaderAndCrlf() {
        val csv = "\uFEFF" + row("Name", "URL", "Username", "Password", "Note") + "\r\n" +
            row("Example", "https://example.com", "alice", "pw", "") + "\r\n"
        assertThat(VaultCsvCodec.detectFormat(csv))
            .isEqualTo(VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        // Raw header with BOM and surrounding whitespace is normalised.
        val messy = "\uFEFF Name , URL , UserName , PASSWORD , Note "
        assertThat(VaultCsvCodec.detectFormat(messy))
            .isEqualTo(VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        val messyBitwarden = " Folder , Favorite , Type , Name , Notes , Fields , Reprompt , " +
            "Login_Uri , Login_Username , Login_Password , Login_Totp "
        assertThat(VaultCsvCodec.detectFormat(messyBitwarden))
            .isEqualTo(VaultCsvFormat.BITWARDEN)
    }

    @Test
    fun detectFormat_rejectsUnknownNearMissesAndMalformedInput() {
        val unknownHeaders = listOf(
            "",
            "   ",
            "\n\r\t",
            "\uFEFF",
            "site,login,secret",
            "$googleHeader,extra",
            "$googleHeader,", // trailing empty header cell
            "url,username,password",
            "name,url,password,username",
            "Title,URL,Username,Password", // Safari without Notes is not accepted
            "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password",
            "name,url,username,password,notes", // notes column name is not Google's `note`
            "\"unterminated",
            "\"a\"b",
        )
        for (header in unknownHeaders) {
            assertThat(VaultCsvCodec.detectFormat(header)).isEqualTo(VaultCsvFormat.UNKNOWN)
        }
    }

    @Test
    fun detectFormat_keepsSafariAndOnePasswordVariantsDistinct() {
        // 1Password canonical has OTPAuth directly after password; Safari has Notes then OTPAuth.
        assertThat(VaultCsvCodec.detectFormat("Title,Url,Username,Password,OTPAuth"))
            .isEqualTo(VaultCsvFormat.ONEPASSWORD)
        assertThat(VaultCsvCodec.detectFormat("Title,Url,Username,Password,Notes,OTPAuth"))
            .isEqualTo(VaultCsvFormat.SAFARI)
        assertThat(VaultCsvCodec.detectFormat("title,website,username,password,notes"))
            .isEqualTo(VaultCsvFormat.ONEPASSWORD)
        assertThat(VaultCsvCodec.detectFormat("title,url,username,password,notes"))
            .isEqualTo(VaultCsvFormat.SAFARI)
    }

    // ---------------------------------------------------------------------------------------
    // Import: Google Password Manager / Chrome legacy
    // ---------------------------------------------------------------------------------------

    @Test
    fun importGoogle_mapsAllColumnsAndPreservesQuotedNotes() {
        val csv = "$googleHeader\n" +
            row(
                "Example, Inc.",
                "https://example.com/login",
                "alice",
                "p@ss,word\"q",
                "Line1\nLine2 \"quoted\"",
            )
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.format).isEqualTo(VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        assertThat(result.totalRows).isEqualTo(1)
        assertThat(result.importedCount).isEqualTo(1)
        assertThat(result.warnings).isEmpty()
        assertThat(result.skipped).isEmpty()
        assertThat(result.folders).isEmpty()
        val entry = result.entries.single()
        assertThat(entry.id).isEqualTo("id-1")
        assertThat(entry.site).isEqualTo("https://example.com/login")
        assertThat(entry.title).isEqualTo("Example, Inc.")
        assertThat(entry.username).isEqualTo("alice")
        assertThat(entry.password).isEqualTo("p@ss,word\"q")
        assertThat(entry.notes).isEqualTo("Line1\nLine2 \"quoted\"")
        assertThat(entry.folderId).isNull()
        assertThat(entry.createdAtEpochMillis).isEqualTo(0L)
        assertThat(entry.updatedAtEpochMillis).isEqualTo(0L)
        assertThat(entry.lastUsedAtEpochMillis).isNull()
    }

    @Test
    fun importChromeLegacy_mapsFourColumnsWithEmptyNotes() {
        val csv = "$chromeHeader\n" +
            row("Chrome Entry", "sub.example.com", "bob", "secret")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.format).isEqualTo(VaultCsvFormat.CHROME_LEGACY)
        val entry = result.entries.single()
        assertThat(entry.site).isEqualTo("sub.example.com")
        assertThat(entry.title).isEqualTo("Chrome Entry")
        assertThat(entry.username).isEqualTo("bob")
        assertThat(entry.password).isEqualTo("secret")
        assertThat(entry.notes).isEmpty()
        assertThat(result.warnings).isEmpty()
    }

    @Test
    fun importGoogle_blankTitleDerivesHostTitleWithWarning() {
        val csv = "$googleHeader\n" +
            row("", "https://sub.example.com:8443/path?q=1", "bob", "pw", "") + "\n" +
            row("", "example.com", "carol", "pw", "")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.entries.map { it.title }).containsExactly("sub.example.com", "example.com")
            .inOrder()
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.TITLE_DERIVED_FROM_SITE),
            VaultCsvWarning(2, VaultCsvWarningCode.TITLE_DERIVED_FROM_SITE),
        ).inOrder()
    }

    @Test
    fun import_blankUrlFallsBackToTitleAsSiteWithWarning() {
        val csv = "$googleHeader\n" + row("My Bank", "", "u", "p", "")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        val entry = result.entries.single()
        assertThat(entry.site).isEqualTo("My Bank")
        assertThat(entry.title).isEqualTo("My Bank")
        assertThat(entry.username).isEqualTo("u")
        assertThat(entry.password).isEqualTo("p")
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.SITE_DERIVED_FROM_TITLE),
        )
    }

    @Test
    fun import_blankUrlAndBlankTitleSkipsRowWithMissingSite() {
        val csv = "$googleHeader\n" +
            row("", "", "user", "pass", "") + "\n" +
            row("Valid", "https://valid.example", "u", "p", "")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.skipped).containsExactly(
            VaultCsvSkippedRow(1, VaultCsvSkipReason.MISSING_SITE),
        )
        assertThat(result.entries.map { it.title }).containsExactly("Valid")
        assertThat(result.totalRows).isEqualTo(2)
        assertThat(result.importedCount).isEqualTo(1)
        assertThat(result.warnings).isEmpty()
    }

    @Test
    fun import_blankCredentialsKeepPartialRowWithWarnings() {
        val csv = "$googleHeader\n" + row("Site", "https://site.test", "", "   ", "notes")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        val entry = result.entries.single()
        assertThat(entry.username).isEmpty()
        assertThat(entry.password).isEqualTo("   ")
        assertThat(entry.notes).isEqualTo("notes")
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.MISSING_USERNAME),
            VaultCsvWarning(1, VaultCsvWarningCode.MISSING_PASSWORD),
        ).inOrder()
    }

    // ---------------------------------------------------------------------------------------
    // Import: Firefox
    // ---------------------------------------------------------------------------------------

    @Test
    fun importFirefox_mapsColumnsTimestampsAndDerivesTitleWithoutWarning() {
        val csv = "$firefoxHeader\n" +
            row(
                "https://accounts.example.com:8443/login",
                "alice",
                "pw",
                "",
                "https://accounts.example.com",
                "{guid-1}",
                "1609459200000",
                "1640995200000",
                "1612137600000",
            )
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.format).isEqualTo(VaultCsvFormat.FIREFOX)
        assertThat(result.warnings).isEmpty()
        assertThat(result.skipped).isEmpty()
        val entry = result.entries.single()
        assertThat(entry.site).isEqualTo("https://accounts.example.com:8443/login")
        assertThat(entry.title).isEqualTo("accounts.example.com")
        assertThat(entry.username).isEqualTo("alice")
        assertThat(entry.password).isEqualTo("pw")
        assertThat(entry.notes).isEmpty()
        assertThat(entry.createdAtEpochMillis).isEqualTo(1_609_459_200_000L)
        assertThat(entry.updatedAtEpochMillis).isEqualTo(1_612_137_600_000L)
        assertThat(entry.lastUsedAtEpochMillis).isEqualTo(1_640_995_200_000L)
    }

    @Test
    fun importFirefox_ignoresImplausibleTimestamps() {
        val csv = "$firefoxHeader\n" +
            row("https://a.example", "u1", "p1", "", "", "{g1}", "0", "abc", "123") + "\n" +
            row("https://b.example", "u2", "p2", "", "", "{g2}", "1609459200000", "", "not-a-number") + "\n" +
            row("https://c.example", "u3", "p3", "", "", "{g3}", "0", "", "1612137600000") + "\n" +
            row("https://d.example", "u4", "p4", "", "", "{g4}", "1609459200000", "1", "1612137600000")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        val entries = result.entries
        assertThat(entries).hasSize(4)

        assertThat(entries[0].createdAtEpochMillis).isEqualTo(0L)
        assertThat(entries[0].updatedAtEpochMillis).isEqualTo(0L)
        assertThat(entries[0].lastUsedAtEpochMillis).isNull()

        assertThat(entries[1].createdAtEpochMillis).isEqualTo(1_609_459_200_000L)
        assertThat(entries[1].updatedAtEpochMillis).isEqualTo(1_609_459_200_000L)
        assertThat(entries[1].lastUsedAtEpochMillis).isNull()

        assertThat(entries[2].createdAtEpochMillis).isEqualTo(0L)
        assertThat(entries[2].updatedAtEpochMillis).isEqualTo(1_612_137_600_000L)
        assertThat(entries[2].lastUsedAtEpochMillis).isNull()

        assertThat(entries[3].createdAtEpochMillis).isEqualTo(1_609_459_200_000L)
        assertThat(entries[3].updatedAtEpochMillis).isEqualTo(1_612_137_600_000L)
        assertThat(entries[3].lastUsedAtEpochMillis).isNull()
        assertThat(entries.map { it.title }).containsExactly(
            "a.example", "b.example", "c.example", "d.example",
        ).inOrder()
    }

    // ---------------------------------------------------------------------------------------
    // Import: Safari
    // ---------------------------------------------------------------------------------------

    @Test
    fun importSafari_withoutOtpAuth_mapsNotes() {
        val csv = "$safariHeader\n" +
            row("iCloud", "https://www.icloud.com", "me@example.com", "pw", "2FA enabled")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.format).isEqualTo(VaultCsvFormat.SAFARI)
        assertThat(result.warnings).isEmpty()
        val entry = result.entries.single()
        assertThat(entry.site).isEqualTo("https://www.icloud.com")
        assertThat(entry.title).isEqualTo("iCloud")
        assertThat(entry.username).isEqualTo("me@example.com")
        assertThat(entry.password).isEqualTo("pw")
        assertThat(entry.notes).isEqualTo("2FA enabled")
    }

    @Test
    fun importSafari_withOtpAuth_dropsTotpSecretAndNeverLeaksIt() {
        val otpSecret = "JBSWY3DPEHPK3PXP-SAFARI"
        val otpUri = "otpauth://totp/Example:alice?secret=$otpSecret&issuer=Example"
        val csv = "$safariOtpHeader\n" +
            row("Example", "https://example.com", "alice", "pw", "note", otpUri) + "\n" +
            row("NoOtp", "https://no-otp.example", "bob", "pw2", "", "")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.entries).hasSize(2)
        assertThat(result.entries[0].notes).isEqualTo("note")
        assertThat(result.entries[0].notes).doesNotContain(otpSecret)
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.TOTP_NOT_IMPORTED),
        )
        assertThat(result.toString()).doesNotContain(otpSecret)
        assertThat(result.warnings.toString()).doesNotContain(otpSecret)
        assertThat(result.warnings.toString()).doesNotContain("otpauth")
    }

    // ---------------------------------------------------------------------------------------
    // Import: Bitwarden
    // ---------------------------------------------------------------------------------------

    @Test
    fun importBitwarden_mapsFoldersDedupesAndAssignsDeterministicIds() {
        val csv = "$bitwardenHeader\n" +
            row("Work", "0", "1", "GitHub", "dev notes", "", "0", "https://github.com/login", "alice", "pw1", "") + "\n" +
            row("Work", "0", "1", "GitLab", "", "", "0", "https://gitlab.com/users/sign_in", "alice", "pw2", "") + "\n" +
            row("", "0", "1", "Personal Site", "", "", "0", "https://personal.example", "bob", "pw3", "") + "\n" +
            row("  Work  ", "0", "1", "Third", "", "", "0", "https://third.example", "carol", "pw4", "") + "\n" +
            row("   ", "0", "1", "Unfiled", "", "", "0", "https://unfiled.example", "dave", "pw5", "")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.format).isEqualTo(VaultCsvFormat.BITWARDEN)
        assertThat(result.entries).hasSize(5)
        assertThat(result.warnings).isEmpty()
        assertThat(result.skipped).isEmpty()
        assertThat(result.folders).hasSize(1)

        val folder = result.folders.single()
        assertThat(folder.name).isEqualTo("Work")
        assertThat(folder.id).startsWith("csv-folder-")
        assertThat(folder.createdAtEpochMillis).isEqualTo(0L)
        assertThat(folder.updatedAtEpochMillis).isEqualTo(0L)

        assertThat(result.entries[0].folderId).isEqualTo(folder.id)
        assertThat(result.entries[1].folderId).isEqualTo(folder.id)
        assertThat(result.entries[2].folderId).isNull()
        assertThat(result.entries[3].folderId).isEqualTo(folder.id)
        assertThat(result.entries[4].folderId).isNull()

        val github = result.entries[0]
        assertThat(github.site).isEqualTo("https://github.com/login")
        assertThat(github.title).isEqualTo("GitHub")
        assertThat(github.username).isEqualTo("alice")
        assertThat(github.password).isEqualTo("pw1")
        assertThat(github.notes).isEqualTo("dev notes")

        val secondRun = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(secondRun.folders).isEqualTo(result.folders)
        assertThat(secondRun.folders.single().id).isEqualTo(folder.id)
    }

    @Test
    fun importBitwarden_skipsNonLoginTypesWithoutImportingOrWarning() {
        val totp = "JBSWY3DPEHPK3PXP-BITWARDEN"
        val csv = "$bitwardenHeader\n" +
            row("", "0", "1", "Login", "", "", "0", "https://login.example", "u", "p", "") + "\n" +
            row("", "0", "2", "Note", "secret note", "", "0", "", "", "", totp) + "\n" +
            row("", "0", "3", "Card", "", "", "0", "", "", "", "") + "\n" +
            row("", "0", "4", "Identity", "", "", "0", "", "", "", "") + "\n" +
            row("", "0", "", "BlankType", "", "", "0", "https://blank.example", "u", "p", "") + "\n" +
            row("", "0", "abc", "BadType", "", "", "0", "https://bad.example", "u", "p", totp)
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.entries.map { it.title }).containsExactly("Login")
        assertThat(result.skipped).containsExactly(
            VaultCsvSkippedRow(2, VaultCsvSkipReason.NOT_A_LOGIN),
            VaultCsvSkippedRow(3, VaultCsvSkipReason.NOT_A_LOGIN),
            VaultCsvSkippedRow(4, VaultCsvSkipReason.NOT_A_LOGIN),
            VaultCsvSkippedRow(5, VaultCsvSkipReason.NOT_A_LOGIN),
            VaultCsvSkippedRow(6, VaultCsvSkipReason.NOT_A_LOGIN),
        ).inOrder()
        assertThat(result.warnings).isEmpty()
        assertThat(result.totalRows).isEqualTo(6)
        assertThat(result.importedCount).isEqualTo(1)
        assertThat(result.toString()).doesNotContain(totp)
        assertThat(result.toString()).doesNotContain("secret note")
    }

    @Test
    fun importBitwarden_dropsTotpFieldsAndFavoriteWithOrderedWarnings() {
        val totpSecret = "JBSWY3DPEHPK3PXP-DROP"
        val customFieldSecret = "custom-field-value-secret"
        val csv = "$bitwardenHeader\n" +
            row(
                "",
                "1",
                "1",
                "Vault Entry",
                "kept note",
                customFieldSecret,
                "2",
                "https://entry.example",
                "",
                "",
                "otpauth://totp/x?secret=$totpSecret",
            )
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        val entry = result.entries.single()
        assertThat(entry.notes).isEqualTo("kept note")
        assertThat(entry.notes).doesNotContain(customFieldSecret)
        assertThat(entry.notes).doesNotContain(totpSecret)
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.MISSING_USERNAME),
            VaultCsvWarning(1, VaultCsvWarningCode.MISSING_PASSWORD),
            VaultCsvWarning(1, VaultCsvWarningCode.TOTP_NOT_IMPORTED),
            VaultCsvWarning(1, VaultCsvWarningCode.FAVORITE_NOT_IMPORTED),
            VaultCsvWarning(1, VaultCsvWarningCode.CUSTOM_FIELDS_NOT_IMPORTED),
        ).inOrder()
        assertThat(result.toString()).doesNotContain(totpSecret)
        assertThat(result.toString()).doesNotContain(customFieldSecret)
        assertThat(result.toString()).doesNotContain("kept note")
    }

    @Test
    fun importBitwarden_favoriteTrueStringsAndZeroDoNotWarnAndRepromptIgnored() {
        val csv = "$bitwardenHeader\n" +
            row("", "true", "1", "A", "", "", "1", "https://a.example", "u", "p", "") + "\n" +
            row("", "0", "1", "B", "", "", "0", "https://b.example", "u", "p", "") + "\n" +
            row("", "false", "1", "C", "", "", "0", "https://c.example", "u", "p", "")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.entries).hasSize(3)
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.FAVORITE_NOT_IMPORTED),
        )
    }

    @Test
    fun importBitwarden_multipleLoginUrisKeepsFirstAndWarnsButCommaIsNotSplit() {
        val csv = "$bitwardenHeader\n" +
            row(
                "",
                "0",
                "1",
                "Multi",
                "",
                "",
                "0",
                "https://first.example\nhttps://second.example",
                "u",
                "p",
                "",
            ) + "\n" +
            row(
                "",
                "0",
                "1",
                "Comma",
                "",
                "",
                "0",
                "https://example.com/path,a",
                "u",
                "p",
                "",
            )
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.entries[0].site).isEqualTo("https://first.example")
        assertThat(result.entries[1].site).isEqualTo("https://example.com/path,a")
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.MULTIPLE_URIS_TRUNCATED),
        )
    }

    @Test
    fun importBitwarden_shortRowIsPaddedAndStillImports() {
        // Only 7 of 11 columns: notes/fields/reprompt present, login_* columns missing.
        val csv = "$bitwardenHeader\n" +
            "\"\",\"0\",\"1\",\"Short Row\",\"note\",\"\",\"0\""
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        val entry = result.entries.single()
        assertThat(entry.site).isEqualTo("Short Row")
        assertThat(entry.title).isEqualTo("Short Row")
        assertThat(entry.username).isEmpty()
        assertThat(entry.password).isEmpty()
        assertThat(entry.notes).isEqualTo("note")
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.SITE_DERIVED_FROM_TITLE),
            VaultCsvWarning(1, VaultCsvWarningCode.MISSING_USERNAME),
            VaultCsvWarning(1, VaultCsvWarningCode.MISSING_PASSWORD),
        ).inOrder()
    }

    // ---------------------------------------------------------------------------------------
    // Import: 1Password
    // ---------------------------------------------------------------------------------------

    @Test
    fun importOnePassword_otpAuthVariantDropsOtpWithoutLeak() {
        val secret = "ONEPASSWORD-OTP-TOPSECRET"
        val csv = "$onePasswordHeader\n" +
            row(
                "Bank",
                "https://bank.example/login",
                "alice",
                "bank-pw",
                "otpauth://totp/Bank:alice?secret=$secret",
            ) + "\n" +
            row("NoOtp", "https://no-otp.example", "bob", "pw2", "")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.format).isEqualTo(VaultCsvFormat.ONEPASSWORD)
        assertThat(result.entries).hasSize(2)
        val bank = result.entries[0]
        assertThat(bank.site).isEqualTo("https://bank.example/login")
        assertThat(bank.title).isEqualTo("Bank")
        assertThat(bank.username).isEqualTo("alice")
        assertThat(bank.password).isEqualTo("bank-pw")
        assertThat(bank.notes).isEmpty()
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.TOTP_NOT_IMPORTED),
        )
        assertThat(result.toString()).doesNotContain(secret)
        assertThat(result.warnings.toString()).doesNotContain(secret)
    }

    @Test
    fun importOnePassword_websiteVariantMapsWebsiteAndNotes() {
        val csv = "$onePasswordWebsiteHeader\n" +
            row("Shop", "https://shop.example/account", "carol", "shop-pw", "note line")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.format).isEqualTo(VaultCsvFormat.ONEPASSWORD)
        val entry = result.entries.single()
        assertThat(entry.site).isEqualTo("https://shop.example/account")
        assertThat(entry.title).isEqualTo("Shop")
        assertThat(entry.username).isEqualTo("carol")
        assertThat(entry.password).isEqualTo("shop-pw")
        assertThat(entry.notes).isEqualTo("note line")
        assertThat(result.warnings).isEmpty()
    }

    // ---------------------------------------------------------------------------------------
    // RFC 4180 syntax
    // ---------------------------------------------------------------------------------------

    @Test
    fun rfc4180_handlesLfCrlfCrLineEndingsAndEmbeddedNewlines() {
        val lfCsv = "$googleHeader\n" +
            "\"A\",\"https://a.example\",\"u1\",\"p1\",\"comma, quote \"\" and\nnewline\"\n"
        val lf = VaultCsvCodec.import(lfCsv, idGenerator = sequentialIds())
        assertThat(lf.entries.single().notes).isEqualTo("comma, quote \" and\nnewline")
        assertThat(lf.entries.single().title).isEqualTo("A")

        val crlfCsv = "$googleHeader\r\n" +
            "\"B\",\"https://b.example\",\"u2\",\"p2\",\"line1\r\nline2\"\r\n"
        val crlf = VaultCsvCodec.import(crlfCsv, idGenerator = sequentialIds())
        assertThat(crlf.entries.single().notes).isEqualTo("line1\r\nline2")

        val crCsv = "$googleHeader\r" +
            "\"C\",\"https://c.example\",\"u3\",\"p3\",\"one\rtwo\"\r"
        val cr = VaultCsvCodec.import(crCsv, idGenerator = sequentialIds())
        assertThat(cr.entries.single().notes).isEqualTo("one\rtwo")
    }

    @Test
    fun rfc4180_decodesDoubledQuotesEmptyQuotedFieldsAndTrailingComma() {
        val csv = "$googleHeader\n" +
            "\"\"\"quoted\"\"\",\"https://q.example\",\"pa\"\"ss\",\"pw\"\"\",\"\"\"\"\"\"" + "\n" +
            "\"A\",\"https://a.example\",\"u\",\"p\"," + "\n" +
            "\"B\",\"https://b.example\",\"u\",\"p\",\"tail\""
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.entries).hasSize(3)

        val first = result.entries[0]
        assertThat(first.title).isEqualTo("\"quoted\"")
        assertThat(first.username).isEqualTo("pa\"ss")
        assertThat(first.password).isEqualTo("pw\"")
        assertThat(first.notes).isEqualTo("\"\"")

        assertThat(result.entries[1].notes).isEmpty()
        assertThat(result.entries[2].notes).isEqualTo("tail")
        assertThat(result.warnings).isEmpty()
    }

    @Test
    fun rfc4180_bomStrippedOnImport() {
        val csv = "\uFEFF$googleHeader\n" +
            row("Bom", "https://bom.example", "u", "p", "note")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.format).isEqualTo(VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        assertThat(result.entries.single().title).isEqualTo("Bom")
        assertThat(result.entries.single().notes).isEqualTo("note")
    }

    @Test
    fun rfc4180_headerOnlyFilesReturnEmptyResults() {
        for (header in listOf(
            googleHeader,
            chromeHeader,
            firefoxHeader,
            safariHeader,
            safariOtpHeader,
            bitwardenHeader,
            onePasswordHeader,
            onePasswordWebsiteHeader,
        )) {
            val result = VaultCsvCodec.import("$header\n\n\r\n")
            assertThat(result.entries).isEmpty()
            assertThat(result.folders).isEmpty()
            assertThat(result.totalRows).isEqualTo(0)
            assertThat(result.importedCount).isEqualTo(0)
            assertThat(result.warnings).isEmpty()
            assertThat(result.skipped).isEmpty()
            assertThat(result.format).isNotEqualTo(VaultCsvFormat.UNKNOWN)
        }
    }

    @Test
    fun rfc4180_trailingBlankLinesIgnoredAndInteriorBlankRowsSkipped() {
        val csv = "$googleHeader\n" +
            row("One", "https://one.example", "u1", "p1", "") + "\n" +
            "\n" +
            row("Two", "https://two.example", "", "p2", "") + "\n" +
            "   \n" +
            "\n\n\n"
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.totalRows).isEqualTo(4)
        assertThat(result.importedCount).isEqualTo(2)
        assertThat(result.entries.map { it.title }).containsExactly("One", "Two").inOrder()
        assertThat(result.skipped).containsExactly(
            VaultCsvSkippedRow(2, VaultCsvSkipReason.EMPTY_ROW),
            VaultCsvSkippedRow(4, VaultCsvSkipReason.EMPTY_ROW),
        ).inOrder()
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(3, VaultCsvWarningCode.MISSING_USERNAME),
        )
        assertThat(result.totalRows).isEqualTo(result.importedCount + result.skipped.size)
    }

    @Test
    fun rfc4180_shortRowsPaddedAndBlankOverflowIgnored() {
        val csv = "$googleHeader\n" +
            "\"Short\",\"https://short.example\",\"user\"\n" +
            "\"A\",\"https://a.example\",\"u\",\"p\",\"n\",\"\",\"\"\n" +
            "\"B\",\"https://b.example\",\"u\",\"p\",\"n\",\" \",\"\t\""
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.entries).hasSize(3)
        assertThat(result.entries[0].password).isEmpty()
        assertThat(result.entries[0].notes).isEmpty()
        assertThat(result.entries[1].notes).isEqualTo("n")
        assertThat(result.entries[2].notes).isEqualTo("n")
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.MISSING_PASSWORD),
        )
        assertThat(result.skipped).isEmpty()
    }

    @Test
    fun rfc4180_extraNonBlankFieldsSkipRowWithRowWidthMismatch() {
        val csv = "$googleHeader\n" +
            "\"Too\",\"https://too.example\",\"u\",\"p\",\"n\",\"EXTRA\"\n" +
            "\"Ok\",\"https://ok.example\",\"u\",\"p\",\"n\""
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.skipped).containsExactly(
            VaultCsvSkippedRow(1, VaultCsvSkipReason.ROW_WIDTH_MISMATCH),
        )
        assertThat(result.entries.map { it.title }).containsExactly("Ok")
        assertThat(result.totalRows).isEqualTo(2)
        assertThat(result.warnings).isEmpty()
    }

    @Test
    fun rfc4180_preservesVerbatimWhitespaceInCredentialsTitlesAndNotes() {
        val csv = "$googleHeader\n" +
            row(" title ", "  https://x.example  ", " user ", "  pass  ", "  note  ")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        val entry = result.entries.single()
        assertThat(entry.title).isEqualTo(" title ")
        assertThat(entry.site).isEqualTo("https://x.example")
        assertThat(entry.username).isEqualTo(" user ")
        assertThat(entry.password).isEqualTo("  pass  ")
        assertThat(entry.notes).isEqualTo("  note  ")
    }

    @Test
    fun rfc4180_emptyFieldsInsideNonBlankRowAreAllowed() {
        val csv = "$googleHeader\n" + row("A", "", "", "", "")
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        val entry = result.entries.single()
        assertThat(entry.site).isEqualTo("A")
        assertThat(entry.username).isEmpty()
        assertThat(entry.password).isEmpty()
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(1, VaultCsvWarningCode.SITE_DERIVED_FROM_TITLE),
            VaultCsvWarning(1, VaultCsvWarningCode.MISSING_USERNAME),
            VaultCsvWarning(1, VaultCsvWarningCode.MISSING_PASSWORD),
        ).inOrder()
    }

    // ---------------------------------------------------------------------------------------
    // Typed errors and guards
    // ---------------------------------------------------------------------------------------

    @Test
    fun import_emptyInputsThrowEmptyInput() {
        for (input in listOf("", "   ", "\n\r\t ", "\uFEFF", "\uFEFF  \r\n")) {
            expectThrows<VaultCsvError.EmptyInput> { VaultCsvCodec.import(input) }
        }
    }

    @Test
    fun import_unrecognizedHeaderThrowsUnrecognizedFormat() {
        val error = expectThrows<VaultCsvError.UnrecognizedFormat> {
            VaultCsvCodec.import("foo,bar\n1,2")
        }
        assertThat(error.columnCount).isEqualTo(2)
        assertThat(error.toString()).doesNotContain("foo")

        expectThrows<VaultCsvError.UnrecognizedFormat> {
            VaultCsvCodec.import("name,url,password,username\nA,https://a.example,p,u")
        }
        expectThrows<VaultCsvError.UnrecognizedFormat> {
            VaultCsvCodec.import("$googleHeader,extra\nA,B,C,D,E,F")
        }

        // Explicit format must still match one of that format's accepted headers.
        val mismatch = expectThrows<VaultCsvError.UnrecognizedFormat> {
            VaultCsvCodec.import(
                "$chromeHeader\n" + row("A", "https://a.example", "u", "p"),
                format = VaultCsvFormat.BITWARDEN,
            )
        }
        assertThat(mismatch.columnCount).isEqualTo(4)

        expectThrows<VaultCsvError.UnrecognizedFormat> {
            VaultCsvCodec.import(
                "$googleHeader\n" + row("A", "https://a.example", "u", "p", ""),
                format = VaultCsvFormat.UNKNOWN,
            )
        }
    }

    @Test
    fun import_explicitFormatIsHonouredWhenHeaderMatches() {
        val csv = "$googleHeader\n" + row("A", "https://a.example", "u", "p", "n")
        val google = VaultCsvCodec.import(
            csv,
            format = VaultCsvFormat.GOOGLE_PASSWORD_MANAGER,
            idGenerator = sequentialIds(),
        )
        assertThat(google.format).isEqualTo(VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        assertThat(google.entries.single().notes).isEqualTo("n")

        val chrome = VaultCsvCodec.import(
            "$chromeHeader\n" + row("C", "https://c.example", "u", "p"),
            format = VaultCsvFormat.CHROME_LEGACY,
            idGenerator = sequentialIds(),
        )
        assertThat(chrome.format).isEqualTo(VaultCsvFormat.CHROME_LEGACY)
        assertThat(chrome.entries.single().title).isEqualTo("C")
    }

    @Test
    fun import_malformedCsvThrowsTypedErrorsWithSafeMessages() {
        val unterminated = expectThrows<VaultCsvError.MalformedCsv> {
            VaultCsvCodec.import(
                "$googleHeader\n\"A\",\"https://a.example\",\"u\",\"p\",\"TOPSECRET-unterminated",
            )
        }
        assertThat(unterminated.row).isEqualTo(2)
        assertThat(unterminated.reason).isEqualTo(VaultCsvMalformedReason.UNTERMINATED_QUOTE)
        assertThat(unterminated.toString()).doesNotContain("TOPSECRET")

        val afterQuote = expectThrows<VaultCsvError.MalformedCsv> {
            VaultCsvCodec.import(
                "$googleHeader\n\"A\",\"https://a.example\",\"u\",\"p\",\"TOPSECRET\"junk",
            )
        }
        assertThat(afterQuote.row).isEqualTo(2)
        assertThat(afterQuote.reason)
            .isEqualTo(VaultCsvMalformedReason.UNEXPECTED_CHARACTER_AFTER_QUOTE)
        assertThat(afterQuote.toString()).doesNotContain("TOPSECRET")

        val bareQuote = expectThrows<VaultCsvError.MalformedCsv> {
            VaultCsvCodec.import("$googleHeader\nA,https://a.example,u,p,no\"TOPSECRET")
        }
        assertThat(bareQuote.row).isEqualTo(2)
        assertThat(bareQuote.reason)
            .isEqualTo(VaultCsvMalformedReason.UNESCAPED_QUOTE_IN_UNQUOTED_FIELD)
        assertThat(bareQuote.toString()).doesNotContain("TOPSECRET")

        val nulInField = expectThrows<VaultCsvError.MalformedCsv> {
            VaultCsvCodec.import(
                "$googleHeader\n\"A\",\"https://a.example\",\"u\",\"p\",\"TOPSECRET\u0000x\"",
            )
        }
        assertThat(nulInField.row).isEqualTo(2)
        assertThat(nulInField.reason).isEqualTo(VaultCsvMalformedReason.NUL_CHARACTER)
        assertThat(nulInField.toString()).doesNotContain("TOPSECRET")

        val nulInHeader = expectThrows<VaultCsvError.MalformedCsv> {
            VaultCsvCodec.import("name,url,username,password,no\u0000te\nA,B,C,D,E")
        }
        assertThat(nulInHeader.row).isEqualTo(1)
        assertThat(nulInHeader.reason).isEqualTo(VaultCsvMalformedReason.NUL_CHARACTER)

        val unterminatedHeader = expectThrows<VaultCsvError.MalformedCsv> {
            VaultCsvCodec.import("\"name,url,username,password,note")
        }
        assertThat(unterminatedHeader.row).isEqualTo(1)
        assertThat(unterminatedHeader.reason).isEqualTo(VaultCsvMalformedReason.UNTERMINATED_QUOTE)
    }

    @Test
    fun import_tooLargeGuardsEnforceCharAndRowLimits() {
        val charError = expectThrows<VaultCsvError.TooLarge> {
            VaultCsvCodec.import(
                "$googleHeader\n" + row("A", "https://a.example", "u", "p", ""),
                limits = VaultCsvLimits(maxInputChars = 10),
            )
        }
        assertThat(charError.kind).isEqualTo(VaultCsvLimitKind.INPUT_CHARS)
        assertThat(charError.limit).isEqualTo(10)
        assertThat(charError.toString()).contains("INPUT_CHARS")

        val rowCsv = "$googleHeader\n" +
            row("A", "https://a.example", "u", "p", "") + "\n" +
            row("B", "https://b.example", "u", "p", "")
        val rowError = expectThrows<VaultCsvError.TooLarge> {
            VaultCsvCodec.import(rowCsv, limits = VaultCsvLimits(maxDataRows = 1))
        }
        assertThat(rowError.kind).isEqualTo(VaultCsvLimitKind.DATA_ROWS)
        assertThat(rowError.limit).isEqualTo(1)
        assertThat(rowError.toString()).contains("DATA_ROWS")

        val zeroLimit = VaultCsvCodec.import(
            "$googleHeader\n",
            limits = VaultCsvLimits(maxDataRows = 0),
        )
        assertThat(zeroLimit.importedCount).isEqualTo(0)
        expectThrows<VaultCsvError.TooLarge> {
            VaultCsvCodec.import(
                rowCsv,
                limits = VaultCsvLimits(maxDataRows = 0),
            )
        }

        assertThat(VaultCsvLimits.DEFAULT_MAX_INPUT_CHARS).isEqualTo(20 * 1024 * 1024)
        assertThat(VaultCsvLimits.DEFAULT_MAX_DATA_ROWS).isEqualTo(100_000)
        assertThat(VaultCsvLimits.Default.maxInputChars).isEqualTo(20 * 1024 * 1024)
        assertThat(VaultCsvLimits.Default.maxDataRows).isEqualTo(100_000)
    }

    @Test
    fun import_largeFieldWithinLimitIsPreserved() {
        val bigNote = "x".repeat(200_000)
        val csv = "$googleHeader\n" + row("Big", "https://big.example", "u", "p", bigNote)
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.entries.single().notes).hasLength(200_000)
        assertThat(result.entries.single().notes).isEqualTo(bigNote)
    }

    @Test
    fun import_invalidIdGeneratorThrowsTypedErrors() {
        val csv = "$googleHeader\n" +
            row("A", "https://a.example", "u", "p", "") + "\n" +
            row("B", "https://b.example", "u", "p", "")

        val blank = expectThrows<VaultCsvError.InvalidGeneratedId> {
            VaultCsvCodec.import(csv, idGenerator = { "   " })
        }
        assertThat(blank.row).isEqualTo(1)

        val duplicate = expectThrows<VaultCsvError.InvalidGeneratedId> {
            VaultCsvCodec.import(csv, idGenerator = { "same" })
        }
        assertThat(duplicate.row).isEqualTo(2)
        assertThat(duplicate.toString()).doesNotContain("https://")
    }

    @Test
    fun import_generatorRunsOncePerImportedRowInOrderAndSkipsBlankRows() {
        val csv = "$googleHeader\n" +
            row("A", "https://a.example", "u", "p", "") + "\n" +
            "\n" +
            row("B", "https://b.example", "u", "p", "")
        var calls = 0
        val result = VaultCsvCodec.import(
            csv,
            idGenerator = { "generated-${++calls}" },
        )
        assertThat(calls).isEqualTo(2)
        assertThat(result.entries.map { it.id }).containsExactly("generated-1", "generated-2").inOrder()
        assertThat(result.skipped).containsExactly(
            VaultCsvSkippedRow(2, VaultCsvSkipReason.EMPTY_ROW),
        )
    }

    @Test
    fun import_defaultIdGeneratorProducesDistinctNonBlankIds() {
        val csv = "$googleHeader\n" +
            row("A", "https://a.example", "u", "p", "") + "\n" +
            row("B", "https://b.example", "u", "p", "") + "\n" +
            row("C", "https://c.example", "u", "p", "")
        val first = VaultCsvCodec.import(csv)
        val second = VaultCsvCodec.import(csv)
        val ids = first.entries.map { it.id } + second.entries.map { it.id }
        assertThat(ids).hasSize(6)
        assertThat(ids.toSet()).hasSize(6)
        assertThat(ids).doesNotContain("")
        for (id in ids) {
            assertThat(id).matches("[0-9a-fA-F-]{36}")
        }
    }

    @Test
    fun import_isDeterministicForSameInputAndGenerator() {
        val csv = "$bitwardenHeader\n" +
            row("Work", "1", "1", "A", "note", "custom", "0", "https://a.example", "", "p", "totp") + "\n" +
            row("Home", "0", "2", "Note", "", "", "0", "", "", "", "") + "\n" +
            row("", "0", "1", "B", "", "", "0", "https://b.example\nhttps://c.example", "u", "", "")
        val first = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        val second = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(first).isEqualTo(second)
        assertThat(first.entries.map { it.id }).containsExactly("id-1", "id-2").inOrder()
        assertThat(first.folders.map { it.name }).containsExactly("Work")
        assertThat(first.warnings.map { it.code }).containsExactly(
            VaultCsvWarningCode.MISSING_USERNAME,
            VaultCsvWarningCode.TOTP_NOT_IMPORTED,
            VaultCsvWarningCode.FAVORITE_NOT_IMPORTED,
            VaultCsvWarningCode.CUSTOM_FIELDS_NOT_IMPORTED,
            VaultCsvWarningCode.MISSING_PASSWORD,
            VaultCsvWarningCode.MULTIPLE_URIS_TRUNCATED,
        ).inOrder()
    }

    // ---------------------------------------------------------------------------------------
    // Smoke/accounting/privacy properties
    // ---------------------------------------------------------------------------------------

    @Test
    fun import_mixedSkipAccountingKeepsRowNumbersAndInvariants() {
        val csv = "$bitwardenHeader\n" +
            row("", "0", "1", "Good", "", "", "0", "https://good.example", "u", "p", "") + "\n" +
            row("", "0", "2", "Note", "note text", "", "0", "", "", "", "") + "\n" +
            "\n" +
            row("", "0", "1", "Wide", "", "", "0", "https://wide.example", "u", "p", "") + ",\"EXTRA\"" + "\n" +
            row("", "0", "1", "", "", "", "0", "", "", "", "") + "\n" +
            "\"\",\"0\",\"1\",\"Fallback Site\",\"n\",\"\",\"0\""
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        assertThat(result.totalRows).isEqualTo(6)
        assertThat(result.importedCount).isEqualTo(2)
        assertThat(result.skipped).containsExactly(
            VaultCsvSkippedRow(2, VaultCsvSkipReason.NOT_A_LOGIN),
            VaultCsvSkippedRow(3, VaultCsvSkipReason.EMPTY_ROW),
            VaultCsvSkippedRow(4, VaultCsvSkipReason.ROW_WIDTH_MISMATCH),
            VaultCsvSkippedRow(5, VaultCsvSkipReason.MISSING_SITE),
        ).inOrder()
        assertThat(result.entries.map { it.title }).containsExactly("Good", "Fallback Site").inOrder()
        assertThat(result.warnings).containsExactly(
            VaultCsvWarning(6, VaultCsvWarningCode.SITE_DERIVED_FROM_TITLE),
            VaultCsvWarning(6, VaultCsvWarningCode.MISSING_USERNAME),
            VaultCsvWarning(6, VaultCsvWarningCode.MISSING_PASSWORD),
        ).inOrder()
        val skippedRows = result.skipped.map { it.row }.toSet()
        assertThat(result.warnings.none { it.row in skippedRows }).isTrue()
        assertThat(result.totalRows).isEqualTo(result.importedCount + result.skipped.size)
        val importedRows = result.skipped.map { it.row }.toSet()
        assertThat((1..6).filter { it !in importedRows }).hasSize(result.importedCount)
    }

    @Test
    fun import_warningsAndResultToStringContainNoSecrets() {
        val password = "ULTRA-SECRET-PASSWORD-1"
        val note = "SECRET-NOTE-CONTENT"
        val totp = "SECRET-TOTP-SEED"
        val csv = "$bitwardenHeader\n" +
            row("Work", "0", "1", "Site", note, "SECRET-CUSTOM-FIELD", "0", "https://site.example", "", password, totp)
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        val rendered = buildString {
            append(result.toString())
            append(result.warnings.toString())
            append(result.skipped.toString())
            append(result.format.toString())
        }
        assertThat(rendered).doesNotContain(password)
        assertThat(rendered).doesNotContain(note)
        assertThat(rendered).doesNotContain(totp)
        assertThat(rendered).doesNotContain("SECRET-CUSTOM-FIELD")
        assertThat(rendered).doesNotContain("site.example")
        for (warning in result.warnings) {
            assertThat(warning.toString()).doesNotContain(password)
            assertThat(warning.toString()).doesNotContain(totp)
        }
    }

    @Test
    fun import_unicodeAndEmojiSurviveRoundTripValues() {
        val title = "Déjà vu 😀 日本語"
        val site = "https://bücher.example/ünïcode"
        val username = "üser@example.com"
        val password = "pässwörd-😀"
        val notes = "line1\nligne2 — 日本語"
        val csv = "$googleHeader\n" + row(title, site, username, password, notes)
        val result = VaultCsvCodec.import(csv, idGenerator = sequentialIds())
        val entry = result.entries.single()
        assertThat(entry.title).isEqualTo(title)
        assertThat(entry.site).isEqualTo(site)
        assertThat(entry.username).isEqualTo(username)
        assertThat(entry.password).isEqualTo(password)
        assertThat(entry.notes).isEqualTo(notes)
    }

    @Test
    fun import_neverThrowsRawExceptionsOnAdversarialInputs() {
        val adversarial = listOf(
            "\u0000",
            "name,url,username,password,note",
            "\"".repeat(1000),
            "\"\"\"\"\"\"\"\"",
            ",".repeat(500),
            "name,url,username,password,note\n" + "\"a\"".repeat(200),
            "name,url,username,password,note\n\"abc",
            "name,url,username,password,note\n\"abc\"\"",
            "name,url,username,password,note\n\"abc\"x,y,z,w,v",
            "name,url,username,password,note\n\"SECRET\"\u0000",
            "name,url,username,password,note\r\n\r\n\r\n",
            "name,url,username,password,note\n\n\n\n",
            "\r".repeat(50),
            "a,b,c\n\"x,y",
            "name,url,username,password,note\n\"\"\"\"\"\"\"\"x",
            "name,url,username,password,note\n" + "a".repeat(100_000),
            "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n" +
                "\"f\",\"0\",\"1\",\"n\",\"SECRET\u0000\"",
        )
        for (input in adversarial) {
            try {
                val result = VaultCsvCodec.import(input)
                assertThat(result.totalRows).isEqualTo(result.importedCount + result.skipped.size)
                assertThat(result.toString()).doesNotContain("SECRET")
            } catch (error: VaultCsvError) {
                assertThat(error.toString()).doesNotContain("SECRET")
            } catch (throwable: Throwable) {
                throw AssertionError(
                    "Unexpected ${throwable.javaClass.name} for adversarial input " +
                        "(length=${input.length}): $throwable",
                    throwable,
                )
            }
            try {
                VaultCsvCodec.detectFormat(input)
            } catch (throwable: Throwable) {
                throw AssertionError(
                    "detectFormat threw ${throwable.javaClass.name} for adversarial input " +
                        "(length=${input.length}): $throwable",
                    throwable,
                )
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Export
    // ---------------------------------------------------------------------------------------

    private fun roundTripSnapshot(): VaultSnapshot = VaultSnapshot(
        entries = listOf(
            VaultEntry(
                id = "e1",
                site = "https://github.com/login",
                title = "GitHub",
                username = "alice",
                password = "p@ss,\"word\"\nnext",
                notes = "Note with, comma and\nnewline",
                folderId = "f-work",
                createdAtEpochMillis = 111L,
                updatedAtEpochMillis = 222L,
                lastUsedAtEpochMillis = 333L,
            ),
            VaultEntry(
                id = "e2",
                site = "example.com",
                title = "Example",
                username = "bob",
                password = "0012345678901234567890",
                notes = "",
                folderId = "f-personal",
            ),
            VaultEntry(
                id = "e3",
                site = "https://unfiled.example",
                title = "Unfiled",
                username = "carol",
                password = "=1+1",
                notes = "n",
                folderId = null,
            ),
        ),
        folders = listOf(
            VaultFolder("f-work", "Work"),
            VaultFolder("f-personal", "Personal"),
        ),
    )

    @Test
    fun exportBitwarden_roundTripsEntryContentAndFoldersExactly() {
        val snapshot = roundTripSnapshot()
        val exported = VaultCsvCodec.export(snapshot, VaultCsvFormat.BITWARDEN)
        assertThat(exported.entryCount).isEqualTo(3)
        assertThat(exported.warnings).isEmpty()
        assertThat(exported.csv.startsWith("\"folder\",\"favorite\",\"type\",\"name\",\"notes\","))
            .isTrue()
        assertThat(exported.csv).endsWith("\r\n")
        assertThat(exported.csv).contains("\"0\",\"1\",\"GitHub\"")
        assertThat(exported.csv).contains("\"p@ss,\"\"word\"\"\nnext\"")
        // No BOM by default.
        assertThat(exported.csv[0]).isEqualTo('"')
        // 4 records (header + 3 entries), each terminated by CRLF; embedded newlines are LF.
        assertThat(exported.csv.split("\r\n")).hasSize(5)

        val imported = VaultCsvCodec.import(exported.csv, idGenerator = sequentialIds())
        assertThat(imported.format).isEqualTo(VaultCsvFormat.BITWARDEN)
        assertThat(imported.importedCount).isEqualTo(3)
        assertThat(imported.totalRows).isEqualTo(3)
        assertThat(imported.warnings).isEmpty()
        assertThat(imported.skipped).isEmpty()
        assertThat(imported.folders.map { it.name }).containsExactly("Work", "Personal").inOrder()

        val original = snapshot.entries.map { contentOf(it, snapshot.folders) }
        val roundTripped = imported.entries.map { contentOf(it, imported.folders) }
        assertThat(roundTripped).isEqualTo(original)

        // Ids are regenerated and timestamps are not carried by the CSV format.
        assertThat(imported.entries.map { it.id }).containsExactly("id-1", "id-2", "id-3").inOrder()
        assertThat(imported.entries.map { it.id }).containsNoneOf("e1", "e2", "e3")
        assertThat(imported.entries.all { it.createdAtEpochMillis == 0L }).isTrue()
        assertThat(imported.entries.all { it.updatedAtEpochMillis == 0L }).isTrue()
        assertThat(imported.entries.all { it.lastUsedAtEpochMillis == null }).isTrue()
    }

    @Test
    fun exportGoogle_roundTripsContentAndWarnsFoldersNotExported() {
        val snapshot = roundTripSnapshot()
        val exported = VaultCsvCodec.export(snapshot, VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        assertThat(exported.entryCount).isEqualTo(3)
        assertThat(exported.csv.startsWith("\"name\",\"url\",\"username\",\"password\",\"note\""))
            .isTrue()
        assertThat(exported.warnings).containsExactly(
            VaultCsvExportWarning(1, VaultCsvExportWarningCode.FOLDER_NOT_EXPORTED),
            VaultCsvExportWarning(2, VaultCsvExportWarningCode.FOLDER_NOT_EXPORTED),
        ).inOrder()

        val imported = VaultCsvCodec.import(exported.csv, idGenerator = sequentialIds())
        assertThat(imported.format).isEqualTo(VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        assertThat(imported.entries).hasSize(3)
        assertThat(imported.folders).isEmpty()
        assertThat(imported.entries.all { it.folderId == null }).isTrue()
        assertThat(imported.warnings).isEmpty()

        val original = snapshot.entries.map {
            contentOf(it, snapshot.folders).copy(folderName = null)
        }
        val roundTripped = imported.entries.map { contentOf(it, imported.folders) }
        assertThat(roundTripped).isEqualTo(original)
    }

    @Test
    fun export_unsupportedFormatsThrowTypedErrorWithoutLeakingSecrets() {
        val snapshot = VaultSnapshot(
            entries = listOf(
                VaultEntry(
                    id = "e1",
                    site = "https://a.example",
                    title = "A",
                    username = "u",
                    password = "SECRET-EXPORT-PW",
                ),
            ),
        )
        val unsupported = listOf(
            VaultCsvFormat.FIREFOX,
            VaultCsvFormat.SAFARI,
            VaultCsvFormat.ONEPASSWORD,
            VaultCsvFormat.CHROME_LEGACY,
            VaultCsvFormat.UNKNOWN,
        )
        for (format in unsupported) {
            val error = expectThrows<VaultCsvError.UnsupportedExportFormat> {
                VaultCsvCodec.export(snapshot, format)
            }
            assertThat(error.format).isEqualTo(format)
            assertThat(error.toString()).contains(format.name)
            assertThat(error.toString()).doesNotContain("SECRET-EXPORT-PW")
        }
    }

    @Test
    fun export_includeBomPrependOptionAndImportStripsIt() {
        val snapshot = roundTripSnapshot()
        val withoutBom = VaultCsvCodec.export(snapshot, VaultCsvFormat.BITWARDEN)
        assertThat(withoutBom.csv.startsWith("\uFEFF")).isFalse()

        val withBom = VaultCsvCodec.export(snapshot, VaultCsvFormat.BITWARDEN, includeBom = true)
        assertThat(withBom.csv.startsWith("\uFEFF")).isTrue()
        assertThat(withBom.csv.drop(1)).isEqualTo(withoutBom.csv)
        assertThat(VaultCsvCodec.detectFormat(withBom.csv)).isEqualTo(VaultCsvFormat.BITWARDEN)

        val imported = VaultCsvCodec.import(withBom.csv, idGenerator = sequentialIds())
        assertThat(imported.importedCount).isEqualTo(3)
        val original = snapshot.entries.map { contentOf(it, snapshot.folders) }
        val roundTripped = imported.entries.map { contentOf(it, imported.folders) }
        assertThat(roundTripped).isEqualTo(original)
    }

    @Test
    fun export_emptySnapshotWritesHeaderOnlyAndImportsBackEmpty() {
        for (format in listOf(VaultCsvFormat.BITWARDEN, VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)) {
            val exported = VaultCsvCodec.export(VaultSnapshot(), format)
            assertThat(exported.entryCount).isEqualTo(0)
            assertThat(exported.warnings).isEmpty()
            assertThat(exported.csv).endsWith("\r\n")
            val imported = VaultCsvCodec.import(exported.csv)
            assertThat(imported.format).isEqualTo(format)
            assertThat(imported.entries).isEmpty()
            assertThat(imported.folders).isEmpty()
            assertThat(imported.totalRows).isEqualTo(0)
            assertThat(imported.importedCount).isEqualTo(0)
            assertThat(imported.warnings).isEmpty()
            assertThat(imported.skipped).isEmpty()
        }
    }

    @Test
    fun export_toStringRedactsCsvAndPasswords() {
        val snapshot = VaultSnapshot(
            entries = listOf(
                VaultEntry(
                    id = "e1",
                    site = "https://secret.example",
                    title = "Secret",
                    username = "alice",
                    password = "ULTRA-SECRET-PW",
                    notes = "SECRET-NOTE",
                ),
            ),
        )
        val exported = VaultCsvCodec.export(snapshot, VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        // The csv property is plaintext by design; the rendered result must not be.
        assertThat(exported.csv).contains("ULTRA-SECRET-PW")
        assertThat(exported.toString()).isEqualTo(
            "VaultCsvExportResult(entryCount=1, warnings=0, csv=<redacted>)",
        )
        assertThat(exported.toString()).doesNotContain("ULTRA-SECRET-PW")
        assertThat(exported.toString()).doesNotContain("SECRET-NOTE")
        assertThat(exported.toString()).doesNotContain("https://secret.example")
    }

    @Test
    fun export_bitwardenOrphanFolderReferenceWarnsAndWritesBlankFolder() {
        val snapshot = VaultSnapshot(
            entries = listOf(
                VaultEntry(
                    id = "e1",
                    site = "https://orphan.example",
                    title = "Orphan",
                    username = "u",
                    password = "p",
                    folderId = "missing-folder",
                ),
            ),
            folders = listOf(VaultFolder("other", "Other")),
        )
        val exported = VaultCsvCodec.export(snapshot, VaultCsvFormat.BITWARDEN)
        assertThat(exported.warnings).containsExactly(
            VaultCsvExportWarning(1, VaultCsvExportWarningCode.UNKNOWN_FOLDER_REFERENCE),
        )
        val dataLine = exported.csv.split("\r\n")[1]
        assertThat(dataLine.startsWith("\"\",\"0\",\"1\",\"Orphan\"")).isTrue()

        val imported = VaultCsvCodec.import(exported.csv, idGenerator = sequentialIds())
        val entry = imported.entries.single()
        assertThat(entry.folderId).isNull()
        assertThat(imported.folders).isEmpty()
    }

    @Test
    fun export_isDeterministic() {
        val snapshot = roundTripSnapshot()
        val first = VaultCsvCodec.export(snapshot, VaultCsvFormat.BITWARDEN)
        val second = VaultCsvCodec.export(snapshot, VaultCsvFormat.BITWARDEN)
        assertThat(first).isEqualTo(second)
        assertThat(first.csv).isEqualTo(second.csv)

        val googleFirst = VaultCsvCodec.export(snapshot, VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        val googleSecond = VaultCsvCodec.export(snapshot, VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        assertThat(googleFirst).isEqualTo(googleSecond)
    }

    @Test
    fun export_quotesEveryFieldSoNumericPasswordsAndFormulaPrefixesSurvive() {
        val numericPassword = "000123450000000000000000000000"
        val snapshot = VaultSnapshot(
            entries = listOf(
                VaultEntry(
                    id = "e1",
                    site = "https://numeric.example",
                    title = "12345",
                    username = "00123",
                    password = numericPassword,
                    notes = "+SUM(A1:A2)",
                ),
            ),
        )
        val exported = VaultCsvCodec.export(snapshot, VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        val contract = exported.csv.split("\r\n")
        // Header + one data row + trailing empty split.
        assertThat(contract).hasSize(3)
        assertThat(contract[1]).isEqualTo(
            "\"12345\",\"https://numeric.example\",\"00123\",\"$numericPassword\",\"+SUM(A1:A2)\"",
        )
        val imported = VaultCsvCodec.import(exported.csv, idGenerator = sequentialIds())
        val entry = imported.entries.single()
        assertThat(entry.password).isEqualTo(numericPassword)
        assertThat(entry.username).isEqualTo("00123")
        assertThat(entry.notes).isEqualTo("+SUM(A1:A2)")
    }
}
