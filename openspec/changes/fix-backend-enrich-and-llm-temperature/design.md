# Design: Backend Enrichment Sanitization and Model Temperature Capabilities

## Context

The Go backend follows Clean Architecture with ports in `internal/ports`, shared domain types in `internal/model`, enrichment use-case orchestration in `internal/enrich`, and the OpenAI-compatible HTTP adapter in `internal/llm`. Logging goes through `slog` wrapped by `obs.NewSentryHandler` (`cmd/server/main.go`), which forwards `WARN` and `ERROR` records to Sentry.

Current defects observed in the codebase:
- In `internal/enrich/enrich.go` (`L899-L902`, `L381-L384`, `L1044-L1141`): `sanitizeEnrichment` drops both expected known-vocabulary matches and genuinely invalid annotations, and `droppedCount` computes only `len(original) - len(clean)`. Every known-vocabulary filter hit emits `log.Warn("enrich: chunk dropped invalid annotations", ...)` with no reason or kept-count details. Echoed words without a glossary fallback also log an extra `WARN` (`L1073`). Meanwhile, chunk-relative 0-based indices on non-first chunks (`span.Start > 0`), slight phrase index drift, empty `Phrase.Text`, and exclusive sentence `EndIndex == len(tokens)` are not recovered.
- In `internal/llm/llm.go` (`L42-L51`, `L659`, `L766`, `L841`, `L865`, `L937-L976`, `L1135-L1170`) and `internal/llm/chat.go` (`L60-L76`): every completion path attaches a non-default `temperature` (`0` in `Normalize`, `0.2` in `Summarize`/`Translate`/`complete`, `0.3` in `StartChatStream`). Only an in-memory `noTemperature` `sync.Map` skips `temperature`, so every restart incurs a failed HTTP 400 round-trip and a `slog.Warn` (Sentry `beqdtr`) for fixed-temperature models like `gpt-6-luna`.

## Goals / Non-Goals

**Goals**
- Keep all valid and safely recoverable annotations in a chunk without silently corrupting token indices.
- Distinguish expected known-vocabulary post-filtering from invalid annotation rejections in both counts and logs.
- Emit structured diagnostics (kept counts, filtered-known counts, and dropped counts by reason) and only emit `WARN` on meaningful quality loss.
- Omit `temperature` before the first HTTP request for known fixed-temperature model families, without adding unnecessary cross-layer coupling.
- Unify capability handling across non-streaming (`postChat`) and streaming (`StartChatStream`) paths in `internal/llm`.

**Non-Goals**
- Changing the enrichment JSON wire schema (`model.Enrichment`) or prompt format.
- Replacing the reactive `isTemperatureUnsupported` fallback (it stays as a safety net for unknown future models).
- Introducing external model-catalog network calls or hardcoding provider-specific SDKs.

## Decisions

### 1. Structured Sanitization Report (`internal/enrich`)

Replace the single `droppedCount` integer check with a pure `sanitizeReport` returned alongside the sanitized `model.Enrichment`:

```go
type sanitizeReport struct {
    // Expected post-filter removals (never treated as errors/warnings).
    KnownWordsFiltered   int
    KnownPhrasesFiltered int

    // Safe recoveries applied before validation.
    RebasedChunkOffsets int
    RealignedPhrases    int
    BackfilledPhraseTxt int
    ClampedSentenceEnds int
    RecoveredFromGloss  int

    // Invalid drops by reason.
    OutOfRange         int
    OutsideSpan        int
    InvertedRange      int
    EmptyTranslation   int
    EchoedSource       int
    PhraseTextMismatch int

    // Surviving counts.
    KeptWords     int
    KeptPhrases   int
    KeptSentences int
}
```

- `InvalidDropped()` returns the sum of invalid-drop fields only (excluding `KnownWordsFiltered` and `KnownPhrasesFiltered`).
- Pass the active `spans []model.Span` into `sanitizeEnrichment` (empty slice means full-article bounds `[0, len(tokens))`). This preserves clean inward-only dependencies within `internal/enrich`.

### 2. Conservative Annotation Recovery Rules (`internal/enrich`)

All recovery steps are pure, deterministic, and fail closed (if recovery cannot verify an exact match, the annotation is dropped):

1. **0-based chunk-relative index rebasing** (single-span chunk mode when `span.Start > 0`):
   - Trigger only when all returned annotations lie inside `[0, spanLen]` AND none lie inside `[span.Start, span.End]`, AND at least one verifiable anchor confirms the shift (for example, shifting phrases by `+span.Start` increases exact `normalizePhraseText` matches against `tokens`, or shifted words match `dw.Lemma`/surface form better than unshifted indices).
   - When confirmed, shift word, phrase, and sentence indices by `+span.Start` and increment `RebasedChunkOffsets`.
