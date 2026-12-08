# Web Reader Performance Specification

## ADDED Requirements

### Requirement: Bound per-click token DOM updates to O(1)

Clicking a word token in `TokenRenderer` SHALL update only the previously active and newly active token elements (1 to 4 spans for a word or phrase) rather than re-evaluating class, `tabindex`, or `aria-describedby` bindings across every token in the article.

#### Scenario: Clicking a word in a long article avoids O(N) template updates
- **WHEN** the user clicks an annotated word in an article with thousands of tokens
- **THEN** only the previous and current active token spans have their active highlight, `tabindex`, and `aria-describedby` attributes updated
- **AND** `tailwind-merge` (`cn()`) is not executed across the article's token list

### Requirement: Parse Markdown blocks and vocabulary overlays in linear time

Opening a Markdown article and computing vocabulary overlay matches SHALL scale linearly with token count rather than quadratically with block or phrase counts.

#### Scenario: Markdown parsing scales linearly with article length
- **WHEN** `buildMarkdownBlocks` parses a Markdown article or comment thread with hundreds of blocks and thousands of tokens
- **THEN** token and markdown-span cursors advance monotonically in O(N) time without rescanning from index 0 per block

#### Scenario: Vocabulary overlay matching avoids rescanning all phrase buckets per token
- **WHEN** `buildOverlayIndices` or `matchPhraseAt` runs over an article
- **THEN** the maximum phrase length is read from the precomputed `VocabIndex` rather than recomputed across all phrase buckets for every token

### Requirement: Avoid full-article UTF-8 re-encoding and excessive listeners on interaction

Reader interaction handlers SHALL use container-level event delegation, cached byte-to-UTF16 offset slicing, sampled progress observation, and frame-coalesced popover scroll reflows.

#### Scenario: Slicing phrases or context sentences reuses cached offset map
- **WHEN** `sliceText` or `extractSentenceQuote` is called during a phrase click, lookup capture, or sentence menu open
- **THEN** it slices `originalText` using a cached byte-to-string offset map rather than re-encoding the entire article with `TextEncoder`

#### Scenario: Scroll reflows in open popovers are passive and frame-coalesced
- **WHEN** the user scrolls while `WordPopover` or `SentenceMenu` is open
- **THEN** scroll listeners are registered with `passive: true` and position recalculation is coalesced via `requestAnimationFrame`
