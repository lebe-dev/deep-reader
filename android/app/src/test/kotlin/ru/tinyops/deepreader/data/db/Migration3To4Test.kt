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

/** Replays the exported version 3 schema and verifies migration to version 4. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration3To4Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun migrationCreatesArticleChatsAndKeepsExistingRows() = runBlocking {
        val file = File(tempFolder.root, "deep_reader.db")
        seedVersion3Database(file)

        val database = openDatabase(file)
        try {
            val meta = assertNotNull(database.articleMetaDao().getById("a1"))
            assertEquals("Title a1", meta.title)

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
            val stored = assertNotNull(chatDao.getById("a1"))
            assertEquals(1, stored.messages.size)
            assertEquals("Quoted sentence", stored.messages.single().quote)
        } finally {
            database.close()
        }

        assertSchema(file, version = 4)
    }

    private fun seedVersion3Database(file: File) {
        val schema = readSchema(version = 3)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            entityObjects(schema).forEach { entity ->
                val table = entity.string("tableName")
                db.execSQL(entity.string("createSql").expandTableName(table))
                entity["indices"]?.jsonArray?.forEach { index ->
                    db.execSQL(index.jsonObject.string("createSql").expandTableName(table))
                }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.version = 3
            db.execSQL(
                "INSERT INTO articles_meta (id, source_url, title, author, source_domain, source_type, status, " +
                    "pinned, created_at, enriched_at, enrichment_version, token_count, enrichment_coverage, " +
                    "summary, llm_model, progress_stage, error, public_url, url_hash, updated_at, raw_response) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(
                    "a1", "https://example.com/a1", "Title a1", "Author", "example.com", "article", "enriched", 0,
                    TIMESTAMP, TIMESTAMP, 1, 42, 1.0, "", "model", "", "", "", "hash-a1", TIMESTAMP, ""
                )
            )
        }
    }

    private fun openDatabase(file: File): DeepReaderDatabase = Room.databaseBuilder(
        ApplicationProvider.getApplicationContext(),
        DeepReaderDatabase::class.java,
        file.absolutePath
    )
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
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
    }
}
