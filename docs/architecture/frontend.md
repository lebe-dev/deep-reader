# Frontend and iOS Architecture

The frontend is a SvelteKit application (`frontend/`) compiled with `adapter-static` into `web/dist/` and embedded into the Go binary via `go:embed` (`web/web.go`).

## Directory Structure

- `frontend/src/routes/` - App pages: library (`/`), reader (`/article/[id]`), vocabulary (`/words`), settings (`/settings`), authentication (`/login`, `/setup`), and mobile server connection (`/connect`). The root layout guards navigation: a native install without a server URL goes to `/connect`, an uninitialized server to `/setup`, an unauthenticated user to `/login`, and a signed-in user away from the auth pages; the app chrome is hidden on the auth pages and while reader fullscreen mode is active.
- `frontend/src/lib/api.ts` - Typed HTTP client for all backend endpoints, handling bearer auth and `OfflineError` / `ApiError` distinction.
- `frontend/src/lib/db.ts` - Client-side IndexedDB cache via `Dexie` (articles, full payloads, progress, thread collapse state, per-article Q&A threads, vocabulary entries, and the offline outbox). The settings snapshot, markdown budget, server info, and sync cursor live in the `sync_state` singleton.
- `frontend/src/lib/sync/` - Delta sync engine (`engine.ts`), reactive sync state (`store.svelte.ts`), and persistence helpers (`persist.ts`).
- `frontend/src/lib/vocab/` - Vocabulary key normalization (`key.ts`), immediate local capture (`capture.ts`), reader token overlay (`overlay.ts`), pending translation queue (`pending.ts`), change notification between the sync engine and the vocab store (`changes.ts`), and reactive store (`store.svelte.ts`).
- `frontend/src/lib/components/reader/` - Reader UI: `TokenRenderer.svelte`, `WordPopover.svelte`, `SentenceMenu.svelte`, `SentenceSheet.svelte`, `ArticleChatSheet.svelte`, `ImageLightbox.svelte`, and `markdown-blocks.ts` (line-based Markdown parser that preserves token offsets and scans inline emphasis across links and images) / `chat-markdown.ts` / `reader-utils.ts`.
- `frontend/src/lib/article-export.ts` - Clipboard formats for the reader: the article as a Markdown document and a JSON bundle with its metadata and enrichment for an agent.
- `frontend/src/lib/components/library/` - Library cards, article addition, deletion, publishing, raw-response inspection dialogs, and sorting/filtering rules (`library-utils.ts`).
- `frontend/src/lib/components/vocabulary/` - Word list rows, the words toolbar, and `/words` filtering helpers.
- `frontend/src/lib/components/settings/` - Settings tabs: reading (level, highlight threshold, budget, bot walls, font), appearance, LLM (providers with reasoning level, prompts, local pipeline settings), Audio (server transcription provider, key, test, and transcript options), public pages, security (passkeys), API (live `PUBLIC_API_ENABLED` / `MCP_ENABLED` feature status, personal API token CRUD with one-time secret reveal, MCP endpoint URL and JSON config snippet), device (server URL, connection test, sign out), storage, and read-only server information.
- `frontend/src/lib/components/ui/` - Shared shadcn-svelte primitives used by every page.
- `frontend/src/lib/auth/` - Auth session store and WebAuthn/passkey client helpers.
- `frontend/src/lib/platform/` - Runtime platform abstraction isolating CapacitorJS plugins from the rest of the app.
- `frontend/src/lib/pwa/` - Service Worker registration, precache helpers, and update banner state.
- `frontend/src/lib/a11y.ts` - Reduced-motion and shared accessibility state.
- `frontend/src/lib/sentry.ts` - Browser Sentry initialization from the build-time or runtime DSN and the scrubbed manual-capture helpers used by the sync, data, and API layers.
- `frontend/src/lib/processing.svelte.ts` - Reactive count of articles currently being fetched or enriched.
- `frontend/src/lib/reader-*.ts` - Reader presentation state: theme resolution, font, typography, column width, enrichment marks, and immersive fullscreen; font, width, and marks persist in `localStorage`.

## Library Views

The library groups records by `source_type`: `'article'` (the default, also when the field is absent), `'comments'` for discussion threads, and `'audio'` for video transcripts. The last value is what the server stores for a YouTube transcript; the UI presents it as a video. A YouTube source domain is also treated as a video transcript, so records saved before the `audio` type existed keep their category without a data migration.

- A single "Add" button in the library header opens `AddArticleDialog`, which switches between a link to fetch and pasted raw text. Switching tabs focuses the first input of the selected tab.
- The Library search button opens a title filter over enriched article metadata in IndexedDB. It works offline and respects the selected content type. The three most recent submitted queries are kept in browser storage and displayed under the search field.
- Supported YouTube video links show a transcription hint when server audio is ready, or a link to `/settings?tab=audio` when configuration or server tools are missing. Audio settings call the server directly and do not put API keys in IndexedDB or the offline outbox. The Server tab shows non-secret audio readiness and runtime limits.
- Every card carries its content kind next to the source domain: a file icon for an article, a comment icon for a discussion, and a video icon labelled "Video transcript" for a transcript. Its actions menu offers `Copy original link` when the article has an http(s) source URL.
- The `Videos` filter tab appears once the library holds a transcript; the filter group itself stays hidden while the library holds only articles. Each tab has its own icon and label: unselected tabs show only the icon on narrow screens but show the label from the `sm` breakpoint up, while the selected tab always shows both. `Articles` excludes both threads and transcripts, and an active filter falls back to `All` when its last record disappears.
- Cards are ordered by reading state: articles in progress first, then pinned ones, then unread before read, newest first within each group.
- The reader header repeats the content kind as an icon. Its article options menu offers `Copy original link` in the Copy section when the article has an http(s) source URL, alongside the Markdown and agent JSON exports. It needs no video-specific handling: a transcript arrives as Markdown with chapter headings and `[MM:SS]` links, so it renders through the normal Markdown block parser and the timestamp links open YouTube at that second.

