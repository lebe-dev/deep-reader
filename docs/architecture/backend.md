# Backend Architecture

The backend is a Go service (`cmd/server/main.go`) organized around explicit interfaces in `internal/ports` and shared domain types in `internal/model`.

## Package Layout

| Package | Responsibility |
|---|---|
| `cmd/server` | Startup, config loading, logging, Sentry setup, dependency wiring, graceful shutdown |
| `internal/config` | Environment-driven configuration (`config.Load`) and `.env` loading |
| `internal/ports` | Interfaces (`Store`, `Extractor`, `LLMClient`, `ChatStream`, `Ingestor`, `EnrichmentWorker`, `Lemmatizer`, `LLMProviderResolver`) and sentinel errors (`ErrNotFound`, `ErrDuplicate`, `ErrAlreadyInitialized`) |
| `internal/model` | Domain models, pipeline status constants, validation bounds, API wire types |
| `internal/store` | SQLite persistence, embedded `goose` migrations (`internal/store/migrations/`), connection management, first-boot provider seeding |
| `internal/api` | Fiber v3 HTTP server, middleware (request id, panic recovery, logging, CORS, rate limits, per-IP login lockout), route handlers, publication sweeper, embedded PWA static serving (`web.FS()`) |
| `internal/auth` | Password hashing (bcrypt), bearer session tokens (SHA-256 hashed in DB), and salted personal API tokens (`dr_` prefix, HMAC-SHA-256) |
| `internal/passkey` | WebAuthn relying party for discoverable passkey login and device registration |
| `internal/ingest` | URL normalization, deduplication by URL hash, enrichment-version requeue, article and pasted-text queueing, worker wakeup |
| `internal/comments` | Extractor router (`comments.NewRouter`) and Hacker News thread fetcher/renderer |
| `internal/youtube` | YouTube URL router, yt-dlp metadata and audio download, ffmpeg chunking, provider transcription, chapter outline, Markdown formatting |
| `internal/markdown` | `markdown.new` extraction client with daily budget tracking and fallback chain, Markdown-to-text cleanup, and YAML frontmatter parsing |
| `internal/extract` | HTTP fetcher with SSRF/private-IP guard and `go-readability` HTML extraction |
| `internal/tokenize` | Deterministic sentence/word tokenizer preserving exact byte offsets and contractions |
| `internal/lemma` | Pure-Go English lemmatizer (`golem` v4 + embedded dictionary) and background backfill |
| `internal/normalize` | Content-cleanup prompt, output guard (`MinKeepRatio`), and helpers for the optional normalization pass |
| `internal/enrich` | Fixed-size worker pool driving fetch, chunked enrichment, top-up, retries, and span-aware annotation sanitization |
| `internal/llm` | OpenAI-compatible Chat Completions client with dynamic provider resolution, pre-request model temperature checks, and format and reasoning-effort fallback |
| `internal/mcp` | Stateless Streamable HTTP MCP server (JSON-RPC 2.0) and scope-filtered tool registry |
| `internal/vocab` | Canonical vocabulary entry keys |
| `internal/publish` | Standalone HTML + Open Graph page renderer and file store; the TTL/orphan sweep runs from `internal/api` |
| `internal/obs` | Structured `slog` handler forwarding `WARN` and above to Sentry, skipping expected 4xx request lines |
| `internal/deps` | Dependency anchor that blank-imports the required modules for `go mod tidy` |
| `internal/version` | Build-time version string injected via `-ldflags` |

## HTTP API and Middleware

`internal/api` configures Fiber v3 with a correlation id (an incoming `X-Request-ID` is sanitized and echoed, otherwise one is generated), panic recovery, structured request logging, CORS (open in dev mode, scoped to `capacitor://localhost` in production so iOS WebView streaming works while web origins stay closed), rate limiters (ingestion, translation, article Q&A, passkey login), and bearer token authentication. `TRUST_PROXY` with `TRUSTED_PROXIES` makes `c.IP()` see the real client address behind a reverse proxy, which the login lockout, rate limiters, and request log all rely on; with an empty allowlist the loopback, private, and link-local ranges are trusted.

Optional capabilities degrade per route rather than failing startup: passkey routes answer `501` when no relying party is configured, `POST /api/translate` and `POST /api/articles/extract` answer `503` without a model client or extractor, publishing answers `503` when the public pages directory cannot be opened, `/api/v1/*` answers `503` when `PUBLIC_API_ENABLED` is false, and `/api/mcp` answers `503` when `MCP_ENABLED` is false.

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
  - Audio: `GET /api/audio-config`, `PATCH /api/audio-config`, `POST /api/audio-config/test` (rate limited, session only).
  - API tokens: `GET /api/tokens`, `POST /api/tokens`, `PATCH /api/tokens/:id`, `DELETE /api/tokens/:id`.
  - Stats: `GET /api/stats`.
