# Spec Delta

## Purpose

Adds Web PWA settings controls for configuring and testing server-side audio transcription, displays audio runtime status on the Server settings tab, and provides clear YouTube link feedback in the Web Add dialog.

## ADDED Requirements

### Requirement: Web Settings Audio tab for server audio transcription
The Web PWA Settings page SHALL include an `Audio` tab beside `LLM` backed directly by `/api/audio-config` and `/api/audio-config/test` (never writing secrets to IndexedDB or the offline outbox), exposing provider presets, endpoint/model/write-only key fields, connection testing, transcript options, and server tool status.

#### Scenario: Switching provider presets updates endpoint and models
- **WHEN** a user selects the `OpenAI` or `OpenRouter` preset chip in Settings > Audio
- **THEN** the form fills the preset `Base URL`, `Transcription model`, and `Outline model` while leaving the `API key` input untouched

#### Scenario: Saving provider settings preserves an existing key when field is blank
- **WHEN** a user already has a saved API key (shown via masked status with a `Clear key` action), edits `Transcription model`, `Language`, or `Include timestamps`, leaves `API key` blank, and clicks `Save`
- **THEN** the Web UI sends `PATCH /api/audio-config` without `api_key`, keeps the stored key intact, and displays a confirmation toast

#### Scenario: Testing connection reports actionable result
- **WHEN** a user clicks `Test connection` in Settings > Audio
- **THEN** the Web UI calls `POST /api/audio-config/test` with the current form values and shows a clear status message indicating success, rejected key, missing model, or unreachable host

#### Scenario: Missing server tools and offline state are surfaced clearly
- **WHEN** the browser is offline or the server reports `yt_dlp_available = false` or `ffmpeg_available = false`
- **THEN** offline mode disables edits with a concise connection notice, and missing server tools display a clear read-only warning explaining that server-side YouTube extraction requires `yt-dlp` and `ffmpeg`

### Requirement: Server settings tab displays audio runtime deployment info
The Web PWA `Server` settings tab SHALL include an `Audio` section showing the non-secret audio runtime fields received from `GET /api/config` (`server_info`): audio configured status, `yt-dlp` availability, `ffmpeg` availability, max duration limit, and whether cookies or proxy are configured.

#### Scenario: Server tab renders audio runtime rows
- **WHEN** a user opens Settings > Server after syncing with the server
- **THEN** the `Audio` section displays the live status values from `server_info` without showing secrets

### Requirement: Web Add dialog YouTube URL feedback
When a user enters a supported YouTube video URL in the Web `AddArticleDialog` URL tab, the dialog SHALL recognize it and show a concise transcription hint when server audio is ready, or a non-blocking setup notice linking to Settings > Audio when server audio is not configured or tools are missing.

#### Scenario: Pasting a YouTube link when server audio is not configured shows setup notice
- **WHEN** `server_info.audio_configured` is `false` (or extractor tools are unavailable) and the user enters `https://www.youtube.com/watch?v=dQw4w9WgXcQ` in `AddArticleDialog`
- **THEN** the dialog displays a non-blocking warning stating that server audio transcription is not set up, with a link to `/settings?tab=audio`

#### Scenario: Pasting a YouTube link when server audio is configured shows transcription hint
- **WHEN** `server_info.audio_configured`, `yt_dlp_available`, and `ffmpeg_available` are all `true` and the user enters a YouTube video URL in `AddArticleDialog`
- **THEN** the dialog displays a brief hint that the video audio will be transcribed on the server and queues the URL normally on submit

#### Scenario: Settings page honors tab query parameter for deep links
- **WHEN** a user navigates to `/settings?tab=audio` from the Add dialog setup notice
- **THEN** the Settings page opens directly with the `Audio` tab selected
