# Proposal

## Why

Adding a YouTube link through the Web PWA, Public API, or MCP currently routes the URL through `markdown.new` or `go-readability`, scraping YouTube HTML chrome and footer boilerplate into broken articles (bug #4145) because audio transcription only exists on-device in Android. Adding a server-side YouTube audio extraction and transcription engine fixes YouTube URL ingestion on the server and makes video transcription available from any browser or API client while keeping Android's on-device workflow untouched.

## What Changes

- Add a server-side YouTube extraction and transcription package (`internal/youtube`) implementing `ports.Extractor`, wired before `markdown.Chain` in `cmd/server/main.go`, that routes supported YouTube video URLs (`youtube.com/watch`, `youtu.be/`, `youtube.com/shorts/`, `youtube.com/live/`, `youtube.com/embed/`, `m.youtube.com`, `music.youtube.com`) without ever falling back to HTML or `markdown.new` scraping.
- Implement the three-stage server audio pipeline mirroring the proven Android contract: `yt-dlp` metadata probe and audio download -> `ffmpeg` 16 kHz mono 32 kbps MP3 transcoding and 20-minute chunking -> audio-model transcription (`{baseUrl}/audio/transcriptions` `verbose_json` with `json` fallback, plus OpenRouter base64 `input_audio` fallback for chunks up to 10 MiB) -> optional chapter outlining (`outline_model`) -> Markdown transcript formatting with `##` chapter headings and clickable `[MM:SS]` links.
- Update `Pool.runFetch` in `internal/enrich/enrich.go` so extracted records with `source_type = "audio"` skip HTML bot-wall detection, HTML entity unescaping, and HTML-oriented normalization (matching `source_type = "comments"`), and harden `detectBotWall` against YouTube stub/footer boilerplate on non-video YouTube pages.
- Add SQLite persistence (`audio_config` singleton table with migration `00033_audio_config.sql`), first-boot environment seeding (`AUDIO_API_BASE_URL`, `AUDIO_API_KEY`, `AUDIO_MODEL`, `AUDIO_OUTLINE_MODEL`, `AUDIO_LANGUAGE`), and deployment-level environment configuration (`YT_DLP_PATH`, `FFMPEG_PATH`, `YT_DLP_COOKIES_FILE`, `YT_DLP_PROXY`, `YT_DLP_MAX_DURATION_SEC`).
- Add session-authenticated REST endpoints (`/api/audio-config` GET/PATCH and `/api/audio-config/test` POST using a silent WAV probe) with write-only masked API key handling consistent with `/api/llm-providers`, and surface non-secret runtime availability/config fields in `GET /api/config` (`ServerInfo`).
- Extend the runtime stage of `Dockerfile` (`alpine:3.24`) with `yt-dlp`, `ffmpeg`, and `python3` (plus documenting optional JS runtime considerations for `yt-dlp`) while keeping the image lean.
- Add a Web PWA `Audio` tab in `frontend/src/routes/settings/+page.svelte` (OpenRouter/OpenAI presets, base URL, model, outline model, write-only API key, language, timestamps toggle, and connection test), show deployment audio settings in `ServerSettings.svelte`, and provide clear YouTube URL handling and unconfigured-provider guidance in `AddArticleDialog.svelte`.
- Android remains on-device for YouTube transcription; no Android changes are included in this change.

## Capabilities

### New Capabilities
- `youtube-audio-extraction`: Server-side YouTube URL routing, `yt-dlp` probing and audio download, `ffmpeg` transcoding/chunking, OpenAI-compatible and OpenRouter audio-model transcription, optional chapter outlining, Markdown formatting, terminal error classification without HTML fallback, and audio-aware fetch-stage handling.
- `audio-transcription-config`: Server-side SQLite persistence, first-boot environment seeding, deployment runtime env vars, session-authenticated `/api/audio-config` CRUD and silent-WAV connection test endpoints, and `ServerInfo` status exposure.
- `web-audio-settings`: Web PWA Audio settings tab, Server tab audio runtime rows, and YouTube URL feedback in the Web Add dialog.

### Modified Capabilities
<!-- No existing specs exist under openspec/specs/. -->

## Impact

- **Backend (`cmd/server`, `internal/`)**: New `internal/youtube` package (router, URL parser, `yt-dlp`/`ffmpeg` runner, transcription client, outliner, formatter, silent WAV helper), updates to `internal/config`, `internal/model`, `internal/ports`, `internal/store` (+ migration `00033_audio_config.sql`), `internal/api`, `internal/enrich`, and `cmd/server/main.go`.
- **Container & Deployment**: `Dockerfile` runtime stage adds `yt-dlp`, `ffmpeg`, and `python3`; `.env.example` documents new `AUDIO_*` and `YT_DLP_*` / `FFMPEG_PATH` variables.
- **Web Frontend (`frontend/`)**: New `AudioSettings.svelte` component, updates to `routes/settings/+page.svelte`, `ServerSettings.svelte`, `AddArticleDialog.svelte`, `lib/api.ts`, `lib/types.ts`, and `lib/sync/store.svelte.ts`.
- **Documentation**: Updates to `docs/architecture/backend.md`, `docs/architecture/frontend.md`, and `docs/architecture/data-flows.md` once implemented.
- **Out of Scope**: Native Android client (`android/`), which continues running its on-device YouTube transcription queue unchanged.
