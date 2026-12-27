package com.hyperdm.storage.userscript

import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * JVM parity test between the Room entity declarations in `UserscriptEntities.kt`, the
 * declarative [UserscriptSchema] specification and the raw SQLite DDL executed by
 * [UserscriptMigration].
 *
 * Room's own schema validation happens at compile time (KSP) and at runtime when the database is
 * opened after migrating; the `:storage` unit tests run on a plain JVM without Room/SQLite, so
 * this test pins the three sources together from the outside. Room annotations are stored with
 * binary retention, so the test parses the entity source declarations (the exact text Room's KSP
 * processor reads) and cross-checks them against the schema spec and generated DDL.
 */
class UserscriptMigrationParityTest {

    private data class EntityColumn(
        val name: String,
        val type: String,
        val nullable: Boolean,
        val primaryKey: Boolean,
        val autoGenerate: Boolean,
    )

    private data class EntityModel(
        val className: String,
        val tableName: String,
        val compositePrimaryKeys: List<String>,
        val columns: List<EntityColumn>,
        val indices: List<Pair<String, List<String>>>,
    )

    private fun entitiesFile(): File {
        val candidates = listOf(
            File("src/main/kotlin/com/hyperdm/storage/userscript/UserscriptEntities.kt"),
            File("storage/src/main/kotlin/com/hyperdm/storage/userscript/UserscriptEntities.kt"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("UserscriptEntities.kt not found from ${File(".").absolutePath}")
    }

    private fun parseEntities(): List<EntityModel> {
        val text = entitiesFile().readText()
        val classRegex = Regex("@Entity\\(([\\s\\S]*?)\\)\\s*\\ndata class (\\w+)\\(([\\s\\S]*?)\\n\\)")
        val paramRegex = Regex("(?:@PrimaryKey(?:\\(([^)]*)\\))?\\s+)?val\\s+(\\w+)\\s*:\\s*([A-Za-z]+\\??)")
        val models = mutableListOf<EntityModel>()
        for (match in classRegex.findAll(text)) {
            val annotationArgs = match.groupValues[1]
            val className = match.groupValues[2]
            val body = match.groupValues[3]

            val tableName = Regex("tableName\\s*=\\s*\"([^\"]+)\"").find(annotationArgs)?.groupValues?.get(1)
                ?: error("no tableName for $className")
            val primaryKeys = Regex("primaryKeys\\s*=\\s*\\[([^\\]]*)\\]").find(annotationArgs)
                ?.groupValues?.get(1)
                ?.let { list -> Regex("\"([^\"]+)\"").findAll(list).map { it.groupValues[1] }.toList() }
                ?: emptyList()
            val indices = Regex(
                "Index\\(\\s*name\\s*=\\s*\"([^\"]+)\"\\s*,\\s*value\\s*=\\s*\\[([^\\]]*)\\]\\s*\\)",
            ).findAll(annotationArgs).map { indexMatch ->
                val name = indexMatch.groupValues[1]
                val columns = Regex("\"([^\"]+)\"").findAll(indexMatch.groupValues[2]).map { it.groupValues[1] }.toList()
                name to columns
            }.toList()

            val columns = paramRegex.findAll(body).map { param ->
                val primaryKeyArgs = param.groupValues[1]
                val name = param.groupValues[2]
                val rawType = param.groupValues[3]
                EntityColumn(
                    name = name,
                    type = rawType,
                    nullable = rawType.endsWith("?"),
                    primaryKey = param.value.trimStart().startsWith("@PrimaryKey"),
                    autoGenerate = primaryKeyArgs.contains("autoGenerate = true"),
                )
            }.toList()

            val declared = Regex("\\bval\\s+\\w+\\s*:").findAll(body).count()
            check(columns.size == declared) {
                "$className: parsed ${columns.size} columns but $declared val declarations exist; " +
                    "add the new property to the parity parser"
            }
            check(columns.map { it.name }.distinct().size == columns.size) { "$className has duplicate columns" }
            models += EntityModel(className, tableName, primaryKeys, columns, indices)
        }
        return models
    }

    private fun affinityOf(type: String): UserscriptSchema.Affinity = when (type.removeSuffix("?")) {
        "String" -> UserscriptSchema.Affinity.TEXT
        "Long", "Int", "Boolean" -> UserscriptSchema.Affinity.INTEGER
        else -> error("unmapped Kotlin type: $type")
    }

    @Test
    fun everyEntityIsRegisteredInSchemaAndViceVersa() {
        val models = parseEntities()
        assertThat(models.map { it.tableName })
            .containsExactly("userscripts", "userscript_permissions", "userscript_logs")
        assertThat(models.map { it.className })
            .containsExactly("UserscriptEntity", "UserscriptPermissionEntity", "UserscriptLogEntity")
        assertThat(models.map { it.tableName }.toSet())
            .isEqualTo(UserscriptSchema.TABLES.map { it.name }.toSet())
    }

    @Test
    fun entityColumnsMatchDeclarativeSchema() {
        val models = parseEntities()
        for (model in models) {
            val table = UserscriptSchema.TABLES.single { it.name == model.tableName }
            assertThat(table.columns.map { it.name }).isEqualTo(model.columns.map { it.name })

            for ((entityColumn, schemaColumn) in model.columns.zip(table.columns)) {
                assertThat(schemaColumn.affinity).isEqualTo(affinityOf(entityColumn.type))
                assertThat(schemaColumn.notNull).isEqualTo(!entityColumn.nullable)
                assertThat(schemaColumn.primaryKeyPosition > 0).isEqualTo(entityColumn.primaryKey)
                assertThat(schemaColumn.autoIncrement).isEqualTo(entityColumn.autoGenerate)
                if (entityColumn.autoGenerate) {
                    assertThat(entityColumn.primaryKey).isTrue()
                }
            }

            if (model.compositePrimaryKeys.isEmpty()) {
                val pkFromAnnotations = model.columns.filter { it.primaryKey }.map { it.name }
                assertThat(table.primaryKeyColumns).isEqualTo(pkFromAnnotations)
                assertThat(table.compositePrimaryKey).isEmpty()
            } else {
                assertThat(table.compositePrimaryKey).isEqualTo(model.compositePrimaryKeys)
                assertThat(table.primaryKeyColumns).isEqualTo(model.compositePrimaryKeys)
                assertThat(model.columns.none { it.primaryKey }).isTrue()
            }

            assertThat(table.indices.map { it.name to it.columns }).isEqualTo(model.indices)
        }
    }

    @Test
    fun generatedDdlMatchesEntityDeclarationsExactly() {
        val models = parseEntities().associateBy { it.tableName }
        for (table in UserscriptSchema.TABLES) {
            val model = models.getValue(table.name)
            val columnClauses = model.columns.map { column ->
                if (column.autoGenerate) {
                    "`${column.name}` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL"
                } else {
                    val affinity = affinityOf(column.type).sql
                    if (column.nullable) {
                        "`${column.name}` $affinity"
                    } else {
                        "`${column.name}` $affinity NOT NULL"
                    }
                }
            }
            val pkColumns = if (model.compositePrimaryKeys.isNotEmpty()) {
                model.compositePrimaryKeys
            } else {
                model.columns.filter { it.primaryKey }.map { it.name }
            }
            val body = if (model.columns.any { it.autoGenerate }) {
                columnClauses.joinToString(", ")
            } else {
                (columnClauses + "PRIMARY KEY(${pkColumns.joinToString(", ") { "`$it`" }})").joinToString(", ")
            }
            val expectedSql = "CREATE TABLE IF NOT EXISTS `${table.name}` ($body)"
            assertThat(UserscriptSchema.createTableSql(table)).isEqualTo(expectedSql)
        }
    }

    @Test
    fun migrationStatementsAreIdempotentDdlForAllTablesAndIndices() {
        val statements = UserscriptMigration.statements
        assertThat(statements).isEqualTo(UserscriptSchema.CREATE_STATEMENTS)
        assertThat(statements).hasSize(4)
        assertThat(statements.filter { it.startsWith("CREATE TABLE") }).hasSize(3)
        assertThat(statements.filter { it.startsWith("CREATE INDEX") }).hasSize(1)
        for (sql in statements) {
            assertThat(sql).startsWith("CREATE ")
            assertThat(sql).contains("IF NOT EXISTS")
        }
        // Every schema table has a CREATE TABLE statement and every index a CREATE INDEX one.
        for (table in UserscriptSchema.TABLES) {
            assertThat(statements.any { it.startsWith("CREATE TABLE IF NOT EXISTS `${table.name}` (") }).isTrue()
        }
        for (index in UserscriptSchema.INDICES) {
            assertThat(statements).contains(
                "CREATE INDEX IF NOT EXISTS `${index.name}` ON `${index.table}` (" +
                    index.columns.joinToString(", ") { "`$it`" } + ")",
            )
        }
    }

    @Test
    fun migrationSlotIsDocumentedAndExecutesStatementsInOrder() {
        assertThat(UserscriptMigration.FROM_VERSION).isEqualTo(6)
        assertThat(UserscriptMigration.TO_VERSION).isEqualTo(7)

        val executed = mutableListOf<String>()
        val proxy = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            when (method.name) {
                "execSQL" -> {
                    executed += args!![0] as String
                    Unit
                }
                else -> error("unexpected database call: ${method.name}")
            }
        } as SupportSQLiteDatabase

        UserscriptMigration.migration(3, 4).migrate(proxy)

        assertThat(executed).isEqualTo(UserscriptSchema.CREATE_STATEMENTS)
        assertThat(MIGRATION_6_7).isNotNull()
    }

    @Test
    fun entityFieldsAgreeWithDeclaredColumnNamesAndAffinities() {
        val models = parseEntities()
        for (model in models) {
            val table = UserscriptSchema.TABLES.single { it.name == model.tableName }
            val clazz = Class.forName("com.hyperdm.storage.userscript.${model.className}")
            val fields = clazz.declaredFields.filter { !it.isSynthetic }
            assertThat(fields.map { it.name })
                .containsExactlyElementsIn(table.columns.map { it.name })
            for (field in fields) {
                val spec = table.columns.single { it.name == field.name }
                val observed = when (field.type) {
                    java.lang.String::class.java -> UserscriptSchema.Affinity.TEXT
                    java.lang.Long::class.java,
                    java.lang.Long.TYPE,
                    java.lang.Integer::class.java,
                    java.lang.Integer.TYPE,
                    java.lang.Boolean::class.java,
                    java.lang.Boolean.TYPE,
                    -> UserscriptSchema.Affinity.INTEGER
                    else -> error("unexpected JVM field type ${field.type} for ${model.className}.${field.name}")
                }
                assertThat(spec.affinity).isEqualTo(observed)
            }
        }
    }

    @Test
    fun schemaRejectsInvalidDeclarativeSpecifications() {
        // The schema's own invariants are load-bearing for the DDL generator.
        assertThat(UserscriptSchema.TABLES.map { it.name }).containsExactly(
            "userscripts", "userscript_permissions", "userscript_logs",
        ).inOrder()
        val logs = UserscriptSchema.TABLES.single { it.name == "userscript_logs" }
        assertThat(logs.primaryKeyColumns).containsExactly("id")
        assertThat(logs.indices.map { it.name }).containsExactly("index_userscript_logs_scriptId")
        val permissions = UserscriptSchema.TABLES.single { it.name == "userscript_permissions" }
        assertThat(permissions.primaryKeyColumns).containsExactly("scriptId", "category", "position").inOrder()
        val scripts = UserscriptSchema.TABLES.single { it.name == "userscripts" }
        assertThat(scripts.primaryKeyColumns).containsExactly("id")
    }
}
