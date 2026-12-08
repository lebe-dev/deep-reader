# Proposal: Fix Web Token Modal Overflow, Reader Click Lag, and Popover Lifecycle

## Why

Three web UX defects degrade daily reading and settings workflows:

1. **Bug #4113 (low, web)**: In Settings > API, the "Token created" one-time secret reveal dialog (`ApiSettings.svelte`) stretches wider than the modal when displaying a 59-character unbreakable API token (`dr_<12>_<43>`), pushing the Copy button outside the modal boundary.
2. **Bug #4106 (low, web)**: Clicking articles, word tooltips, and controls exhibits noticeable UI lag:
   - Clicking a single word in `TokenRenderer.svelte` invalidates reactive state (`highlightedWordIndex`, `highlightedPhraseRange`, `activeIndex`/`rovingIndex`, `describedIndex`) bound to every token `<span>` in the article, triggering O(N) re-evaluation across thousands of spans.
   - Immediately after the first tap on a word, `captureLookup` calls `refreshVocab()`, which replaces `vocabStore.entries`, triggers an $O(N \times |\text{phrases}|)$ `buildOverlayIndices` scan, re-runs `tailwind-merge` (`cn()`) on every token in `baseTokenClass`, and re-invokes `openWordPanel`.
   - Opening a Markdown article runs an $O(\text{blocks} \times N)$ token scan in `markdown-blocks.ts`, attaches 6-7 inline event listeners and an `IntersectionObserver` entry to every word span, and `sliceText`/`extractSentenceQuote` re-encode the entire article to UTF-8 on every phrase click, lookup capture, and context menu open.
   - Open popovers/menus run unthrottled scroll reflows (`getBoundingClientRect`), and `ArticleCard.svelte` mounts dialog trees per card.
3. **Bug #4105 (low, web; Android audited and confirmed unaffected)**: After clicking a translated word and closing the tooltip (via outside click or Escape), the word remains highlighted and later the tooltip re-opens on its own without user interaction. `WordPopover` calls `closeWordPopover()` in `article/[id]/+page.svelte`, clearing `wordContent` and `wordAnchor`, but `TokenRenderer` never clears its local `highlightedWordIndex`, `highlightedPhraseRange`, or `describedIndex`. When `vocabIndex` later updates (from the 60s periodic sync, foreground sync, or progress-triggered sync), `TokenRenderer`'s `$effect` sees non-null `describedIndex` and calls `openWordPanel()`, re-opening the closed tooltip. Android (`ReaderViewModel.kt`, `ReaderOverlays.kt`) already derives both popover and highlight from a single `interaction.selection` state cleared on every dismiss path and is not affected.

## What Changes

- **Token reveal dialog layout (`ApiSettings.svelte`)**:
  - Constrain the grid child and flex container inside the "Token created" dialog with `min-w-0`, wrap the token string with `break-all` (removing horizontal overflow), and keep the copy button fixed inside the modal with `shrink-0`. Apply matching `min-w-0` / `shrink-0` guards to the dialog title and MCP endpoint URL row.
- **Single-source-of-truth popover and highlight lifecycle (`TokenRenderer.svelte`, `article/[id]/+page.svelte`)**:
  - Drive active highlight and `aria-describedby` from the page's active `wordContent` state (or clear `TokenRenderer` highlight and `describedIndex` whenever `wordContent` becomes `null` on outside click, Escape, sheet/menu/chat open, or article switch).
  - Guard the `vocabIndex` refresh `$effect` so it only refreshes content while the popover is actually open.
- **Reader click, open, and control responsiveness (`TokenRenderer.svelte`, `markdown-blocks.ts`, `reader-utils.ts`, `vocab/overlay.ts`, `vocab/store.svelte.ts`, `WordPopover.svelte`, `SentenceMenu.svelte`, `ArticleCard.svelte`)**:
  - Apply transient `.token-active`, `tabindex="0"`, and `aria-describedby` imperatively on the 1-4 affected DOM elements via `tokenEls` instead of reactive bindings on all N spans.
  - Replace per-token `cn()` calls in `baseTokenClass` with precomputed static class constants and precompute `maxPhraseLen` once in `buildVocabIndex`.
  - Update `vocabStore` incrementally on local capture (avoiding full Dexie table scans on every word tap).
  - Replace linear `stokens`/`spans` scans in `markdown-blocks.ts` with monotonic cursor pointers ($O(N)$), delegate token pointer/keyboard events to `.reader-content`, sample `IntersectionObserver` checkpoints, memoize UTF-8/string offset mapping for `sliceText` and `extractSentenceQuote`, throttle popover/menu scroll reflows with `requestAnimationFrame` + passive listeners, and lift per-card dialogs out of `ArticleCard.svelte`.

## Capabilities

### New Capabilities

- `api-token-reveal-dialog`: Contained, wrapped token display with copy button always visible inside the modal across desktop and narrow viewports.
- `web-reader-popover-lifecycle`: Synchronized highlight and tooltip dismissal preventing stale highlights and spontaneous tooltip re-opening on background vocabulary syncs.
- `web-reader-performance`: Bounded O(1) per-click highlight updates, O(N) Markdown/overlay indexing, delegated token events, cached text slicing, and throttled popover reflows.

### Modified Capabilities

- None (no existing main specs under `openspec/specs/` are modified by this proposal).

## Impact

- **Frontend (`frontend/`)**:
  - `frontend/src/lib/components/settings/ApiSettings.svelte`
  - `frontend/src/routes/article/[id]/+page.svelte`
  - `frontend/src/lib/components/reader/TokenRenderer.svelte`
  - `frontend/src/lib/components/reader/WordPopover.svelte`
  - `frontend/src/lib/components/reader/SentenceMenu.svelte`
  - `frontend/src/lib/components/reader/reader-utils.ts`
  - `frontend/src/lib/components/reader/markdown-blocks.ts`
  - `frontend/src/lib/vocab/overlay.ts`
  - `frontend/src/lib/vocab/store.svelte.ts`
  - `frontend/src/lib/components/library/ArticleCard.svelte` and `frontend/src/routes/+page.svelte`
  - Corresponding Vitest unit tests.
- **iOS (CapacitorJS)**: Automatically inherits all fixes because iOS bundles the same `frontend/` build.
- **Android**: Audited (`ReaderViewModel.kt`, `ReaderScreen.kt`, `ReaderOverlays.kt`, `WordPopover.kt`); confirmed not affected by #4105. No Android code changes required.
- **Backend**: No backend changes required.
