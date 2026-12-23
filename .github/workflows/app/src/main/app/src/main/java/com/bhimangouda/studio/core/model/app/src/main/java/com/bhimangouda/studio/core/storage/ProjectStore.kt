package com.bhimangouda.studio.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.bhimangouda.studio.core.model.StudioProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class ProjectStore(context: Context) : SQLiteOpenHelper(context, "bhimangouda_studio.db", null, 1) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE projects (
                id TEXT PRIMARY KEY,
                updated_at INTEGER NOT NULL,
                is_draft INTEGER NOT NULL,
                payload TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE exports (
                uri TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    suspend fun saveProject(project: StudioProject) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put("id", project.id)
            put("updated_at", project.updatedAtMs)
            put("is_draft", if (project.isDraft) 1 else 0)
            put("payload", json.encodeToString(project))
        }
        writableDatabase.insertWithOnConflict("projects", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun loadAllProjects(): List<StudioProject> = withContext(Dispatchers.IO) {
        val list = mutableListOf<StudioProject>()
        readableDatabase.rawQuery("SELECT payload FROM projects ORDER BY updated_at DESC", null).use { c ->
            while (c.moveToNext()) {
                runCatching { json.decodeFromString<StudioProject>(c.getString(0)) }
                    .getOrNull()?.let(list::add)
            }
        }
        list
    }

    suspend fun saveExportRecord(uri: String, title: String) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put("uri", uri)
            put("title", title)
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("exports", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun loadExportRecords(): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val list = mutableListOf<Pair<String, String>>()
        readableDatabase.rawQuery("SELECT uri, title FROM exports ORDER BY created_at DESC", null).use { c ->
            while (c.moveToNext()) {
                list += c.getString(0) to c.getString(1)
            }
        }
        list
    }
}
