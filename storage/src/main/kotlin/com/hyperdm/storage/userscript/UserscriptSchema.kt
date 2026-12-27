package com.hyperdm.storage.userscript

/**
 * Declarative schema + raw SQLite DDL for the Wave 14 userscript tables.
 *
 * The DDL strings are generated from [TABLES] and [INDICES] so the migration statements and the
 * declarative specification used by the JVM parity test cannot diverge. Entity annotations are
 * validated against this schema by Room's KSP processor at compile time; opening the database
 * after the migration (Room runtime schema check) must be exercised on a real Android runtime by
 * the Integrator, because `:storage` unit tests run on a plain JVM without Room/SQLite.
 *
 * SQLite affinities follow Room's mapping: `String`/`String?` → `TEXT`, `Long`/`Long?`,
 * `Int`/`Int?` and `Boolean` → `INTEGER`. Non-null properties emit `NOT NULL`; nullable
 * properties omit it. Primary keys are table constraints in column order, except the
 * auto-generated log id which uses Room's inline `INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL`.
 *
 * All statements use `IF NOT EXISTS` so a combined/repaired migration is idempotent.
 */
object UserscriptSchema {

    const val TABLE_SCRIPTS = "userscripts"
    const val TABLE_PERMISSIONS = "userscript_permissions"
    const val TABLE_LOGS = "userscript_logs"
    const val INDEX_LOGS_SCRIPT_ID = "index_userscript_logs_scriptId"

    enum class Affinity(val sql: String) {
        TEXT("TEXT"),
        INTEGER("INTEGER"),
    }

    data class ColumnSpec(
        val name: String,
        val affinity: Affinity,
        val notNull: Boolean,
        val primaryKeyPosition: Int = 0,
        val autoIncrement: Boolean = false,
    )

    data class IndexSpec(
        val name: String,
        val table: String,
        val columns: List<String>,
    )

    data class TableSpec(
        val name: String,
        val columns: List<ColumnSpec>,
        val compositePrimaryKey: List<String> = emptyList(),
        val indices: List<IndexSpec> = emptyList(),
    ) {
        /** Columns that form the primary key, in key order. */
        val primaryKeyColumns: List<String>
            get() = if (compositePrimaryKey.isNotEmpty()) {
                compositePrimaryKey
            } else {
                columns.filter { it.primaryKeyPosition > 0 }
                    .sortedBy { it.primaryKeyPosition }
                    .map { it.name }
            }
    }

    private fun col(
        name: String,
        affinity: Affinity,
        notNull: Boolean,
        pk: Int = 0,
        autoIncrement: Boolean = false,
    ) = ColumnSpec(name, affinity, notNull, pk, autoIncrement)

    val TABLES: List<TableSpec> = listOf(
        TableSpec(
            name = TABLE_SCRIPTS,
            columns = listOf(
                col("id", Affinity.TEXT, notNull = true, pk = 1),
                col("name", Affinity.TEXT, notNull = true),
                col("namespace", Affinity.TEXT, notNull = false),
                col("version", Affinity.TEXT, notNull = false),
                col("description", Affinity.TEXT, notNull = false),
                col("author", Affinity.TEXT, notNull = false),
                col("source", Affinity.TEXT, notNull = true),
                col("runAt", Affinity.TEXT, notNull = true),
                col("noFrames", Affinity.INTEGER, notNull = true),
                col("enabled", Affinity.INTEGER, notNull = true),
                col("installedAtEpochMs", Affinity.INTEGER, notNull = true),
                col("updatedAtEpochMs", Affinity.INTEGER, notNull = true),
                col("lastUpdateCheckEpochMs", Affinity.INTEGER, notNull = false),
                col("approvedVersion", Affinity.TEXT, notNull = false),
                col("approvedAtEpochMs", Affinity.INTEGER, notNull = true),
                col("updateUrl", Affinity.TEXT, notNull = false),
                col("downloadUrl", Affinity.TEXT, notNull = false),
                col("approvedSnapshotJson", Affinity.TEXT, notNull = true),
                col("pendingUpdateJson", Affinity.TEXT, notNull = false),
            ),
        ),
        TableSpec(
            name = TABLE_PERMISSIONS,
            columns = listOf(
                col("scriptId", Affinity.TEXT, notNull = true),
                col("category", Affinity.TEXT, notNull = true),
                col("position", Affinity.INTEGER, notNull = true),
                col("value", Affinity.TEXT, notNull = true),
            ),
            compositePrimaryKey = listOf("scriptId", "category", "position"),
        ),
        TableSpec(
            name = TABLE_LOGS,
            columns = listOf(
                col("id", Affinity.INTEGER, notNull = true, pk = 1, autoIncrement = true),
                col("scriptId", Affinity.TEXT, notNull = true),
                col("timestampEpochMs", Affinity.INTEGER, notNull = true),
                col("level", Affinity.TEXT, notNull = true),
                col("message", Affinity.TEXT, notNull = true),
            ),
            indices = listOf(
                IndexSpec(name = INDEX_LOGS_SCRIPT_ID, table = TABLE_LOGS, columns = listOf("scriptId")),
            ),
        ),
    )

