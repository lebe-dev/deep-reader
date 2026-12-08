# Tasks: Fix Backend Enrichment Sanitization and Model Temperature Capabilities

## 1. Enrichment Sanitization & Diagnostics (#4098)

- [x] 1.1 Refactor `sanitizeEnrichment` in `internal/enrich/enrich.go` to accept active `spans []model.Span` and return `(model.Enrichment, sanitizeReport)` with separate counters for known-vocabulary filtering, recoveries, kept annotations, and per-reason invalid drops.
- [x] 1.2 Implement conservative recovery helpers in `internal/enrich/enrich.go`: 0-based chunk-relative index rebasing when `span.Start > 0`, bounded phrase range realignment (`+/-3` tokens) by normalized `Phrase.Text`, blank `Phrase.Text` backfill for valid short spans, and exclusive sentence `EndIndex` boundary clamping.
- [x] 1.3 Update `enrichChunk` and `runTopUp` in `internal/enrich/enrich.go` to remove `droppedCount`, stop counting known-vocab removals as invalid, remove duplicate per-word echoed-source `WARN` logs, and emit structured diagnostics (`INFO` for minor/partial drops, `WARN` only on severe loss such as zero kept sentences).
- [x] 1.4 Add unit tests in `internal/enrich/enrich_test.go` covering: known-vocab filtering produces zero invalid drops and no `WARN`; 0-based chunk-relative rebasing on chunk 2 of N; phrase index drift realignment; blank `Phrase.Text` backfill; exclusive sentence end clamp; unrecoverable invalid entries dropped individually while preserving valid entries; structured log severity rules.

## 2. Model Temperature Capability Detection (#3485)

- [x] 2.1 Add pre-request static capability detection (`modelSupportsTemperature` and `prepareRequest`) in `internal/llm/` that unconditionally omits `temperature` for `gpt-5*`, `gpt-6*` (including `gpt-6-luna`), `o1*`, `o3*`, and `o4*` (with or without vendor prefix such as `openai/`), combined with the in-memory `noTemperature`/`noReasoning` fallback caches (no DB persistence).
- [x] 2.2 Wire `prepareRequest` into both `postChat` (`internal/llm/llm.go`) and `StartChatStream` (`internal/llm/chat.go`), removing duplicated temperature fallback logic.
- [x] 2.3 Downgrade reactive temperature-fallback discovery logs from `slog.Warn` to `slog.Info` in `internal/llm/llm.go` and `internal/llm/chat.go`.
- [x] 2.4 Add unit tests in `internal/llm/llm_test.go` verifying: `gpt-6-luna`, `openai/gpt-6-luna`, `gpt-5`, `o3-mini` omit `temperature` on the very first request across `Normalize`, `Summarize`, `Translate`, `Enrich`, and `StartChatStream`; standard models still send `temperature`; uncataloged models fall back once without `WARN` and cache the capability.

## 3. Optional Android Parity

- [x] 3.1 Mirror `modelSupportsTemperature` pre-check in `android/app/src/main/kotlin/ru/tinyops/deepreader/data/local/ChatCompletionsClient.kt` and add unit tests.
- [x] 3.2 Mirror conservative phrase/sentence recovery helpers in `android/core/src/main/kotlin/ru/tinyops/deepreader/core/enrich/EnrichmentSanitizer.kt` and add `:core` unit tests.

## 4. Verification & Docs

- [x] 4.1 Run `just test-backend` and `just lint-backend` (and `just test-android` / `just lint-android` if section 3 is included).
- [x] 4.2 Update `docs/architecture/backend.md` if model capability or enrichment sanitization notes need alignment with the new behavior.
