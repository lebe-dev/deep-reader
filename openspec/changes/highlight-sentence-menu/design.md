# Design

## Context

Both readers open the sentence action menu from a token and use the same covering sentence lookup, but the menu content carries only sentence text and translation, not its token range. Opening the menu also clears the existing word or phrase highlight, so nothing in the article marks the sentence the actions apply to.

The web reader renders each word as a separate span with spaces and punctuation in text nodes between spans. Its active word or phrase highlight is a per-token background and accent text color driven by `--reader-accent`, with per-theme values and read-portion background shading. The Android reader highlights `AnnotatedString` spans per block through `TokenHighlight` and a palette background token, which already covers gaps between tokens inside a block.

## Goals / Non-Goals

**Goals:**

- Carry the covering sentence token range through the open sentence menu on both clients.
- Render a continuous theme-aware background range on web and Android without recoloring body text.
- Clear the highlight through the existing menu lifecycle.

**Non-Goals:**

- Changing the word or phrase popover highlight appearance.
- Keeping the sentence highlighted after the menu closes into the sentence sheet or chat.
- Changing sentence segmentation or adding sentences where enrichment has none.

## Decisions

### Carry the sentence range in the menu state

Include the covering sentence token range in `SentenceMenuContent` on web and `ReaderSentenceMenu` on Android. The menu remains the single source of truth: the highlight is derived from open menu state and disappears when the menu clears. The page passes the active sentence range to `TokenRenderer` on web; on Android `buildOverlays` turns the menu range into a highlight when no word popover is open.

Alternative considered: keeping highlight state inside the token renderer or view model interaction. That duplicates menu closure paths and risks stale highlights after navigation or dismissal.

### Use a continuous range on web

Render the sentence background with the CSS Custom Highlight API: create a DOM `Range` from the first token in the sentence to the last, including trailing sentence punctuation, and register it under a fixed highlight name styled with `::highlight(...)`. A range paints behind spaces, punctuation, inline marks, line wraps, and block fragments without modifying Svelte-managed DOM.

Fall back to per-token sentence background styling when the browser lacks the Highlight API. The fallback loses the continuous gaps but preserves target visibility and text color. Highlight styling uses a CSS variable derived from `--reader-accent` at low opacity, so Light, Sepia, Dark, and Sky Castle values update automatically and compose over the read background.

Alternative considered: wrapping sentence tokens in a Svelte span. Sentence ranges can cross inline marks and Markdown blocks, which makes wrapping invasive and brittle with interactive token rendering.

### Extend the existing highlight model on Android

Add a sentence or range variant to `TokenHighlight`. Its character range spans from the first covered token to the last, including adjacent trailing punctuation, and applies per text block so a sentence crossing blocks is highlighted in each fragment. Add a background-only sentence span style to `TokenTextStyles` using the active palette selection background token without the accent text color. Existing word and phrase highlight styles remain unchanged.

Alternative considered: reusing the existing word highlight style directly. Recoloring an entire sentence in accent ink makes long sentences noisy and reduces readability; sharing the background token keeps the theme behavior consistent.

### Keep text foreground and marks intact

Both clients use only a subtle background tint for the sentence. Body text keeps its normal foreground color, and underlines drawn by the enrichment remain visible. A semi-transparent or palette-matched background composes over the read-portion shading, so the sentence stays legible in both read and unread areas. If a theme tint is too weak over the read background, tune that theme's selection background token rather than adding a separate visual language.

## Risks / Trade-offs

- Older browsers or WebViews lack the CSS Custom Highlight API -> fall back to per-token background highlighting.
- CSS highlight pseudo-elements can have limited support for custom properties in some engines -> verify in browser and iOS wrapper; define explicit per-theme highlight background rules if the variable does not resolve.
- A sentence crossing Markdown blocks or collapsed comments may have hidden fragments -> highlight each visible block fragment and skip missing endpoints.
- Sentence ranges only include word tokens while punctuation lies in gaps -> extend the end through adjacent sentence punctuation so the range looks complete.
