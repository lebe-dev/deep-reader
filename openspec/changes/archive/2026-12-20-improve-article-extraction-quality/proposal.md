# Proposal

## Why

Some web pages are extracted into unreadable navigation dumps or glued-together text instead of the actual article body. Inspecting `https://www.mirf.ru/book/ivan-belov-interview` in the synced Android database showed that only 2,883 characters of the site's `<header>` mega-menu were stored (truncated mid-word at `Как Грант М`, with glued link labels like `КнигиКиноСериалыИгры...` and zero interview prose), even though the page's real article body is over 50 KB and local `go-readability` extracts it cleanly. This reflects general gaps in both the backend and Android extraction pipelines: the `markdown.new` -> Readability chain accepts any non-empty HTTP 200 response without checking extraction quality, adjacent inline links are concatenated without whitespace during text conversion, and `markdown.new` conversion metadata is not logged for diagnosis.

## What Changes

- Add deterministic extraction-quality checks in the `markdown.new` -> Readability chain on both backend (`internal/markdown`) and Android (`ExtractorChain`) so degraded primary results (mega-menu/navigation dumps, link-dominated text without prose sentences, or severely truncated output) trigger a fallback to local Readability (and keep whichever result is substantially better when both are available).
- Refund the `markdown.new` budget unit when a primary result is rejected by the quality gate and falls back to Readability, matching the existing failure-refund behavior.
- Preserve word boundaries between adjacent inline links during Markdown-to-text conversion (`internal/markdown/text.go` and `android/core/.../MarkdownCleaner.kt`) and between adjacent inline elements in Android's `ReadabilityExtractor.kt` so consecutive menu, tag, breadcrumb, or card links are never glued into fused tokens.
- Log the `markdown.new` conversion method, raw Markdown byte length, cleaned text length, and fallback reason on backend and Android to make future extraction issues diagnosable without inspecting stored databases.
- Add unit tests covering degraded primary responses, quality-gate fallback and budget refunding, adjacent link separation, and the `mirf.ru`-style mega-menu / truncated fragment fixtures on both Go and Kotlin.

## Capabilities

### New Capabilities
- `article-extraction-quality`: Deterministic quality gating and fallback selection for web article extraction (`markdown.new` -> Readability), whitespace preservation across adjacent inline links/elements, and extraction diagnostics across backend and Android.

### Modified Capabilities

## Impact

- Backend: `internal/markdown/markdown.go`, `internal/markdown/chain.go`, `internal/markdown/text.go`, plus a small quality-check helper and tests in `internal/markdown/`.
- Android: `android/core/src/main/kotlin/ru/tinyops/deepreader/core/markdown/MarkdownCleaner.kt`, `android/app/src/main/kotlin/ru/tinyops/deepreader/data/local/MarkdownNewExtractor.kt`, `android/app/src/main/kotlin/ru/tinyops/deepreader/data/local/ExtractorChain.kt`, `android/app/src/main/kotlin/ru/tinyops/deepreader/data/local/ReadabilityExtractor.kt`, plus a shared quality helper in `android/core` and unit tests.
- No database schema changes, no HTTP API contract changes, and no frontend bundle changes (the web reader displays the improved text synced from the server).
- Single-binary deployment is unchanged; the fix lives inside the embedded Go backend and the standalone Android client.
