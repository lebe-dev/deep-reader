package ru.tinyops.deepreader.data.db

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Replays the shipped version 2 schema and verifies the migration to version 3.
 *
 * The database is built from the exported schema so the fixture matches what
 * existing installs contain, and the migrated file is compared against the
 * exported version 3 schema.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration2To3Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun migrationKeepsExistingRows() = runBlocking {
        val file = File(tempFolder.root, "deep_reader.db")
        seedVersion2Database(file)

        val database = openDatabase(file)
        try {
            val meta = database.articleMetaDao().getById("a1")
            assertNotNull(meta)
            assertEquals("Title a1", meta.title)
            assertEquals(HASH, meta.urlHash)
            assertEquals("provider failure", meta.error)
            assertEquals(1, database.articlePayloadDao().count())
            assertEquals(1, database.outboxDao().count())
            assertEquals("retry", database.outboxDao().getAll().single().kind.wireName)
        } finally {
            database.close()
        }
    }

    @Test
    fun migrationCreatesUsableTranscriptionJobsTable() = runBlocking {
        val file = File(tempFolder.root, "deep_reader.db")
        seedVersion2Database(file)

        val database = openDatabase(file)
        try {
            val dao = database.transcriptionJobDao()
            dao.upsert(job(id = "job-1", status = TranscriptionJobStatus.QUEUED))
            dao.upsert(job(id = "job-2", status = TranscriptionJobStatus.FAILED))

            assertEquals(setOf("job-1", "job-2"), dao.getAllIds().toSet())
            val stored = assertNotNull(dao.getById("job-1"))
            assertEquals("vid00000001", stored.videoId)
            assertEquals("Channel", stored.author)
            assertEquals(3_600, stored.durationSeconds)
            assertEquals("[]", stored.completedChunksJson)
            assertEquals(40, stored.progressPercent)

            dao.deleteById("job-1")
            assertEquals(listOf("job-2"), dao.getAllIds())
            dao.clear()
            assertEquals(0, dao.getAll().size)
        } finally {
            database.close()
        }
    }

    @Test
    fun migratedFileMatchesExportedVersion3Schema() {
        val file = File(tempFolder.root, "deep_reader.db")
        seedVersion2Database(file)

        val database = openDatabase(file)
        try {
            database.openHelper.writableDatabase
        } finally {
            database.close()
        }

        assertSchema(file, version = CURRENT_VERSION)
    }

    private fun seedVersion2Database(file: File) {
        val schema = readSchema(version = 2)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            entityObjects(schema).forEach { entity ->
                val table = entity.string("tableName")
                db.execSQL(entity.string("createSql").expandTableName(table))
                entity["indices"]?.jsonArray?.forEach { index ->
                    db.execSQL(index.jsonObject.string("createSql").expandTableName(table))
                }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.version = 2
            seedRows(db)
        }
    }

    private fun seedRows(db: SQLiteDatabase) {
        db.execSQL(
            "INSERT INTO articles_meta (id, source_url, title, author, source_domain, source_type, status, pinned, " +
                "created_at, enriched_at, enrichment_version, token_count, enrichment_coverage, summary, llm_model, " +
                "progress_stage, error, public_url, url_hash, updated_at, raw_response) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "a1", "https://example.com/a1", "Title a1", "Author", "example.com", "article", "fetched", 0,
                TIMESTAMP, null, 1, 42, 0.0, "", "model", "", "provider failure", "", HASH, TIMESTAMP, ""
            )
        )
        db.execSQL(
            "INSERT INTO articles_payload (id, status, title, author, lang, original_text, content_format, " +
                "source_type, summary, tokens_json, enrichment_json, enrichment_version, enrichment_coverage, " +
                "llm_model, progress_stage, synced_updated_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "a1", "fetched", "Title a1", "Author", "en", "Hello world.", "plain", "article", "", "[]", null,
                1, 0.0, "model", "", ""
            )
        )
        db.execSQL(
            "INSERT INTO outbox (kind, payload_json, created_at) VALUES (?, ?, ?)",
            arrayOf<Any?>("retry", """{"id":"a1"}""", TIMESTAMP)
        )
    }

    private fun openDatabase(file: File): DeepReaderDatabase = Room.databaseBuilder(
        ApplicationProvider.getApplicationContext(),
        DeepReaderDatabase::class.java,
        file.absolutePath
    )
        .addMigrations(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8
        )
        .allowMainThreadQueries()
        .build()

    private fun assertSchema(file: File, version: Int) {
        val schema = readSchema(version)
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            entityObjects(schema).forEach { entity ->
                val table = entity.string("tableName")
                assertEquals(expectedColumns(entity), actualColumns(db, table), "columns of $table")
                assertEquals(expectedIndices(entity), actualIndices(db, table), "indices of $table")
            }
        }
    }

    private fun expectedColumns(entity: JsonObject): Map<String, ColumnSpec> {
        val primaryKey = entity.getValue("primaryKey")
            .jsonObject.getValue("columnNames").jsonArray.map { it.jsonPrimitive.content }
        return entity.getValue("fields").jsonArray.associate { field ->
            val column = field.jsonObject
            val name = column.string("columnName")
            name to ColumnSpec(
                type = column.string("affinity"),
                notNull = column["notNull"]?.jsonPrimitive?.booleanOrNull ?: false,
                defaultValue = column["defaultValue"]?.jsonPrimitive?.contentOrNull,
                primaryKeyPosition = primaryKey.indexOf(name) + 1
            )
        }
    }

    private fun actualColumns(db: SQLiteDatabase, table: String): Map<String, ColumnSpec> {
        val columns = mutableMapOf<String, ColumnSpec>()
        db.rawQuery("PRAGMA table_info(`$table`)", null).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(cursor.getColumnIndexOrThrow("name"))
                columns[name] = ColumnSpec(
                    type = cursor.getString(cursor.getColumnIndexOrThrow("type")),
                    notNull = cursor.getInt(cursor.getColumnIndexOrThrow("notnull")) != 0,
                    defaultValue = cursor.getString(cursor.getColumnIndexOrThrow("dflt_value")),
                    primaryKeyPosition = cursor.getInt(cursor.getColumnIndexOrThrow("pk"))
                )
            }
        }
        return columns
    }

    private fun expectedIndices(entity: JsonObject): Map<String, IndexSpec> =
        entity["indices"]?.jsonArray.orEmpty().associate { index ->
            val entry = index.jsonObject
            entry.string("name") to IndexSpec(
                unique = entry.getValue("unique").jsonPrimitive.booleanOrNull ?: false,
                columns = entry.getValue("columnNames").jsonArray.map { it.jsonPrimitive.content }
            )
        }

    private fun actualIndices(db: SQLiteDatabase, table: String): Map<String, IndexSpec> {
        val indices = mutableMapOf<String, IndexSpec>()
        db.rawQuery("PRAGMA index_list(`$table`)", null).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(cursor.getColumnIndexOrThrow("name"))
                if (name.startsWith("sqlite_autoindex")) continue
                indices[name] = IndexSpec(
                    unique = cursor.getInt(cursor.getColumnIndexOrThrow("unique")) != 0,
                    columns = indexColumns(db, name)
                )
            }
        }
        return indices
    }

    private fun indexColumns(db: SQLiteDatabase, index: String): List<String> {
        val columns = mutableListOf<String>()
        db.rawQuery("PRAGMA index_info(`$index`)", null).use { cursor ->
            while (cursor.moveToNext()) {
                columns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
            }
        }
        return columns
    }

    private fun readSchema(version: Int): JsonObject {
        val relative = "schemas/$DATABASE_CLASS/$version.json"
        val userDir = System.getProperty("user.dir") ?: "."
        val file = generateSequence(File(userDir).absoluteFile) { it.parentFile }
            .map { File(it, relative) }
            .firstOrNull { it.isFile }
        assertNotNull(file, "Exported schema $version not found")
        return Json.parseToJsonElement(file.readText()).jsonObject.getValue("database").jsonObject
    }

    private fun entityObjects(schema: JsonObject): List<JsonObject> =
        schema.getValue("entities").jsonArray.map { it.jsonObject }

    private fun JsonObject.string(name: String): String = getValue(name).jsonPrimitive.content

    private fun String.expandTableName(table: String): String = replace("\${TABLE_NAME}", table)

    private fun job(id: String, status: String): TranscriptionJobEntity = TranscriptionJobEntity(
        id = id,
        videoId = "vid00000001",
        sourceUrl = "https://www.youtube.com/watch?v=vid00000001",
        title = "Video",
        author = "Channel",
        durationSeconds = 3_600,
        status = status,
        progressStage = status,
        progressPercent = 40,
        error = "",
        chaptersJson = "[]",
        chunksJson = "[]",
        completedChunksJson = "[]",
        workId = "work-$id",
        createdAt = TIMESTAMP,
        updatedAt = TIMESTAMP
    )

    private data class ColumnSpec(
        val type: String,
        val notNull: Boolean,
        val defaultValue: String?,
        val primaryKeyPosition: Int
    )

    private data class IndexSpec(val unique: Boolean, val columns: List<String>)

    private companion object {
        const val DATABASE_CLASS = "ru.tinyops.deepreader.data.db.DeepReaderDatabase"
        const val TIMESTAMP = "2026-01-02T00:00:00Z"
        const val HASH = "hash-a1"
        const val CURRENT_VERSION = 8
    }
}
