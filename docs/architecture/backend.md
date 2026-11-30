# Backend Architecture

The backend is a Go service (`cmd/server/main.go`) organized around explicit interfaces in `internal/ports` and shared domain types in `internal/model`.

## Package Layout

| Package | Responsibility |
|---|---|
| `cmd/server` | Startup, config loading, logging, Sentry setup, dependency wiring, graceful shutdown |
| `internal/config` | Environment-driven configuration (`config.Load`) and `.env` loading |
| `internal/ports` | Interfaces (`Store`, `Extractor`, `LLMClient`, `Ingestor`, `EnrichmentWorker`, `Lemmatizer`, `LLMProviderResolver`) and sentinel errors (`ErrNotFound`, `ErrDuplicate`, `ErrAlreadyInitialized`) |
| `internal/model` | Domain models, pipeline status constants, validation bounds, API wire types |
| `internal/store` | SQLite persistence, embedded `goose` migrations (`internal/store/migrations/`), connection management |
| `internal/api` | Fiber v3 HTTP server, middleware, route handlers, embedded PWA static serving (`web.FS()`) |
| `internal/auth` | Password hashing (bcrypt), bearer session tokens (SHA-256 hashed in DB), per-IP login lockout |
| `internal/passkey` | WebAuthn relying party for discoverable passkey login and device registration |
| `internal/ingest` | URL normalization, deduplication by URL hash, article and pasted-text queueing, worker wakeup |
| `internal/comments` | Extractor router (`comments.NewRouter`) and Hacker News thread fetcher/renderer |
| `internal/markdown` | `markdown.new` extraction client with daily budget tracking and fallback chain |
| `internal/extract` | HTTP fetcher with SSRF/private-IP guard and `go-readability` HTML extraction |
| `internal/tokenize` | Deterministic sentence/word tokenizer preserving exact byte offsets and contractions |
| `internal/lemma` | Pure-Go English lemmatizer (`golem` v4 + embedded dictionary) and background backfill |
| `internal/normalize` | Text normalization helpers |
| `internal/enrich` | Fixed-size worker pool driving fetch, chunked enrichment, top-up, and retries |
| `internal/llm` | OpenAI-compatible Chat Completions client with dynamic provider resolution and format, temperature, and reasoning-effort fallback |
| `internal/vocab` | Canonical vocabulary entry keys |
| `internal/publish` | Standalone HTML + Open Graph page renderer, file store, and TTL sweeper |
| `internal/obs` | Structured `slog` handler forwarding `ERROR`+ events to Sentry |
| `internal/version` | Build-time version string injected via `-ldflags` |

## HTTP API and Middleware

`internal/api` configures Fiber v3 with panic recovery, structured request logging, CORS (open in dev mode, scoped to `capacitor://localhost` in production so iOS WebView streaming works while web origins stay closed), rate limiters (ingestion, translation, article Q&A, passkey login), and bearer token authentication.

- **Unauthenticated routes**:
  - `GET /healthz` - Liveness probe.
  - `GET /api/config` - Bootstrap and delta sync (`?since=<RFC3339>`). Reports setup/auth status and passkey availability; includes library, settings, and vocabulary data only when authenticated.
  - `POST /api/setup` - One-time creation of the single built-in account.
  - `POST /api/login` - Username/password login returning a bearer token (guarded by per-IP lockout).
  - `POST /api/passkeys/login/begin`, `POST /api/passkeys/login/finish` - Discoverable WebAuthn login.
  - `GET /.well-known/apple-app-site-association`, `GET /.well-known/assetlinks.json` - Native passkey domain association.
  - `GET /p/:token` - Published standalone article page (returns `404` when expired or missing).
  - `GET /*` - Embedded SvelteKit SPA with fallback to `index.html`.
- **Authenticated routes** (`/api/*` with `Authorization: Bearer <token>`):
  - Session & passkeys: `POST /api/logout`, `GET /api/passkeys`, `POST /api/passkeys/register/begin`, `POST /api/passkeys/register/finish`, `PATCH /api/passkeys/:id`, `DELETE /api/passkeys/:id`.
  - Articles: `GET /api/articles/:id`, `GET /api/articles/:id/raw`, `POST /api/articles`, `POST /api/articles/import`, `POST /api/articles/extract`, `DELETE /api/articles/:id`, `POST /api/articles/:id/retry`, `POST /api/articles/:id/reenrich`, `PUT /api/articles/:id/progress`, `PUT /api/articles/:id/collapse`, `GET /api/articles/:id/chat`, `POST /api/articles/:id/chat`, `PUT /api/articles/:id/chat`, `PUT /api/articles/:id/pin`.
  - Publishing: `GET /api/articles/:id/publish`, `POST /api/articles/:id/publish`, `DELETE /api/articles/:id/publish`.
  - Vocabulary & translation: `POST /api/lookups`, `POST /api/vocab/delete`, `POST /api/translate`.
  - Settings & providers: `PATCH /api/settings`, `GET /api/llm-providers`, `POST /api/llm-providers`, `PATCH /api/llm-providers/:id`, `DELETE /api/llm-providers/:id`, `POST /api/llm-providers/:id/activate`.
  - Stats: `GET /api/stats`.

