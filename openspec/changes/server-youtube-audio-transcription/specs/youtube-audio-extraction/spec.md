# Spec Delta

## Purpose

Extracts and transcribes YouTube videos on the server into structured Markdown transcripts with chapter headings and clickable timestamps, routing YouTube URLs directly to the audio pipeline without scraping YouTube HTML pages.

## ADDED Requirements

### Requirement: YouTube URL recognition and non-fallback routing
The server extraction pipeline SHALL recognize single-video YouTube URLs across supported YouTube hosts (`youtube.com`, `www.youtube.com`, `m.youtube.com`, `music.youtube.com`, `youtu.be`) and route them exclusively to the YouTube audio extractor before web-page extractors run. A failed YouTube extraction SHALL never fall back to HTML or Markdown web-scraping extractors.

#### Scenario: Supported YouTube video URL bypasses web extractors
- **WHEN** a user submits a valid single-video YouTube URL (`/watch?v=<id>`, `youtu.be/<id>`, `/shorts/<id>`, `/live/<id>`, `/embed/<id>`, `/v/<id>`, or `/e/<id>` with an 11-character video ID) through `POST /api/articles`, `POST /api/v1/articles`, MCP `add_article`, or `POST /api/articles/extract`
- **THEN** the server routes extraction to the YouTube audio extractor and produces canonical URL `https://www.youtube.com/watch?v=<id>`, `source_type = "audio"`, and `content_format = "markdown"`

#### Scenario: YouTube extraction failure never falls back to HTML scraping
- **WHEN** a supported YouTube video URL fails during configuration check, metadata probing, audio download, transcoding, or transcription
- **THEN** the server returns the YouTube extraction error directly, does NOT invoke `markdown.new` or HTML readability extraction, and marks the article `fetch_failed` with an actionable error message

#### Scenario: Non-video YouTube page is not scraped as a normal article
- **WHEN** a non-video YouTube URL (such as a channel, homepage, or playlist page) yields YouTube shell or footer boilerplate during web extraction
- **THEN** bot-wall detection blocks the boilerplate page before enrichment instead of spending translation tokens on YouTube chrome

### Requirement: Metadata probe, safety limits, and audio preparation
Before downloading audio, the server SHALL probe video metadata (`id`, `title`, `author`, `duration`, `is_live`, creator `chapters`), reject active livestreams and videos over `YT_DLP_MAX_DURATION_SEC` (default 14400 seconds), download an audio-only stream, transcode it to 16 kHz mono 32 kbps MP3, and split long audio into sequential 20-minute chunks while cleaning up temp files on exit.

#### Scenario: Active livestream is rejected as terminal error
- **WHEN** the metadata probe reports an active livestream
- **THEN** extraction fails immediately without downloading audio or retrying, recording a clear error indicating that active livestreams are not supported

#### Scenario: Video exceeding maximum duration is rejected
- **WHEN** the metadata probe reports a duration greater than the configured maximum duration
- **THEN** extraction fails immediately without downloading audio or retrying, recording an error stating the duration limit

#### Scenario: Long video is transcoded and split into bounded chunks
- **WHEN** a valid 55-minute video is extracted (exceeding 20 minutes or 18 MiB)
- **THEN** the server downloads an audio-only track, transcodes it to 16 kHz mono 32 kbps MP3, splits it into three sequential chunks of up to 20 minutes each, and measures each chunk's duration for timestamp offsets

#### Scenario: Temporary working directory is always removed
- **WHEN** a YouTube extraction finishes, fails, times out, or is canceled via context cancellation
- **THEN** any running external process is terminated and the per-job temporary directory containing raw and chunked audio files is deleted

### Requirement: Audio-model transcription with compatibility fallbacks
The server SHALL transcribe audio chunks sequentially against `{baseUrl}/audio/transcriptions` with previous-chunk continuity prompts and configured language (`auto` omits language), trying `verbose_json` multipart first, falling back to `json` multipart on HTTP 400/415/422, and falling back to OpenRouter base64 `input_audio` JSON when targeting `openrouter.ai` for chunks up to 10 MiB.

