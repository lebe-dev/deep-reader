# Proposal

## Why

When readers scroll back or reopen an article, they need to see where they stopped reading. A subtle change in the text column's background makes that boundary visible in context.

## What Changes

- Shade the read portion of the text column in the Android and web readers. Use a slightly darker background in Light and Sepia, and a slightly lighter background in Dark and Sky Castle.
- Advance the boundary as text scrolls past the top of the unobscured reading area. Retain the furthest boundary when scrolling back.
- Restore the boundary each time the article is reopened and clear it when reading progress is reset.

## Capabilities

### New Capabilities

- `reader-read-background` covers the read background, the scroll boundary, and its restoration.

### Modified Capabilities

## Impact

- Android and web reader layout, themes, progress capture, and restore behavior.
- Persisted reading progress, including existing records and cross-client sync.
