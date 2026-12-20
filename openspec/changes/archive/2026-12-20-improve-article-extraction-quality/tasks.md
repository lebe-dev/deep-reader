# Tasks

## 1. Backend Extraction Quality and Link Spacing

- [x] 1.1 Update `internal/markdown/text.go` so adjacent inline and reference links (`](...)[`, `][...][`) preserve a single space between non-empty labels without adding space before trailing punctuation or from empty links, and verify with unit tests in `internal/markdown/text_test.go`.
- [x] 1.2 Add deterministic extraction-quality evaluation (`evaluateQuality`) in `internal/markdown/quality.go` covering link density, sentence punctuation density, glued-link density, and trailing truncation, plus unit tests with normal prose, mega-menu dump, and truncated fragment fixtures.
- [x] 1.3 Wire the quality gate, fallback selection, budget refunding (refund only when Readability beats the rejected primary), and structured diagnostic logging (`method`, `raw_bytes`, `text_bytes`, `reason`, `primary_words`, `fallback_words`, `chosen`) into `internal/markdown/markdown.go` and `internal/markdown/chain.go`, and verify with unit tests covering acceptance, fallback+refund, and fallback-error degradation (`just test-backend` and `just lint-backend`).

## 2. Android Extraction Quality and Link Spacing

- [x] 2.1 Update `android/core/src/main/kotlin/ru/tinyops/deepreader/core/markdown/MarkdownCleaner.kt` to preserve a single space between adjacent non-empty Markdown links without adding space before punctuation or from empty links, and verify with unit tests in `MarkdownCleanerTest.kt`.
- [x] 2.2 Add shared extraction-quality evaluation in `android/core` matching the backend thresholds and rules, and verify with mirrored unit test fixtures (normal prose, mega-menu dump, truncated fragment).
- [x] 2.3 Update `android/app/src/main/kotlin/ru/tinyops/deepreader/data/local/MarkdownNewExtractor.kt`, `ExtractorChain.kt`, and `ReadabilityExtractor.kt` to pass quality metrics into the chain, run Readability fallback with budget refunding on rejection, log conversion metadata and fallback decisions, and preserve word boundaries between adjacent inline HTML elements; verify with unit tests (`just test-android` and `just lint-android`).

## 3. Documentation and Verification

- [x] 3.1 Update `docs/architecture/data-flows.md` to briefly reflect the quality-gate fallback in the server and on-device extraction flows, ensuring straight quotes and plain hyphens.
- [ ] 3.2 Run `just test` and `just lint` across the repository and confirm all checks pass.
