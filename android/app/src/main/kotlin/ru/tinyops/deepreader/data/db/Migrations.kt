package ru.tinyops.deepreader.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Adds the standalone-mode columns and tables.
 *
 * Existing rows keep their data: the new `articles_meta` columns start empty,
 * and every other table is created empty by this migration.
 */
val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE articles_meta ADD COLUMN url_hash TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE articles_meta ADD COLUMN updated_at TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE articles_meta ADD COLUMN raw_response TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_articles_meta_url_hash ON articles_meta (url_hash)")

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS local_providers (" +
                "id TEXT NOT NULL, " +
                "name TEXT NOT NULL, " +
                "base_url TEXT NOT NULL, " +
                "model TEXT NOT NULL, " +
                "is_active INTEGER NOT NULL DEFAULT 0, " +
                "force_json_object INTEGER NOT NULL DEFAULT 0, " +
                "has_key INTEGER NOT NULL DEFAULT 0, " +
                "key_preview TEXT NOT NULL DEFAULT '', " +
                "created_at TEXT NOT NULL, " +
                "updated_at TEXT NOT NULL, " +
                "PRIMARY KEY(id))"
        )

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS markdown_usage (" +
                "day_utc TEXT NOT NULL, " +
                "units_used INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY(day_utc))"
        )

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS pending_translations (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "entry_key TEXT NOT NULL, " +
                "kind TEXT NOT NULL, " +
                "surface TEXT NOT NULL, " +
                "lemma TEXT NOT NULL, " +
                "context TEXT NOT NULL, " +
                "created_at TEXT NOT NULL, " +
                "attempts INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS index_pending_translations_entry_key " +
                "ON pending_translations (entry_key)"
        )

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS local_lookup_dedupe (" +
                "article_id TEXT NOT NULL, " +
                "kind TEXT NOT NULL, " +
                "span_start INTEGER NOT NULL, " +
                "PRIMARY KEY(article_id, kind, span_start))"
        )
    }
}

/** Adds the YouTube transcription queue without touching existing rows. */
val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS transcription_jobs (" +
                "id TEXT NOT NULL, " +
                "video_id TEXT NOT NULL, " +
                "source_url TEXT NOT NULL, " +
                "title TEXT NOT NULL, " +
                "author TEXT NOT NULL, " +
                "duration_seconds INTEGER NOT NULL, " +
                "status TEXT NOT NULL, " +
                "progress_stage TEXT NOT NULL, " +
                "progress_percent INTEGER, " +
                "error TEXT NOT NULL, " +
                "chapters_json TEXT NOT NULL, " +
                "chunks_json TEXT NOT NULL, " +
                "completed_chunks_json TEXT NOT NULL, " +
                "work_id TEXT NOT NULL, " +
                "created_at TEXT NOT NULL, " +
                "updated_at TEXT NOT NULL, " +
                "PRIMARY KEY(id))"
        )
    }
}

/** Adds local pipeline resume checkpoints without touching existing rows. */
val MIGRATION_3_4: Migration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE articles_meta ADD COLUMN retry_stage TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE articles_payload ADD COLUMN completed_spans_json TEXT NOT NULL DEFAULT ''")
    }
}

/** Adds per-article Q&A conversations without modifying existing rows. */
val MIGRATION_4_5: Migration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `article_chats` (" +
                "`article_id` TEXT NOT NULL, " +
                "`messages_json` TEXT NOT NULL, " +
                "`updated_at` TEXT NOT NULL, " +
                "PRIMARY KEY(`article_id`))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_article_chats_updated_at` " +
                "ON `article_chats` (`updated_at`)"
        )
    }
}

/** Adds the local pipeline routing marker without touching existing rows. */
val MIGRATION_5_6: Migration = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE articles_meta ADD COLUMN local_pipeline TEXT NOT NULL DEFAULT ''")
    }
}

/** Adds the per-provider reasoning level; existing profiles default to medium. */
val MIGRATION_6_7: Migration = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE local_providers ADD COLUMN reasoning_effort TEXT NOT NULL DEFAULT 'medium'")
    }
}

val MIGRATION_7_8: Migration = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE progress ADD COLUMN read_boundary INTEGER")
    }
}
