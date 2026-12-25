package net.hlan.sushi

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `sushi_plays.db` v2 → v3 adds the `interactive` column. Uses a database file of its own, so the
 * app's real Plays — and the managed-Play seeding at app start — are not involved.
 */
@RunWith(AndroidJUnit4::class)
class PlayDatabaseHelperMigrationTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var helper: PlayDatabaseHelper? = null

    @Before
    fun deleteOldFile() {
        context.deleteDatabase(TEST_DATABASE)
    }

    @After
    fun tearDown() {
        helper?.close()
        context.deleteDatabase(TEST_DATABASE)
    }

    private fun open(): PlayDatabaseHelper = PlayDatabaseHelper(context, TEST_DATABASE).also { helper = it }

    /** The schema as version 2 created it, with one row. */
    private fun seedVersion2() {
        val file = context.getDatabasePath(TEST_DATABASE)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                """
                CREATE TABLE plays (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    description TEXT NOT NULL,
                    script_template TEXT NOT NULL,
                    parameters_json TEXT NOT NULL,
                    managed INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            db.insert(
                "plays",
                null,
                ContentValues().apply {
                    put("name", "Restart service")
                    put("description", "From version 2")
                    put("script_template", "sudo systemctl restart {{ service }}")
                    put("parameters_json", "[]")
                    put("managed", 1)
                }
            )
            db.version = 2
        }
    }

    @Test
    fun version2Row_readsBackAsNotInteractive_withItsOtherFieldsIntact() {
        seedVersion2()

        val play = open().getAllPlays().single()

        assertFalse(play.interactive)
        assertEquals("Restart service", play.name)
        assertEquals("From version 2", play.description)
        assertEquals("sudo systemctl restart {{ service }}", play.scriptTemplate)
        assertTrue(play.managed)
    }

    @Test
    fun migratedDatabase_storesAnInteractivePlay() {
        seedVersion2()
        val db = open()

        db.insert(Play(name = "Start agent", description = "", scriptTemplate = "claude rc", interactive = true))

        assertTrue(db.getPlayByName("Start agent")?.interactive == true)
        assertFalse(db.getPlayByName("Restart service")?.interactive == true)
    }

    @Test
    fun freshDatabase_roundTripsInteractive_throughInsertUpdateAndUpsert() {
        val db = open()
        db.insert(Play(name = "Start agent", description = "", scriptTemplate = "claude rc", interactive = true))
        val stored = db.getPlayByName("Start agent") ?: error("play was not stored")
        assertTrue(stored.interactive)

        db.update(stored.copy(interactive = false))
        assertFalse(db.getPlayByName("Start agent")?.interactive == true)

        db.upsertByName("Start agent", "", "claude rc", interactive = true)
        assertTrue(db.getPlayByName("Start agent")?.interactive == true)
    }

    private companion object {
        const val TEST_DATABASE = "sushi_plays_migration_test.db"
    }
}
