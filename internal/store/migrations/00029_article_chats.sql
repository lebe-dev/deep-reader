-- +goose Up

ALTER TABLE settings ADD COLUMN chat_prompt TEXT NOT NULL DEFAULT '';

CREATE TABLE IF NOT EXISTS article_chats (
    article_id TEXT PRIMARY KEY REFERENCES articles(id) ON DELETE CASCADE,
    messages   TEXT NOT NULL DEFAULT '[]',
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_article_chats_updated_at ON article_chats(updated_at);

-- +goose Down

DROP INDEX IF EXISTS idx_article_chats_updated_at;
DROP TABLE IF EXISTS article_chats;
ALTER TABLE settings DROP COLUMN chat_prompt;
