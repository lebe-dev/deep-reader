# Design

## Context

Both the Go backend (`internal/markdown`, `internal/extract`) and the Android standalone client (`android/app/.../data/local`, `android/core/.../core/markdown`) share the same web extraction design:

1. Call `markdown.new` with `method: "auto"` and `retain_images: false`.
2. Strip Markdown to plain text via `markdownToText` (`internal/markdown/text.go` / `MarkdownCleaner.kt`).
3. Only fall back to local Readability (`go-readability/v2` / `Readability4J`) on HTTP/network errors, `success: false`, or empty cleaned text.

See `proposal.md` (Why) for the `https://www.mirf.ru/book/ivan-belov-interview` failure: the synced article stored 2,883 chars (5,129 bytes) of glued `<header>` mega-menu links ending mid-word (`Как Грант М`), while the actual page has a 53 KB interview body extracted cleanly by `go-readability`.

## Goals / Non-Goals

**Goals:**
- Catch degraded `markdown.new` outputs deterministically (no extra model calls, no external dependencies) on both backend and Android.
- Preserve word boundaries between adjacent inline links in Markdown-to-text conversion and between adjacent inline elements in Android Readability HTML-to-text conversion.
- Keep `internal/markdown` and `android/core` heuristics aligned with shared test fixtures.
- Add structured diagnostic logging for conversion method, sizes, and fallback decisions.

**Non-Goals:**
- Changing the stored `content_format` from `plain` to `markdown` for `markdown.new` articles (that affects enrichment, tokenization, publishing, and both readers and deserves its own proposal if wanted).
- Adding site-specific scraping rules for `mirf.ru`.
- Changing the enrichment prompt or non-English article handling (the `mirf.ru` article is in Russian, which separately yields 0.0 enrichment coverage under the English-learning prompt).
- Changing the HTTP API, database schema, or frontend UI.

## Decisions

### Decision 1: Deterministic quality gate in the chain (primary -> evaluate -> fallback)

Run a lightweight quality check on the primary result right after `markdown.new` returns a non-empty `ExtractResult`:

- Compute metrics on BOTH the raw Markdown (before stripping links) and the cleaned plain text:
  - `linkLabelChars / visibleChars`: high link density (> 0.55) with low prose sentence density indicates navigation/menu/index chrome.
  - `sentenceCount` and `avgWordsPerSentence` (counting `.`, `!`, `?` followed by whitespace or end-of-line): menu dumps have almost no terminating sentence punctuation across many lines/words.
  - `trailingTruncation`: non-empty text that does not end with sentence-ending or closing punctuation (`"."`, `"!"`, `"?"`, `"\""`, `")"`, `"]"`, `">"`, etc.) combined with short length relative to a Readability fallback.
  - `gluedLinkCount`: count of `](...)[` occurrences in the raw Markdown; high density on a short response is a strong mega-menu signal.
- Only trigger the Readability fallback when the primary result is **suspect** (fails at least one heuristic). Normal prose articles pay zero extra latency or network cost.
- When fallback runs and succeeds:
  - Pick Readability if Readability has substantially more prose (`readabilityWordCount >= 1.5 * primaryWordCount` or Readability passes the prose check while primary fails it).
  - Refund the reserved `markdown.new` budget unit ONLY when Readability is chosen over the rejected primary.
- When fallback fails (network error, SSRF block, unparseable), keep the primary result rather than failing ingestion.

**Alternatives considered:**
- Always run both `markdown.new` and Readability in parallel and compare: rejected because it doubles outbound requests, slows down every normal article, and hits origin servers unnecessarily.
- Rely on the normalization pass to remove mega-menus: rejected because the normalization pass cannot recover an article body that `markdown.new` never returned (and its fail-open guard keeps the menu when over half the text is chrome).
- Switch primary default from `markdown.new` to Readability: rejected because `markdown.new` works well for JS-rendered and complex sites that local Readability misses.

### Decision 2: Carry raw Markdown metrics cleanly without breaking `ports.Extractor`

In Go, `ports.ExtractResult` already stores the raw Markdown in `HTML` and the cleaned prose in `Text`. `Chain.Extract` can pass `result.HTML` and `result.Text` directly into a package-local `evaluateQuality(rawMarkdown, cleanText string) qualityReport` helper with no interface change to `ports.Extractor`.

On Android, `ExtractedArticle` does not currently carry raw Markdown. Pass a small `MarkdownExtractResult(article: ExtractedArticle, quality: ExtractionQuality)` internally between `MarkdownNewExtractor` and `ExtractorChain` (keeping the public `LocalExtractor.extract(url): ExtractedArticle` contract unchanged).

### Decision 3: Preserve whitespace between adjacent inline links and elements

- In `internal/markdown/text.go` (`inlineClean`) and `android/core/.../MarkdownCleaner.kt` (`cleanInline`):
  - Before replacing inline links/reference links, insert a single space between `](...)[` (and `][...][`) boundaries when the preceding link has non-empty label text and the following link has non-empty label text. Wait: ensure empty links like `[](url)` do not introduce leading/double spaces, and collapse repeated horizontal spaces created on the line (preserving leading indentation/line breaks).
  - Note that trailing punctuation directly after a link (`[Word](/url),`) has no `[` after `)`, so it stays attached.
- In `android/app/.../ReadabilityExtractor.kt` (`appendText`):
  - When appending a non-blank `TextNode` after a non-blank inline run without trailing whitespace, insert a single space unless the new text starts with closing/sentence punctuation (`,`, `.`, `;`, `:`, `!`, `?`, `)`, `]`, `}`).

**Alternatives considered:**
- Replace `inlineLinkRe` with `" $1 "` unconditionally: rejected because it inserts stray spaces before commas/periods and inside parentheses.

### Decision 4: Minimal diagnostic logging

- Go (`internal/markdown/markdown.go` and `chain.go`):
  - Include `method`, `raw_bytes`, `text_bytes`, and `link_count` in the `markdown: response received` / `extracted via markdown.new` log records.
  - On quality-gate rejection, log `slog.Warn` with `url`, `reason`, `primary_words`, `fallback_words`, and `chosen`.
- Android (`MarkdownNewExtractor.kt` and `ExtractorChain.kt`):
  - Include `method`, `raw_bytes`, `text_bytes` in debug logs and log the quality-gate reason/selection when fallback triggers, matching backend fields without logging article bodies.

## Risks / Trade-offs

- [False-positive quality check on valid short link-heavy articles (e.g., changelogs, link digests)] -> Mitigation: Fallback only compares against Readability and keeps the primary result unless Readability produces clearly stronger prose (`>= 1.5x` words or passes prose checks while primary does not).
- [Extra origin request when a suspect article triggers Readability] -> Mitigation: Only suspect primary results invoke Readability, and `markdown.new` already ran as primary; normal prose articles incur zero extra requests.
- [Slight divergence between Go and Kotlin heuristics] -> Mitigation: Keep the threshold constants and decision rules identical and mirror the same unit-test fixtures (normal prose, `mirf.ru` mega-menu, truncated fragment, adjacent links, punctuation after link) in both suites.
