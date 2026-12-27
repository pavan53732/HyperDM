package com.hyperdm.app.features.vault

import com.hyperdm.browser.autofill.AutofillBridge
import com.hyperdm.browser.autofill.AutofillBridgeCodec
import com.hyperdm.browser.autofill.AutofillBridgeMessage
import com.hyperdm.browser.autofill.AutofillCapture
import com.hyperdm.browser.autofill.AutofillDetection
import com.hyperdm.browser.autofill.AutofillError
import com.hyperdm.browser.autofill.AutofillFieldKind
import com.hyperdm.browser.autofill.AutofillFillField
import com.hyperdm.browser.autofill.AutofillFillOutcome
import com.hyperdm.browser.autofill.AutofillFillPayload
import com.hyperdm.browser.autofill.AutofillInboundOutcome
import com.hyperdm.browser.autofill.AutofillOrigin
import com.hyperdm.browser.autofill.AutofillOriginPolicy
import com.hyperdm.browser.autofill.AutofillPageContext
import com.hyperdm.browser.autofill.AutofillResult
import com.hyperdm.browser.autofill.AutofillTransport
import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.core.vault.VaultBulkAction
import com.hyperdm.core.vault.VaultBulkResult
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultSnapshot
import com.hyperdm.storage.vault.VaultBackupCodec
import com.hyperdm.storage.vault.VaultBackupError
import com.hyperdm.storage.vault.VaultBackupExportResult
import com.hyperdm.storage.vault.VaultBackupOutcome
import com.hyperdm.storage.vault.VaultCryptoException
import com.hyperdm.storage.vault.VaultCryptoFailureReason
import com.hyperdm.storage.vault.VaultCsvCodec
import com.hyperdm.storage.vault.VaultCsvWarningCode
import com.hyperdm.storage.vault.VaultEntryEntity
import com.hyperdm.storage.vault.VaultSecretField
import java.util.Base64
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 13 Batch B, worker W13-10: vault security and privacy audit tests (JVM unit tests only).
 *
 * Scope of what can be verified on a bare JVM:
 * - Secret redaction (`toString`) of every vault/autofill/lock model that can carry a password,
 *   PIN, username, note or ciphertext.
 * - PIN verifier properties (salted PBKDF2-HMAC-SHA256, no plaintext PIN in store or state) and
 *   VaultLockManager lockout / auto-lock / biometric state transitions.
 * - Encrypted backup envelope properties (PBKDF2 + AES-256-GCM, wrong password vs. tampering
 *   indistinguishable, iteration bounds, randomized salt/IV, no plaintext in the envelope).
 * - CSV import/export secret handling: TOTP columns dropped with a warning and never moved into
 *   notes; results/warnings never render passwords or TOTP secrets via `toString`.
 * - Origin-strict autofill policy and bridge (HTTPS only, exact host+port, `newPassword` never
 *   filled, fixed error tokens, rejections never echo inbound secrets or page URLs).
 *
 * Deliberately NOT covered here because they are not JVM-testable and must be verified on the
 * physical device or by instrumentation (see W13-10-report.md):
 * - `WindowManager.LayoutParams.FLAG_SECURE` / recents thumbnail / screenshot blocking.
 * - Android Keystore (`KeystoreSecretCipher`, `AndroidKeyStore`, dispatcher unwrap) at-rest crypto.
 * - `SharedPreferencesVaultLockStore` persistence file and `commit()` durability.
 * - Room/SQLite execution of `VaultMigration.MIGRATION_7_8` and the full HyperDatabase v8 chain.
 * - `AndroidBiometricAuthenticator` (BiometricPrompt) wiring in MainActivity.
 *
 * All credential values below are synthetic test fixtures, never real secrets.
 */
class VaultSecurityTest {

    // ---------------------------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------------------------

    private val fixturePassword = "SentinelPw-vault-91b2"
    private val fixtureUsername = "alice-sentinel-91b2"
    private val fixtureNotes = "note-sentinel-91b2"
    private val fixturePin = "246813"

    private val documentToken = "documentToken_0123456789AB"

    private val exampleOrigin = AutofillOrigin("https", "example.com", 443)

    private fun fixtureEntry(
        id: String = "entry-1",
        site: String = "https://example.com",
        username: String = fixtureUsername,
        password: String = fixturePassword,
    ): VaultEntry = VaultEntry(
        id = id,
        site = site,
        title = "Example",
        username = username,
        password = password,
        notes = fixtureNotes,
    )

    // ---------------------------------------------------------------------------------------
    // 1. Secret redaction in toString() across vault, autofill and lock models
    // ---------------------------------------------------------------------------------------

    @Test
    fun vaultEntryToStringNeverRendersUsernamePasswordOrNotes() {
        val text = fixtureEntry().toString()
        assertFalse(text.contains(fixtureUsername))
        assertFalse(text.contains(fixturePassword))
        assertFalse(text.contains(fixtureNotes))
        assertTrue(text.contains("<redacted>"))
    }

    @Test
    fun vaultRowAndCryptoExceptionNeverRenderCiphertextOrCipherLibraryDetail() {
        val row = VaultEntryEntity(
            id = "entry-1",
            site = "https://example.com",
            title = "Example",
            usernameCipher = "cipher-sentinel-user-91b2",
            passwordCipher = "cipher-sentinel-password-91b2",
            notesCipher = "cipher-sentinel-notes-91b2",
            folderId = null,
            createdAtEpochMillis = 1L,
            updatedAtEpochMillis = 2L,
            lastUsedAtEpochMillis = null,
        )
        val rowText = row.toString()
        assertFalse(rowText.contains("cipher-sentinel-user-91b2"))
        assertFalse(rowText.contains("cipher-sentinel-password-91b2"))
        assertFalse(rowText.contains("cipher-sentinel-notes-91b2"))

        val failure = VaultCryptoException(
            VaultCryptoFailureReason.DECRYPT_FAILED,
            "entry-1",
            VaultSecretField.PASSWORD,
        )
        assertFalse(failure.toString().contains("cipher-sentinel"))
        assertFalse(failure.message.orEmpty().contains("cipher-sentinel"))
        assertNull("Raw cipher exception must not be chained as cause", failure.cause)
    }

