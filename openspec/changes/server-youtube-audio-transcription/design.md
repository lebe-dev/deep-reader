# Design

## Context

Deep Reader is a single-binary Go service (`cmd/server`, Fiber v3, pure-Go SQLite via `modernc.org/sqlite` + embedded `goose` migrations) with an embedded SvelteKit 5 PWA (`frontend/`) and a native Kotlin/Compose Android app (`android/`).

Today, the backend extraction chain in `cmd/server/main.go` wraps `extract.New(cfg)` (`go-readability`) with `markdown.NewChain` (`markdown.new`) and `comments.NewRouter` (Hacker News). All other URLs - including YouTube links - flow to `markdown.new` or `go-readability`, producing broken HTML chrome articles (bug #4145). Meanwhile, the Android client already ships a complete on-device YouTube audio transcription pipeline (`youtubedl-android` + FFmpeg + OpenAI/OpenRouter audio transcription + optional outline model + Markdown formatter) that uploads finished transcripts to the server as `source_type = "audio"` and `content_format = "markdown"`. The backend already supports `model.SourceTypeAudio` in storage, ingestion (`AddText` / `ImportArticle`), Public API, MCP, and Web library/reader display, but has no server-side YouTube extractor, no audio transcription client, no audio configuration storage, and no `yt-dlp`/`ffmpeg` binaries in `Dockerfile`.

See `proposal.md` for motivation and `specs/*/spec.md` for behavioral contracts.

## Goals / Non-Goals

**Goals:**
- Introduce a clean, self-contained `internal/youtube` package implementing `ports.Extractor` and clean architecture boundaries (stdlib-only domain/ports, small consumer-defined interfaces, compile-time interface assertions, explicit wiring in `cmd/server/main.go`).
- Reuse the proven Android transcript format, URL parsing rules, MP3 chunking spec (16 kHz mono 32 kbps, 20-minute chunks), transcription request fallback chain (`verbose_json` -> `json` -> OpenRouter `input_audio`), and optional chapter outlining so server-produced and Android-produced transcripts are indistinguishable in the reader.
- Persist audio transcription configuration in SQLite (`audio_config` table) with write-only masked API key handling and first-boot `AUDIO_*` env seeding, plus deployment-level `YT_DLP_*` / `FFMPEG_PATH` env configuration.
- Keep `Pool.runFetch` clean by skipping HTML-only passes (`detectBotWall`, `html.UnescapeString`, `runNormalize`) for `model.SourceTypeAudio`.
- Add lean runtime support (`yt-dlp`, `ffmpeg`, `python3`) in `Dockerfile` and a clear Web PWA `Audio` settings tab + `AddArticleDialog` feedback.

**Non-Goals:**
- Modifying the native Android app (`android/`); Android keeps its on-device YouTube transcription workflow.
- Persisting mid-video audio chunk checkpoints in SQLite across server restarts (chunk-level HTTP retries run within a single fetch attempt; full job checkpointing can be revisited later if needed).
- Adding a separate `transcription_jobs` queue table on the server; YouTube videos flow through the standard `articles` two-stage pipeline (`queued -> fetching -> fetched -> enriching -> enriched`) with progress stage updates.
- Supporting arbitrary non-YouTube video sites or arbitrary uploaded audio files in this change.
- Introducing multi-profile audio provider tables (a single `audio_config` singleton row matches Android's single-provider design and avoids unnecessary UI complexity).

## Decisions

### 1. Clean Architecture boundaries and `internal/youtube` package layout
- **Decision**: Create `internal/youtube` organized around small interfaces and explicit dependency injection, keeping `internal/model` and `internal/ports` free of infrastructure imports:
  - `internal/model/audio.go` (or section in `internal/model/model.go`): Domain structs `AudioConfig`, `AudioConfigView`, `AudioConfigPatch`, `AudioTestRequest`, `AudioTestResult`, defaults, validation (`Validate`), and `MaskSecret` reuse.
  - `internal/ports/ports.go`: Extend `Store` with `GetAudioConfig(ctx) (model.AudioConfig, error)` and `UpdateAudioConfig(ctx, patch model.AudioConfigPatch) (model.AudioConfig, error)`. Add small consumer-oriented interfaces:
    - `AudioConfigResolver` (`GetAudioConfig(ctx) (model.AudioConfig, error)`) - satisfied by `*store.SQLite`.
    - `AudioTester` (`TestConnection(ctx, cfg model.AudioConfig) model.AudioTestResult`) - satisfied by `*youtube.TranscriptionClient` and injected into `api.Server` via `api.WithAudioTester(...)`.
    - Optional progress reporter hook via context or a small `StageReporter` callback (`func(stage string)`) so `internal/youtube` does not depend on `ports.Store` directly.
  - `internal/youtube/`:
    - `url.go`: Pure YouTube URL parser/validator mirroring Android `YouTubeUrl.kt` (`youtube.com`, `www.youtube.com`, `m.youtube.com`, `music.youtube.com`, `youtu.be`; `/watch?v=`, `/<id>`, `/shorts/`, `/live/`, `/embed/`, `/v/`, `/e/`; 11-char `[A-Za-z0-9_-]{11}` ID; canonical `https://www.youtube.com/watch?v=<id>`).
    - `router.go`: `Router` implementing `ports.Extractor` (`var _ ports.Extractor = (*Router)(nil)`). Matches supported YouTube video URLs and delegates to `Extractor` with NO fallback to `fallback` on failure; all other URLs pass through to `fallback`.
    - `errors.go`: Typed sentinel errors (`ErrAudioNotConfigured`, `ErrVideoUnavailable`, `ErrLiveStreamNotSupported`, `ErrAudioTooLong`, `ErrExtractorUnavailable`, `ErrDownloadFailed`, `ErrTranscodeFailed`, `ErrUnauthorized`, `ErrModelNotFound`, `ErrPayloadTooLarge`) plus a `TransientError` wrapper implementing `Retryable() bool { return true }` so `enrich.Pool` distinguishes terminal vs retryable failures cleanly.
    - `runner.go`: `MediaRunner` interface + `ExecMediaRunner` adapter invoking `yt-dlp` and `ffmpeg` / `ffprobe` via `exec.CommandContext` with strict argument lists (never shell interpolation), optional `--cookies` and `--proxy`, bounded stderr tail capture (2 KiB) for diagnostics without leaking secrets, duration measurement via `ffprobe` (falling back to chunk nominal duration if needed), and deterministic temp directory cleanup (`os.MkdirTemp("", "deep-reader-yt-*")` + `defer os.RemoveAll`).
    - `probe.go`: Pure JSON parser for `yt-dlp --dump-single-json` output (title, uploader/channel, duration, `is_live`/`live_status`, creator chapters) and duration/livestream validation.
    - `transcribe.go`: `TranscriptionClient` (dedicated `http.Client`, separate from `internal/llm`) implementing `{baseUrl}/audio/transcriptions` with `verbose_json` multipart -> `json` multipart -> OpenRouter base64 `input_audio` (`<= 10 MiB`) fallback, chunk-level retry with exponential backoff (2s, 6s, 18s; honors `Retry-After` capped at 60s), continuity prompt (tail of previous chunk), proportional splitting for untimed responses, and `TestConnection` using an embedded/generated 16 kHz mono silent WAV (`silentwav.go`).
    - `outline.go`: Best-effort `Outliner` calling `{baseUrl}/chat/completions` in ~20k-char windows when creator chapters have fewer than 2 entries and `outline_model` is non-empty, with `json_schema` -> `json_object` -> unrestricted fallback; any failure returns empty chapters and never fails extraction.
    - `format.go`: Pure Markdown formatter mirroring `TranscriptFormatter.kt` + `TranscriptText.kt` + `TranscriptMarkdown.kt` (overlap deduplication at chunk boundaries, chapter grouping with 1s lead tolerance, paragraph breaks on >=1.5s pause / >=380 chars sentence end / >=650 chars hard limit, `## [MM:SS](https://youtu.be/<id>?t=<sec>) Title` headings, timestamp-prefixed paragraphs, and line-leading Markdown marker escaping when timestamps are off).
    - `extractor.go`: `Extractor` coordinating concurrency semaphore (channel of size 1 by default to avoid parallel yt-dlp/ffmpeg CPU/disk spikes), config resolution, probe, download, transcode/split, sequential chunk transcription, optional outlining, and Markdown formatting.
- **Wiring in `cmd/server/main.go`**:
  - Extractor chain order: `youtube.NewRouter(comments.NewRouter(articleExtractor, comments.NewHackerNews(cfg)), ytExtractor)` (or inside the same composition block right before `markdown.Chain` / `comments.Router`, so YouTube URLs are claimed before `markdown.new` and `readability` ever see them).
  - Detect `yt-dlp` and `ffmpeg` availability via `exec.LookPath(cfg.YtDlpPath)` / `exec.LookPath(cfg.FFmpegPath)` (checked dynamically or at request time via a small helper so runtime binary installs are reflected without stale cache).
- **Rationale**: Mirrors `internal/comments.Router`'s proven no-fallback routing pattern, keeps all YouTube/audio logic cohesive in one package, satisfies `golang-clean-architecture` inward-dependency rules, and enables fast unit testing of URL parsing, probe parsing, chunk transcription, outlining, and formatting with fake `MediaRunner` and `httptest.Server`.
- **Alternatives considered**:
  - *Registering YouTube as a `comments.Source`*: Semantically wrong (`comments` implies discussion threads with `SourceTypeComments`) and would conflate comment APIs with heavy external media tooling.
  - *Spawning a separate YouTube worker pool and DB table*: Duplicates article lifecycle, sync, retry, and library card status mechanics already handled by `articles` + `enrich.Pool`.

### 2. Fetch-stage integration, progress reporting, and bot-wall hardening
- **Decision**:
  - Update `Pool.runFetch` (`internal/enrich/enrich.go`) so `skipHTMLCleanup := result.SourceType == model.SourceTypeComments || result.SourceType == model.SourceTypeAudio`. Both comment threads and audio transcripts are pre-formatted Markdown assembled from structured sources and must skip `detectBotWall`, `html.UnescapeString`, and `runNormalize`.
  - Pass an optional stage callback via context (e.g. `ports.WithProgressReporter(ctx, fn)`) from `Pool.runFetch` into `p.ex.Extract(ctx, a.SourceURL)` so `internal/youtube` can report live progress stages (`"Checking video"`, `"Downloading audio"`, `"Preparing audio"`, `"Transcribing (1/3)"`, `"Formatting transcript"`) via `store.SetProgressStage` without breaking the `ports.Extractor` method signature.
  - Add YouTube shell/footer boilerplate signatures (e.g. `"about press copyright contact us creators advertise developers"` / `"youtube, a google company"`) to `model.DefaultBotWallSignatures` (guarded by the existing `botWallMaxWords = 120` short-body check) so non-video YouTube URLs (channels, playlists, homepage) that fall through to web extraction are marked `blocked` instead of enriched as garbage prose.
  - Update `internal/api/handlers.go` (`extractArticle` / `mapExtractError`) so `POST /api/articles/extract` maps `ErrAudioNotConfigured` / `ErrExtractorUnavailable` to `503`, `ErrLiveStreamNotSupported` / `ErrAudioTooLong` to `400`, and other YouTube errors to `502`.
- **Rationale**: Preserves the exact `ports.Extractor` interface across all callers and tests while giving Web/API users clear per-stage progress during multi-minute transcriptions.
- **Alternatives considered**:
  - *Changing `ports.Extractor.Extract` signature to accept `articleID` and `Store`*: Breaks clean separation between extraction and persistence and forces `extractArticle` (`POST /api/articles/extract`, which has no article row) to pass dummy IDs.

### 3. SQLite schema (`00033_audio_config.sql`), env seeding, and REST API
- **Decision**: Add a singleton table `audio_config` (id = 1 with `CHECK (id = 1)`):
  ```sql
  CREATE TABLE IF NOT EXISTS audio_config (
      id                 INTEGER PRIMARY KEY CHECK (id = 1),
      base_url           TEXT    NOT NULL DEFAULT 'https://openrouter.ai/api/v1',
      model              TEXT    NOT NULL DEFAULT 'openai/gpt-transcribe',
      outline_model      TEXT    NOT NULL DEFAULT '',
      api_key            TEXT    NOT NULL DEFAULT '',
      language           TEXT    NOT NULL DEFAULT 'en',
      include_timestamps INTEGER NOT NULL DEFAULT 1,
      updated_at         TEXT    NOT NULL
  );
  ```
- **First-boot seeding (`store.seedAudioConfig`)**: On `NewSQLite`, if `audio_config` has 0 rows, insert row `id = 1` using `cfg.AudioAPIBaseURL`, `cfg.AudioAPIKey`, `cfg.AudioModel`, `cfg.AudioOutlineModel`, `cfg.AudioLanguage` (falling back to defaults for empty fields). Once the row exists, env vars never overwrite UI changes (identical to `seedLLMProvider`).
- **Deployment env vars (`internal/config/config.go`)**:
  - Seed-only: `AUDIO_API_BASE_URL`, `AUDIO_API_KEY`, `AUDIO_MODEL`, `AUDIO_OUTLINE_MODEL`, `AUDIO_LANGUAGE`.
  - Runtime deployment settings: `YT_DLP_PATH` (default `"yt-dlp"`), `FFMPEG_PATH` (default `"ffmpeg"`), `YT_DLP_COOKIES_FILE` (default `""`), `YT_DLP_PROXY` (default `""`), `YT_DLP_MAX_DURATION_SEC` (default `14400`).
  - Timeout/concurrency bounds: per-stage timeouts derived safely (e.g., probe 60s, download 15m, ffmpeg 10m, per-chunk HTTP request 5m) and a semaphore of 1 concurrent YouTube extraction per server instance.
- **Session-only HTTP endpoints (`internal/api`)**:
  - `GET /api/audio-config` -> `200` `model.AudioConfigView` (`base_url`, `model`, `outline_model`, `has_key`, `key_preview`, `language`, `include_timestamps`, `is_configured`, `yt_dlp_available`, `ffmpeg_available`, `updated_at`).
  - `PATCH /api/audio-config` -> `200` `model.AudioConfigView`. Uses pointer fields (`AudioConfigPatch`) so partial updates work cleanly; `api_key`: `nil` keeps stored key, `""` clears stored key, non-empty replaces stored key.
  - `POST /api/audio-config/test` (rate-limited with `translateRateLimiter` or dedicated light limiter) -> accepts `{base_url, model, api_key?, language?}`. If `api_key` is omitted/nil and `sameOrigin(req.BaseURL, stored.BaseURL)`, uses the stored key; if the origin differs, sends no stored key (preventing SSRF/key-exfiltration to an attacker-supplied host). Returns `200` `{status: "ok"|"unauthorized"|"model_not_found"|"unreachable"|"error", message?: string}`.
- **`GET /api/config` (`model.ServerInfo`)**: Add `audio_configured` (computed dynamically from `store.GetAudioConfig`), `yt_dlp_available`, `ffmpeg_available`, `yt_dlp_max_duration_sec`, `yt_dlp_cookies_configured`, `yt_dlp_proxy_configured`. Note: `GET /api/config` currently maps static `cfg` in `serverInfoFromConfig`; `getConfig` will populate the live `audio_configured` and binary availability fields alongside it.
- **Rationale**: Matches `llm_providers` security model (write-only secrets, masked preview, session-only endpoints, never synced into browser IndexedDB/outbox) while protecting stored keys from origin-switching exfiltration during connection testing.

### 4. Docker runtime image (`alpine:3.24`)
- **Decision**: Update Stage 3 (`runtime`) in `Dockerfile` to install `ffmpeg`, `python3`, and `yt-dlp` via `apk add --no-cache ca-certificates tzdata wget ffmpeg python3 yt-dlp` (verifying package availability on Alpine 3.24 during implementation; if Alpine's `yt-dlp` package is outdated or absent, install the official standalone `yt-dlp` binary from GitHub releases with pinned version/checksum alongside `python3` and `ffmpeg`).
- **JS runtime note for `yt-dlp`**: Recent YouTube signature/n-challenge changes in `yt-dlp` may require an external JS runtime (such as `deno` or `nodejs`) for some videos or formats. Because adding a full JS runtime increases image size, start with `ffmpeg`, `python3`, and `yt-dlp` and evaluate adding lightweight `nodejs` (or `quickjs`/`deno` if available on Alpine 3.24) during implementation/Docker build verification; document cookies (`YT_DLP_COOKIES_FILE`), proxy (`YT_DLP_PROXY`), and JS runtime behavior in `.env.example` and architecture docs.
- **Rationale**: Keeps the single-container deployment self-contained without needing a sidecar container.

### 5. Web PWA UI (`AudioSettings.svelte`, `ServerSettings.svelte`, `AddArticleDialog.svelte`)
- **Decision**:
  - Add `Audio` tab to `frontend/src/routes/settings/+page.svelte` right after `LLM`. Support `?tab=<name>` URL query parameter initialization so deep links (`/settings?tab=audio`) open the tab directly.
  - Create `frontend/src/lib/components/settings/AudioSettings.svelte` following `LlmProvidersSettings.svelte` conventions (Svelte 5 `$state`/`$derived`, shadcn `Card`, `Button`, `Input`, `Label`, `Switch`, `Badge`, `svelte-sonner` toasts, `syncStatus.online` gating):
    - Preset chips: `OpenRouter` (`https://openrouter.ai/api/v1`, `openai/gpt-transcribe`, `openai/gpt-4o-mini` / matching Android preset defaults) and `OpenAI` (`https://api.openai.com/v1`, `whisper-1`, `gpt-4o-mini` - note: verify exact model defaults with Android `AudioProviderPreset` or standard stable OpenAI/OpenRouter model IDs).
    - Provider card: `Base URL`, `Transcription model`, `Outline model (optional)`, `API key` (password input with saved preview + `Clear key` button), `Test connection`, `Save`.
    - Transcript options card: `Language` input (`en`, `auto`, or ISO-639-1 code) and `Include timestamps` switch.
    - Warning banner when `yt_dlp_available` or `ffmpeg_available` is `false`.
  - Update `frontend/src/lib/components/settings/ServerSettings.svelte` to add an `Audio` section displaying the new `ServerInfo` fields.
  - Update `frontend/src/lib/sync/store.svelte.ts` (or expose `serverInfo` reactively on `syncStatus`) so `AddArticleDialog.svelte` can check `serverInfo?.audio_configured` and binary availability when a user types/pastes a YouTube video URL:
    - Add a small shared helper `isYouTubeVideoUrl(raw: string): boolean` in `frontend/src/lib/components/library/library-utils.ts` mirroring `YouTubeUrl` rules.
    - When a YouTube video URL is entered:
      - If server audio is configured and tools are available: show a subtle hint ("YouTube audio will be transcribed on the server.").
      - If server audio is not configured (or tools are unavailable): show a non-blocking warning ("YouTube transcription is not set up on the server.") with a link to `/settings?tab=audio` ("Open Audio settings").
- **Rationale**: Keeps Web settings aligned with Android's Audio settings mental model, applies concise UX copy without jargon, and never blocks submission in case `serverInfo` in IndexedDB is slightly stale.

## Risks / Trade-offs

- **Risk**: YouTube rate-limiting, bot checks, or player signature changes can break `yt-dlp` in datacenter IPs.
  - **Mitigation**: Support `YT_DLP_COOKIES_FILE` and `YT_DLP_PROXY` deployment env vars, document JS runtime requirements for `yt-dlp`, surface clear `fetch_failed` errors without falling back to HTML scraping, and never retry terminal errors blindly.
- **Risk**: Long YouTube videos (up to 4 hours) take several minutes to download, transcode, and transcribe, potentially blocking an enrichment worker slot.
  - **Mitigation**: Guard YouTube extractions with a semaphore (concurrency 1) and per-stage timeouts, report live progress stages (`Downloading audio`, `Transcribing (2/4)`, etc.) so the UI reflects activity, and delete temp directories via `defer os.RemoveAll` on every exit path.
- **Risk**: Adding `ffmpeg`, `python3`, and `yt-dlp` increases the runtime Docker image size compared to pure `alpine:3.24`.
  - **Mitigation**: Install minimal Alpine packages with `--no-cache` and no build toolchains in the final stage; document the footprint trade-off.
- **Risk**: `POST /api/audio-config/test` could be abused to exfiltrate the stored API key to an arbitrary URL or probe internal network hosts.
  - **Mitigation**: Only reuse the stored API key when the test request's `base_url` matches the stored `base_url` scheme+host+port (`sameOrigin`), keep the endpoint session-authenticated and rate-limited, and never return raw upstream response bodies or credentials.
- **Risk**: Long `POST /api/articles/extract` calls for YouTube videos could exceed default HTTP reverse-proxy timeouts.
  - **Mitigation**: Document that `POST /api/articles` (asynchronous queue) is the primary path for YouTube URLs; `POST /api/articles/extract` respects request context cancellation and cleans up processes/temp files if the caller disconnects.

## Migration Plan

1. Apply database migration `00033_audio_config.sql` automatically via embedded `goose` on startup; existing databases gain the singleton `audio_config` table with default values (or seeded from `AUDIO_*` env vars on first boot).
2. Existing articles, Android clients, and Web clients remain fully backward-compatible: `ServerInfo` adds only optional fields, and `source_type = "audio"` is already supported across backend, Web, and Android.
3. Rollback: Removing or reverting the server binary requires no destructive schema changes (`audio_config` can remain unused or be rolled back via the `goose Down` statement).
