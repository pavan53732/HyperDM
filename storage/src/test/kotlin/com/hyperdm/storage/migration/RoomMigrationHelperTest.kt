package com.hyperdm.storage.migration

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.hyperdm.storage.database.HyperDatabase
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [MigrationTestHelper] coverage for every [HyperDatabase] migration step (`1->2` through `9->10`
 * and full chain `1->10`).
 *
 * Each test loads the exported schema JSON from `storage/schemas/com.hyperdm.storage.database.HyperDatabase/`
 * (registered as a test asset directory in `storage/build.gradle.kts`). Tests skip via JUnit
 * assumption if a historical schema JSON has not yet been exported and committed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class RoomMigrationHelperTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        HyperDatabase::class.java.canonicalName!!,
        FrameworkSQLiteOpenHelperFactory(),
    )

    private fun requireSchema(version: Int) {
        val path = "${HyperDatabase::class.java.canonicalName}/$version.json"
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val stream = javaClass.classLoader?.getResourceAsStream(path)
            ?: runCatching { assets.open(path) }.getOrNull()
        val present = stream != null
        stream?.close()
        assumeTrue("Exported Room schema missing: $path", present)
    }

    @Test
    fun migrate1To2() {
        requireSchema(1)
        requireSchema(2)
        helper.createDatabase(DB_NAME, 1).close()
        helper.runMigrationsAndValidate(DB_NAME, 2, true, HyperDatabase.MIGRATION_1_2)
    }

    @Test
    fun migrate2To3() {
        requireSchema(2)
        requireSchema(3)
        helper.createDatabase(DB_NAME, 2).close()
        helper.runMigrationsAndValidate(DB_NAME, 3, true, HyperDatabase.MIGRATION_2_3)
    }

    @Test
    fun migrate3To4() {
        requireSchema(3)
        requireSchema(4)
        helper.createDatabase(DB_NAME, 3).close()
        helper.runMigrationsAndValidate(DB_NAME, 4, true, HyperDatabase.MIGRATION_3_4)
    }

    @Test
    fun migrate4To5() {
        requireSchema(4)
        requireSchema(5)
        helper.createDatabase(DB_NAME, 4).close()
        helper.runMigrationsAndValidate(DB_NAME, 5, true, HyperDatabase.MIGRATION_4_5)
    }

    @Test
    fun migrate5To6() {
        requireSchema(5)
        requireSchema(6)
        helper.createDatabase(DB_NAME, 5).close()
        helper.runMigrationsAndValidate(DB_NAME, 6, true, HyperDatabase.MIGRATION_5_6)
    }

    @Test
    fun migrate6To7() {
        requireSchema(6)
        requireSchema(7)
        helper.createDatabase(DB_NAME, 6).close()
        helper.runMigrationsAndValidate(DB_NAME, 7, true, HyperDatabase.MIGRATION_6_7)
    }

    @Test
    fun migrate7To8() {
        requireSchema(7)
        requireSchema(8)
        helper.createDatabase(DB_NAME, 7).close()
        helper.runMigrationsAndValidate(DB_NAME, 8, true, HyperDatabase.MIGRATION_7_8)
    }

    @Test
    fun migrate8To9() {
        requireSchema(8)
        requireSchema(9)
        helper.createDatabase(DB_NAME, 8).close()
        helper.runMigrationsAndValidate(DB_NAME, 9, true, HyperDatabase.MIGRATION_8_9)
    }

    @Test
    fun migrate9To10() {
        requireSchema(9)
        requireSchema(10)
        helper.createDatabase(DB_NAME, 9).close()
        helper.runMigrationsAndValidate(DB_NAME, 10, true, HyperDatabase.MIGRATION_9_10)
    }

    @Test
    fun migrate1To10FullChain() {
        requireSchema(1)
        requireSchema(10)
        helper.createDatabase(DB_NAME, 1).close()
        helper.runMigrationsAndValidate(
            DB_NAME,
            10,
            true,
            HyperDatabase.MIGRATION_1_2,
            HyperDatabase.MIGRATION_2_3,
            HyperDatabase.MIGRATION_3_4,
            HyperDatabase.MIGRATION_4_5,
            HyperDatabase.MIGRATION_5_6,
            HyperDatabase.MIGRATION_6_7,
            HyperDatabase.MIGRATION_7_8,
            HyperDatabase.MIGRATION_8_9,
            HyperDatabase.MIGRATION_9_10,
        )
    }

    private companion object {
        const val DB_NAME = "migration_helper_test.db"
    }
}
