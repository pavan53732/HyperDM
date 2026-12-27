package com.hyperdm.storage.userscript

import com.hyperdm.browser.userscript.ScriptPermissionSnapshot

/**
 * Projects a canonical [ScriptPermissionSnapshot] onto `userscript_permissions` rows and back.
 *
 * The projection is a queryable mirror of the authoritative `userscripts.approvedSnapshotJson`:
 * every list of the snapshot becomes one category of rows, `position` is the canonical (distinct,
 * sorted) index and `value` the canonical token. Both are produced through
 * [UserscriptSnapshotCodec.canonicalize], so the rows always agree with the serialized baseline.
 *
 * Category order is fixed by [UserscriptPermissionCategory] declaration order; row order is
 * category order, then `position` ascending.
 */
object UserscriptPermissionProjection {

    /** Categories in row order. */
    val ORDER: List<UserscriptPermissionCategory> = UserscriptPermissionCategory.entries

    /** Builds the `userscript_permissions` rows for [snapshot] under [scriptId]. */
    fun rows(scriptId: String, snapshot: ScriptPermissionSnapshot): List<UserscriptPermissionEntity> {
        val canonical = UserscriptSnapshotCodec.canonicalize(snapshot)
        val out = ArrayList<UserscriptPermissionEntity>()
        for (category in ORDER) {
            valuesFor(category, canonical).forEachIndexed { position, value ->
                out += UserscriptPermissionEntity(
                    scriptId = scriptId,
                    category = category.name,
                    position = position,
                    value = value,
                )
            }
        }
        return out
    }

    /**
     * Rebuilds a snapshot from persisted [rows]. Rows with an unknown category, duplicate
     * `(category, position)` or a position beyond the category bound are ignored; the result is
     * canonicalized. The snapshot version is not stored in these rows (it lives in
     * `userscripts.approvedVersion`/`approvedSnapshotJson`), so it is null here.
     */
    fun snapshotFrom(rows: List<UserscriptPermissionEntity>): ScriptPermissionSnapshot {
        fun values(category: UserscriptPermissionCategory): List<String> =
            rows.asSequence()
                .filter { it.category == category.name }
                .filter { it.position >= 0 && it.position < UserscriptStorageLimits.MAX_SNAPSHOT_ENTRIES_PER_CATEGORY }
                .sortedBy { it.position }
                .map { it.value }
                .toList()

        return UserscriptSnapshotCodec.canonicalize(
            ScriptPermissionSnapshot(
                version = null,
                grants = values(UserscriptPermissionCategory.GRANT),
                matches = values(UserscriptPermissionCategory.MATCH),
                excludeMatches = values(UserscriptPermissionCategory.EXCLUDE_MATCH),
                includes = values(UserscriptPermissionCategory.INCLUDE),
                excludes = values(UserscriptPermissionCategory.EXCLUDE),
                connects = values(UserscriptPermissionCategory.CONNECT),
                requires = values(UserscriptPermissionCategory.REQUIRE),
                resources = values(UserscriptPermissionCategory.RESOURCE),
            ),
        )
    }

    private fun valuesFor(
        category: UserscriptPermissionCategory,
        snapshot: ScriptPermissionSnapshot,
    ): List<String> = when (category) {
        UserscriptPermissionCategory.GRANT -> snapshot.grants
        UserscriptPermissionCategory.MATCH -> snapshot.matches
        UserscriptPermissionCategory.EXCLUDE_MATCH -> snapshot.excludeMatches
        UserscriptPermissionCategory.INCLUDE -> snapshot.includes
        UserscriptPermissionCategory.EXCLUDE -> snapshot.excludes
        UserscriptPermissionCategory.CONNECT -> snapshot.connects
        UserscriptPermissionCategory.REQUIRE -> snapshot.requires
        UserscriptPermissionCategory.RESOURCE -> snapshot.resources
    }
}
