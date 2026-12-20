# Spec Delta

## Purpose

Show which sentence the open sentence action menu applies to by highlighting the whole covering sentence in the reader.

## ADDED Requirements

### Requirement: Highlight the covering sentence while the sentence menu is open

When the sentence action menu opens for a word, the web and Android readers SHALL highlight the entire sentence covering that word as a continuous background range, including spaces and punctuation across line wraps and block fragments. The highlight SHALL replace any word highlight for the menu target. When no sentence covers the pressed token, the readers SHALL show no sentence highlight.

#### Scenario: Open the sentence menu inside a sentence

- **WHEN** the reader opens the sentence action menu on a word covered by a sentence
- **THEN** the whole covering sentence is highlighted continuously, including spaces and punctuation across line wraps
- **AND** the pressed word is not shown with a separate narrower highlight

#### Scenario: Open the sentence menu on an unannotated token

- **WHEN** the reader opens the sentence action menu on a token with no covering sentence
- **THEN** the menu still opens for the available word actions
- **AND** no sentence highlight is shown

### Requirement: Theme-aware sentence highlight

The sentence highlight SHALL use a subtle background tint derived from the active reader theme and SHALL keep body text and existing reading marks legible in the Light, Sepia, Dark, and Sky Castle palettes. It SHALL remain visible over the read-portion background shading. The highlight SHALL NOT recolor the sentence body text.

#### Scenario: Switch reader theme with the menu open

- **WHEN** the reader changes the theme while the sentence action menu is open
- **THEN** the highlighted sentence uses the new theme's background tint and remains legible

#### Scenario: Highlight a sentence over the read background

- **WHEN** the highlighted sentence lies entirely or partly in the shaded read portion of the article
- **THEN** the sentence tint remains distinguishable from the read background in both unread and read portions

### Requirement: Clear the sentence highlight with the menu

The sentence highlight SHALL remain only while the sentence action menu is open. Closing the menu, dismissing it, tapping outside it, scrolling it away, or choosing a menu action SHALL clear the highlight so no stale sentence highlight remains.

#### Scenario: Close the sentence menu

- **WHEN** the reader closes or dismisses the open sentence action menu
- **THEN** the sentence highlight is removed

#### Scenario: Open a word or phrase panel instead

- **WHEN** the reader activates a word or phrase after the sentence menu was open
- **THEN** the sentence highlight is cleared and only the active word or phrase panel highlight remains
