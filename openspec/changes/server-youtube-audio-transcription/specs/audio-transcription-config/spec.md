# Spec Delta

## Purpose

Persists and exposes server-side audio transcription provider settings and deployment runtime options in SQLite and via session-authenticated REST endpoints, protecting API keys with write-only masked semantics and offering a silent-WAV connection check.

## ADDED Requirements

### Requirement: Persistent audio transcription configuration with first-boot env seeding
The server SHALL store audio transcription settings in a singleton SQLite record (`base_url`, `model`, `outline_model`, `api_key`, `language`, `include_timestamps`, `updated_at`) with built-in defaults, and SHALL seed the record on first boot from optional `AUDIO_*` environment variables only when no record exists yet.

#### Scenario: Fresh database seeds audio config from environment variables
- **WHEN** the server starts against a database with no `audio_config` row and any of `AUDIO_API_BASE_URL`, `AUDIO_API_KEY`, `AUDIO_MODEL`, `AUDIO_OUTLINE_MODEL`, or `AUDIO_LANGUAGE` are set
- **THEN** the server initializes the singleton `audio_config` row with the provided values (defaulting omitted fields to `https://openrouter.ai/api/v1`, `openai/gpt-transcribe`, `en`, and `include_timestamps = true`) and uses the database row as the authoritative runtime source thereafter

#### Scenario: Subsequent restarts preserve UI-edited audio config
- **WHEN** a user edits audio transcription settings via the API and the server later restarts with different `AUDIO_*` environment variables
- **THEN** the server keeps the stored database values and does not overwrite them with environment variables

### Requirement: Deployment-level extractor runtime environment configuration
The server SHALL support deployment-level environment variables for external binary execution and safety guards (`YT_DLP_PATH`, `FFMPEG_PATH`, `YT_DLP_COOKIES_FILE`, `YT_DLP_PROXY`, and `YT_DLP_MAX_DURATION_SEC` defaulting to 14400 seconds) and SHALL fail startup validation on invalid values.

#### Scenario: Invalid duration limit fails configuration validation
- **WHEN** `YT_DLP_MAX_DURATION_SEC` is set to zero or a negative integer
- **THEN** server startup configuration validation returns an error identifying `YT_DLP_MAX_DURATION_SEC`

#### Scenario: Optional cookies and proxy flags are passed only when configured
- **WHEN** `YT_DLP_COOKIES_FILE` or `YT_DLP_PROXY` is non-empty
- **THEN** `yt-dlp` invocations include `--cookies <path>` and/or `--proxy <url>` without logging credentialed proxy URLs or cookie file contents

### Requirement: Session-authenticated audio configuration REST API
The server SHALL expose session-authenticated `GET /api/audio-config` and `PATCH /api/audio-config` endpoints (inaccessible to personal API tokens) returning masked key previews, configuration readiness, and binary availability, while treating `api_key` as write-only on update.

#### Scenario: Reading audio config never exposes the raw API key
- **WHEN** an authenticated session user calls `GET /api/audio-config` after saving an API key
- **THEN** the server responds with HTTP 200 containing `has_key: true`, a masked `key_preview` (bullets plus last four characters), `is_configured`, `yt_dlp_available`, `ffmpeg_available`, and no raw `api_key` field

#### Scenario: Updating settings without api_key preserves the stored secret
- **WHEN** an authenticated session user calls `PATCH /api/audio-config` changing `model` or `language` while omitting `api_key` (or passing `null`)
- **THEN** the server persists the updated fields and retains the previously stored API key; passing `api_key: ""` clears the stored key and passing a non-empty string replaces it

#### Scenario: Hosted cloud endpoints require an API key to count as configured
- **WHEN** `base_url` points to `openrouter.ai` or `api.openai.com` with an empty `api_key`
- **THEN** `is_configured` is `false`; when `base_url` points to a self-hosted HTTP/HTTPS endpoint with a non-empty `model`, `is_configured` is `true` even without an API key

#### Scenario: Invalid patch payload is rejected with HTTP 400
- **WHEN** `PATCH /api/audio-config` supplies a non-HTTP(S) `base_url`, an empty `base_url` or `model`, or an invalid `language` (neither `"auto"` nor a valid 2-letter ISO-639-1 code)
- **THEN** the server rejects the request with HTTP 400 and leaves the stored configuration unchanged

#### Scenario: API bearer token cannot access audio configuration routes
- **WHEN** a client sends a `/api/v1` personal API token to `GET /api/audio-config`, `PATCH /api/audio-config`, or `POST /api/audio-config/test`
- **THEN** the server rejects the request with HTTP 401

### Requirement: Silent-WAV provider connection test endpoint
The server SHALL expose a rate-limited, session-authenticated `POST /api/audio-config/test` endpoint that probes the submitted transcription provider without retries using a generated silent WAV sample and returns a structured status (`ok`, `unauthorized`, `model_not_found`, `unreachable`, or `error`).

#### Scenario: Connection test succeeds with stored key on same origin
- **WHEN** an authenticated session user submits `POST /api/audio-config/test` targeting the same scheme, host, and port as the saved `base_url` and omits `api_key`
- **THEN** the server uses the stored API key to probe the provider with a silent WAV (with a single OpenRouter `input_audio` fallback if multipart is rejected on `openrouter.ai`) and returns HTTP 200 `{status: "ok"}` on acceptance

#### Scenario: Connection test never sends stored key to a different origin
- **WHEN** an authenticated session user submits `POST /api/audio-config/test` with a different origin from the saved `base_url` and omits `api_key`
- **THEN** the server does NOT attach the stored API key to the outbound probe request

#### Scenario: Connection test classifies provider errors cleanly
- **WHEN** the provider responds with HTTP 401/403, HTTP 404, or cannot be reached
- **THEN** the server returns HTTP 200 with structured `status` (`"unauthorized"`, `"model_not_found"`, or `"unreachable"`) and a concise user-facing message without leaking keys or raw upstream details

### Requirement: Non-secret audio runtime status in bootstrap config
`GET /api/config` (`ServerInfo`) SHALL expose non-secret audio deployment fields (`audio_configured`, `yt_dlp_available`, `ffmpeg_available`, `yt_dlp_max_duration_sec`, `yt_dlp_cookies_configured`, `yt_dlp_proxy_configured`) so clients can inspect readiness without exposing secrets or credentialed paths.

#### Scenario: Bootstrap config reports live audio readiness
- **WHEN** an authenticated client calls `GET /api/config`
- **THEN** `server_info` includes `audio_configured` (reflecting the current database config), binary availability flags, and non-secret deployment limits without exposing API keys, cookie paths, or proxy credentials