- **Public REST API** (`/api/v1/*` with `Authorization: Bearer <api_token>`, gated by `PUBLIC_API_ENABLED`):
  - Read (`read` or `write` scope): `GET /api/v1/articles`, `GET /api/v1/articles/:id`, `GET /api/v1/vocab`, `GET /api/v1/stats`.
  - Write (`write` scope): `POST /api/v1/articles` (ingestion rate-limited), `POST /api/v1/articles/:id/retry`, `POST /api/v1/articles/:id/reenrich`, `PUT /api/v1/articles/:id/pin`, `POST /api/v1/articles/:id/publish`, `DELETE /api/v1/articles/:id/publish`, `POST /api/v1/vocab` (translation rate-limited when `translate=true`), `POST /api/v1/vocab/delete`.
- **MCP endpoint** (`POST /api/mcp` with `Authorization: Bearer <api_token>`, gated by `MCP_ENABLED`):
  - Stateless Streamable HTTP JSON-RPC 2.0 server (`initialize`, `ping`, `tools/list`, `tools/call`). Filters `tools/list` and enforces `read` vs `write` token scope across 12 tools (`list_articles`, `get_article`, `list_vocabulary`, `get_stats`, `add_article`, `retry_article`, `reenrich_article`, `pin_article`, `publish_article`, `unpublish_article`, `add_vocab`, `delete_vocab`), sharing backend validation, lemmatization, and rate limits with `/api/v1/*`. Non-POST requests answer `405`.

### Article text ingestion and the audio source type

`POST /api/articles` also accepts pasted content: when `text` is set, the request skips the fetch stage and is stored already `fetched`, with tokenized text, so only enrichment runs. For pasted prose (`source_type` not `"audio"`), a leading YAML frontmatter block (`---` ... `---`) is stripped before hashing, tokenization, and storage, so its metadata never appears in the article body. A paste left with an empty body after stripping is rejected as empty text.

- `title` is optional; without it the title comes from the frontmatter `title`, otherwise the heading is derived from the first line.
- `author` is an optional display credit, trimmed and capped at 200 runes; when blank it falls back to the frontmatter `author` (a scalar or list, with Obsidian wikilinks reduced to their display text).
- `source_type` is optional: empty or `"article"` for pasted prose, `"audio"` for a speech transcript. A transcript skips frontmatter parsing and is always stored as Markdown, so its chapter headings and timestamp links render; any other value is rejected with `400`. Pasted prose with frontmatter is also stored as Markdown (`content_format=markdown`) regardless of the inline format heuristic, and frontmatter fences are recognized with LF or CRLF line endings.
- `url` remains optional metadata, a link back to the original page; when blank, a valid http(s) frontmatter `source` or `url` is normalized and used instead. Explicit request `title`, `author`, and `url` values win over frontmatter. Deduplication uses a hash of the text after frontmatter removal, so the same paste returns the existing article.

`internal/model` defines the content kinds as `SourceTypeArticle`, `SourceTypeComments`, and `SourceTypeAudio`, and an empty `source_type` is read as `SourceTypeArticle`. The Android client produces video transcripts on the device and submits them as `audio` through this endpoint, or through `POST /api/articles/import` when moving a library onto a server. The clients label these records as video transcripts in their libraries.

### Article import fast path

`POST /api/articles/import` accepts an article a client already extracted, and optionally enriched, locally, so moving a library onto a server does not repeat the provider spend. The body carries the metadata, the original text, its tokens, and (optionally) the enrichment, summary, model name and timestamps; the response is the stored `ArticleMeta`.

- The record is deduplicated on the same `url_hash` the ingestion pipeline computes: a normalized source URL when one is supplied, otherwise a hash of the trimmed pasted text.
- An optional client-supplied `id` ULID keeps the importing client's local row id. Without it the store assigns a fresh ULID; when deduplication matches another row the server returns that row's id.
- Importing an already-enriched article is a no-op answered with `200` and the existing metadata. Importing over a not-yet-enriched record promotes it in place to `enriched`, keeping its id, creation time, pin, progress and folded branches, and is answered with `200`. A new record is answered with `201`.
- Without an enrichment the article is stored as `fetched` so server workers can enrich it later; the import handler wakes the enrichment pool immediately. A `normalize` flag asks the pool to run the optional normalization pass once before summarizing and annotating the imported text, which is what a client does when it downloaded the page but left processing to the server. An `enrichment_version` below one resolves to the deployment's current version.
- Validation rejects missing text or tokens, token offsets that do not index the text, out-of-range enrichment spans, a malformed `id`, and unknown `source_type` / `content_format` values with `400`. `source_type` accepts `"article"`, `"comments"`, and `"audio"`. The whole API inherits Fiber's 4 MiB default body limit, so an oversized article is rejected on every route; the import model's larger text cap is therefore unreachable in practice.

### Fetch-only extraction

`POST /api/articles/extract` runs only the fetch stage and returns the extractor output without creating an article. A client that processes content on the device uses it to borrow the server's extractor: the body carries `{url}`, the response carries the canonical URL, title, author, domain, language, raw text, source type, and content format. The text is returned before HTML entity decoding, normalization, tokenization, and enrichment, so the caller can align its own token offsets with the text it stores. The route is authenticated and shares the ingestion rate limiter; blocked hosts map to `400`, oversized pages to `413`, and other extractor failures to `502`.

