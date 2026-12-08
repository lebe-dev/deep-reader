# Proposal: Fix Enrichment Sanitization and Model Temperature Capability Handling

## Why

Two high-priority backend issues are generating excessive Sentry noise, wasted provider round-trips, and avoidable annotation drops during article enrichment:

1. **Bug #4098 (Sentry `00000e`, 212 events)**: `enrich: chunk dropped invalid annotations` fires at `WARN` level (forwarded to Sentry by `internal/obs`) on normal enrichment chunks. Two distinct defects cause this:
   - `droppedCount` in `internal/enrich/enrich.go` subtracts `len(clean)` from `len(original)`, so expected known-vocabulary post-filter removals are counted as invalid annotations and logged as `WARN`.
   - `sanitizeEnrichment` provides no structured reason/kept breakdown and rejects recoverable annotations (such as phrases with slight index drift or blank `text`, exclusive end-index off-by-one, or non-first chunks where the model returns 0-based chunk-relative token indices instead of full-article indices).
2. **Bug #3485 (Sentry `beqdtr`)**: Models that reject custom `temperature` values (such as `gpt-6-luna` rejecting `temperature=0` with HTTP `400 unsupported_value`) fail on their first request after every server restart. `internal/llm` relies solely on a cold in-memory `noTemperature` map (`sync.Map`) with no pre-request model capability check, causing an extra failed request and a Sentry `WARN` on every process start.

## What Changes

- **Enrichment sanitization & observability (`internal/enrich`, optional Android `:core` parity)**:
  - Separate expected vocabulary post-filtering (`filteredKnownWords`, `filteredKnownPhrases`) from invalid annotation rejections in `sanitizeEnrichment` so known-word filtering never triggers invalid-annotation warnings.
  - Add conservative, deterministic recovery before dropping annotations:
    - Detect and rebase 0-based chunk-relative token indices when `span.Start > 0` and indices match the chunk after offsetting.
    - Realign drifted phrase `[StartIndex, EndIndex]` within a small local window when `Phrase.Text` matches an exact token sequence in the chunk, and backfill blank `Phrase.Text` for valid short ranges.
    - Clamp exclusive sentence `EndIndex == len(tokens)` off-by-one when the sentence ends at the last token.
  - Validate chunk annotations against the requested chunk span (in addition to article bounds) and emit structured counts by kind, reason, kept, and filtered-known. Reserve `WARN` for severe loss (for example, zero kept sentences on a non-empty chunk) and log minor/recoverable drops at `INFO`.
  - Keep Android's `EnrichmentSanitizer.kt` aligned on deterministic recovery rules where applicable.
- **Model temperature capability detection (`internal/llm`, optional Android `ChatCompletionsClient.kt` parity)**:
  - Add a static pre-request model capability predicate in `internal/llm` (`modelSupportsTemperature(modelID)`) that strips optional vendor prefixes (such as `openai/`) and unconditionally omits `temperature` up front for fixed-temperature model families (`o1`, `o3`, `o4`, `gpt-5*`, `gpt-6*`).
  - Unify pre-request capability application between `postChat` (`internal/llm/llm.go`) and `StartChatStream` (`internal/llm/chat.go`).
  - Keep the reactive `isTemperatureUnsupported` + in-memory `noTemperature` cache (no DB persistence) as a fallback for unknown models, and downgrade its one-time discovery log from `slog.Warn` to `slog.Info` so expected capability negotiation does not page Sentry.
  - Mirror the pre-request capability predicate in Android's `ChatCompletionsClient.kt`.

## Capabilities

### New Capabilities

- `enrichment-sanitization`: Deterministic annotation validation, conservative recovery, separation of expected vocabulary filtering from invalid drops, and structured chunk-level diagnostics.
- `model-temperature-capabilities`: Pre-request per-model `temperature` capability resolution, unified completion/stream handling, and non-paging reactive fallback.

### Modified Capabilities

- None (no existing main specs under `openspec/specs/` are modified by this proposal).

## Impact

- **Backend**: `internal/enrich/enrich.go`, `internal/enrich/enrich_test.go`, `internal/llm/llm.go`, `internal/llm/chat.go`, `internal/llm/llm_test.go`.
- **Android (optional parity)**: `android/core/src/main/kotlin/ru/tinyops/deepreader/core/enrich/EnrichmentSanitizer.kt`, `android/app/src/main/kotlin/ru/tinyops/deepreader/data/local/ChatCompletionsClient.kt` and their unit tests.
- **Architecture boundaries**: No changes to `internal/ports`, `internal/model` wire contracts, HTTP APIs, or SQLite schema.
- **Observability**: Eliminates routine Sentry warning spam from known-vocab filtering and fixed-temperature model discovery while surfacing actionable structured diagnostics when real chunk degradation happens.