#### Scenario: Verbose multipart response preserves segment timestamps
- **WHEN** the configured transcription endpoint accepts `verbose_json` multipart requests and returns timed segments
- **THEN** the server shifts each segment's `start` and `end` timestamps by the chunk's cumulative playback offset and concatenates the timeline across chunks

#### Scenario: Provider rejecting verbose multipart falls back cleanly
- **WHEN** the configured transcription endpoint rejects `verbose_json` with HTTP 400, 415, or 422
- **THEN** the server retries the chunk with plain `json` multipart, and if targeting OpenRouter with a chunk of at most 10 MiB and multipart is still rejected, retries with the base64 `input_audio` JSON body

#### Scenario: Untimed transcript text receives proportional offsets
- **WHEN** the transcription provider returns plain `text` without a `segments` array
- **THEN** the server splits the text along sentence boundaries and assigns proportional timestamps across the chunk duration so formatting and outlining still succeed

#### Scenario: Transient vs terminal transcription errors are classified accurately
- **WHEN** the transcription provider returns HTTP 429 or 5xx or encounters a transient network error
- **THEN** the client retries the chunk with bounded exponential backoff (honoring `Retry-After` up to 60 seconds) before failing; HTTP 401/403, 404, and 413 fail immediately as non-retryable terminal errors without logging secrets or transcript text

### Requirement: Optional chapter outlining and Markdown transcript formatting
The server SHALL format segments into Markdown matching Deep Reader's transcript contract: deduplicating chunk-boundary overlap, grouping chapters and paragraphs, escaping leading Markdown markers when timestamps are off, and prefixing `##` headings and paragraphs with clickable `[MM:SS]` links when `include_timestamps` is enabled. Creator chapters with 2+ sections SHALL take precedence over optional `outline_model` outlining.

#### Scenario: Creator chapters become Markdown headings with timestamp links
- **WHEN** a video has two or more creator chapters and `include_timestamps` is true
- **THEN** the output Markdown contains `## [MM:SS](https://youtu.be/<id>?t=<sec>) <Chapter Title>` (or `[H:MM:SS]`) headings followed by paragraphs broken on pauses >= 1.5s, sentence boundaries after 380 characters, or 650 characters hard limit

#### Scenario: Outline model failure degrades gracefully
- **WHEN** a video has fewer than two creator chapters, `outline_model` is set, and the `{baseUrl}/chat/completions` outline call fails or returns invalid JSON
- **THEN** transcription still succeeds and formats the transcript without generated chapter headings

### Requirement: Fetch-stage handling and bounded server concurrency
The enrichment fetch stage SHALL skip HTML bot-wall checks, HTML entity unescaping, and HTML-oriented normalization for extracted records with `source_type = "audio"` (matching `source_type = "comments"`). Concurrent YouTube extractions on the server SHALL be bounded so external audio downloads and transcodes cannot exhaust server resources.

#### Scenario: Audio extract bypasses HTML post-processing in fetch stage
- **WHEN** the fetch stage receives an extraction result with `source_type = "audio"` and `content_format = "markdown"`
- **THEN** it skips bot-wall detection, HTML entity unescaping, and text normalization, tokenizes and lemmatizes the Markdown transcript, persists `source_type = "audio"` and `content_format = "markdown"`, and advances the article to `fetched`

#### Scenario: Unconfigured audio provider fails fast without retry loop
- **WHEN** a user submits a YouTube video URL while no valid audio transcription configuration is stored on the server
- **THEN** extraction returns a terminal `audio transcription is not configured` error immediately so the article transitions directly to `fetch_failed` with guidance to configure Audio settings

### Requirement: Container runtime tools for server extraction
The production container runtime image SHALL include `yt-dlp`, `ffmpeg`, and `python3` so server-side YouTube extraction works out of the box in Docker deployments while remaining non-root and lean.

#### Scenario: Runtime container executes yt-dlp and ffmpeg as non-root user
- **WHEN** the server runs inside the built container image as the non-root application user
- **THEN** both `yt-dlp` and `ffmpeg` are resolvable on `PATH` (or via `YT_DLP_PATH` / `FFMPEG_PATH`) and can write temporary files to the system temp directory
