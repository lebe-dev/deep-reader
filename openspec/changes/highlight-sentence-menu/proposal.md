# Proposal

## Why

The sentence action menu opens on a word, but the reader cannot see which sentence the menu actions apply to. Highlighting the whole covering sentence makes the target clear, especially in long sentences across line wraps.

## What Changes

- Highlight the entire covering sentence while the sentence action menu is open in the web and Android readers.
- Render the sentence highlight as a continuous theme-aware background across words, spaces, and punctuation, without changing the body text color.
- Clear the highlight when the menu closes. Show no highlight when no sentence covers the pressed token.

## Capabilities

### New Capabilities

- `reader-sentence-highlight`: covers the sentence highlighted while the sentence action menu is open, its theme-aware appearance, and its lifecycle with the menu.

### Modified Capabilities

## Impact

- Web reader token rendering, sentence menu content, reader theme styles, and the article page.
- Android reader token highlight model, sentence menu state, reader palette styles, and token text rendering.
