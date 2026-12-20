# Tasks

## 1. Progress storage and sync

- [x] 1.1 Add the optional UTF-8 boundary to the backend progress record, SQLite storage, and sync payload. Extend progress tests to verify round trips for an absent, cleared, or measured boundary and rejection of stale updates. Document the synced field in the backend architecture.

## 2. Android reader

- [x] 2.1 Carry the boundary through Room, progress updates, and sync in both operating modes. Verify that leaving the article persists the latest boundary, existing rows can use the resume position as an estimate, and resetting progress clears pending writes and survives reopening.
- [x] 2.2 Measure the first fully visible body line using Compose layout and draw the column background in all four themes. Verify downward and upward scrolling through a long paragraph, reflow at a different font size, and full shading when marked read. Document how the Android reader tracks and restores the boundary.

## 3. Web reader

- [x] 3.1 Carry the boundary through local progress storage and the sync queue, including navigation away and reset. Verify that old records use the resume position as an estimate, a measured boundary replaces that estimate, and pending writes cannot restore a cleared boundary.
- [x] 3.2 Measure the first fully visible body line below the sticky header and draw the column background in all four themes. Verify scrolling in both directions with the header visible and hidden, restoration after viewport reflow, and full shading when marked read. Document how the web reader tracks and restores the boundary.

## 4. Integration

- [x] 4.1 Run the backend, Android, and frontend lint and test recipes. Verify that an article read on one connected client restores the boundary on the other, that Android standalone and the web reader restore locally stored boundaries offline after restart, and that resetting progress clears the shading after sync.
