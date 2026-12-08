# Enrichment Sanitization Specification

## ADDED Requirements

### Requirement: Separate expected vocabulary filtering from invalid annotations

The enrichment sanitizer SHALL track annotations removed by the user's known-vocabulary post-filter separately from annotations rejected as invalid.

#### Scenario: Known words filtered without triggering invalid-annotation warning
- **WHEN** a chunk response contains difficult words or phrases that match the user's known vocabulary and all remaining annotations are valid
- **THEN** the known words and phrases are omitted from the sanitized enrichment
- **AND** the invalid-dropped count is `0`
- **AND** no `WARN` log event is emitted for dropped invalid annotations

#### Scenario: Mixed known-vocabulary removals and invalid annotations
- **WHEN** a chunk response contains 3 known-vocabulary words and 1 word with an empty translation
- **THEN** the sanitization report records `known_filtered = 3` and `invalid_dropped = 1`
- **AND** only the 1 invalid entry is counted as an invalid drop

### Requirement: Recover valid annotations with deterministic fixes before dropping

The enrichment sanitizer SHALL preserve valid annotations and attempt conservative, deterministic recovery for common model indexing defects before dropping an annotation.

#### Scenario: Rebase 0-based chunk-relative indices on non-first chunks
- **WHEN** chunk enrichment runs for a span with `span.Start > 0`
- **AND** all returned annotation indices fall within `[0, span.End - span.Start]` with none inside `[span.Start, span.End]`
- **AND** shifting indices by `+span.Start` matches the chunk's token text for phrases or words
- **THEN** the sanitizer rebases the chunk's indices by `+span.Start` and keeps the valid annotations instead of dropping them

#### Scenario: Realign drifted phrase token range using echoed text
- **WHEN** a phrase has non-empty `translation` and `text`, but `[start_index, end_index]` is shifted by up to 3 tokens from the matching token sequence in the chunk
- **AND** `normalizePhraseText(phrase.text)` uniquely matches a contiguous token sequence within the local search window
- **THEN** the sanitizer updates `start_index` and `end_index` to the matched range and keeps the phrase

#### Scenario: Backfill blank phrase text for valid short range
- **WHEN** a phrase has non-empty `translation`, blank `text`, and a valid token range within the chunk of length 1 to 6 tokens
- **THEN** the sanitizer populates `text` from the spanned tokens and keeps the phrase

#### Scenario: Clamp exclusive sentence end index at boundary
- **WHEN** a sentence has non-empty `translation`, a valid `start_index`, and `end_index` equal to `len(tokens)` (or `span.End + 1` in single-span mode)
- **THEN** the sanitizer clamps `end_index` by `-1` and keeps the sentence

#### Scenario: Drop genuinely invalid annotations individually
- **WHEN** a chunk contains both valid annotations and unrecoverable invalid entries (out-of-range indices, inverted ranges, blank translations, unmatched drifted phrase text, or source-echoed words with no glossary definition)
- **THEN** only the unrecoverable invalid entries are dropped and all valid annotations in the chunk are preserved

### Requirement: Emit structured sanitization diagnostics with appropriate severity

The enrichment worker SHALL emit structured counts for kept, filtered-known, recovered, and per-reason dropped annotations, reserving `WARN` for severe chunk degradation.

#### Scenario: Minor partial drop logs at INFO with structured breakdown
- **WHEN** a chunk drops a small number of invalid annotations while keeping valid sentence translations
- **THEN** the worker logs at `INFO` with kept counts, known-filtered counts, recovery counts, and per-reason invalid counts
- **AND** does not emit duplicate per-word `WARN` events for echoed-source drops

#### Scenario: Severe chunk annotation loss logs at WARN
- **WHEN** a non-empty chunk ends with zero kept sentences after sanitization (or invalid drops exceed kept annotations)
- **THEN** the worker logs at `WARN` with the chunk index, total chunks, kept counts, and per-reason invalid counts
