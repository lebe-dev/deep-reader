-- +goose Up

-- needs_normalization marks an article whose text was imported as fetched by a
-- client that did not run the optional normalization pass. The enrichment
-- worker normalizes the text once before summarizing and annotating it, then
-- clears the flag.
ALTER TABLE articles ADD COLUMN needs_normalization INTEGER NOT NULL DEFAULT 0;

-- +goose Down

ALTER TABLE articles DROP COLUMN needs_normalization;
