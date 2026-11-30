# Frontend and iOS Architecture

The frontend is a SvelteKit application (`frontend/`) compiled with `adapter-static` into `web/dist/` and embedded into the Go binary via `go:embed` (`web/web.go`).

## Directory Structure

- `frontend/src/routes/` - App pages: library (`/`), reader (`/article/[id]`), vocabulary (`/words`), settings (`/settings`), authentication (`/login`, `/setup`), and mobile server connection (`/connect`).
- `frontend/src/lib/api.ts` - Typed HTTP client for all backend endpoints, handling bearer auth and `OfflineError` / `ApiError` distinction.
- `frontend/src/lib/db.ts` - Client-side IndexedDB cache via `Dexie` (articles, full payloads, progress, thread collapse state, per-article Q&A threads, settings, vocabulary entries, sync state, and offline outbox).
- `frontend/src/lib/sync/` - Delta sync engine (`engine.ts`), reactive sync state (`store.svelte.ts`), and persistence helpers (`persist.ts`).
- `frontend/src/lib/vocab/` - Vocabulary key normalization (`key.ts`), immediate local capture (`capture.ts`), reader token overlay (`overlay.ts`), pending translation queue (`pending.ts`), and reactive store (`store.svelte.ts`).
- `frontend/src/lib/components/reader/` - Reader UI: `TokenRenderer.svelte`, `WordPopover.svelte`, `SentenceMenu.svelte`, `SentenceSheet.svelte`, `ArticleChatSheet.svelte`, `ImageLightbox.svelte`, and `markdown-blocks.ts` / `chat-markdown.ts` / `reader-utils.ts`.
- `frontend/src/lib/components/library/` - Library cards, article addition, deletion, publishing, and raw-response inspection dialogs.
- `frontend/src/lib/components/settings/` - Settings panels for appearance, reading typography, model providers (connection profiles and per-profile reasoning level), prompts, passkeys, public pages, storage, and server connection.
- `frontend/src/lib/auth/` - Auth session store and WebAuthn/passkey client helpers.
- `frontend/src/lib/platform/` - Runtime platform abstraction isolating CapacitorJS plugins from the rest of the app.
- `frontend/src/lib/pwa/` - Service Worker registration, precache helpers, and update banner state.

## Library Views

The library groups records by `source_type`: `'article'` (the default, also when the field is absent), `'comments'` for discussion threads, and `'audio'` for video transcripts. The last value is what the server stores for a YouTube transcript; the UI presents it as a video. A YouTube source domain is also treated as a video transcript, so records saved before the `audio` type existed keep their category without a data migration.

- A single "Add" button in the library header opens `AddArticleDialog`, which switches between a link to fetch and pasted raw text.
- Every card carries its content kind next to the source domain: a file icon for an article, a comment icon for a discussion, and a video icon labelled "Video transcript" for a transcript.
- The `Videos` filter tab appears once the library holds a transcript; the filter group itself stays hidden while the library holds only articles. Each tab has its own icon, `Articles` excludes both threads and transcripts, and an active filter falls back to `All` when its last record disappears.
- The reader header repeats the content kind as an icon. It needs no video-specific handling: a transcript arrives as Markdown with chapter headings and `[MM:SS]` links, so it renders through the normal Markdown block parser and the timestamp links open YouTube at that second.

## Offline Storage and Sync

IndexedDB is a local cache; the server SQLite database is the source of truth.

- **Delta sync (`GET /api/config?since=<server_time>`)**:
  - The sync engine stores the server's `server_time` as the sync cursor.
  - Incremental pulls merge updated articles, progress, thread collapse states, per-article Q&A conversations, settings, and vocabulary changes.
  - Full pulls (no `since` cursor) also reconcile deletions by removing local articles no longer present on the server.
- **Outbox**:
  - Mutations performed while offline or before server confirmation are appended to the `outbox` table in IndexedDB (`progress`, `collapse`, `chat`, `settings`, `add_article`, `add_text`, `delete_article`, `retry`, `reenrich`, `pin`, `lookup`, `manual_lookup`, `vocab_delete`).
  - On drain, `lookup` events are flushed in batches (up to 200 per request) ahead of the FIFO queue for the remaining outbox kinds.

## Service Worker

`frontend/src/service-worker.ts` uses SvelteKit's `$service-worker` module:
- **App shell**: Build assets and static files are precached per-asset on install (avoiding `Cache.addAll` atomicity failures) and served cache-first. Updates wait for user confirmation via `UpdateBanner.svelte` (`SKIP_WAITING`).
- **`GET /api/config`**: Network-only so auth and sync state are never stale.
- **`GET /api/articles/:id`**: Cache-first for enriched articles, except when the request opts out (`cache: 'no-store'` or `'reload'`), which uses network-first (used during re-enrichment polling).
- **Navigation**: Falls back to the cached SPA `index.html` when offline.
- **Error forwarding**: Failures inside the Service Worker are broadcast via `postMessage` (`SW_ERROR`) so controlled pages can forward them to Sentry.

## Accessibility

- **Composite reader widget**: `TokenRenderer.svelte` exposes only annotated tokens (and all tokens during phrase-selection mode) as `role="button"` with a single roving `tabindex="0"`. Arrow keys (`Left`/`Right`) navigate interactive stops, `Enter`/`Space` opens translations, `Shift+F10` / Menu opens sentence actions, and `Escape` closes panels.
- **Language tagging**: Translated words, phrases, sentences, and vocabulary definitions carry `lang` matching `Settings.target_language` for screen readers, while English summaries remain untagged.
- **Visual and motion**: Supports light, sepia, dark, and Sky Castle reader themes (using `--reader-accent` for dark-mode contrast), adjustable typography including Atkinson Hyperlegible, and `prefers-reduced-motion`.

## iOS Wrapper (CapacitorJS)

`frontend/src/lib/platform/` is the only layer aware of Capacitor (`Capacitor.isNativePlatform()`):
- The native iOS project (`frontend/ios/`) bundles the static SvelteKit output (`just cap-sync`) and connects to a user-configured remote server URL (`/connect`).
- Platform helpers adapt HTTP transport, key-value storage, lifecycle events, network status, native UI chrome, and passkey handling while keeping the web PWA and iOS codebase unified.

Android ships as the native client in `android/`, described in [android.md](android.md).
