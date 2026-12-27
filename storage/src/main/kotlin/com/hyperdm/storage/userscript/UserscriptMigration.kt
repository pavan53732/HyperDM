package com.hyperdm.storage.userscript

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Integrator-owned schema slot for the Wave 14 userscript tables.
 *
 * At the integration baseline the Captain's `HyperDatabase` is already at version 6 with
 * `MIGRATION_5_6` (W11-05 torrent tables). Wave 14 therefore occupies the next slot:
 * **version 7 + `MIGRATION_6_7`** (registered in the migration list together with the entity/DAO
 * additions listed in the handoff report). The DDL in [UserscriptSchema] is slot-independent;
 * if the Integrator assigns a different slot, use [migration] with that slot's bounds — the
 * statements are identical and idempotent (`IF NOT EXISTS`).
 *
 * All tables/indices are additive; existing rows are never rewritten or dropped.
 */
object UserscriptMigration {
    /** Schema slot assigned to Wave 14 (HyperDatabase version 6 → 7). */
    const val FROM_VERSION: Int = 6
    const val TO_VERSION: Int = 7

    /** Raw DDL executed by the migration, in creation order. */
    val statements: List<String> get() = UserscriptSchema.CREATE_STATEMENTS

    /** Builds a Room [Migration] running this wave's DDL for an explicit version range. */
    fun migration(fromVersion: Int, toVersion: Int): Migration = object : Migration(fromVersion, toVersion) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (sql in UserscriptSchema.CREATE_STATEMENTS) {
                db.execSQL(sql)
            }
        }
    }

    /** Wave 14 migration (`6→7`). Lazily built so DDL-only tests avoid Room class loading. */
    val MIGRATION_6_7: Migration by lazy { migration(FROM_VERSION, TO_VERSION) }
}

/** Top-level alias matching the plan's migration naming (`addMigrations(..., MIGRATION_6_7)`). */
val MIGRATION_6_7: Migration get() = UserscriptMigration.MIGRATION_6_7