2. **Phrase realignment and text backfill**:
   - If `ph.Text` is blank, `[ph.StartIndex, ph.EndIndex]` is within valid bounds/span, and length is `1..6` tokens, populate `ph.Text = joinTokenText(tokens, ph.StartIndex, ph.EndIndex)` and increment `BackfilledPhraseTxt`.
   - If `ph.Text` is non-empty and `normalizePhraseText(ph.Text) != want`, tokenize `ph.Text` into normalized words (length `k` in `1..8`) and search for an exact contiguous normalized token match within `[max(minBound, ph.StartIndex-3), min(maxBound, ph.EndIndex+3)]`. If a single unique match exists, update `StartIndex`/`EndIndex` and increment `RealignedPhrases`; otherwise drop and increment `PhraseTextMismatch`.
3. **Exclusive sentence end clamp**:
   - If `s.StartIndex >= 0 && s.StartIndex < tokenCount && s.EndIndex == tokenCount` (or `s.EndIndex == span.End + 1` in single-span mode when `s.StartIndex <= span.End`), clamp `s.EndIndex` by `-1` and increment `ClampedSentenceEnds`.
4. **Glossary echo recovery**:
   - Keep existing `glossaryDefinitionFor` recovery, counting `RecoveredFromGloss` instead of logging a per-word `WARN`. Drop unrecoverable echoes into `EchoedSource` (counted once in the chunk summary instead of emitting two separate `WARN` records).

### 3. Chunk Logging Severity (`internal/enrich`)

- If `report.InvalidDropped() == 0`: log nothing extra at `WARN` (optionally include `known_filtered` and `recovered` fields in the existing `enrich: chunk done` `INFO` log).
- If `report.InvalidDropped() > 0`:
  - Emit structured fields: `chunk`, `of`, `invalid_dropped`, `known_filtered`, `kept_words`, `kept_phrases`, `kept_sentences`, `out_of_range`, `outside_span`, `inverted_range`, `empty_translation`, `echoed_source`, `phrase_text_mismatch`, `rebased`, `realigned_phrases`.
  - Log at `WARN` only when the chunk suffered severe loss (`report.KeptSentences == 0` when the chunk had tokens and input sentences or total invalid drops exceed kept annotations); otherwise log at `INFO`. This keeps Sentry focused on actionable degradation while preserving full structured logs for debugging.

### 4. Pre-Request Temperature Capability Resolution (`internal/llm`)

Keep provider/model quirks encapsulated inside the `internal/llm` adapter (matching Clean Architecture boundaries):

- Add a pure helper `modelSupportsTemperature(modelID string) bool` in `internal/llm/capabilities.go` (or `internal/llm/llm.go`):
  - Normalize `modelID`: `strings.ToLower(strings.TrimSpace(modelID))`, then take the substring after the last `/` (so `openai/gpt-6-luna` and `gpt-6-luna` normalize identically).
  - Unconditionally return `false` for fixed-temperature model families:
    - OpenAI reasoning families: `o1`, `o1-*`, `o3`, `o3-*`, `o4`, `o4-*` (boundary-checked so unrelated names like `o10` or words containing `o3` are not false positives).
    - `gpt-5` / `gpt-5-*` and `gpt-6` / `gpt-6-*` (including `gpt-6-luna`).
- Add a shared `Client.prepareRequest(cn conn, req *chatRequest)` method used by both `postChat` (`internal/llm/llm.go`) and `StartChatStream` (`internal/llm/chat.go`):
  - Applies `reasoningEffort` (unless `reasoningUnsupported(cn, req.Model)`).
  - Clears `req.Temperature = nil` before sending if `!modelSupportsTemperature(req.Model)` OR `c.temperatureUnsupported(cn, req.Model)`.
- Keep the reactive `isTemperatureUnsupported(err)` retry and in-memory `markTemperatureUnsupported(cn, req.Model)` cache (no SQLite persistence) as a fallback for uncataloged models, changing its log level from `slog.Warn` to `slog.Info`.
- Apply the same pure `modelSupportsTemperature` rule in Android `ChatCompletionsClient.kt` (`chat` and `streamWithFieldRetries`).

## Risks / Trade-offs

- **Heuristic false positives on model names**: A future `gpt-5*`/`gpt-6*` variant might accept `temperature`, in which case omitting `temperature` simply lets the provider apply its default value without risking HTTP 400 rejections.
- **0-based chunk rebasing false positive**: Rebasing is guarded by requiring zero indices in `[span.Start, span.End]`, all indices in `[0, spanLen]`, and positive text/lemma verification after shifting, preventing accidental shifts on legitimately out-of-span model hallucinations.
- **No persistence across restarts for unknown custom models**: Unknown model names outside the known families will perform one silent discovery retry (`slog.Info`, no Sentry alert) per server boot, keeping SQLite schema and provider profiles unchanged.
