# Tasks

## 1. Web

- [x] 1.1 Add title matching to the Library projection using the existing sorted IndexedDB metadata. Extend `library-utils.test.ts` to cover case, whitespace, title-only matching, enrichment status, and the selected content type.
- [x] 1.2 Add the magnifying glass next to Sync, the inline field and its submit and clear controls, and the search empty state. Add the ordered three-entry history to browser storage and update the Library Views section of `docs/architecture/frontend.md`. Verify keyboard submission, replay, dismissal, and history restoration after a page reload.

## 2. Android

- [x] 2.1 Add title matching to the existing Room-backed `LibraryViewModel` projection. Extend `LibraryViewModelTest` to cover matching across content types, preserved order, and exclusion of pending additions, jobs, and unfinished materials while a query is active.
- [x] 2.2 Add the magnifying glass next to Refresh, the inline field and its submit and clear controls, and the search empty state. Persist ordered history through `DevicePrefsStore` and update the Library section of `docs/architecture/android.md`. Cover the history limit and persistence in the preferences tests, and verify keyboard submission, replay, and dismissal on the Library screen.

## 3. Cross-client verification

- [x] 3.1 Run `just lint-frontend`, `just test-frontend`, `just lint-android`, and `just test-android`. Verify that Web and server-connected Android can search cached title metadata with the backend unreachable and that search actions produce no backend requests. Verify that standalone Android searches the Room library and that Web and Android both retain the last three attempts after reload or restart.
