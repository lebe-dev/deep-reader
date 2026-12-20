# Design

## Context

The Web Library route observes article metadata through a Dexie `liveQuery`. Android's `LibraryViewModel` projects Room metadata, reading progress, pending additions, and transcription jobs into `LibraryUiState`. Both clients already derive a sorted list for the selected content type. Each card distinguishes completed enrichment from other statuses.

## Goals / Non-Goals

**Goals**

- Derive results from each client's existing reactive library state so title and status changes appear as local records update.
- Keep draft input in screen state and persist submitted history locally.

**Non-Goals**

- Full-text indexing, server search endpoints, and synced search history.

## Decisions

1. **Filter the existing library projection.** On Web, pass the active query through the list derivation in `frontend/src/routes/+page.svelte` and keep the matching predicate in `library-utils.ts`. On Android, pass the active query through `LibraryViewModel` and use a pure helper in `core/library/LibraryUtils.kt` when building the list state. Apply the trimmed, case-insensitive substring check to the stored title of rows with status `enriched` after the existing type filter. When a query is active, omit pending additions and transcription job cards on Android. Reuse the usual cards, stable item keys, and reader navigation. The current library snapshot already contains titles, so a database search index would duplicate work for this lookup.
2. **Place the search field under the library header.** Reuse the Web icon button and input components and the Android Compose header and text-field controls. Give the search controls accessible labels, focus the field when opened, and support a visible submit action plus Enter on Web and the Search IME action on Android. A clear action restores the regular list and closing also hides the input. Keep loading feedback until local metadata is loaded, then use a dedicated empty state for nonblank queries with no matches. When the query changes on Android, show results from the start of the list.
3. **Save ordered history as local UI state.** Store a small JSON array in a dedicated browser `localStorage` key and an ordered string value encoded as JSON in Android's existing `DevicePrefsStore`. Prepend a trimmed query and retain the first three entries on each nonblank submit or history replay. Perform the Android read and update in one DataStore edit. Read with an empty default and keep the current session usable if persistence is unavailable. Writing on submission gives the history a deliberate action while the result list can respond immediately to typing.

## Risks / Trade-offs

- Search coverage depends on the locally stored metadata. Keep the results reactive to the usual database updates, including changes from independent sync runs.
- Search history storage can be missing or unreadable. Treat an unreadable value as empty and keep the filter usable in memory.