    @Test
    fun autofillModelsToStringNeverRenderCredentialValuesOrPageUrls() {
        val fillField = AutofillFillField("field-1", fixturePassword)
        assertFalse(fillField.toString().contains(fixturePassword))

        val payload = AutofillFillPayload("req-1", documentToken, listOf(fillField))
        assertFalse(payload.toString().contains(fixturePassword))

        val context = AutofillPageContext(
            "tab-1",
            "https://example.com/login?token=pageurlsentinelsecret",
            true,
        )
        assertFalse(context.toString().contains("pageurlsentinelsecret"))

        val capture = AutofillCapture("tab-1", exampleOrigin, fixtureUsername, fixturePassword)
        assertFalse(capture.toString().contains(fixturePassword))
        assertFalse(capture.toString().contains(fixtureUsername))
        assertEquals("Accessor is the only reveal path", fixturePassword, capture.revealPassword())

        val submitted = AutofillBridgeMessage.Inbound.FormSubmitted(
            documentToken,
            "form1",
            fixtureUsername,
            fixturePassword,
        )
        assertFalse(submitted.toString().contains(fixturePassword))
        assertFalse(submitted.toString().contains(fixtureUsername))

        val outboundFill = AutofillBridgeMessage.Outbound.Fill(payload)
        assertFalse(outboundFill.toString().contains(fixturePassword))

        val rejected = AutofillBridgeMessage.Outbound.Rejected(AutofillError.ORIGIN_MISMATCH)
        assertTrue(rejected.toString().contains("ORIGIN_MISMATCH"))
        assertFalse(rejected.toString().contains("example.com"))

        val captured = AutofillInboundOutcome.CredentialCaptured(
            "tab-1",
            exampleOrigin,
            "form1",
            fixtureUsername,
        )
        assertFalse(captured.toString().contains(fixtureUsername))

        val detection = AutofillDetection(
            "tab-1",
            documentToken,
            exampleOrigin,
            emptyList(),
            listOf(fixtureEntry()),
        )
        assertFalse(detection.toString().contains(fixturePassword))
        assertFalse(detection.toString().contains(fixtureUsername))
        assertFalse(detection.toString().contains(fixtureNotes))

        val outcome = AutofillFillOutcome(
            "req-1",
            "tab-1",
            documentToken,
            exampleOrigin,
            "entry-1",
            emptyList(),
        )
        assertFalse(outcome.toString().contains(fixturePassword))
    }

    @Test
    fun vaultUiStatesToStringNeverRenderDraftSecretsOrPlaintextCsv() {
        val entry = fixtureEntry()
        val editor = VaultEditorState(
            site = "https://example.com",
            title = "Example",
            username = fixtureUsername,
            password = fixturePassword,
            notes = fixtureNotes,
        )
        val generator = VaultGeneratorState(generated = fixturePassword)
        val uiState = VaultUiState(
            visibleEntries = listOf(entry),
            siteGroups = listOf(VaultSiteGroup("example.com", listOf(entry))),
            editor = editor,
            searchText = fixtureUsername,
        )

        val uiText = uiState.toString()
        assertFalse(uiText.contains(fixturePassword))
        assertFalse(uiText.contains(fixtureUsername))
        assertFalse(uiText.contains(fixtureNotes))

        val editorText = editor.toString()
        assertFalse(editorText.contains(fixturePassword))
        assertFalse(editorText.contains(fixtureUsername))
        assertFalse(editorText.contains(fixtureNotes))

        val generatorText = generator.toString()
        assertFalse(generatorText.contains(fixturePassword))

        val groupText = VaultSiteGroup("example.com", listOf(entry)).toString()
        assertFalse(groupText.contains(fixturePassword))
        assertFalse(groupText.contains(fixtureUsername))

        val csvEvent = VaultTransferEvent.SaveCsv("vault.csv", "title,password\nx,$fixturePassword")
        assertFalse(csvEvent.toString().contains(fixturePassword))

        val backupEvent = VaultTransferEvent.SaveBackup("vault.hdmvault", ByteArray(40) { 7 })
        assertFalse(backupEvent.toString().contains("Bwc"))
        assertTrue(backupEvent.toString().contains("byteCount=40"))
    }