## Persistence (SQLite)

The `audio_config` singleton stores the transcription endpoint, models, language, timestamp preference, and API key. Migration `00033_audio_config.sql` creates the table. `AUDIO_*` environment values seed it only when it has no row. The API returns a masked key preview, and `PATCH` treats an omitted key as unchanged and an empty key as cleared. The connection test reuses the stored key only for the same URL origin.

YouTube extraction uses `YT_DLP_PATH`, `FFMPEG_PATH`, optional `YT_DLP_COOKIES_FILE` and `YT_DLP_PROXY`, and `YT_DLP_MAX_DURATION_SEC` (default 14400). The runtime image includes `yt-dlp`, `ffmpeg`, and Python. Some YouTube player formats may require an additional JavaScript runtime supported by yt-dlp. Provider credentials, cookie paths, and proxy URLs stay out of bootstrap server information.

`internal/store.NewSQLite` opens the SQLite database, applies embedded `goose` migrations, and seeds the initial LLM provider profile from `LLM_API_BASE_URL`, `LLM_API_KEY`, and `LLM_MODEL` on first boot when the table is empty and both the base URL and model are set.

Main tables:
- `app_user`, `sessions`, `webauthn_credentials` - Single-user account, active bearer token hashes, and registered passkeys.
- `api_tokens` - Scoped personal API tokens (public id, prefix, per-token salt, HMAC-SHA-256 hash, `read`/`write` scope, last-used timestamp).
- `settings` - User preferences (CEFR level, minimum highlighted difficulty, target language, prompts, chunk token size, vocabulary assistance, summary skip, reader appearance, bot-wall signatures, markdown warn threshold, public page TTL, chat prompt).
- `llm_providers` - Connection profiles (base URL, plaintext API key masked on read, model, `force_json_object` flag, reasoning level defaulting to `medium`, active indicator).
- `articles`, `enrichments` - Article metadata, pipeline status, progress stage, raw error/response diagnostics, tokenized content, and enrichment payloads.
- `progress`, `thread_collapse`, `article_chats` - Per-article reading progress, folded comment branch state, and Q&A conversation threads (LWW by timestamp).
- `lookup_events`, `vocab_entries` - Append-only lookup history and materialized vocabulary entries with soft-delete tombstones.
- `publications` - Publicly shared article links with token, metadata, and expiration timestamp; one per article, so republishing replaces the previous link and its file.
- `markdown_usage` - Daily conversion counter for `markdown.new` budget enforcement.

Reading progress sync carries an optional `read_boundary` field independently of the resume position. A nonnegative value is a UTF-8 byte offset into the article body, and `-1` clears the boundary. Progress writes that omit the field preserve a stored boundary until they reset the resume position to zero.

The progress endpoint returns `404` when the article is missing, including when a queued update arrives after deletion. Clients discard the stale update and continue syncing.

## Extraction and Model Client

- **Extractor chain**: `comments.NewRouter` intercepts supported discussion URLs (Hacker News) and renders nested comment trees as Markdown. All other URLs pass to `markdown.NewChain` (when enabled, uses `markdown.new` within the daily limit and falls back to `extract.Extractor`) or directly to `extract.Extractor` (`go-readability` with SSRF protection).
- **Model client (`internal/llm`)**: Resolves connection credentials per call from the active `llm_providers` profile via `ports.LLMProviderResolver` (falling back to environment config only when no resolver is configured). Supports both structured JSON completions (`json_schema` with a one-shot fallback to `json_object`) and Server-Sent Events streaming completions (`StartChatStream`) for reader Q&A. Known fixed-temperature model families omit `temperature` before the first request. Other `(base_url, model)` pairs that reject `temperature` or `reasoning_effort` are remembered in memory for later requests.
- **Enrichment (`internal/enrich`)**: Sanitizes model annotations against the requested token spans before merging them. It recovers verifiable chunk-relative indices, nearby phrase ranges, blank short phrase text, and exclusive sentence ends. Chunk diagnostics count known-vocabulary filtering separately from invalid drops; warnings are reserved for severe annotation loss.

## Startup, Configuration, and Background Work

`cmd/server` loads configuration from the environment (after a best-effort `.env` read in development), initializes structured logging with Sentry forwarding when `SENTRY_DSN` is set, opens the store, and builds the extractor chain, model client, enrichment pool, and ingestor. Startup then launches:

- The enrichment pool (`enrich.Pool.Start`), sized by `LLM_MAX_CONCURRENT`.
- The lemma backfill that repairs tokens stored before lemmatization existed.
- A best-effort prune of expired vocabulary tombstones.
- The hourly publication sweeper that deletes expired pages and files orphaned by article deletion. Expiry itself is enforced on every `GET /p/:token`.
- The Fiber listener.

SIGINT or SIGTERM starts a graceful shutdown with a 15-second drain and flushes Sentry. `internal/config` reads every deployment setting from the environment; `.env.example` is the authoritative list. The `LLM_API_BASE_URL`, `LLM_API_KEY`, and `LLM_MODEL` variables are only a first-boot seed for the `llm_providers` table.
