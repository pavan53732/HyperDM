package com.hyperdm.core.vault

import java.util.Locale

/** Folder constraint for a vault search (catalog 2.13.2). */
sealed interface VaultFolderFilter {
    /** Entries in any folder, including unfiled entries. */
    data object All : VaultFolderFilter

    /** Only entries that are not in any folder. */
    data object Unfiled : VaultFolderFilter

    /** Only entries filed in [folderId]. */
    data class InFolder(val folderId: String) : VaultFolderFilter {
        init {
            require(folderId.isNotBlank()) { "Folder id must not be blank." }
        }
    }
}

/** Sort options for the vault list. All comparisons are deterministic and locale-independent. */
enum class VaultSortOrder {
    TITLE_ASC,
    TITLE_DESC,
    SITE_ASC,
    RECENTLY_UPDATED,
    RECENTLY_USED,
}

/**
 * Search/filter request for vault entries. [text] is split on whitespace into terms that must
 * all match (case-insensitive) somewhere in title, site, username, or — when [includeNotes] is
 * true — notes. [siteKey] filters by normalized registrable domain/host.
 *
 * [toString] redacts [text] because users may type a password fragment or other sensitive value
 * into the search box.
 */
data class VaultSearchQuery(
    val text: String = "",
    val folder: VaultFolderFilter = VaultFolderFilter.All,
    val siteKey: String? = null,
    val sortOrder: VaultSortOrder = VaultSortOrder.TITLE_ASC,
    val includeNotes: Boolean = true,
) {
    init {
        require(siteKey == null || siteKey.isNotBlank()) { "Site key must not be blank." }
    }

    override fun toString(): String =
        "VaultSearchQuery(folder=$folder, siteKey=$siteKey, sortOrder=$sortOrder, " +
            "includeNotes=$includeNotes, text=<redacted>)"

    companion object {
        /** Matches every entry in default title order. */
        fun all(): VaultSearchQuery = VaultSearchQuery()
    }
}

/** Result of applying a [VaultSearchQuery]. Entries keep their redacted [VaultEntry.toString]. */
data class VaultSearchResult(
    val query: VaultSearchQuery,
    val entries: List<VaultEntry>,
) {
    val count: Int get() = entries.size
    val isEmpty: Boolean get() = entries.isEmpty()
}

/**
 * Pure filtering/sorting/grouping helpers shared by repository implementations, the vault UI
 * and tests.
 */
object VaultSearch {

    /** Filters and sorts [entries] according to [query] using [matcher] for site keys. */
    fun filter(
        entries: List<VaultEntry>,
        query: VaultSearchQuery,
        matcher: VaultDomainMatcher = VaultDomainMatcher.Default,
    ): VaultSearchResult {
        val terms = query.text
            .trim()
            .lowercase(Locale.ROOT)
            .split(REGEX_WHITESPACE)
            .filter { it.isNotEmpty() }
        val wantedSiteKey = query.siteKey?.let { normalizeKey(it, matcher) }
        val filtered = entries.asSequence()
            .filter { entry -> matchesFolder(entry, query.folder) }
            .filter { entry -> wantedSiteKey == null || normalizeKey(entry.site, matcher) == wantedSiteKey }
            .filter { entry -> matchesTerms(entry, terms, query.includeNotes) }
            .sortedWith(comparatorFor(query.sortOrder, matcher))
            .toList()
        return VaultSearchResult(query, filtered)
    }

    /**
     * Groups entries by normalized site key while preserving first-seen group order and
     * per-group entry order. Multi-account entries for the same site land in one group.
     */
    fun groupBySite(
        entries: List<VaultEntry>,
        matcher: VaultDomainMatcher = VaultDomainMatcher.Default,
    ): Map<String, List<VaultEntry>> {
        val groups = LinkedHashMap<String, MutableList<VaultEntry>>()
        entries.forEach { entry ->
            groups.getOrPut(normalizeKey(entry.site, matcher)) { mutableListOf() }.add(entry)
        }
        return groups.mapValues { (_, value) -> value.toList() }
    }

    private fun matchesFolder(entry: VaultEntry, filter: VaultFolderFilter): Boolean = when (filter) {
        VaultFolderFilter.All -> true
        VaultFolderFilter.Unfiled -> entry.folderId == null
        is VaultFolderFilter.InFolder -> entry.folderId == filter.folderId
    }

    private fun matchesTerms(entry: VaultEntry, terms: List<String>, includeNotes: Boolean): Boolean {
        if (terms.isEmpty()) return true
        val haystacks = ArrayList<String>(4)
        haystacks += entry.title.lowercase(Locale.ROOT)
        haystacks += entry.site.lowercase(Locale.ROOT)
        haystacks += entry.username.lowercase(Locale.ROOT)
        if (includeNotes) haystacks += entry.notes.lowercase(Locale.ROOT)
        return terms.all { term -> haystacks.any { it.contains(term) } }
    }

    private fun comparatorFor(
        sortOrder: VaultSortOrder,
        matcher: VaultDomainMatcher,
    ): Comparator<VaultEntry> = when (sortOrder) {
        VaultSortOrder.TITLE_ASC ->
            compareBy<VaultEntry> { it.title.lowercase(Locale.ROOT) }.thenBy { it.id }
        VaultSortOrder.TITLE_DESC ->
            compareByDescending<VaultEntry> { it.title.lowercase(Locale.ROOT) }.thenBy { it.id }
        VaultSortOrder.SITE_ASC ->
            compareBy<VaultEntry> { normalizeKey(it.site, matcher) }
                .thenBy { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.id }
        VaultSortOrder.RECENTLY_UPDATED ->
            compareByDescending<VaultEntry> { it.updatedAtEpochMillis }
                .thenBy { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.id }
        VaultSortOrder.RECENTLY_USED -> Comparator<VaultEntry> { a, b ->
            val aUsed = a.lastUsedAtEpochMillis
            val bUsed = b.lastUsedAtEpochMillis
            when {
                aUsed == null && bUsed == null -> 0
                aUsed == null -> 1
                bUsed == null -> -1
                else -> bUsed.compareTo(aUsed)
            }
        }.thenBy { it.title.lowercase(Locale.ROOT) }.thenBy { it.id }
    }

    private fun normalizeKey(site: String, matcher: VaultDomainMatcher): String =
        matcher.siteKey(site) ?: site.trim().lowercase(Locale.ROOT)

    private val REGEX_WHITESPACE = Regex("\\s+")
}

/** Groups entries by normalized site key (multi-account view). */
fun groupEntriesBySite(
    entries: List<VaultEntry>,
    matcher: VaultDomainMatcher = VaultDomainMatcher.Default,
): Map<String, List<VaultEntry>> = VaultSearch.groupBySite(entries, matcher)