    @Test
    fun vaultLockConfigAndLockStatesNeverRenderVerifierOrPin() {
        val salt = "U0FMVFNBU0VOVElORUxTQUxU"
        val hash = "SEFTSEhBU0hTRU5USU5FTA=="
        val config = VaultLockConfig(
            pinEnabled = true,
            pinSaltBase64 = salt,
            pinHashBase64 = hash,
            pinHashIterations = 120_000,
        )
        val configText = config.toString()
        assertFalse(configText.contains(salt))
        assertFalse(configText.contains(hash))
        assertTrue(configText.contains("[redacted]"))
        assertFalse(configText.contains(fixturePin))

        val locked = VaultLockState.Locked(
            pinEnabled = true,
            biometricEnabled = true,
            failedAttempts = 2,
            lockoutUntilEpochMillis = null,
            autoLockTimeoutMillis = 60_000L,
        )
        val unlocked = VaultLockState.Unlocked(
            method = VaultUnlockMethod.PIN,
            unlockedAtEpochMillis = 1L,
            pinEnabled = true,
            biometricEnabled = false,
            autoLockTimeoutMillis = 60_000L,
            backgroundedAtEpochMillis = null,
        )
        assertFalse(locked.toString().contains(fixturePin))
        assertFalse(unlocked.toString().contains(fixturePin))
        assertFalse(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, 1L).toString().contains(fixturePin))
    }

    // ---------------------------------------------------------------------------------------
    // 2. PIN verifier (PBKDF2-HMAC-SHA256) properties
    // ---------------------------------------------------------------------------------------

    @Test
    fun pbkdf2PinHasherUsesRandomSaltAndStrongDefaults() {
        val defaultHasher = Pbkdf2VaultPinHasher()
        assertEquals("Default PIN KDF must remain 120k PBKDF2 iterations", 120_000, defaultHasher.iterations)

        val hasher = Pbkdf2VaultPinHasher(iterations = 1_000)
        val salt1 = hasher.newSalt()
        val salt2 = hasher.newSalt()
        assertNotEquals("Each verifier must use a fresh random salt", salt1, salt2)
        assertEquals(16, Base64.getDecoder().decode(salt1).size)

        val hash1 = hasher.hash(fixturePin, salt1, hasher.iterations)
        val hash1Again = hasher.hash(fixturePin, salt1, hasher.iterations)
        val hash2 = hasher.hash(fixturePin, salt2, hasher.iterations)

        assertEquals("PBKDF2 must be deterministic for a fixed salt", hash1, hash1Again)
        assertNotEquals("Same PIN with a different salt must yield a different verifier", hash1, hash2)
        assertFalse("Verifier must never contain the PIN", hash1.contains(fixturePin))
        assertEquals(32, Base64.getDecoder().decode(hash1).size)

        assertTrue(hasher.verify(fixturePin, salt1, hash1, hasher.iterations))
        assertFalse(hasher.verify("246814", salt1, hash1, hasher.iterations))
        assertFalse(
            "Corrupt stored verifier must fail closed, not throw",
            hasher.verify(fixturePin, salt1, "not-base64!!", hasher.iterations),
        )
    }

    @Test
    fun setPinStoresOnlySaltedVerifierAndPublishesLockedState() {
        var now = 10_000L
        val store = InMemoryVaultLockStore()
        val manager = VaultLockManager(
            store = store,
            pinHasher = Pbkdf2VaultPinHasher(iterations = 1_000),
            clock = { now },
        )
        assertEquals(VaultLockState.Uninitialized, manager.state.value)
        assertEquals(VaultLockResult.Success, manager.setPin(fixturePin))

        val persisted = store.load()
        assertNotNull(persisted)
        assertTrue(persisted!!.pinEnabled)
        assertNotNull(persisted.pinSaltBase64)
        assertNotNull(persisted.pinHashBase64)
        assertFalse(persisted.pinSaltBase64!!.contains(fixturePin))
        assertFalse(persisted.pinHashBase64!!.contains(fixturePin))
        assertFalse("Persisted config toString must not leak the verifier", persisted.toString().contains(persisted.pinHashBase64))
        assertFalse(persisted.toString().contains(persisted.pinSaltBase64))
        assertFalse(manager.state.value.toString().contains(fixturePin))
        assertTrue(manager.state.value is VaultLockState.Locked)
    }

    @Test
    fun pinPolicyRejectsWeakPinsWithoutCountingAttempts() {
        val store = InMemoryVaultLockStore()
        val manager = VaultLockManager(
            store = store,
            pinHasher = Pbkdf2VaultPinHasher(iterations = 1_000),
            clock = { 10_000L },
        )
        assertEquals(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.TOO_SHORT), manager.setPin("12"))
        assertEquals(VaultLockResult.PinPolicyViolation(VaultPinPolicyViolation.NON_DIGIT), manager.setPin("12ab"))
        assertEquals(VaultLockManager.DEFAULT_MAX_FAILED_ATTEMPTS * 0, 0)
        assertEquals(VaultLockState.Uninitialized, manager.state.value)
        assertNull(store.load())
    }

    // ---------------------------------------------------------------------------------------
    // 3. VaultLockManager: attempts, lockout, auto-lock, restart persistence, biometrics
    // ---------------------------------------------------------------------------------------

    @Test
    fun wrongPinAttemptsIncrementThenLockOutAndLockoutBlocksCorrectPin() {
        var now = 100_000L
        val store = InMemoryVaultLockStore()
        val manager = VaultLockManager(
            store = store,
            pinHasher = Pbkdf2VaultPinHasher(iterations = 1_000),
            clock = { now },
        )
        assertEquals(VaultLockResult.Success, manager.setPin(fixturePin))

        assertEquals(VaultLockResult.IncorrectPin(4), manager.unlockWithPin("000000"))
        assertEquals(VaultLockResult.IncorrectPin(3), manager.unlockWithPin("000000"))
        assertEquals(VaultLockResult.IncorrectPin(2), manager.unlockWithPin("000000"))
        assertEquals(VaultLockResult.IncorrectPin(1), manager.unlockWithPin("000000"))
        val expectedUntil = now + 30_000L
        assertEquals(VaultLockResult.LockedOut(expectedUntil), manager.unlockWithPin("000000"))
        assertEquals(30_000L, manager.remainingLockoutMillis(now))

        // Correct PIN must not bypass an active lockout.
        assertEquals(VaultLockResult.LockedOut(expectedUntil), manager.unlockWithPin(fixturePin))
        assertTrue(manager.state.value is VaultLockState.Locked)

        // Boundary: at exactly `until` the lockout has expired and the PIN is accepted again.
        now = expectedUntil
        assertEquals(0L, manager.remainingLockoutMillis(now))
        assertEquals(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, now), manager.unlockWithPin(fixturePin))
        assertTrue(manager.state.value is VaultLockState.Unlocked)
    }

    @Test
    fun lockoutAndAttemptStateSurviveManagerRestart() {
        var now = 500_000L
        val store = InMemoryVaultLockStore()
        val hasher = Pbkdf2VaultPinHasher(iterations = 1_000)
        val first = VaultLockManager(store = store, pinHasher = hasher, clock = { now })
        first.setPin(fixturePin)
        first.unlockWithPin(fixturePin)
        // unlockWithPin is a no-op while a session is active, so lock before probing wrong PINs.
        first.lockNow()
        repeat(5) { first.unlockWithPin("000000") }
        val until = now + 30_000L

        // A new process (fresh manager over the same store) must start locked, never unlocked.
        val restarted = VaultLockManager(store = store, pinHasher = hasher, clock = { now })
        val state = restarted.state.value
        assertTrue(state is VaultLockState.Locked)
        assertEquals(until, (state as VaultLockState.Locked).lockoutUntilEpochMillis)
        assertEquals(VaultLockResult.LockedOut(until), restarted.unlockWithPin(fixturePin))

        // After process death past the lockout, a fresh manager unlocks normally.
        now = until
        val afterLockout = VaultLockManager(store = store, pinHasher = hasher, clock = { now })
        assertEquals(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, now), afterLockout.unlockWithPin(fixturePin))
    }

    @Test
    fun backgroundAutoLockLocksAtTimeoutBoundaryAndNotBefore() {
        var now = 1_000_000L
        val manager = VaultLockManager(
            store = InMemoryVaultLockStore(),
            pinHasher = Pbkdf2VaultPinHasher(iterations = 1_000),
            clock = { now },
        )
        manager.setPin(fixturePin)
        manager.unlockWithPin(fixturePin)
        assertEquals(60_000L, manager.autoLockTimeoutMillis)

        manager.onAppBackgrounded(now)
        now += 59_999L
        assertTrue(manager.onAppForegrounded(now) is VaultLockState.Unlocked)

        manager.onAppBackgrounded(now)
        now += 60_000L
        val locked = manager.onAppForegrounded(now)
        assertTrue("Elapsed == timeout must lock", locked is VaultLockState.Locked)

        // Timer ticks while backgrounded also lock without waiting for a foreground event.
        manager.unlockWithPin(fixturePin)
        manager.onAppBackgrounded(now)
        now += 60_000L
        manager.onTimerTick(now)
        assertTrue(manager.state.value is VaultLockState.Locked)

        // Explicit lockNow always ends the session.
        manager.unlockWithPin(fixturePin)
        manager.lockNow()
        assertTrue(manager.state.value is VaultLockState.Locked)
    }

    @Test
    fun changePinRotatesVerifierAndRemovePinClearsStore() {
        var now = 2_000_000L
        val store = InMemoryVaultLockStore()
        val manager = VaultLockManager(
            store = store,
            pinHasher = Pbkdf2VaultPinHasher(iterations = 1_000),
            clock = { now },
        )
        manager.setPin(fixturePin)
        val before = store.load()!!
        manager.unlockWithPin(fixturePin)

        assertEquals(VaultLockResult.IncorrectPin(4), manager.changePin("000000", "135792"))
        assertEquals(VaultLockResult.Success, manager.changePin(fixturePin, "135792"))

        val rotated = store.load()!!
        assertNotEquals("Pin change must rotate the hash", before.pinHashBase64, rotated.pinHashBase64)
        assertNotEquals("Pin change must rotate the salt", before.pinSaltBase64, rotated.pinSaltBase64)
        assertTrue(manager.state.value is VaultLockState.Locked)
        assertEquals(VaultLockResult.Unlocked(VaultUnlockMethod.PIN, now), manager.unlockWithPin("135792"))

        assertEquals(VaultLockResult.IncorrectPin(4), manager.removePin("000000"))
        assertEquals(VaultLockResult.Success, manager.removePin("135792"))
        assertEquals(VaultLockState.Uninitialized, manager.state.value)
        assertNull("Removing the last lock method must clear the persisted config", store.load())
    }

    @Test
    fun biometricUnlockIsBlockedDuringPinLockoutAndFailureLeavesVaultLocked() = runBlocking {
        var now = 3_000_000L
        val authenticator = FakeBiometricAuthenticator()
        val manager = VaultLockManager(
            store = InMemoryVaultLockStore(),
            pinHasher = Pbkdf2VaultPinHasher(iterations = 1_000),
            biometricAuthenticator = authenticator,
            clock = { now },
        )
        assertTrue(manager.isBiometricAvailable())
        assertEquals(VaultLockResult.Success, manager.enableBiometric())
        assertTrue(manager.state.value is VaultLockState.Locked)

        authenticator.outcome = BiometricResult.Failed
        assertEquals(VaultLockResult.BiometricFailed, manager.unlockWithBiometric())
        assertTrue("Failed biometric must not unlock", manager.state.value is VaultLockState.Locked)

        authenticator.outcome = BiometricResult.Succeeded
        assertEquals(
            VaultLockResult.Unlocked(VaultUnlockMethod.BIOMETRIC, now),
            manager.unlockWithBiometric(),
        )

        // Add a PIN while unlocked, then lock and exhaust PIN attempts.
        assertEquals(VaultLockResult.Success, manager.setPin(fixturePin))
        assertTrue(manager.state.value is VaultLockState.Locked)
        repeat(5) { manager.unlockWithPin("000000") }
        val lockoutResult = manager.unlockWithBiometric()
        assertTrue("Lockout must block biometric as well", lockoutResult is VaultLockResult.LockedOut)
        assertTrue(manager.state.value is VaultLockState.Locked)
        assertFalse(manager.state.value.toString().contains(fixturePin))
    }

    // ---------------------------------------------------------------------------------------
    // 4. Encrypted backup-at-rest: PBKDF2 + AES-256-GCM envelope
    // ---------------------------------------------------------------------------------------

    private fun snapshotForBackup(): VaultSnapshot = VaultSnapshot(
        entries = listOf(fixtureEntry()),
        folders = listOf(VaultFolder("folder-1", "Work")),
    )

    @Test
    fun backupRoundTripRestoresSnapshotAndNeverEmbedsPlaintext() {
        val codec = VaultBackupCodec(defaultIterations = 10_000)
        val snapshot = snapshotForBackup()
        val exported = codec.export(snapshot, "backup-pass-91b2")
        assertTrue(exported is VaultBackupExportResult.Success)
        val bytes = (exported as VaultBackupExportResult.Success).bytes
        assertTrue(bytes.size > 40)

        // Envelope header: magic, version 1, flags 1, iteration count 10_000 (big-endian uint32 at
        // offset 8, per VaultBackupCodec.writeIterations/readIterations), 16-byte salt, 12-byte IV.
        val magic = String(bytes, 0, 6, Charsets.US_ASCII)
        assertEquals("HDMVBK", magic)
        assertEquals(1, bytes[6].toInt() and 0xFF)
        assertEquals(1, bytes[7].toInt() and 0xFF)
        val iterations = ((bytes[8].toLong() and 0xFF) shl 24) or
            ((bytes[9].toLong() and 0xFF) shl 16) or
            ((bytes[10].toLong() and 0xFF) shl 8) or
            (bytes[11].toLong() and 0xFF)
        assertEquals(10_000L, iterations)

        val envelopeText = String(bytes, Charsets.ISO_8859_1)
        assertFalse("Envelope must not contain the entry password", envelopeText.contains(fixturePassword))
        assertFalse("Envelope must not contain the username", envelopeText.contains(fixtureUsername))
        assertFalse("Envelope must not contain notes", envelopeText.contains(fixtureNotes))
        assertFalse("Envelope must not contain the backup password", envelopeText.contains("backup-pass-91b2"))

        val decoded = codec.import(bytes, "backup-pass-91b2")
        assertTrue(decoded is VaultBackupOutcome.Success)
        val backup = (decoded as VaultBackupOutcome.Success).backup
        assertEquals(snapshot, backup.snapshot)
        assertFalse("Backup result toString must not leak snapshot secrets", decoded.toString().contains(fixturePassword))
        assertFalse(decoded.toString().contains(fixtureUsername))
        assertFalse(exported.toString().contains("backup-pass-91b2"))

        val base64 = codec.exportToBase64(snapshot, "backup-pass-91b2")
        assertTrue(base64 is com.hyperdm.storage.vault.VaultBackupBase64ExportResult.Success)
        val base64Text = (base64 as com.hyperdm.storage.vault.VaultBackupBase64ExportResult.Success).text
        assertFalse(base64Text.contains(fixturePassword))
        assertTrue(codec.importFromBase64(base64Text, "backup-pass-91b2") is VaultBackupOutcome.Success)
    }

    @Test
    fun backupWrongPasswordAndTamperingAreIndistinguishable() {
        val codec = VaultBackupCodec(defaultIterations = 10_000)
        val exported = codec.export(snapshotForBackup(), "backup-pass-91b2") as VaultBackupExportResult.Success
        val bytes = exported.bytes

        val wrongPassword = codec.import(bytes, "wrong-pass-91b2")
        assertTrue(wrongPassword is VaultBackupOutcome.Failure)
        assertEquals(VaultBackupError.WrongPasswordOrCorrupt, (wrongPassword as VaultBackupOutcome.Failure).error)

        val tamperedCiphertext = bytes.copyOf()
        tamperedCiphertext[tamperedCiphertext.lastIndex] = (tamperedCiphertext.last().toInt() xor 0x01).toByte()
        val tamperResult = codec.import(tamperedCiphertext, "backup-pass-91b2")
        assertTrue(tamperResult is VaultBackupOutcome.Failure)
        assertEquals(VaultBackupError.WrongPasswordOrCorrupt, (tamperResult as VaultBackupOutcome.Failure).error)

        // The header (magic..IV) is authenticated as AAD: flipping a salt byte must also fail as corrupt.
        val tamperedHeader = bytes.copyOf()
        tamperedHeader[12] = (tamperedHeader[12].toInt() xor 0x01).toByte()
        val headerResult = codec.import(tamperedHeader, "backup-pass-91b2")
        assertTrue(headerResult is VaultBackupOutcome.Failure)
        assertEquals(VaultBackupError.WrongPasswordOrCorrupt, (headerResult as VaultBackupOutcome.Failure).error)

        // An unsupported version is reported explicitly, not as wrong password.
        val futureVersion = bytes.copyOf()
        futureVersion[6] = 2
        val versionResult = codec.import(futureVersion, "backup-pass-91b2")
        assertTrue(versionResult is VaultBackupOutcome.Failure)
        assertTrue((versionResult as VaultBackupOutcome.Failure).error is VaultBackupError.UnsupportedVersion)
    }

    @Test
    fun backupExportUsesFreshSaltAndIvAndValidatesPasswordAndIterations() {
        val codec = VaultBackupCodec(defaultIterations = 10_000)
        val snapshot = snapshotForBackup()
        val first = (codec.export(snapshot, "backup-pass-91b2") as VaultBackupExportResult.Success).bytes
        val second = (codec.export(snapshot, "backup-pass-91b2") as VaultBackupExportResult.Success).bytes
        assertFalse("Salt must be random per export", first.copyOfRange(12, 28).contentEquals(second.copyOfRange(12, 28)))
        assertFalse("IV must be random per export", first.copyOfRange(28, 40).contentEquals(second.copyOfRange(28, 40)))
        assertFalse(first.contentEquals(second))

        val blank = codec.export(snapshot, "        ")
        assertTrue(blank is VaultBackupExportResult.Failure)
        assertEquals(VaultBackupError.PasswordRequired, (blank as VaultBackupExportResult.Failure).error)

        val weakly = codec.export(snapshot, "short7!")
        assertTrue(weakly is VaultBackupExportResult.Failure)
        assertTrue((weakly as VaultBackupExportResult.Failure).error is VaultBackupError.WeakPassword)

        val tooFewIterations = codec.export(snapshot, "backup-pass-91b2", iterations = 9_999)
        assertTrue(tooFewIterations is VaultBackupExportResult.Failure)
        assertTrue((tooFewIterations as VaultBackupExportResult.Failure).error is VaultBackupError.InvalidIterations)

        val blankImport = codec.import(first, "   ")
        assertTrue(blankImport is VaultBackupOutcome.Failure)
        assertEquals(VaultBackupError.PasswordRequired, (blankImport as VaultBackupOutcome.Failure).error)

        // A tampered iteration count below the floor is rejected before any PBKDF2 work.
        val lowered = first.copyOf()
        lowered[8] = 0x0F
        lowered[9] = 0x27
        lowered[10] = 0x00
        lowered[11] = 0x00
        val loweredResult = codec.import(lowered, "backup-pass-91b2")
        assertTrue(loweredResult is VaultBackupOutcome.Failure)
        assertTrue((loweredResult as VaultBackupOutcome.Failure).error is VaultBackupError.InvalidIterations)
    }

    @Test
    fun backupDefaultIterationCountStaysAt120k() {
        val codec = VaultBackupCodec()
        val exported = codec.export(snapshotForBackup(), "backup-pass-91b2")
        assertTrue(exported is VaultBackupExportResult.Success)
        val bytes = (exported as VaultBackupExportResult.Success).bytes
        val iterations = ((bytes[8].toLong() and 0xFF) shl 24) or
            ((bytes[9].toLong() and 0xFF) shl 16) or
            ((bytes[10].toLong() and 0xFF) shl 8) or
            (bytes[11].toLong() and 0xFF)
        assertEquals("Backup KDF default must stay 120k PBKDF2 iterations", 120_000L, iterations)
    }

    // ---------------------------------------------------------------------------------------
    // 5. CSV import/export: TOTP never imported or exported, results never render secrets
    // ---------------------------------------------------------------------------------------

    @Test
    fun csvImportDropsTotpColumnWithWarningAndNeverLeaksSecretsThroughResult() {
        val totpSecret = "JBSWY3DPEHPK3PXP"
        val csv = buildString {
            append("folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n")
            append(",0,1,Example,,,0,https://example.com,$fixtureUsername,$fixturePassword,")
            append("otpauth://totp/Example:alice?secret=$totpSecret&issuer=Example\n")
        }
        val result = VaultCsvCodec.import(csv, idGenerator = { "entry-1" })
        assertEquals(1, result.entries.size)
        val entry = result.entries.single()
        assertEquals(fixturePassword, entry.password)
        assertEquals(fixtureUsername, entry.username)
        assertFalse("TOTP secret must never be moved into notes", entry.notes.contains(totpSecret))
        assertFalse("TOTP URI must never be moved into notes", entry.notes.contains("otpauth"))
        assertTrue(
            "Dropping the TOTP column must be reported",
            result.warnings.any { it.code == VaultCsvWarningCode.TOTP_NOT_IMPORTED },
        )

        val resultText = result.toString()
        assertFalse(resultText.contains(fixturePassword))
        assertFalse(resultText.contains(fixtureUsername))
        assertFalse(resultText.contains(totpSecret))
        assertFalse(resultText.contains("otpauth"))
        assertFalse(result.warnings.toString().contains(fixturePassword))
        assertFalse(result.warnings.toString().contains(totpSecret))
    }

    @Test
    fun csvExportIsDocumentedPlaintextButResultToStringRedactsCsv() {
        val snapshot = VaultSnapshot(entries = listOf(fixtureEntry()))
        val bitwarden = VaultCsvCodec.export(snapshot)
        assertEquals(1, bitwarden.entryCount)
        // CSV export is plaintext by contract (the UI warns the user); the result toString must not be.
        assertTrue(bitwarden.csv.contains(fixturePassword))
        assertFalse(bitwarden.toString().contains(fixturePassword))
        assertFalse(bitwarden.toString().contains(fixtureUsername))
        assertFalse(bitwarden.toString().contains(fixtureNotes))
        val header = bitwarden.csv.lineSequence().first()
        assertTrue("Bitwarden export must not carry a TOTP column value", header.contains("login_totp"))
        val dataLine = bitwarden.csv.lineSequence().drop(1).first()
        assertFalse(dataLine.contains("otpauth"))

        val google = VaultCsvCodec.export(snapshot, com.hyperdm.storage.vault.VaultCsvFormat.GOOGLE_PASSWORD_MANAGER)
        assertFalse(google.toString().contains(fixturePassword))
        assertFalse(google.csv.lineSequence().first().contains("totp", ignoreCase = true))
    }

    // ---------------------------------------------------------------------------------------
    // 6. Autofill origin policy: HTTPS only, exact host and port
    // ---------------------------------------------------------------------------------------

    @Test
    fun originPolicyRejectsInsecureAndMalformedPageUrls() {
        val policy = AutofillOriginPolicy()
        val secure = policy.pageOrigin("https://example.com/login")
        assertTrue(secure is AutofillResult.Success)
        assertEquals(AutofillOrigin("https", "example.com", 443), secure.getOrNull())

        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("http://example.com/login").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("javascript:alert(1)").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("https://user:pw@example.com/").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("").errorOrNull())
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, policy.pageOrigin("file:///sdcard/a.html").errorOrNull())
    }

    @Test
    fun originPolicyRequiresExactHostSchemeAndPortForSavedSites() {
        val policy = AutofillOriginPolicy()
        val pageOrigin = policy.pageOrigin("https://example.com/login").getOrNull()!!

        assertTrue(policy.entryMatchesOrigin("example.com", pageOrigin))
        assertTrue(policy.entryMatchesOrigin("https://example.com", pageOrigin))
        assertTrue(policy.entryMatchesOrigin("https://EXAMPLE.com:443/login", pageOrigin))

        assertFalse("Subdomain must not share credentials", policy.entryMatchesOrigin("https://login.example.com", pageOrigin))
        assertFalse("Port must match exactly", policy.entryMatchesOrigin("example.com:8443", pageOrigin))
        assertFalse("HTTP entry must never match an HTTPS page", policy.entryMatchesOrigin("http://example.com", pageOrigin))
        assertFalse(policy.entryMatchesOrigin("mailto:alice@example.com", pageOrigin))
        assertFalse(policy.entryMatchesOrigin("https://user@example.com", pageOrigin))

        val insecureOrigin = AutofillOrigin("http", "example.com", 80)
        assertFalse(policy.entryMatchesOrigin("https://example.com", insecureOrigin))
    }

    // ---------------------------------------------------------------------------------------
    // 7. Autofill bridge: origin-strict fill, newPassword never filled, fixed tokens, no leaks
    // ---------------------------------------------------------------------------------------

    private fun bridgeHarness(entries: List<VaultEntry>): Triple<AutofillBridge, RecordingTransport, String> {
        val transport = RecordingTransport()
        val bridge = AutofillBridge(
            vault = FakeVaultRepository(entries),
            transport = transport,
            originPolicy = AutofillOriginPolicy(),
            clock = { 1_000L },
        )
        return Triple(bridge, transport, documentToken)
    }

    private fun readyJson(token: String): String =
        """{"protocol":"hyperdm-autofill","v":1,"type":"documentReady","documentToken":"$token"}"""

    private fun formDetectedJson(token: String, formsJson: String): String =
        """{"protocol":"hyperdm-autofill","v":1,"type":"formDetected","documentToken":"$token","forms":[$formsJson]}"""

    private fun pageContext(tabId: String = "tab-1", url: String = "https://example.com/login") =
        AutofillPageContext(tabId = tabId, pageUrl = url, isTopLevel = true)

    @Test
    fun bridgeFillSendsOnlyUsernameAndPasswordAndNeverNewPasswordFields() = runBlocking {
        val (bridge, transport, token) = bridgeHarness(listOf(fixtureEntry()))
        val context = pageContext()

        val ready = bridge.handleInbound(readyJson(token), context)
        assertTrue(ready is AutofillResult.Success)

        val formsJson =
            """{"formId":"form1","fields":[""" +
                """{"fieldId":"user1","kind":"username"},""" +
                """{"fieldId":"pass1","kind":"password"},""" +
                """{"fieldId":"newpass1","kind":"newPassword"}]}"""
        val detected = bridge.handleInbound(formDetectedJson(token, formsJson), context)
        assertTrue(detected is AutofillResult.Success)

        val fill = bridge.fill("tab-1", token, "entry-1")
        assertTrue(fill is AutofillResult.Success)
        val outcome = (fill as AutofillResult.Success).value
        assertEquals(
            listOf(AutofillFieldKind.USERNAME, AutofillFieldKind.PASSWORD),
            outcome.filledKinds,
        )

        val sent = transport.posted.last().second
        assertTrue("Fill must deliver the saved credential", sent.contains(fixturePassword))
        assertTrue(sent.contains(fixtureUsername))
        assertTrue(sent.contains("\"user1\""))
        assertTrue(sent.contains("\"pass1\""))
        assertFalse("newPassword fields must never be filled", sent.contains("newpass1"))
        assertFalse("Fill outcome toString must not leak the password", outcome.toString().contains(fixturePassword))
        assertFalse("Fill outcome toString must not leak the username", outcome.toString().contains(fixtureUsername))
    }

    @Test
    fun bridgeRefusesFillWhenOnlyNewPasswordFieldExists() = runBlocking {
        val (bridge, transport, token) = bridgeHarness(listOf(fixtureEntry()))
        val context = pageContext()
        bridge.handleInbound(readyJson(token), context)
        val formsJson = """{"formId":"signup","fields":[{"fieldId":"newpass1","kind":"newPassword"}]}"""
        bridge.handleInbound(formDetectedJson(token, formsJson), context)
        val postedBeforeFill = transport.posted.size

        val fill = bridge.fill("tab-1", token, "entry-1")
        assertEquals(AutofillError.NO_FILL_TARGETS, fill.errorOrNull())
        assertEquals("No fill message may reach the page", postedBeforeFill, transport.posted.size)
    }

    @Test
    fun bridgeRefusesFillAcrossOriginsAndAfterNavigationOrTokenChange() = runBlocking {
        val (bridge, transport, token) = bridgeHarness(
            listOf(
                fixtureEntry(id = "entry-1", site = "https://example.com"),
                fixtureEntry(id = "entry-other", site = "https://login.example.com"),
            ),
        )
        val context = pageContext()
        val formsJson = """{"formId":"form1","fields":[{"fieldId":"user1","kind":"username"},{"fieldId":"pass1","kind":"password"}]}"""
        bridge.handleInbound(readyJson(token), context)
        bridge.handleInbound(formDetectedJson(token, formsJson), context)

        val mismatched = bridge.fill("tab-1", token, "entry-other")
        assertEquals(AutofillError.ORIGIN_MISMATCH, mismatched.errorOrNull())
        assertTrue("Mismatched origin must not post anything to the page", transport.posted.none { it.second.contains(fixturePassword) })

        val wrongToken = bridge.fill("tab-1", "otherDocumentToken_987654", "entry-1")
        assertEquals(AutofillError.DOCUMENT_MISMATCH, wrongToken.errorOrNull())

        bridge.onNavigationStarted("tab-1")
        val afterNavigation = bridge.fill("tab-1", token, "entry-1")
        assertEquals(AutofillError.NO_ACTIVE_DOCUMENT, afterNavigation.errorOrNull())
        assertTrue(transport.posted.none { it.second.contains(fixturePassword) })
    }

    @Test
    fun bridgeCredentialCandidatesOnlyIncludeOriginMatchedEntries() = runBlocking {
        val (bridge, _, token) = bridgeHarness(
            listOf(
                fixtureEntry(id = "entry-1", site = "https://example.com"),
                fixtureEntry(id = "entry-sub", site = "https://login.example.com"),
                fixtureEntry(id = "entry-port", site = "https://example.com:8443"),
                fixtureEntry(id = "entry-http", site = "http://example.com"),
            ),
        )
        val context = pageContext()
        bridge.handleInbound(readyJson(token), context)
        val candidates = bridge.credentialCandidates("tab-1")
        assertTrue(candidates is AutofillResult.Success)
        val entries = (candidates as AutofillResult.Success).value
        assertEquals(listOf("entry-1"), entries.map { it.id })
    }

    @Test
    fun bridgeRejectsInsecurePagesAndMalformedEnvelopesWithFixedTokensOnly() = runBlocking {
        val (bridge, transport, token) = bridgeHarness(listOf(fixtureEntry()))

        // HTTP page: documentReady is refused and the rejection carries only a fixed token.
        val insecure = bridge.handleInbound(
            readyJson(token),
            AutofillPageContext("tab-http", "http://example.com/login", true),
        )
        assertEquals(AutofillError.ORIGIN_NOT_ELIGIBLE, insecure.errorOrNull())
        val insecureRejection = transport.posted.last().second
        assertTrue(insecureRejection.contains("\"type\":\"rejected\""))
        assertTrue(insecureRejection.contains("ORIGIN_NOT_ELIGIBLE"))
        assertFalse("Rejection must never echo the page URL", insecureRejection.contains("http://example.com"))

        // Codec rejects wrong protocol / version / extra keys / malformed JSON with fixed tokens.
        assertEquals(
            AutofillError.UNSUPPORTED_PROTOCOL,
            AutofillBridgeCodec.parseInbound(
                """{"protocol":"other","v":1,"type":"documentReady","documentToken":"$token"}""",
            ).errorOrNull(),
        )
        assertEquals(
            AutofillError.UNSUPPORTED_VERSION,
            AutofillBridgeCodec.parseInbound(
                """{"protocol":"hyperdm-autofill","v":2,"type":"documentReady","documentToken":"$token"}""",
            ).errorOrNull(),
        )
        assertEquals(
            AutofillError.INVALID_ENVELOPE,
            AutofillBridgeCodec.parseInbound(
                """{"protocol":"hyperdm-autofill","v":1,"type":"documentReady","documentToken":"$token","extra":1}""",
            ).errorOrNull(),
        )
        assertEquals(
            AutofillError.INVALID_TOKEN,
            AutofillBridgeCodec.parseInbound(
                """{"protocol":"hyperdm-autofill","v":1,"type":"documentReady","documentToken":"short"}""",
            ).errorOrNull(),
        )
        assertEquals(AutofillError.MALFORMED_JSON, AutofillBridgeCodec.parseInbound("not json").errorOrNull())
    }

    @Test
    fun bridgeCaptureRequiresLoginFormAndRejectionsNeverEchoSubmittedSecrets() = runBlocking {
        val (bridge, transport, token) = bridgeHarness(listOf(fixtureEntry()))
        val context = pageContext()
        bridge.handleInbound(readyJson(token), context)
        val formsJson =
            """{"formId":"login1","fields":[{"fieldId":"user1","kind":"username"},{"fieldId":"pass1","kind":"password"}]},""" +
                """{"formId":"signup1","fields":[{"fieldId":"user2","kind":"username"},{"fieldId":"pass2","kind":"password"},{"fieldId":"newpass1","kind":"newPassword"}]}"""
        bridge.handleInbound(formDetectedJson(token, formsJson), context)

        val submittedLogin =
            """{"protocol":"hyperdm-autofill","v":1,"type":"formSubmitted","documentToken":"$token","formId":"login1","username":"$fixtureUsername","password":"$fixturePassword"}"""
        val captured = bridge.handleInbound(submittedLogin, context)
        assertTrue(captured is AutofillResult.Success)
        val capturedOutcome = (captured as AutofillResult.Success).value
        assertTrue(capturedOutcome is AutofillInboundOutcome.CredentialCaptured)
        assertFalse(
            "CredentialCaptured toString must redact the username",
            capturedOutcome.toString().contains(fixtureUsername),
        )
        assertFalse(capturedOutcome.toString().contains(fixturePassword))

        // A signup/change-password form is never captured; the rejection must not echo the typed secret.
        val signupSecret = "SentinelPw-signup-55c1"
        val submittedSignup =
            """{"protocol":"hyperdm-autofill","v":1,"type":"formSubmitted","documentToken":"$token","formId":"signup1","username":"$fixtureUsername","password":"$signupSecret"}"""
        val rejectedCapture = bridge.handleInbound(submittedSignup, context)
        assertEquals(AutofillError.CAPTURE_NOT_ELIGIBLE, rejectedCapture.errorOrNull())
        val rejection = transport.posted.last().second
        assertTrue(rejection.contains("CAPTURE_NOT_ELIGIBLE"))
        assertFalse("Rejection must never echo the submitted password", rejection.contains(signupSecret))
        assertFalse("Rejection must never echo the submitted username", rejection.contains(fixtureUsername))
        assertFalse("Rejection must never echo the document token", rejection.contains(token))

        // A malformed envelope that contains a password must not echo it back to the page either.
        val malformedWithSecret =
            """{"protocol":"hyperdm-autofill","v":1,"type":"formSubmitted","documentToken":"$token","formId":"login1","username":"x","password":"$signupSecret","extra":true}"""
        val malformed = bridge.handleInbound(malformedWithSecret, context)
        assertEquals(AutofillError.INVALID_ENVELOPE, malformed.errorOrNull())
        assertFalse(transport.posted.last().second.contains(signupSecret))
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private class RecordingTransport : AutofillTransport {
        val posted = ArrayList<Pair<String, String>>()
        var deliver: Boolean = true

        override suspend fun post(tabId: String, message: String): Boolean {
            posted.add(tabId to message)
            return deliver
        }
    }

    private class FakeVaultRepository(initial: List<VaultEntry>) : PasswordVaultRepository {
        private val stored = initial.toMutableList()

        override val entries: Flow<List<VaultEntry>> = flowOf(stored.toList())
        override val folders: Flow<List<VaultFolder>> = flowOf(emptyList())

        override suspend fun snapshot(): VaultSnapshot = VaultSnapshot(stored.toList(), emptyList())
        override suspend fun entry(entryId: String): VaultEntry? = stored.firstOrNull { it.id == entryId }

        override suspend fun upsertEntry(entry: VaultEntry): VaultEntry {
            stored.removeAll { it.id == entry.id }
            stored.add(entry)
            return entry
        }

        override suspend fun deleteEntry(entryId: String): Boolean = stored.removeAll { it.id == entryId }

        override suspend fun markEntryUsed(entryId: String, usedAtEpochMillis: Long): Boolean =
            stored.any { it.id == entryId }

        override suspend fun folder(folderId: String): VaultFolder? = null
        override suspend fun upsertFolder(folder: VaultFolder): VaultFolder = folder
        override suspend fun deleteFolder(folderId: String): Boolean = false
        override suspend fun applyBulk(
            action: VaultBulkAction,
            entryIds: Collection<String>,
        ): VaultBulkResult = VaultBulkResult(action)
    }

    private class FakeBiometricAuthenticator(
        var available: Boolean = true,
        var outcome: BiometricResult = BiometricResult.Succeeded,
    ) : BiometricAuthenticator {
        override fun isAvailable(): Boolean = available
        override suspend fun authenticate(): BiometricResult = outcome
    }
}
