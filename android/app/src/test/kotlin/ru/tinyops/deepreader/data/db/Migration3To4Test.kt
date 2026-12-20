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
import ru.tinyops.deepreader.core.model.ChatMessage
import ru.tinyops.deepreader.core.model.ChatRole

/**
 * Replays the shipped version 3 schema and verifies the migration to version 5.
 *
 * The database is built from the exported schema so the fixture matches what
 * existing installs contain, and the migrated file is compared against the
 * exported version 5 schema.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration3To4Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun migrationKeepsExistingRowsAndAddsResumeColumns() = runBlocking {
        val file = File(tempFolder.root, "deep_reader.db")
        seedVersion3Database(file)

        val database = openDatabase(file)
        try {
            val meta = assertNotNull(database.articleMetaDao().getById("a1"))
            assertEquals("Title a1", meta.title)
            assertEquals(HASH, meta.urlHash)
            assertEquals("provider failure", meta.error)
            assertEquals("", meta.retryStage)

            val payload = assertNotNull(database.articlePayloadDao().getById("a1"))
            assertEquals("Hello world.", payload.originalText)
            assertEquals("", payload.completedSpansJson)

            val job = assertNotNull(database.transcriptionJobDao().getById("job-1"))
            assertEquals("vid00000001", job.videoId)
        } finally {
            database.close()
        }
    }

    @Test
    fun migratedFileMatchesExportedVersion5Schema() {
        val file = File(tempFolder.root, "deep_reader.db")
        seedVersion3Database(file)

        val database = openDatabase(file)
        try {
            database.openHelper.writableDatabase
        } finally {
            database.close()
        }

        assertSchema(file, version = CURRENT_VERSION)
    }

    @Test
    fun migrationFromVersion4KeepsRowsAndCreatesArticleChats() = runBlocking {
        val file = File(tempFolder.root, "deep_reader.db")
        seedDatabase(file, version = 4)

        val database = openDatabase(file)
        try {
            assertEquals("Title a1", assertNotNull(database.articleMetaDao().getById("a1")).title)
            val chatDao = database.articleChatDao()
            chatDao.upsert(
                ArticleChatEntity(
                    articleId = "a1",
                    messages = listOf(
                        ChatMessage(
                            id = "m1",
                            role = ChatRole.USER,
                            content = "Question?",
                            quote = "Quoted sentence",
                            createdAt = TIMESTAMP
                        )
                    ),
                    updatedAt = TIMESTAMP
                )
            )
            assertEquals("Quoted sentence", assertNotNull(chatDao.getById("a1")).messages.single().quote)
        } finally {
            database.close()
        }
        assertSchema(file, version = CURRENT_VERSION)
    }

    @Test
    fun migrationFromVersion5AddsLocalPipelineColumn() = runBlocking {
        val file = File(tempFolder.root, "deep_reader.db")
        seedDatabase(file, version = 5)

        val database = openDatabase(file)
        try {
            val meta = assertNotNull(database.articleMetaDao().getById("a1"))
            assertEquals("", meta.localPipeline)
        } finally {
            database.close()
        }
        assertSchema(file, version = CURRENT_VERSION)
    }

    @Test
    fun migrationFromVersion7KeepsProgressWithoutInventingAReadBoundary() = runBlocking {
        val file = File(tempFolder.root, "deep_reader.db")
        seedDatabase(file, version = 7)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL(
                "INSERT INTO progress (article_id, position, is_read, updated_at) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>("a1", 7, 0, TIMESTAMP)
            )
        }

        val database = openDatabase(file)
        try {
            val progress = assertNotNull(database.progressDao().getById("a1"))
            assertEquals(7, progress.position)
            assertEquals(null, progress.readBoundary)
            database.progressDao().upsert(progress.copy(readBoundary = 42))
            assertEquals(42, database.progressDao().getById("a1")?.readBoundary)
        } finally {
            database.close()
        }
    }

    private fun seedVersion3Database(file: File) = seedDatabase(file, version = 3)

    private fun seedDatabase(file: File, version: Int) {
        val schema = readSchema(version = version)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            entityObjects(schema).forEach { entity ->
                val table = entity.string("tableName")
                db.execSQL(entity.string("createSql").expandTableName(table))
                entity["indices"]?.jsonArray?.forEach { index ->
                    db.execSQL(index.jsonObject.string("createSql").expandTableName(table))
                }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.version = version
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
                "a1", "https://example.com/a1", "Title a1", "Author", "example.com", "article", "enrich_failed", 0,
                TIMESTAMP, null, 1, 42, 0.0, "", "model", "", "provider failure", "", HASH, TIMESTAMP, ""
            )
        )
        db.execSQL(
            "INSERT INTO articles_payload (id, status, title, author, lang, original_text, content_format, " +
                "source_type, summary, tokens_json, enrichment_json, enrichment_version, enrichment_coverage, " +
                "llm_model, progress_stage, synced_updated_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "a1", "enrich_failed", "Title a1", "Author", "en", "Hello world.", "plain", "article", "", "[]", null,
                1, 0.0, "model", "", ""
            )
        )
        db.execSQL(
            "INSERT INTO transcription_jobs (id, video_id, source_url, title, author, duration_seconds, status, " +
                "progress_stage, progress_percent, error, chapters_json, chunks_json, completed_chunks_json, " +
                "work_id, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "job-1", "vid00000001", "https://www.youtube.com/watch?v=vid00000001", "Video", "Channel", 600,
                "failed", "", null, "timeout", "[]", "[]", "{}", "", TIMESTAMP, TIMESTAMP
            )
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