## Offline Storage and Sync

IndexedDB is a local cache; the server SQLite database is the source of truth.

- **Delta sync (`GET /api/config?since=<cursor>`)**:
  - The sync engine stores the response `cursor` as the sync cursor, falling back to `server_time` when the server omits it.
  - Incremental pulls merge updated articles, progress, thread collapse states, per-article Q&A conversations, settings, and vocabulary changes.
  - Full pulls (no `since` cursor) also reconcile deletions by removing local articles no longer present on the server.
- **Outbox**:
  - Mutations performed while offline or before server confirmation are appended to the `outbox` table in IndexedDB (`progress`, `collapse`, `chat`, `settings`, `add_article`, `add_text`, `delete_article`, `retry`, `reenrich`, `pin`, `lookup`, `manual_lookup`, `vocab_delete`).
  - On drain, `lookup` events are flushed in batches (up to 200 per request) ahead of the FIFO queue for the remaining outbox kinds.

## Service Worker

`frontend/src/service-worker.ts` uses SvelteKit's `$service-worker` module:
- **App shell**: Build assets and static files are precached per-asset on install (avoiding `Cache.addAll` atomicity failures) and served cache-first. Updates wait for user confirmation via `UpdateBanner.svelte` (`SKIP_WAITING`).
- **`GET /api/config`**: Network-only so auth and sync state are never stale. Every other `/api/*` path is network-only too, and non-GET or cross-origin requests pass through untouched.
- **`GET /api/articles/:id`**: Cache-first for enriched articles, except when the request opts out (`cache: 'no-store'` or `'reload'`), which uses network-first (used during re-enrichment polling). Payloads are cached per `?v=<updated_at>` URL, so a re-enriched article is a new cache key.
- **Caches**: The shell and API caches are versioned; obsolete caches are deleted on `activate`.
- **Navigation**: Falls back to the cached SPA `index.html` when offline.
- **Error forwarding**: Failures inside the Service Worker are broadcast via `postMessage` (`SW_ERROR`).
- Registration is web-only: the native iOS shell skips Service Worker setup and relies on its own platform layer.

## Accessibility

- **Dialog focus**: Shared `Dialog.Content` focuses the first enabled, non-readonly text input or textarea inside the active tab panel (or the dialog itself) when it opens, unless a caller prevents the event. `AddArticleDialog` focuses the active tab's first input on tab switch, and `PublishDialog` focuses its title field after the publication lookup finishes without an existing link.
- **Composite reader widget**: `TokenRenderer.svelte` exposes only annotated or vocabulary-matched tokens (and all tokens during phrase-selection mode) as `role="button"` with a single roving `tabindex="0"`. Arrow keys (`Left`/`Right`) navigate interactive stops, `Enter`/`Space` opens translations, `Shift+F10` / Menu opens sentence actions, and `Escape` closes panels.
- **Sentence menu highlight**: `SentenceMenuContent` carries the covering sentence token range, and `article/[id]/+page.svelte` passes that range back to `TokenRenderer.svelte` while the action menu is open. The renderer paints a continuous background with the CSS Custom Highlight API (`::highlight(reader-sentence)`) from the first token to the last, including adjacent trailing punctuation, spaces, inline marks, line wraps, and Markdown block fragments. The background uses the theme-aware `--reader-sentence-highlight` token from `app.css`, composes over the read-portion shading, and leaves body text color unchanged. Browsers without the Highlight API fall back to per-token backgrounds. Word and phrase highlights take precedence, missing DOM endpoints are skipped, closing the menu clears the highlight, and unannotated tokens open the menu with no sentence highlight.
- **Language tagging**: Translated words, phrases, sentences, and vocabulary definitions carry `lang` matching `Settings.target_language` for screen readers, while English summaries remain untagged.
- **Visual and motion**: Supports light, sepia, dark, and Sky Castle reader themes (using `--reader-accent` for dark-mode contrast), adjustable typography including Atkinson Hyperlegible, and `prefers-reduced-motion`.
- **Read background**. The reader measures the first fully visible text line below the header during downward scrolling. It stores a UTF-8 body offset with reading progress and resolves that offset to a rendered line on reopen or reflow. The progress outbox carries the offset between devices. Each theme shades the read portion of the text column.


## iOS Wrapper (CapacitorJS)

`frontend/src/lib/platform/` is the only layer aware of Capacitor (`Capacitor.isNativePlatform()`):
- The native iOS project (`frontend/ios/`) bundles the static SvelteKit output (`just cap-sync`) and connects to a user-configured remote server URL (`/connect`).
- API calls go through `CapacitorHttp`, which issues them from the native layer and bypasses CORS while the backend keeps its closed web CORS policy.
- Platform helpers adapt key-value storage, lifecycle events, network status, native UI chrome, and passkey handling while keeping the web PWA and iOS codebase unified.
- The layout sends a native install without a server URL to `/connect` before any auth check runs.
- `@capacitor/preferences` mirrors the server URL, token, and sync cursor so a WKWebView storage eviction does not sign the user out. A restore deliberately resets the cursor, forcing the next pull to be a full sync that rebuilds the local library.
- The WebAuthn relying party cannot change at runtime: the domain is baked into the native project at build time from `PASSKEY_RP_ID` (`frontend/capacitor.config.ts`).

Android ships as the native client in `android/`, described in [android.md](android.md).
