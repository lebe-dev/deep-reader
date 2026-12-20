package ru.tinyops.deepreader.data.db

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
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
 * Replays the shipped version 1 schema and verifies the migration path.
 *
 * The database is built from the exported schema so the fixture cannot drift
 * from what existing installs actually contain, and the upgraded file is
 * compared against the current exported schema.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration1To2Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun migrationKeepsEveryExistingRowAndAddsDefaultColumns() = runBlocking {
        val file = File(tempFolder.root, "deep_reader.db")
        seedVersion1Database(file)

        val database = openDatabase(file)
        try {
            val meta = database.articleMetaDao().getById("a1")
            assertNotNull(meta)
            assertEquals("Title a1", meta.title)
            assertEquals("provider failure", meta.error)
            assertEquals("", meta.urlHash)
            assertEquals("", meta.updatedAt)
            assertEquals("", meta.rawResponse)

            assertEquals(1, database.articlePayloadDao().count())
            assertEquals(1, database.progressDao().getAll().size)
            assertEquals(1, database.threadCollapseDao().getAll().size)
            assertEquals(1, database.vocabDao().count())
            assertEquals(1, database.outboxDao().count())
            assertEquals(TIMESTAMP, database.syncStateDao().get()?.cursor)

            assertNull(database.localProviderDao().getActive())
            assertEquals(0, database.pendingTranslationDao().count())
        } finally {
            database.close()
        }
    }

    @Test
    fun migrationCreatesUsableStandaloneTables() = runBlocking {
        val file = File(tempFolder.root, "deep_reader.db")
        seedVersion1Database(file)

        val database = openDatabase(file)
        try {
            val provider = LocalProviderEntity(
                id = "p1",
                name = "Local",
                baseUrl = "http://127.0.0.1:11434/v1",
                model = "model",
                createdAt = TIMESTAMP,
                updatedAt = TIMESTAMP
            )
            database.localProviderDao().upsert(provider)
            database.localProviderDao().setActive("p1")
            assertEquals("p1", database.localProviderDao().getActive()?.id)

            assertTrue(database.markdownUsageDao().reserve(DAY, limit = 2))
            assertTrue(database.markdownUsageDao().reserve(DAY, limit = 2))
            assertFalse(database.markdownUsageDao().reserve(DAY, limit = 2))
            assertEquals(2, database.markdownUsageDao().get(DAY)?.unitsUsed)
            database.markdownUsageDao().refund(DAY)
            assertEquals(1, database.markdownUsageDao().get(DAY)?.unitsUsed)

            val translation = PendingTranslationEntity(
                entryKey = "hello:word",
                kind = "word",
                surface = "hello",
                lemma = "hello",
                context = "Hello world.",
                createdAt = TIMESTAMP
            )
            assertTrue(database.pendingTranslationDao().insert(translation) > 0)
            assertEquals(-1L, database.pendingTranslationDao().insert(translation))
            assertEquals(1, database.pendingTranslationDao().count())

            val lookup = LocalLookupDedupeEntity(articleId = "a1", kind = "word", spanStart = 0)
            assertTrue(database.localLookupDedupeDao().insert(lookup) >= 0)
            assertEquals(-1L, database.localLookupDedupeDao().insert(lookup))
            assertTrue(database.localLookupDedupeDao().contains("a1", "word", spanStart = 0))
        } finally {
            database.close()
        }
    }

    @Test
    fun migratedFileMatchesExportedSchema() {
        val file = File(tempFolder.root, "deep_reader.db")
        seedVersion1Database(file)

        val database = openDatabase(file)
        try {
            database.openHelper.writableDatabase
        } finally {
            database.close()
        }

        assertSchema(file, version = CURRENT_VERSION)
    }

    private fun seedVersion1Database(file: File) {
        val schema = readSchema(version = 1)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            entityObjects(schema).forEach { entity ->
                val table = entity.string("tableName")
                db.execSQL(entity.string("createSql").expandTableName(table))
                entity["indices"]?.jsonArray?.forEach { index ->
                    db.execSQL(index.jsonObject.string("createSql").expandTableName(table))
                }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.version = 1
            seedRows(db)
        }
    }

    private fun seedRows(db: SQLiteDatabase) {
        db.execSQL(
            "INSERT INTO articles_meta (id, source_url, title, author, source_domain, source_type, status, pinned, " +
                "created_at, enriched_at, enrichment_version, token_count, enrichment_coverage, summary, llm_model, " +
                "progress_stage, error, public_url) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "a1", "https://example.com/a1", "Title a1", "Author", "example.com", "article", "enriched", 0,
                TIMESTAMP, TIMESTAMP, 1, 42, 0.5, "Summary", "model", "", "provider failure", ""
            )
        )
        db.execSQL(
            "INSERT INTO articles_payload (id, status, title, author, lang, original_text, content_format, " +
                "source_type, summary, tokens_json, enrichment_json, enrichment_version, enrichment_coverage, " +
                "llm_model, progress_stage, synced_updated_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "a1", "enriched", "Title a1", "Author", "en", "Hello world.", "plain", "article", "Summary",
                "[]", null, 1, 0.5, "model", "", TIMESTAMP
            )
        )
        db.execSQL(
            "INSERT INTO progress (article_id, position, is_read, updated_at) VALUES (?, ?, ?, ?)",
            arrayOf<Any?>("a1", 4, 0, TIMESTAMP)
        )
        db.execSQL(
            "INSERT INTO thread_collapse (article_id, collapsed_json, updated_at) VALUES (?, ?, ?)",
            arrayOf<Any?>("a1", "[1]", TIMESTAMP)
        )
        db.execSQL(
            "INSERT INTO vocab_entries (entry_key, kind, lemma, target_lang, surface_forms_json, count, " +
                "first_seen, last_seen, latest_translation, latest_cefr_level, latest_phrase_type, latest_context, " +
                "latest_article_id, latest_article_title, latest_source, updated_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "hello", "word", "hello", "ru", "[\"hello\"]", 2, TIMESTAMP, TIMESTAMP, "privet", null, null,
                "Hello world.", "a1", "Title a1", null, TIMESTAMP
            )
        )
        db.execSQL(
            "INSERT INTO outbox (kind, payload_json, created_at) VALUES (?, ?, ?)",
            arrayOf<Any?>("retry", """{"id":"a1"}""", TIMESTAMP)
        )
        db.execSQL(
            "INSERT INTO sync_state (id, cursor, last_synced_at) VALUES (?, ?, ?)",
            arrayOf<Any?>("singleton", TIMESTAMP, TIMESTAMP)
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
        const val DAY = "2026-01-02"
        const val CURRENT_VERSION = 8
    }
}