    init {
        TABLES.forEach { table ->
            require(table.columns.isNotEmpty()) { "table ${table.name} has no columns" }
            require(table.columns.map { it.name }.distinct().size == table.columns.size) {
                "table ${table.name} has duplicate columns"
            }
            require(table.primaryKeyColumns.isNotEmpty()) { "table ${table.name} has no primary key" }
            val auto = table.columns.filter { it.autoIncrement }
            require(auto.size <= 1) { "table ${table.name} has multiple autoincrement columns" }
            if (auto.size == 1) {
                require(auto[0].affinity == Affinity.INTEGER && table.columns.count { it.primaryKeyPosition > 0 } == 1) {
                    "table ${table.name}: autoincrement requires a single INTEGER primary key column"
                }
            }
            table.indices.forEach { index ->
                require(index.table == table.name) { "index ${index.name} points at wrong table" }
                require(index.columns.isNotEmpty() && index.columns.all { col -> table.columns.any { it.name == col } }) {
                    "index ${index.name} references unknown column"
                }
            }
        }
    }

    val INDICES: List<IndexSpec> = TABLES.flatMap { it.indices }

    /** Generates a `CREATE TABLE IF NOT EXISTS` statement for [table]. */
    fun createTableSql(table: TableSpec): String {
        val parts = mutableListOf<String>()
        val pkDeclaredByAutoIncrement = table.columns.any { it.autoIncrement }
        for (column in table.columns) {
            if (column.autoIncrement) {
                require(column.affinity == Affinity.INTEGER && column.notNull) {
                    "autoincrement column must be INTEGER NOT NULL"
                }
                parts += "`${column.name}` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL"
            } else {
                parts += "`${column.name}` ${column.affinity.sql}${if (column.notNull) " NOT NULL" else ""}"
            }
        }
        if (!pkDeclaredByAutoIncrement) {
            val pk = table.primaryKeyColumns
            require(pk.isNotEmpty()) { "table ${table.name} has no primary key" }
            parts += "PRIMARY KEY(${pk.joinToString(", ") { "`$it`" }})"
        }
        return "CREATE TABLE IF NOT EXISTS `${table.name}` (${parts.joinToString(", ")})"
    }

    /** Generates a `CREATE INDEX IF NOT EXISTS` statement for [index]. */
    fun createIndexSql(index: IndexSpec): String =
        "CREATE INDEX IF NOT EXISTS `${index.name}` ON `${index.table}` (" +
            index.columns.joinToString(", ") { "`$it`" } + ")"

    /** All statements in creation order: tables first, then indices. */
    val CREATE_STATEMENTS: List<String> =
        TABLES.map(::createTableSql) + INDICES.map(::createIndexSql)
}
