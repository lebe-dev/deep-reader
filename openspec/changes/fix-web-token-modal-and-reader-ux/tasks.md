# Tasks: Fix Web Token Modal Overflow, Reader Click Lag, and Popover Lifecycle

## 1. Token Created Modal Layout (#4113)

- [x] 1.1 Update the reveal dialog in `frontend/src/lib/components/settings/ApiSettings.svelte` (`L491-L528`): add `break-words` on `Dialog.Title`, `min-w-0` on the content wrapper and token flex row, `min-w-0 flex-1 break-all font-mono` on `<code>` (removing `overflow-x-auto`), and `shrink-0` on the Copy `Button`.
- [x] 1.2 Add `min-w-0` and `shrink-0` guards on the MCP Endpoint URL row in `frontend/src/lib/components/settings/ApiSettings.svelte` (`L385-L401`).

## 2. Popover and Highlight Lifecycle (#4105)

- [x] 2.1 Pass `activePopover={wordContent}` from `frontend/src/routes/article/[id]/+page.svelte` into `TokenRenderer.svelte`, and call `closeWordPopover()` when switching articles in the `articleId` `$effect`.
- [x] 2.2 Refactor `TokenRenderer.svelte` so active highlight range and `describedIndex` derive from `activePopover` (clearing immediately when `activePopover` becomes `null` on outside click, Escape, sheet/menu/chat open, or navigation).
- [x] 2.3 Guard the `vocabIndex` refresh `$effect` in `TokenRenderer.svelte` so it only re-resolves when `activePopover !== null` and only emits `onWordClick` when the resolved content actually changed (preventing spontaneous tooltip re-opens on background syncs).
- [x] 2.4 Add Vitest tests verifying: dismissing `WordPopover` via outside click or Escape clears highlight and `describedIndex`; a subsequent `vocabIndex` change does NOT re-open the tooltip; an open pending-translation popover still updates live when the translation arrives.

## 3. Reader & UI Click Performance (#4106)

- [x] 3.1 Replace per-token reactive highlight/roving-tabindex/`aria-describedby` bindings in `TokenRenderer.svelte` with O(1) imperative DOM updates (`data-active="true"`, `tabindex`, `aria-describedby`) on only the previous and next affected spans, styled via `:global(.token[data-active='true'])`.
- [x] 3.2 Replace `cn(...)` inside `baseTokenClass` (`TokenRenderer.svelte`) with precomputed static class constants so `tailwind-merge` never runs per token.
- [x] 3.3 Precompute `maxPhraseLen` in `buildVocabIndex` (`frontend/src/lib/vocab/overlay.ts`) and remove the per-token phrase-bucket scan in `matchPhraseAt`; update `vocab/store.svelte.ts` / `article/[id]/+page.svelte` so local passive taps do not trigger redundant full-Dexie reloads and full-article class rebuilds when the tapped word is already annotated.
- [x] 3.4 Convert `appendRange` and `appendEmphasized` in `frontend/src/lib/components/reader/markdown-blocks.ts` from index-0 linear loops to monotonic cursor scans (O(N)), and add a regression/perf unit test.
- [x] 3.5 Migrate per-token pointer, touch, keyboard, and focus listeners in `TokenRenderer.svelte` to event delegation on `.reader-content`, and sample `IntersectionObserver` checkpoints (every ~20th token plus first/last) instead of observing every word span.
- [x] 3.6 Memoize `buildByteToStrMap` in `frontend/src/lib/components/reader/reader-utils.ts` and use it in `sliceText` and `extractSentenceQuote` to eliminate repeated `new TextEncoder().encode(originalText)` calls.
- [x] 3.7 Update scroll listeners in `WordPopover.svelte` and `SentenceMenu.svelte` to `{ capture: true, passive: true }` with `requestAnimationFrame` coalescing.
- [x] 3.8 Lift per-card `DeleteDialog`, `RawResponseDialog`, and summary `Dialog.Root` out of `ArticleCard.svelte` into `frontend/src/routes/+page.svelte`.

## 4. Verification

- [x] 4.1 Run `just test-frontend` and `just lint-frontend` (`svelte-check`, `eslint`, `prettier`, `vitest run`).
- [x] 4.2 Verify all 3 bugs manually in desktop and narrow mobile viewports (and confirm no regressions in keyboard navigation, touch long-press, phrase selection, and scroll restore).
