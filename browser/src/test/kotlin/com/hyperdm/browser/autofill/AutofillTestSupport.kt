package com.hyperdm.browser.autofill

import com.hyperdm.core.vault.PasswordVaultRepository
import com.hyperdm.core.vault.VaultBulkAction
import com.hyperdm.core.vault.VaultBulkResult
import com.hyperdm.core.vault.VaultDomainMatcher
import com.hyperdm.core.vault.VaultEntry
import com.hyperdm.core.vault.VaultFolder
import com.hyperdm.core.vault.VaultMatchPolicy
import com.hyperdm.core.vault.VaultSiteMatch
import com.hyperdm.core.vault.VaultSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory `:core` vault contract double; the bridge only reads entries and marks usage. */
internal class FakeVault(initial: List<VaultEntry> = emptyList()) : PasswordVaultRepository {
    private val entriesState = MutableStateFlow(initial)
    private val foldersState = MutableStateFlow<List<VaultFolder>>(emptyList())
    val usedMarks = mutableListOf<Pair<String, Long>>()
    var failMatching = false

    fun currentEntries(): List<VaultEntry> = entriesState.value

    override val entries: Flow<List<VaultEntry>> get() = entriesState
    override val folders: Flow<List<VaultFolder>> get() = foldersState

    override suspend fun snapshot(): VaultSnapshot = VaultSnapshot(entriesState.value, foldersState.value)

    override suspend fun entry(entryId: String): VaultEntry? = entriesState.value.firstOrNull { it.id == entryId }

    override suspend fun upsertEntry(entry: VaultEntry): VaultEntry {
        entriesState.value = entriesState.value.filterNot { it.id == entry.id } + entry
        return entry
    }

    override suspend fun deleteEntry(entryId: String): Boolean {
        val before = entriesState.value
        entriesState.value = before.filterNot { it.id == entryId }
        return before.size != entriesState.value.size
    }

    override suspend fun markEntryUsed(entryId: String, usedAtEpochMillis: Long): Boolean {
        usedMarks += entryId to usedAtEpochMillis
        val existing = entriesState.value.any { it.id == entryId }
        if (existing) {
            entriesState.value = entriesState.value.map {
                if (it.id == entryId) it.copy(lastUsedAtEpochMillis = usedAtEpochMillis) else it
            }
        }
        return existing
    }

    override suspend fun folder(folderId: String): VaultFolder? = foldersState.value.firstOrNull { it.id == folderId }

    override suspend fun upsertFolder(folder: VaultFolder): VaultFolder {
        foldersState.value = foldersState.value.filterNot { it.id == folder.id } + folder
        return folder
    }

    override suspend fun deleteFolder(folderId: String): Boolean {
        val before = foldersState.value
        foldersState.value = before.filterNot { it.id == folderId }
        return before.size != foldersState.value.size
    }

    override suspend fun applyBulk(action: VaultBulkAction, entryIds: Collection<String>): VaultBulkResult {
        val ids = entriesState.value.map { it.id }.toSet()
        return VaultBulkResult(
            action = action,
            succeededIds = entryIds.filter { it in ids }.toSet(),
            missingIds = entryIds.filterNot { it in ids }.toSet(),
        )
    }

    override suspend fun entriesForUrl(
        pageUrl: String,
        policy: VaultMatchPolicy,
        matcher: VaultDomainMatcher,
    ): List<VaultSiteMatch> {
        if (failMatching) throw IllegalStateException("vault unavailable")
        return matcher.matchEntries(entriesState.value, pageUrl, policy)
    }
}

/** Records every message the bridge posts so tests can assert exactly what crossed the wire. */
internal class RecordingTransport(
    private val deliver: (String, String) -> Boolean = { _, _ -> true },
) : AutofillTransport {
    val posted = mutableListOf<Pair<String, String>>()
    var failNext = false
    var throwNext = false

    override suspend fun post(tabId: String, message: String): Boolean {
        if (throwNext) {
            throwNext = false
            throw IllegalStateException("transport down")
        }
        if (failNext) {
            failNext = false
            return false
        }
        if (!deliver(tabId, message)) return false
        posted += tabId to message
        return true
    }

    fun messages(): List<String> = posted.map { it.second }

    fun lastMessage(): String = posted.last().second

    fun lastMessageFor(tabId: String): String? = posted.lastOrNull { it.first == tabId }?.second

    /** Messages delivered to [tabId] whose `type` is [type], in send order. */
    fun messagesOfType(type: String, tabId: String? = null): List<String> =
        posted.filter { tabId == null || it.first == tabId }
            .map { it.second }
            .filter { it.contains("\"type\":\"$type\"") }
}

internal object AutofillFixtures {
    const val PROTOCOL = AutofillProtocol.PROTOCOL
    const val PASSWORD = "s3cret-pw-xyz"
    const val USERNAME = "alice@example.com"
    const val PAGE_URL = "https://example.com/login?next=%2Fhome#top"

    val tabId = "tab-1"
    val documentToken = "doc-ABCDEFGHIJKLMNOPQRSTUVWX"

    fun context(
        tabId: String = this.tabId,
        pageUrl: String = PAGE_URL,
        isTopLevel: Boolean = true,
    ) = AutofillPageContext(tabId = tabId, pageUrl = pageUrl, isTopLevel = isTopLevel)

    fun entry(
        id: String = "entry-1",
        site: String = "https://example.com",
        username: String = USERNAME,
        password: String = PASSWORD,
        title: String = "Example",
    ) = VaultEntry(id = id, site = site, title = title, username = username, password = password)

    fun documentReady(token: String = documentToken): String =
        """{"protocol":"$PROTOCOL","v":1,"type":"documentReady","documentToken":"$token"}"""

    fun formDetected(
        token: String = documentToken,
        formsJson: String =
            """[{"formId":"fm1","fields":[{"fieldId":"af1","kind":"username"},""" +
                """{"fieldId":"af2","kind":"password"}]}]""",
    ): String =
        """{"protocol":"$PROTOCOL","v":1,"type":"formDetected","documentToken":"$token","forms":$formsJson}"""

    fun fillAcknowledged(
        token: String = documentToken,
        requestId: String,
        filled: Int = 2,
        skipped: Int = 0,
    ): String =
        """{"protocol":"$PROTOCOL","v":1,"type":"fillAcknowledged","documentToken":"$token",""" +
            """"requestId":"$requestId","filled":$filled,"skipped":$skipped}"""
}
