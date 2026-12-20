# Proposal

## Why

Finding a particular processed material in the library currently requires browsing its cards. Both clients already store library titles locally, so users can find materials even when the server is unreachable.

## What Changes

- Add a magnifying-glass button next to the refresh button on the Web and Android Library home screens.
- Add an inline search field that filters processed materials by title using local library metadata and the selected content type.
- Show the three most recent submitted searches directly below the field and let users run them again.

## Capabilities

### New Capabilities

- `library-title-search` covers local title matching, library search controls, and recent searches.

### Modified Capabilities

## Impact

The change affects the Web Library route and Android Library screen in standalone and server modes. Web reads titles from IndexedDB and Android reads them from Room. Search history stays in local client storage.
