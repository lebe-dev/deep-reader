# reader-read-background Specification

## Purpose

Show how far the reader has progressed through an article so they can find their place after scrolling back or reopening it.

## Requirements

### Requirement: Shade the read portion of the text column

The Android and web readers SHALL shade the text column from the start of the body to the read boundary using a subtle variation of the active theme's background. Text and its existing marks SHALL remain legible.

#### Scenario: Change the theme while reading

- **WHEN** the reader changes the theme of a partially read article
- **THEN** the same portion remains shaded
- **AND** its background is slightly darker in Light and Sepia and slightly lighter in Dark and Sky Castle

### Requirement: Measure the boundary from the top of the reading area

The reader SHALL advance the boundary during downward scrolling to the start of the first fully visible body text line below any visible reader controls. Scrolling up SHALL retain the furthest boundary reached.

#### Scenario: Scroll through a long paragraph

- **WHEN** the reader scrolls down until a line within a paragraph is the first fully visible line
- **THEN** the read background ends at the start of that line within the paragraph
- **AND** lines that have only entered the bottom of the screen keep the regular background

#### Scenario: Reread an earlier paragraph

- **WHEN** the reader scrolls upward and then returns toward the furthest boundary reached
- **THEN** the boundary stays at that point until downward scrolling passes it

### Requirement: Restore the saved boundary on every open

The reader SHALL persist the boundary per article and restore it when the article is reopened, including after restarting the app or browser. The saved boundary SHALL follow the same text position when the layout changes.

#### Scenario: Reopen after changing the display layout

- **WHEN** the reader reopens a partially read article with a different font size or viewport width
- **THEN** the background ends at the rendered line containing the saved text position

#### Scenario: Open an article with existing progress and no saved boundary

- **WHEN** the reader opens a partially read article with an existing progress position and no saved read boundary
- **THEN** the background uses the existing position as an estimate

### Requirement: Reflect explicit completion and reset

The reader SHALL shade the entire body of an article marked as read and clear the read background when the reader resets progress.

#### Scenario: Mark an article as read

- **WHEN** the reader marks an article as read
- **THEN** the entire article body is shaded, including on reopening

#### Scenario: Reset reading progress

- **WHEN** the reader resets progress on a partially read or completed article
- **THEN** the previous shading clears and stays cleared on reopening until reading advances again
