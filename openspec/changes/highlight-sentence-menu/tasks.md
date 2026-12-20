# Tasks

## 1. Web reader sentence highlight

- [x] 1.1 Include the covering sentence token range in `SentenceMenuContent` from `showSentenceMenuForToken`, and add a pure helper that resolves the sentence highlight range including adjacent trailing punctuation; add unit tests in `frontend/src/lib/components/reader/reader-utils.test.ts` and verify with `just test-frontend`.
- [x] 1.2 Pass the open sentence menu range from the article page into `TokenRenderer` and render a continuous sentence background with the CSS Custom Highlight API from the first to the last token, including punctuation and line wraps; keep body text color unchanged and clear the highlight when the menu closes or a word popover opens.
- [x] 1.3 Define the theme-aware sentence highlight background from the reader accent tokens for Light, Sepia, Dark, and Sky Castle, add a per-token fallback when the Highlight API is unavailable, and verify the highlight over read and unread article backgrounds in the browser across all four themes.
- [x] 1.4 Update the reader UI notes in `docs/architecture/frontend.md` to describe the sentence menu highlight and verify with `just lint-frontend`.

## 2. Android reader sentence highlight

- [x] 2.1 Add the covering sentence token range to `ReaderSentenceMenu` and `buildReaderSentenceMenu`; add unit tests for covered and unannotated tokens and verify with `just test-android`.
- [x] 2.2 Add a sentence range variant to `TokenHighlight`, compute its character range including gaps and adjacent punctuation, apply it per block for sentences crossing blocks, and add a background-only sentence span style using the active reader palette; add unit tests for highlight ranges and verify with `just test-android`.
- [x] 2.3 Select the sentence highlight in `buildOverlays` when the sentence menu is open and no popover is active, clear it through existing menu dismissal paths, and verify in the Android reader in Light, Sepia, Dark, and Sky Castle over read background shading.
- [x] 2.4 Update the reader UI notes in `docs/architecture/android.md` to describe the sentence menu highlight and verify with `just lint-android`.

## 3. Cross-client verification

- [x] 3.1 Verify the sentence highlight in browser and Android for right-click, long-press, and keyboard menu opening, multi-line and multi-block sentences, unannotated tokens, theme changes while open, and clearing on close or action; run `just test-frontend`, `just test-android`, and `just lint`.

## Workflow follow-up

- Archive the change after review requirements are satisfied.
