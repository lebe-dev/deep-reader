-- +goose Up

CREATE TABLE api_tokens (
    id           TEXT PRIMARY KEY,
    name         TEXT NOT NULL,
    public_id    TEXT NOT NULL UNIQUE,
    prefix       TEXT NOT NULL,
    salt         TEXT NOT NULL,
    token_hash   TEXT NOT NULL,
    scope        TEXT NOT NULL CHECK (scope IN ('read', 'write')),
    created_at   TEXT NOT NULL,
    updated_at   TEXT NOT NULL,
    last_used_at TEXT
);

-- +goose Down

DROP TABLE IF EXISTS api_tokens;
