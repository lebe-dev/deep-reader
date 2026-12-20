# library-title-search Specification

## Purpose

Let users find processed library materials by title on Web and Android, even when the server is unreachable.

## Requirements

### Requirement: Library search controls

The Web and Android Library home screens SHALL offer a magnifying-glass button with an accessible name next to the refresh control. It SHALL toggle a labelled search field below the header. Closing search SHALL clear the active query and restore the library view for the selected content type.

#### Scenario: Open search while offline

- **WHEN** the user activates the magnifying glass while the refresh control is unavailable offline
- **THEN** the search field opens and receives input focus

#### Scenario: Clear or close search

- **WHEN** the user clears the query or closes search
- **THEN** the library shows the usual list for the selected content type

### Requirement: Local title matching

For a nonblank query, the library SHALL filter as the user types. Results SHALL include only locally available metadata rows with completed enrichment whose titles contain the trimmed query, ignoring case. The library SHALL apply the selected content type and preserve its existing order. Search SHALL work without contacting the backend.

#### Scenario: Filter locally available material

- **GIVEN** a processed article titled "Learning Japanese" whose title metadata is stored locally but whose body is uncached
- **WHEN** the user types " JAPANESE " with the Articles or All filter selected and the backend unreachable
- **THEN** the article appears without a body download or a search request
- **AND** rows with incomplete or failed processing and rows matching only in their body or summary are excluded

#### Scenario: Search through the selected type

- **GIVEN** a processed discussion and a processed video transcript with matching titles
- **WHEN** the user selects Videos while a search is active
- **THEN** the video appears and the discussion is omitted

#### Scenario: No matching titles

- **WHEN** the local library has loaded and no eligible title matches a nonblank query
- **THEN** the library shows a search-specific empty state and keeps the search controls available

### Requirement: Recent search attempts

Each client SHALL store up to three submitted nonblank search queries locally, including searches with no matches. The search area SHALL display them newest first directly below the field, including after a reload or restart. Selecting a history entry SHALL fill the field and submit that query again.

#### Scenario: Record an attempt on submission

- **WHEN** the user submits a nonblank query through the search action or the keyboard
- **THEN** its trimmed text is recorded as the newest attempt even if it has no matches
- **AND** edits before submission and blank submissions leave history unchanged

#### Scenario: Retain the last three attempts

- **GIVEN** three attempts are already recorded
- **WHEN** the user submits another query, including a repeat
- **THEN** the new attempt appears first and the oldest is removed
- **AND** reopening search after a reload or restart shows the same three attempts in order

#### Scenario: Replay a recent attempt

- **WHEN** the user selects a query below the search field
- **THEN** the field and results are updated with that query
- **AND** it is recorded as the newest attempt