### Article text ingestion and the audio source type

`POST /api/articles` also accepts pasted content: when `text` is set, the request skips the fetch stage and is stored already `fetched`, with tokenized text, so only enrichment runs.

- `title` is optional; without it the heading is derived from the first line.
- `author` is an optional display credit, trimmed and capped at 200 runes.
- `source_type` is optional: empty or `"article"` for pasted prose, `"audio"` for a speech transcript. A transcript is always stored as Markdown, so its chapter headings and timestamp links render; any other value is rejected with `400`.
- `url` remains optional metadata, a link back to the original page. Deduplication uses a hash of the text, so the same paste returns the existing article.

`internal/model` defines the content kinds as `SourceTypeArticle`, `SourceTypeComments`, and `SourceTypeAudio`, and an empty `source_type` is read as `SourceTypeArticle`. The Android client produces video transcripts on the device and submits them as `audio` through this endpoint, or through `POST /api/articles/import` when moving a library onto a server. The clients label these records as video transcripts in their libraries.

### Article import fast path

`POST /api/articles/import` accepts an article a client already extracted, and optionally enriched, locally, so moving a library onto a server does not repeat the provider spend. The body carries the metadata, the original text, its tokens, and (optionally) the enrichment, summary, model name and timestamps; the response is the stored `ArticleMeta`.

- The record is deduplicated on the same `url_hash` the ingestion pipeline computes: a normalized source URL when one is supplied, otherwise a hash of the trimmed pasted text.
- An optional client-supplied `id` ULID keeps the importing client's local row id. Without it the store assigns a fresh ULID; when deduplication matches another row the server returns that row's id.
- Importing an already-enriched article is a no-op answered with `200` and the existing metadata. Importing over a not-yet-enriched record promotes it in place to `enriched`, keeping its id, creation time, pin, progress and folded branches, and is answered with `200`. A new record is answered with `201`.
- Without an enrichment the article is stored as `fetched` so server workers can enrich it later; the import handler wakes the enrichment pool immediately. A `normalize` flag asks the pool to run the optional normalization pass once before summarizing and annotating the imported text, which is what a client does when it downloaded the page but left processing to the server. An `enrichment_version` below one resolves to the deployment's current version.
- Validation rejects missing text or tokens, token offsets that do not index the text, out-of-range enrichment spans, a malformed `id`, and unknown `source_type` / `content_format` values with `400`. `source_type` accepts `"article"`, `"comments"`, and `"audio"`. The HTTP transport also caps a request body at 4 MiB, so a client sends larger articles through `POST /api/articles` instead.

### Fetch-only extraction

`POST /api/articles/extract` runs only the fetch stage and returns the extractor output without creating an article. A client that processes content on the device uses it to borrow the server's extractor: the body carries `{url}`, the response carries the canonical URL, title, author, domain, language, raw text, source type, and content format. The text is returned before HTML entity decoding, normalization, tokenization, and enrichment, so the caller can align its own token offsets with the text it stores. The route is authenticated and shares the ingestion rate limiter; blocked hosts map to `400`, oversized pages to `413`, and other extractor failures to `502`.

## Persistence (SQLite)

`internal/store.NewSQLite` opens the SQLite database, applies embedded `goose` migrations, and seeds the singleton `settings` row.

Main tables:
- `app_user`, `sessions`, `webauthn_credentials` - Single-user account, active bearer token hashes, and registered passkeys.
- `settings` - User preferences (CEFR level, target language, prompts, chunk token size, reader appearance, bot-wall signatures, markdown warn threshold).
- `llm_providers` - Connection profiles (base URL, encrypted/stored API key, model, `force_json_object` flag, reasoning level, active indicator).
- `articles`, `enrichments` - Article metadata, pipeline status, progress stage, raw error/response diagnostics, tokenized content, and enrichment payloads.
- `progress`, `thread_collapse`, `article_chats` - Per-article reading progress, folded comment branch state, and Q&A conversation threads (LWW by timestamp).
- `lookup_events`, `vocab_entries` - Append-only lookup history and materialized vocabulary entries with soft-delete tombstones.
- `publications` - Publicly shared article links with token, metadata, and expiration timestamp.
- `markdown_usage` - Daily conversion counter for `markdown.new` budget enforcement.

## Extraction and Model Client

- **Extractor chain**: `comments.NewRouter` intercepts supported discussion URLs (Hacker News) and renders nested comment trees as Markdown. All other URLs pass to `markdown.NewChain` (when enabled, uses `markdown.new` within the daily limit and falls back to `extract.Extractor`) or directly to `extract.Extractor` (`go-readability` with SSRF protection).
- **Model client (`internal/llm`)**: Resolves connection credentials per call from the active `llm_providers` profile via `ports.LLMProviderResolver` (falling back to environment config only when no resolver is configured). Supports both structured JSON completions (`json_schema` with a one-shot fallback to `json_object`) and Server-Sent Events streaming completions (`StartChatStream`) for reader Q&A, tracking `(base_url, model)` pairs that reject custom `temperature` or `reasoning_effort` values so subsequent requests omit them.
