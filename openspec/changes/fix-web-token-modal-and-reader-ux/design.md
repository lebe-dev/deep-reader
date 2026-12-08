# Design: Web Token Modal Layout, Reader Popover Lifecycle, and Click Performance

## Context

The web client (and Capacitor iOS shell) is a SvelteKit 2 + Svelte 5 runes SPA using Tailwind CSS v4, shadcn-svelte (`bits-ui`), and Dexie (IndexedDB). Because `TokenRenderer.svelte` and `article/[id]/+page.svelte` own both the popover lifecycle (#4105) and the main click-path bottlenecks (#4106), designing them together ensures a single coherent state and DOM update model.

### Android Audit Summary for #4105

Inspection of Android's native Compose reader confirms it does **not** share web bug #4105:
- `ReaderViewModel.kt` (`L230-L243`, `L389-L403`, `L811-L832`) holds `interaction.selection: TokenSelection?` as the single source of truth.
- `buildOverlays` derives both `popover` and `highlight` directly from `interaction.selection` (`popover?.highlight() ?: phraseAnchor?.let { ... }`).
- Every dismiss path - scroll (`ReaderScreen.kt:172-174`), empty tap (`ReaderScreen.kt:199`), plain-token tap (`ReaderViewModel.kt:367-369`), chat open (`ReaderScreen.kt:226`), and back button (`ReaderOverlays.kt:99-101`) - sets `selection = null`.
- Subsequent `vocabIndex` emissions while `selection == null` produce `popover = null` and `highlight = null`, so highlights never linger and popovers never re-open.

## Goals / Non-Goals

**Goals**
- Keep the full created API token readable, selectable, and wrapped inside the "Token created" dialog with the copy button always inside modal bounds.
- Make web reader highlight and tooltip visibility share a single lifecycle so closing a tooltip immediately clears the highlight and prevents any future sync/vocab update from re-opening it.
- Eliminate O(N) per-click reactive work, `tailwind-merge` calls on vocab updates, quadratic Markdown parsing, full-article UTF-8 re-encoding on clicks, and excessive per-token DOM listeners / observer entries.

**Non-Goals**
- Virtualizing the web article DOM (keeping normal document flow preserves browser find-in-page, accessibility, and scroll restoration).
- Changing backend APIs, IndexedDB schema, or Android code.

## Decisions

### 1. Token Created Modal Wrapping Fix (#4113)

In `frontend/src/lib/components/ui/dialog/dialog-content.svelte` (`L31`), `Dialog.Content` uses CSS Grid (`grid max-w-[calc(100%-2rem)] ... sm:max-w-md w-full`). A grid item defaults to `min-width: auto`, so an unbreakable 59-char token (`dr_<12>_<43>` from `internal/auth/api_token.go`) expands the track past `max-w-md`.

In `frontend/src/lib/components/settings/ApiSettings.svelte` (`L491-L528`):
- Add `break-words` to `<Dialog.Title>` (`L493`).
- Add `min-w-0` to `<div class="min-w-0 space-y-3 py-2">` (`L500`) so the grid child respects the dialog's `max-w-md` width.
- Change the token row (`L509`) to `<div class="flex min-w-0 items-start gap-2">`.
- Change `<code>` (`L511`) to `class="bg-muted min-w-0 flex-1 break-all rounded-md border px-3 py-2 font-mono text-xs select-all"` (removes `overflow-x-auto` so the full secret wraps cleanly inside the modal).
- Add `class="shrink-0"` to the copy `<Button>` (`L515`).
- Apply `min-w-0` on `<code>` and `shrink-0` on `<Button>` in the MCP Endpoint URL row (`L385-L401`) for consistency.

### 2. Single-Source-of-Truth Popover & Highlight State (#4105)

Remove split ownership between `article/[id]/+page.svelte` (`wordContent`, `wordAnchor`) and `TokenRenderer.svelte` (`highlightedWordIndex`, `highlightedPhraseRange`, `describedIndex`):
- Pass `activePopover={wordContent}` from `article/[id]/+page.svelte` into `TokenRenderer.svelte`.
- Derive the active highlight range and `describedIndex` inside `TokenRenderer.svelte` directly from `activePopover`:
  - When `activePopover === null`: highlight range is `null` and `describedIndex` is `null`.
  - When `activePopover.kind === 'phrase'`: highlight range is `[startIndex, endIndex]` and `describedIndex` is the clicked token index (tracked alongside `activePopover` or `startIndex`).
  - When `activePopover.kind === 'word'`: highlight range is `[tokenIndex, tokenIndex]` and `describedIndex` is `tokenIndex`.
- Update the `vocabIndex` refresh `$effect` (`TokenRenderer.svelte:523-531`) to check `activePopover !== null` (in addition to `describedIndex !== null`) before re-resolving and calling `onWordClick`. Furthermore, only call `onWordClick` if the resolved `PopoverContent` actually changed (e.g., pending translation filled in or `seenCount` updated), preventing redundant re-opens right after a tap's own `captureLookup`.
- Ensure `closeWordPopover()` in `article/[id]/+page.svelte` is invoked on article navigation (`$effect` on `articleId`) so switching articles never leaves a stale popover open.

### 3. Eliminating Click and Article-Open Lag (#4106)

#### 3a. O(1) Imperative DOM Highlight, Roving Tabindex, and `aria-describedby` (`TokenRenderer.svelte`)
- Remove `highlightedWordIndex`, `highlightedPhraseRange`, `rovingIndex`, and `describedIndex` reads from the per-token `{#snippet wordSpan}` template attributes (`L677-L691`).
- Use targeted `$effect`s that track only the previously active indices (1-4 elements in `tokenEls`) and toggle `.token-active` / `rounded`, `tabindex="0"` vs `"-1"`, and `aria-describedby` directly on the affected DOM nodes. Clicking a word touches at most ~8 DOM nodes instead of re-evaluating 2,000-10,000 reactive bindings.

#### 3b. Precomputed Static Token Classes & O(N) Overlay Matching (`TokenRenderer.svelte`, `vocab/overlay.ts`, `vocab/store.svelte.ts`)
- Replace `cn(...)` inside `baseTokenClass` (`TokenRenderer.svelte:175-205`) with 4 precomputed module-level string constants (`TOKEN_CLASS_PLAIN`, `TOKEN_CLASS_DIFFICULT`, `TOKEN_CLASS_PHRASE`, `TOKEN_CLASS_VOCAB`), eliminating all `tailwind-merge` execution across N tokens.
- Store `maxPhraseLen: number` on `VocabIndex` in `frontend/src/lib/vocab/overlay.ts` (computed once inside `buildVocabIndex`), removing the per-token `for (const bucket of index.phrases.values())` loop inside `matchPhraseAt` (`L122-L125`).
- In `vocab/store.svelte.ts`, add an incremental local update helper (used after `captureLookup` / `saveManualTerm`) or avoid replacing unchanged entries unnecessarily, and only rebuild `vocabSet` / `baseTokenClass` when an entry affecting the overlay is added/removed (e.g., a word already annotated in `difficultWordMap`/`phraseMap` does not need a full article class rebuild on tap).

#### 3c. O(N) Markdown Block Construction (`markdown-blocks.ts`)
- In `buildMarkdownBlocks` (`markdown-blocks.ts:304-441`), pass a shared monotonic pointer `{ tokenPos, spanPos }` (or binary search `lowerBound` on sorted `stokens`/`spans`) into `appendRange` and `appendEmphasized` instead of scanning from index `0` on every block. Complexity drops from $O(\text{blocks} \times N)$ to $O(N)$.

#### 3d. Event Delegation & Sampled `IntersectionObserver` (`TokenRenderer.svelte`)
- Move `onclick`, `onkeydown`, `onfocusin`, `oncontextmenu`, `ontouchstart`, `ontouchend`, and `ontouchmove` from individual `<span class="token">` nodes to the single `.reader-content` container using `closest('.token')` and `dataset.index`.
- Register only sampled checkpoint tokens (e.g., every 20th token plus the first and last token) in `IntersectionObserver` instead of every word span, keeping progress tracking accurate within ~20 words while cutting observer overhead by ~95%.

#### 3e. Cached UTF-8 Offset Slicing (`reader-utils.ts`)
- Cache `byteToStr` (via a `WeakMap` or single-entry last-`originalText` cache) inside `sliceText` and `extractSentenceQuote` (`reader-utils.ts:79-91`, `L295-L326`) so slicing uses `originalText.slice(byteToStr[start], byteToStr[end])` in $O(1)$ instead of `new TextEncoder().encode(originalText)` on every click/capture/context-menu.

#### 3f. Throttled Popover Reflows & Shared Library Dialogs (`WordPopover.svelte`, `SentenceMenu.svelte`, `ArticleCard.svelte`)
- In `WordPopover.svelte` (`L34-L53`) and `SentenceMenu.svelte` (`L61-L78`), attach scroll listeners with `{ capture: true, passive: true }` and coalesce `reflowTick++` via `requestAnimationFrame` (canceling pending frames on cleanup).
- In `frontend/src/routes/+page.svelte` and `ArticleCard.svelte` (`L382-L397`), lift `DeleteDialog`, `RawResponseDialog`, and the summary `Dialog.Root` to the library page (one mounted instance driven by selected article state instead of N instances per list).

## Risks / Trade-offs

- **Imperative DOM classes vs. Svelte re-renders**: When `baseTokenClass` or `phraseSelecting` updates a span's `class` attribute, Svelte could overwrite an imperatively added `.token-active` class if the effect does not re-apply it. Keeping `token-active` synced via `$effect` that depends on `(activePopover, phraseAnchor, vocabSet)` or using a `data-active="true"` attribute styled in CSS (`:global(.token[data-active='true'])`) completely avoids any collision with Svelte's `class` updates! **Decision**: Use `data-active="true"` (plus `tabindex` / `aria-describedby` imperative updates) so Svelte's `class` binding and imperative active-state styling never collide.
- **Event delegation for `touchstart`/`touchend` on mobile/iOS**: Must verify `closest('.token')` handles text nodes inside `<span>` (call `e.target instanceof Element ? e.target : e.target?.parentElement`) and preserves `longPressFired` click suppression and Safari/WKWebView touch behavior.
- **Sampled `IntersectionObserver` granularity**: Sampling every 20th token (plus first and last) means progress updates in ~20-token increments (well under 1-2% on typical articles), while preserving exact `initialPosition` scroll restore via `tokenEls.get(initialPosition)` (which can look up via `containerEl.querySelector('[data-index="..."]')` so `tokenEls` map doesn't even need to be populated for all N spans).
