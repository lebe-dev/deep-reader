-- +goose Up

-- reasoning_effort: the reasoning level sent as reasoning_effort on every LLM
-- call for this profile. Providers name their levels differently, so the value
-- is free-form; "medium" is the default for both existing and new profiles.
ALTER TABLE llm_providers ADD COLUMN reasoning_effort TEXT NOT NULL DEFAULT 'medium';

-- +goose Down

ALTER TABLE llm_providers DROP COLUMN reasoning_effort;
