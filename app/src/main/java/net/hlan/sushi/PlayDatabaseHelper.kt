package net.hlan.sushi

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class PlayDatabaseHelper @androidx.annotation.VisibleForTesting internal constructor(
    context: Context,
    databaseName: String
) : SQLiteOpenHelper(context, databaseName, null, DATABASE_VERSION) {

    constructor(context: Context) : this(context, DATABASE_NAME)

    private val _playsFlow = MutableStateFlow<List<Play>>(emptyList())
    val playsFlow: Flow<List<Play>> = _playsFlow.asStateFlow()

    private val initialLoad: Job = CoroutineScope(Dispatchers.IO).launch {
        runCatching { refreshFlow() }
    }

    /**
     * Waits for the load started at construction before closing. `SQLiteOpenHelper` reopens a
     * closed database on the next query, so a load still on its way would bring the file back
     * after the caller has closed, and perhaps deleted, it.
     */
    override fun close() {
        runBlocking { initialLoad.join() }
        super.close()
    }

    override fun onCreate(db: SQLiteDatabase) {
        val createTable = """
            CREATE TABLE $TABLE_PLAYS (
                $COLUMN_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COLUMN_NAME TEXT NOT NULL,
                $COLUMN_DESCRIPTION TEXT NOT NULL,
                $COLUMN_SCRIPT_TEMPLATE TEXT NOT NULL,
                $COLUMN_PARAMETERS_JSON TEXT NOT NULL,
                $COLUMN_MANAGED INTEGER NOT NULL DEFAULT 0,
                $COLUMN_INTERACTIVE INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent()
        db.execSQL(createTable)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 → v2: PlayParameter gained default/description/example fields.
        // These are stored as JSON inside parameters_json, so the column schema is
        // unchanged — the new fields are simply absent in old rows and default to null
        // when decoded. No ALTER TABLE needed.

        // v2 → v3: Play.interactive. Existing Plays keep running on the exec channel.
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE $TABLE_PLAYS ADD COLUMN $COLUMN_INTERACTIVE INTEGER NOT NULL DEFAULT 0")
        }
    }

    private fun readPlay(cursor: Cursor): Play = Play(
        id = cursor.getLong(cursor.getColumnIndexOrThrow(COLUMN_ID)),
        name = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_NAME)),
        description = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_DESCRIPTION)),
        scriptTemplate = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_SCRIPT_TEMPLATE)),
        parametersJson = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_PARAMETERS_JSON)),
        managed = cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_MANAGED)) == 1,
        interactive = cursor.getInt(cursor.getColumnIndexOrThrow(COLUMN_INTERACTIVE)) == 1
    )

    private fun playValues(play: Play) = ContentValues().apply {
        put(COLUMN_NAME, play.name)
        put(COLUMN_DESCRIPTION, play.description)
        put(COLUMN_SCRIPT_TEMPLATE, play.scriptTemplate)
        put(COLUMN_PARAMETERS_JSON, play.parametersJson)
        put(COLUMN_MANAGED, if (play.managed) 1 else 0)
        put(COLUMN_INTERACTIVE, if (play.interactive) 1 else 0)
    }

    fun getAllPlays(): List<Play> {
        val plays = mutableListOf<Play>()
        val db = this.readableDatabase
        val cursor = db.query(
            TABLE_PLAYS,
            null,
            null,
            null,
            null,
            null,
            "$COLUMN_NAME ASC"
        )

        cursor.use {
            while (it.moveToNext()) {
                plays.add(readPlay(it))
            }
        }

        return plays
    }

    fun getPlayByName(name: String): Play? {
        val db = this.readableDatabase
        val cursor = db.query(
            TABLE_PLAYS,
            null,
            "$COLUMN_NAME = ?",
            arrayOf(name),
            null,
            null,
            null,
            "1"
        )

        cursor.use {
            return if (it.moveToFirst()) readPlay(it) else null
        }
    }

    fun insert(play: Play): Long {
        val db = this.writableDatabase
        val values = playValues(play)
        val id = db.insert(TABLE_PLAYS, null, values)
        refreshFlow()
        return id
    }

    fun update(play: Play): Int {
        val db = this.writableDatabase
        val values = playValues(play)
        val rows = db.update(TABLE_PLAYS, values, "$COLUMN_ID = ?", arrayOf(play.id.toString()))
        refreshFlow()
        return rows
    }

    fun delete(play: Play): Int {
        val db = this.writableDatabase
        val rows = db.delete(TABLE_PLAYS, "$COLUMN_ID = ?", arrayOf(play.id.toString()))
        refreshFlow()
        return rows
    }

    fun upsertByName(
        name: String,
        description: String,
        scriptTemplate: String,
        parametersJson: String = "[]",
        managed: Boolean = false,
        interactive: Boolean = false
    ): UpsertResult {
        val normalizedName = name.trim()
        val existing = getPlayByName(normalizedName)
        return if (existing == null) {
            insert(
                Play(
                    name = normalizedName,
                    description = description.trim(),
                    scriptTemplate = scriptTemplate.trim(),
                    parametersJson = parametersJson,
                    managed = managed,
                    interactive = interactive
                )
            )
            UpsertResult(inserted = 1, updated = 0)
        } else {
            update(
                existing.copy(
                    description = description.trim(),
                    scriptTemplate = scriptTemplate.trim(),
                    parametersJson = parametersJson,
                    managed = managed,
                    interactive = interactive
                )
            )
            UpsertResult(inserted = 0, updated = 1)
        }
    }

    private fun refreshFlow() {
        _playsFlow.value = getAllPlays()
    }

    companion object {
        private const val DATABASE_VERSION = 3
        private const val DATABASE_NAME = "sushi_plays.db"
        private const val TABLE_PLAYS = "plays"
        private const val COLUMN_ID = "id"
        private const val COLUMN_NAME = "name"
        private const val COLUMN_DESCRIPTION = "description"
        private const val COLUMN_SCRIPT_TEMPLATE = "script_template"
        private const val COLUMN_PARAMETERS_JSON = "parameters_json"
        private const val COLUMN_MANAGED = "managed"
        private const val COLUMN_INTERACTIVE = "interactive"

        @Volatile
        private var INSTANCE: PlayDatabaseHelper? = null

        fun getInstance(context: Context): PlayDatabaseHelper {
            return INSTANCE ?: synchronized(this) {
                val instance = PlayDatabaseHelper(context.applicationContext)
                INSTANCE = instance
                instance
            }
        }

        @androidx.annotation.VisibleForTesting
        fun resetInstance() {
            synchronized(this) {
                INSTANCE?.close()
                INSTANCE = null
            }
        }
    }
}
