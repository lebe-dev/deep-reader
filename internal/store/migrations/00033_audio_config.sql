-- +goose Up
CREATE TABLE audio_config (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    base_url TEXT NOT NULL DEFAULT 'https://openrouter.ai/api/v1',
    model TEXT NOT NULL DEFAULT 'openai/gpt-transcribe',
    outline_model TEXT NOT NULL DEFAULT '',
    api_key TEXT NOT NULL DEFAULT '',
    language TEXT NOT NULL DEFAULT 'en',
    include_timestamps INTEGER NOT NULL DEFAULT 1,
    updated_at TEXT NOT NULL
);

-- +goose Down
DROP TABLE IF EXISTS audio_config;
