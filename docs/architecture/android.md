# Android Client

The Android client is a native Kotlin application in `android/` (`applicationId = "ru.tinyops.deepreader"`, `minSdk = 34`, `targetSdk = 36`). It runs in one of two operating modes: standalone on the device, or connected to a Deep Reader server with offline-first sync. Room holds the library in both modes, so reading, vocabulary capture, and library edits work without a network connection.

```mermaid
flowchart LR
    UI["Compose UI (:app)"] --> VM["View models"]
    VM --> Repo["Mode-aware repositories"]
    Repo --> Room["Room library and cache"]
    Repo --> Outbox["Outbox table"]
    Repo --> Sched["LocalPipelineScheduler"]
    Sched --> Pipe["LocalPipelineWorker"]
    Sched --> Trans["LocalTranslationWorker"]
    Pipe --> Extract["LocalExtractorRouter"]
    Pipe --> Chat["ChatCompletionsClient"]
    Trans --> Chat
    Repo --> Img["ArticleImagePrefetcher"]
    Repo --> TransRepo["TranscriptionRepository"]
    TransRepo --> TWorker["YoutubeTranscriptionWorker"]
    TWorker --> Ytdlp["yt-dlp + FFmpeg"]
    TWorker --> Whisper["AudioTranscriptionClient"]
    TWorker --> Room
    Sync["SyncEngine"] --> Outbox
    Sync --> Room
    Sync --> API["HTTP API (Retrofit)"]
    Work["WorkManager"] --> Sync
    Core[":core domain"] -.-> VM
    Core -.-> Sync
    Core -.-> Pipe
    Core -.-> TWorker
```

## Modules

| Module | Kind | Responsibility |
|---|---|---|
| `:core` | Pure Kotlin/JVM | Wire models and serialization, reader engine, vocabulary engines, library and words utilities, publish utilities, and the deterministic pipeline engine. No Android dependencies, so its tests run on the JVM. |
| `:app` | Android application | Compose UI, Hilt dependency graph, Room, Retrofit/OkHttp, DataStore, WorkManager, Coil, Sentry. |

`:core` holds the parts that are shared with the web and backend semantics:

- `core/model/` - DTOs matching `internal/model/model.go`, plus the enums, settings models, and `SettingsDefaults`.
- `core/serialization/` - `DeepReaderJson` configuration, null-to-empty-list serializers, and timestamp helpers.
- `core/reader/` - `MarkdownBlocks` (line-based Markdown parser that preserves token offsets and scans inline emphasis across links and images), `ReaderUtils`, and `Utf8OffsetMapper`.
- `core/vocab/` - canonical entry keys, tap capture, reader overlay resolution, and the pending translation queue.
- `core/library/`, `core/words/`, `core/publish/` - sorting, filtering, progress, search, and public-page formatting rules.
- `core/ingest/` - URL normalization and hashing, ULID generation, and title derivation.
- `core/tokenize/`, `core/lemma/` - byte-offset tokenizer and the bundled English lemmatizer.
- `core/markdown/`, `core/comments/` - Markdown cleanup, YAML frontmatter parsing, and format detection, Hacker News thread rendering, and Markdown image URL discovery.
- `core/enrich/` - bot-wall detection, chunk splitting, known-vocabulary filtering, normalization guard, enrichment sanitizing and merging, and prompt building.
- `core/transcript/` - YouTube link parsing and validation, transcript formatting into Markdown chapters and timestamped paragraphs, and escaping that keeps spoken prose from being read as Markdown blocks.
- `core/pipeline/` - built-in enrichment, summary, normalize, and translate prompts plus the default bot-wall signatures.
- `core/motioncues/` (`ru.tinyops.deepreader.core.motioncues`) - sensor models (`MotionSensorSample`, `VehicleMotionState`, `MotionCueOffset`, `MotionCueFrame`), `SensorAxisRemapper`, `GravityFallbackFilter`, `VehicleMotionDetector`, `MotionCuePhysics`, and `MotionCuesEngine`.

The vocabulary normalization test reads `../internal/vocab/testdata/normalize_golden.json`, so Kotlin keys stay identical to the Go and TypeScript implementations.

## Operating Modes

`AppMode` is stored in `AuthState` next to the server credentials:

| Mode | Meaning | Entry point |
|---|---|---|
| `UNCONFIGURED` | Fresh install, no choice made yet. | Connect |
| `LOCAL` | Standalone: everything runs on the device, no server is needed. | Library |
| `SERVER` | Connected to a Deep Reader server with offline-first sync. | Library, or Setup/Login when the session is missing |

`ConnectScreen` offers "Use on this device" as the primary path and a server section with the URL field and Connect action. Choosing standalone seeds `SettingsDefaults.defaultSettings()` into the `sync_state` singleton when no snapshot exists and writes `AppMode.LOCAL`; connecting to a server stores the URL and session and writes `AppMode.SERVER`.

`AuthGate` resolves the start destination from the stored mode before it looks at the credentials: local mode opens the library without a probe or a sync request, unconfigured opens Connect, and server mode keeps the session and probe routing (Setup for a server without an account, Login without a session, Library with a token, online or not). A `401` clears the session and returns the user to Login while leaving the outbox intact.

`ShareReceiverActivity` treats local mode as ready, accepts a server share only with a non-blank URL and a token, and shows a setup prompt on an unconfigured install.

## Application Shell

`DeepReaderApp` is the Hilt application: it installs Sentry when a DSN is configured, starts `SyncTriggers`, sweeps orphaned transcription cache directories in the background, and provides the app-wide Coil image loader.

`MainActivity` renders edge-to-edge Compose content, reads `deepreader://article/<id>` and `deepreader://library` intents, drives `MotionCuesController` in `onStart`/`onStop`, and renders `VehicleMotionCuesOverlay` above `DeepReaderNavHost`.

Navigation uses typed Compose routes (`ui/navigation/Routes.kt`): Connect, Setup, Login, Library, Reader, Words, and Settings. `SettingsRoute` carries an optional section name, so a hint can open a specific section. A `deepreader://settings/<section>` link opens the same hub from outside the app, which the library and the share sheet use to send the user straight to the audio provider settings when no Whisper provider is configured.

`AppScaffold` provides a bottom `NavigationBar` on compact widths and a `NavigationRail` on medium and expanded widths. Each page renders its own header; the theme is chosen in the Appearance settings section.

## Application Log

`AppLog` always records at debug level into a bounded in-memory buffer and three rotating files of 1 MB each under `files/logs`. The App log section in Settings only controls whether the entries are visible: the switch is off by default, and the viewer filters the buffer to Info (Info, Warn, Error), Error, or Debug. The same section offers a share action.

The share action writes a ZIP to `cache/app_log` and hands it to Android Share through a cache-scoped `FileProvider`. The archive contains `app.log` filtered to the selected level and `config.json` with the application build, device model and locale, operation mode, sanitized server URL, synced settings, device preferences, and the last server snapshot with database paths, Sentry DSNs, sessions, and account names omitted.

HTTP requests add one debug line per exchange with method, host, path, status, and duration; headers, bodies, and query strings are never recorded. Sync, outbox, on-device pipeline, translation, share intake, reader load, mode migration, and backup failures add level-appropriate entries. A logged failure keeps only the exception type and the failing operation: a provider response body or an extractor message never reaches the log archive.

## Data Layer

Room (`data/db/`, database `deep_reader.db`, schema version 8) stores:

| Table | Contents |
|---|---|
| `articles_meta` | Library rows: title, author, source, status, pin, progress stage, summary, model, coverage, public URL, normalized `url_hash`, local `updated_at`, the truncated provider output in `raw_response`, the local `retry_stage`, and the local-only `local_pipeline` routing marker |
| `articles_payload` | Cached bodies: tokens, enrichment, source text and format, and `completed_spans_json` checkpoints |
| `progress` | Reading position and read flag per article |
| `thread_collapse` | Folded comment branches per article |
| `article_chats` | Synced Q&A conversation messages per article |
| `vocab_entries` | Saved vocabulary with surface forms and context |
| `outbox` | Queued offline mutations for server mode |
| `sync_state` | Sync cursor, settings snapshot, markdown budget, server info |
| `local_providers` | Standalone model provider profiles without their keys, including the reasoning level |
| `markdown_usage` | Daily `markdown.new` conversion budget |
| `pending_translations` | Saved words and phrases waiting for an on-device translation |
| `local_lookup_dedupe` | Counted lookup spans, so repeated taps are idempotent |
| `transcription_jobs` | Queued, running, failed, and cancelled YouTube transcriptions with stage, progress, error, chapters, chunk manifest, and completed chunk checkpoint |

Room upgrades run through the explicit migrations registered in `StorageModule`; `MIGRATION_2_3` creates `transcription_jobs`, `MIGRATION_3_4` adds the local pipeline resume columns (`retry_stage` and `completed_spans_json`), `MIGRATION_4_5` creates `article_chats`, `MIGRATION_5_6` adds the local `local_pipeline` column, `MIGRATION_6_7` adds the per-provider `reasoning_effort` to `local_providers`, and `MIGRATION_7_8` adds the optional read boundary to `progress`. Existing article rows survive each upgrade. Destructive migrations are never enabled, because in standalone mode the database is the only copy of the library. The exported schema is `android/app/schemas/ru.tinyops.deepreader.data.db.DeepReaderDatabase/8.json`.

`EncryptedAuthStore` keeps the server URL, bearer token, username, passkey flag, and operation mode in a Tink-encrypted (AES-256-GCM) DataStore file outside Room, so clearing the article cache never signs the user out. `EncryptedProviderSecretsStore` keeps the standalone provider API keys in a second encrypted file at `files/auth/provider_secrets.enc`; Room only holds a masked `key_preview` and a `has_key` flag, and the key material never reaches the outbox, a log line, a crash report, or a backup archive.

`EncryptedAudioConfigStore` keeps the audio transcription provider settings in a third Tink-encrypted DataStore file outside Room: base URL, model, outline model, API key, language, timestamp toggle, and the Wi-Fi-only option. The config is device-scoped and never synced, so each install points at its own transcription endpoint; `AudioTranscriptionConfig` masks the key for display, omits it from `toString`, and offers OpenRouter and OpenAI presets. Clearing the key keeps the endpoint and preferences, and clearing the article cache leaves the config intact.

`DevicePrefsStore` keeps device-scoped preferences: reader theme, font, width, reading marks, `motionCuesMode` (`MotionCuesMode`: `AUTOMATIC` default, `ON`, `OFF`), last login name, background sync interval, image prefetch toggles, the application log switch and level, the download and processing targets used in server mode, and the on-device pipeline settings (`localMarkdownNewEnabled`, `localMarkdownBaseUrl`, `localMarkdownDailyLimit`, `localNormalizeEnabled`, `localChunkTokensDefault`, `localMaxRetries`, `localRequestTimeoutSeconds`). Synced settings live in the `sync_state` snapshot instead; before the first sync delivers one, `SettingsRepository` falls back to `SettingsDefaults.defaultSettings()`, so the settings sections stay editable without a server.

### Mode-aware repositories

View models observe Room flows as their single UI data source. Repositories branch on the stored mode only for write orchestration and side effects:

| Repository | `LOCAL` | `SERVER` |
|---|---|---|
| `ArticleRepository` | Writes Room only. `addByUrl` normalizes the link, deduplicates by `url_hash`, inserts a pinned `queued` row, and schedules the pipeline. `addText` strips leading YAML frontmatter from non-audio text, fills missing title, author, and source URL from it, derives the title if still empty, marks the payload as Markdown when frontmatter was present (otherwise detects the format), tokenizes and lemmatizes, writes metadata and payload as `fetched`, and schedules the pipeline; a frontmatter-only paste is ignored. Pin, delete, progress, and collapse stay local. `reEnrich` keeps the body readable: a top-up marks `topup_queued`, a full run clears only the annotations. | Writes Room plus an outbox entry for every mutation and schedules a drain. `addByUrl` and `addText` queue the request, while the library shows the pending item from the outbox. When the Processing settings assign a stage to this device, the article is created locally instead; it is uploaded through `import_article` once that stage finishes. |
| `VocabRepository` | Inserts the `local_lookup_dedupe` span first and increments `count` only when the insert claims it. A term without a translation also joins `pending_translations` and schedules the translation worker. Deletion removes the entry and any pending row. | Merges the entry and queues a `lookup` or `manual_lookup` row in the same transaction; deletions queue `vocab_delete`. |
| `SettingsRepository` | Merges the patch into `sync_state.settings`, stamps `updated_at`, and writes no outbox row. | Merges the patch locally and queues a `settings` row. |
| `LlmProviderRepository` | Delegates to `LocalLlmProviderStore`: CRUD on `local_providers` plus the encrypted secret store, fully offline. | Calls the server provider endpoints, which stay online-only because keys never enter the outbox. |
| `PublishRepository` | Hidden in the UI; hosted public pages need a server. | Calls the publish endpoints. |
| `ChatRepository` | Streams answers directly from `ChatCompletionsClient` and stores the conversation in `article_chats`. | Streams Server-Sent Events from `POST /api/articles/:id/chat`, caches the returned thread, and queues conversation clears as `chat` outbox rows. |

Retrofit (`data/api/`) resolves the server URL per request through `BaseUrlInterceptor`, attaches the bearer token in `AuthInterceptor`, and maps failures to `ApiError` variants (`OfflineError`, `UnauthorizedError`, `RateLimitedError`, `ClientError`, `ServerError`).

`ArticlePayloadDao` reads the cached article's large text and JSON fields in bounded byte slices to fit Android's SQLite cursor window. It reassembles each field before decoding and reads the slices and metadata in one transaction. The reader reports cache read failures through the diagnostics pipeline and lets the user retry.

### Mixed download and processing

Settings > Processing controls two stages independently in server mode: the download (fetch and extract) and the processing (normalization, summary, and translations). Either stage can run on the device or on the server, so the phone can download a page over a weak link and leave the expensive model work to the server.

The choice is stored in `DevicePrefsStore` and copied to `articles_meta.local_pipeline` when a new article is created:

| Download | Processing | `local_pipeline` | Flow |
|---|---|---|---|
| Server | Server | empty | The URL or text goes through the regular outbox into server ingestion. |
| Device | Server | `local_fetch` | `LocalPipelineWorker` extracts the page, stores it as `fetched`, and queues `import_article`. The server runs the optional normalization pass and then enriches it. |
| Server | Device | `local_enrich` | `POST /api/articles/extract` returns the page without storing it; the device normalizes and enriches locally, then imports the finished article. |
| Device | Device | `local_all` | The device extracts and enriches, then imports the finished article. |

A `local_*` row stays readable while it waits: the reader loads its cached payload, reading progress and folded branches stay local, and the import upload replays them against the server id. When the chosen side is unreachable, the run keeps the downloaded text and retries later; the server extract fallback is the on-device extractor. `import_article` rebuilds the request from Room at drain time, falls back to the regular ingestion endpoints when the server has no import fast path, and is protected from a full-sync deletion by `PullRunner`. After a successful import the local marker is cleared and the server owns the article.

## Offline-First Sync

`SyncEngine` is the single entry point for server-mode synchronisation. Every run holds a mutex, drains the outbox first, and pulls the server delta second, so optimistic local writes are confirmed by the pull that follows them.

- **Outbox**: mutations are appended as `lookup`, `progress`, `collapse`, `settings`, `add_article`, `add_text`, `import_article`, `delete_article`, `retry`, `reenrich`, `pin`, `manual_lookup`, and `vocab_delete`. Progress and thread collapse are replayed as full state, so a redelivery is a no-op.
- **Drain order**: batched `lookup` events go first (up to 200 per request), then the remaining entries in insertion order. An undecodable payload or a `4xx` response drops the entry; `5xx`, `429`, and offline failures retain it and stop the run.
- **Pull**: `GET /api/config?since=<cursor>` returns the delta. A run without a cursor is a full sync and also removes local articles that are absent from the response; a delta run treats absence as unchanged. Progress and thread collapse are applied with last-write-wins on their client timestamps, and vocabulary removals arrive as explicit tombstones. The pull carries the local-only `url_hash`, `updated_at`, `raw_response`, and `error` columns across a server response.
- **Payload freshness**: after the snapshot is committed, bodies of `enriched` articles are fetched when they are missing, when `enrichment_version` changed, or when the cached `enriched_at` no longer matches the metadata row. Prefetch stops at the first offline failure.
- **Triggers**: app foreground, network regained, user actions, mode changes, and WorkManager jobs. Foreground triggers have a one-minute cooldown, while reconnects and writes remain immediate. In server mode a trigger runs `SyncEngine`; in local mode it wakes the on-device pipeline when queued work exists and never calls the server. `OutboxDrainWorker` is enqueued as unique work with `KEEP` (re-enqueued if writes arrive during a pull), a connected-network constraint, and 30-second exponential backoff. `PeriodicSyncWorker` uses the interval from device preferences (default 30 minutes, minimum 15), waits while the battery is low, and is cancelled on sign out and on a switch to standalone mode.
- **Connectivity**: `NetworkMonitor` exposes reachability and metered status. A non-captive network that reports INTERNET or uses a Wi-Fi, Ethernet, VPN, or cellular transport counts as online, so a self-hosted server on a LAN, a VPN peer, or a local model endpoint stays reachable without public internet validation; actual request failures still map to `ApiError.OfflineError`.
- **Status**: `SyncStatusMonitor` combines connectivity, the running flag, and the outbox row count into `Offline`, `Syncing`, `Pending(n)`, or `Synced` for the UI.

## On-Device Pipeline

Standalone mode runs the same two-stage pipeline as the server: `queued -> fetching -> fetched -> enriching -> enriched`, plus `topup_queued`, `blocked`, `fetch_failed`, and `enrich_failed`. Articles produced on the device carry the same `ArticleMeta`, `ArticlePayload`, token, and enrichment shape as server-produced ones.

In server mode the same worker drives the device-owned stages of a mixed article. It only picks rows whose `local_pipeline` marker is set, and it uploads the result when the assigned stage finishes. A `local_fetch` row stops after the fetch stage and queues the import; `local_enrich` and `local_all` rows enrich locally first and import the finished article. The settings policy applies to new content; articles already in the library keep the route they were created with.

`LocalPipelineScheduler` queues unique one-time work `deep_reader_local_pipeline` and `deep_reader_local_translation` with `KEEP` and a connected-network constraint, and exposes `isPipelineRunning` for the library status line. `cancelAllLocalWork()` stops both jobs when the library moves to a server.

### Fetch and enrich stages

`LocalPipelineWorker` processes work-status articles pinned-first, then oldest-first:

- **Fetch stage** (`queued`, `fetching`): sets the progress stage, extracts the page through `LocalExtractorRouter` with stage-appropriate retries, checks the result against the user's or built-in bot-wall signatures (skipped for comment threads), decodes HTML entities, optionally cleans the body through the model provider (`localNormalizeEnabled`, skipped for comment threads), tokenizes and lemmatizes on `Dispatchers.IO`, saves metadata and payload as `fetched`, prefetches Markdown images, and continues into enrichment.
- **Enrich stage** (`fetched`, `enriching`): generates a summary unless `skipSummary` is set or a summary exists, loads the known vocabulary when `vocabAssist` is on, splits the tokens into chunks sized by `settings.chunkTokens` or `localChunkTokensDefault`, and annotates each unfinished chunk with exponential backoff capped by `localMaxRetries`. Every completed chunk span is committed to Room (`completed_spans_json`) with a `Translating (done/total)` stage, and the loop stops at the first failed chunk, so a cancelled, interrupted, or retried run resumes from that exact chunk even when earlier chunks contain headings or non-sentence tokens.
- **Top-up stage** (`topup_queued`): widens the uncovered spans to whole sentences, annotates only the gaps in chunk-sized batches, and merges the answer into the stored enrichment without dropping prior annotations. `retry_stage` remembers an in-flight or failed top-up so an interruption or manual retry resumes top-up rather than full chunk enrichment.
- **Failure handling**: a permanent error or an exhausted retry budget keeps the completed chunks, sets `enrich_failed`, and stores the error and the truncated provider output in `articles_meta` for offline inspection. `retry` skips the fetch stage whenever stored text already exists, resumes at the failed chunk or top-up batch, and updates both metadata and payload statuses so the reader banner clears immediately.

The run is promoted to a foreground data-sync service while it works (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, the merged `SystemForegroundService` with `foregroundServiceType="dataSync"`), which keeps a multi-minute enrichment alive through Doze; when the system refuses the promotion, the pipeline continues as a constrained background job. The low-importance notification shows the current stage and offers a cancel action.

`LocalTranslationWorker` drains `pending_translations` in batches of 20. A successful answer updates `vocab_entries` so open reader popovers and My Words update live; a retryable error or a missing provider keeps the row for the next run; a permanently rejected row is dropped after three attempts, leaving the saved word without its translation.

### Extraction and model adapters

The adapters live in `data/local/` and use the plain OkHttp client, so no Deep Reader token is ever sent to an external host:

- **`LocalExtractorRouter`** routes a Hacker News permalink to `HackerNewsExtractor` and every other URL to `ExtractorChain`.
- **`HackerNewsExtractor`** reads the whole thread from the Algolia items API and renders it as Markdown. A thread that cannot be fetched never falls back to a web article extractor.
- **`ExtractorChain`** uses `markdown.new` while the daily budget lasts, reserving and refunding a unit around the call, and falls back to `ReadabilityExtractor`. A disabled preference or an exhausted budget goes straight to Readability.
- **`ReadabilityExtractor`** fetches the page with a capped body and redirect chain, resolves the canonical URL, and extracts title, byline, language, and prose with `Readability4J` and `Jsoup`.
- **`ChatCompletionsClient`** resolves the active profile and key on every call, sends `POST {baseUrl}/chat/completions`, and omits the `Authorization` header for keyless local endpoints. It reproduces the server compatibility layer: a one-shot `json_object` fallback when a provider rejects `json_schema`, a one-shot retry without `temperature` or `reasoning_effort` (remembered per base URL and model), a bounded response, a capped error body for the raw-response dialog, and retryable versus permanent error classification. `normalize` and `translate` apply the same fail-open and sanitizing rules as the server.

## Audio Transcription

A YouTube link becomes an article through a job queue that runs on the device until the finished transcript is handed to the library.

- **Queue (`TranscriptionRepository`)**: `YouTubeUrl` validates the link and produces the canonical watch URL. A `queued` row is written to `transcription_jobs` before the serial drain worker is scheduled under the unique `youtube_transcription_queue` with a connected-network constraint, or an unmetered one when Wi-Fi only is on. Because a single drain worker loops over pending rows and records per-job failures in Room, one failed or cancelled video never strands subsequent queued jobs. Each job works in `cacheDir/youtube_audio/<jobId>`; the directory is removed after success, dismissal, and cancellation, stale directories are swept at startup, and the storage section measures and clears inactive audio cache.
- **Extraction (`YoutubeAudioExtractor`)**: `youtubedl-android` and its bundled FFmpeg are initialized lazily on the IO dispatcher. A probe reads the video metadata, rejects livestreams and videos over four hours, and checks free space for the expected download. The smallest sufficient audio stream is downloaded with progress callbacks and process cancellation, then transcoded to 16 kHz mono 32 kbps MP3 and split into 20-minute chunks whose exact durations are read back through `MediaMetadataRetriever`.
- **Transcription (`AudioTranscriptionClient`)**: a dedicated OkHttp client without the Deep Reader interceptors sends each chunk as verbose multipart and keeps the segment timestamps. A provider that rejects that shape is retried once with a plain JSON answer, and an OpenRouter endpoint may receive the audio inline as `input_audio`. Plain-text answers without timestamps are split into segments with proportional offsets. Rate limits, server errors, and IO failures are retried with exponential backoff and `Retry-After`, then mapped to typed errors; the tail of the previous chunk goes as a continuity prompt.
- **Run (`YoutubeTranscriptionWorker`)**: the work is promoted to a foreground data-sync notification that shows the title, stage, chunk progress, and a cancel action, and continues as a constrained background job when the system refuses the promotion. Completed downloads are marked in the job directory so an FFmpeg failure retries transcoding without downloading the video again, every finished Whisper chunk and generated chapter outline is committed to `transcription_jobs`, and compatible chunk checkpoints are preserved even when missing audio files have to be rebuilt.
- **Outline (`TranscriptOutliner`)**: creator chapters win when the video has more than one. Otherwise, and only when the config names an outline model, the transcript goes to the provider's chat completions endpoint in windows of about 20k characters, each answering with section starts and short titles. Sections are sorted, merged, and clamped to the timeline; rejected `json_schema` and `json_object` response formats fall back to an unrestricted request, and any provider or decode failure keeps the creator chapters instead of failing the job.
- **Formatting (`TranscriptFormatter`)**: chapters become `##` headings that start with their own `[MM:SS](https://youtu.be/<id>?t=<sec>)` link, pauses and length decide paragraph breaks, each paragraph starts with the same kind of link, and block markers at line start are escaped so speech stays prose.
- **Handoff**: the transcript is stored as a video transcript with the `audio` source type in Markdown. Server mode writes an `add_text` outbox row carrying the author and `source_type = audio` inside the transaction that deletes the job, then drains; standalone mode stores the article in Room and schedules the pipeline. The temporary audio directory is deleted as soon as the transaction commits, before any follow-up work can fail. Both modes then run the regular enrichment stages, so a transcript gets a summary, translations, and vocabulary like any article.

## Images

`buildArticleImageLoader` wires Coil 3 to the plain OkHttp client with a dedicated persistent disk cache at `filesDir/article_images` (ceiling 250 MB), so Android's shared cache trimming cannot evict offline reading images. Every successful image response is written to the cache regardless of upstream `Cache-Control` headers, and a size interceptor rejects responses larger than 10 MB.

`ArticleImagePrefetcher` collects the unique Markdown image URLs of an article through `extractMarkdownImageUrls`, respects the `prefetchImages` and `prefetchImagesWifiOnly` device preferences, limits concurrency to three requests, and treats every failure as best effort. It runs after a Markdown payload is committed, both after a server pull and after the standalone fetch stage.

The reader renders an unavailable image as a bordered card with an icon, the alt text (or "Image unavailable offline"), and a Retry button that is enabled when the device is online. The lightbox shows the same fallback. Storage metrics and the image cache action measure and clear this directory.

## Mode Switching

`ServerConnectService` probes, sets up, and logs in against a candidate server through `MigrationApiFactory`, so a standalone install can reach a server that is not stored yet and a failed probe never wipes Room.

**Server to standalone (`ServerToLocalMigrator`)**: a pre-flight reports cached and total articles, missing bodies, outbox size, and connectivity. The switch optionally syncs pending changes and downloads missing bodies plus their images, cancels both sync workers, attempts a best-effort logout with a two-second cap, and then commits one transaction that converts untranslated `manual_lookup` rows into `pending_translations`, clears the outbox, cursor, server info, Sentry config, and public links, and backfills `url_hash` from the source URL or the pasted text. Article bodies, progress, folded branches, vocabulary, settings, and the image cache stay untouched. The credential write happens non-cancellably after the transaction, so a cancelled run leaves the install connected.

**Standalone to server (`LocalToServerMigrator`)**: after the user chooses between merging and starting fresh, the merge path uploads every article, replays its pin, reading progress, and folded branches against the returned server id, uploads vocabulary as idempotent lookup events in batches, optionally patches the reading and prompt settings, and only then cancels local work, clears the local queues and dedupe rows, writes the session, schedules periodic sync, and runs a full sync. Any article or vocabulary failure stops before finalization and reports the counts, so nothing is deleted locally. The start-fresh path clears the library, vocabulary, pending queues, dedupe rows, and sync state inside one transaction and starts from the server.

Article upload goes through `ImportUploadStrategy`, which sends what the device already extracted and enriched to `POST /api/articles/import`. A `201` insert and a `200` dedupe hit both return the server `ArticleMeta`. An article without stored text or tokens, a body over 3 MiB, a `413`, or a `404`/`405` from a server without the endpoint falls back to `POST /api/articles` (a `404`/`405` disables the fast path for the rest of the run), so the migration never repeats the provider spend when it can avoid it.

## Backup and Restore

Standalone mode is the only copy of the library, and the application declares `allowBackup="false"`, so the storage settings offer a versioned ZIP export and import through the Storage Access Framework, without storage permissions.

Archive layout (`deep-reader-backup-YYYYMMDD-HHMM.zip`, `schema_version = 1`):

```text
manifest.json          schema version, app version, export time, counts
settings.json          synced Settings plus device preferences
providers.json         provider metadata without API keys
vocab.json             saved vocabulary entries
lookups.json           counted lookup spans
articles/<id>.json     article metadata, payload, progress, folded branches
```

`BackupExporter` streams one article entry at a time, so peak heap follows the largest single body instead of the library size. The archive never contains the session token, the server URL, the account name, or provider API keys; provider profiles come back with `has_key = false` and the UI asks for the keys again. Failure diagnostics, pending translations, the outbox, the sync cursor, the markdown budget, the audio transcription config, and transcription jobs are not archived.

`BackupImporter` validates the manifest, rejects unknown or unsafe entry names and oversized entries (64 MiB per entry, 4 GiB per archive), and previews the contents before writing. Merge deduplicates articles by `url_hash` (falling back to the stored id), keeps a locally enriched body, fills a missing or lower-coverage one, resolves progress and folded branches by timestamp, and merges vocabulary by entry key with the higher count, the union of surface forms, and the newest detail. Replace clears the library tables and restores the archive inside a single transaction, so a damaged file leaves the previous library untouched.

## Library

The library list mixes articles, pending adds, and transcription jobs: article cards carry their source, reading progress, and status, and each card marks its content kind with an icon: a file for an article, a comment bubble for a discussion thread, and a video frame for a video transcript. A YouTube source domain is treated as a video transcript even when the row still carries the article source type, which keeps transcripts saved before the `audio` type existed in the Videos category. A pinned card keeps the pin control before the title and the actions menu as the rightmost element of the header. A partially read card shows the progress bar together with its percentage. A `TranscriptionJobCard` reports a queued, running, failed, or cancelled job with its stage, a progress bar, and Cancel, Retry, and Dismiss actions.

In server mode, the library polls sync while an article is processing and the screen is visible. Adding an article or transcription job emits a one-shot event that scrolls the list to its first item.

The filter group appears once the library holds a comment thread or a video transcript and offers All, Articles, Comments, and Videos. Unselected tabs show only their icon; the selected tab expands to show its icon and label. An active filter whose last record disappeared falls back to All.

The search button opens a title filter over enriched material metadata in Room in both app modes. It works offline and applies within the selected content type. Device preferences retain the three most recent submitted queries, which appear under the search field.

The library header offers one `Add` button that opens `AddArticleSheet`, which switches between URL, text, and YouTube video modes in place. A pasted YouTube link in URL mode shows a hint that switches to the video mode; the video mode validates the link through `YouTubeUrl` and queues it with `TranscriptionRepository`. Without a configured Whisper provider, the sheet and the share sheet show a prompt that opens Settings, Audio.

## Reader

`ReaderFlattener` turns a cached article into the rows of a `LazyColumn`: header, summary, body blocks, glossary, and end-of-article actions. Plain articles are split into paragraphs on blank lines; Markdown articles go through `MarkdownBlocks` and `nestBlocks`; comment threads additionally go through `groupComments`, and folded branches keep only their author line. Inline emphasis is scanned across the whole content range with link and image spans masked, so emphasis opened before a link continues through it and closes after it. A video transcript renders through the same Markdown path, and adds a table of contents: its second-level chapter headings become a contents card before the body, and tapping a row scrolls to that heading. A heading starts with its `[MM:SS]` link, so every chapter jumps into the video at its first transcribed second.

`TokenText` renders one block as an annotated string and reports taps through `TextLayoutResult` hit testing. It draws dotted and solid word marks with `drawBehind`, highlights the active token, opens links, and exposes accessible custom actions for the marked words and sentence menu. While the sentence menu is open, the covering sentence is highlighted across its blocks with a background-only tint from the active palette's selection background, without changing body text color, and the highlight clears when the menu closes. Word popovers, the sentence sheet, the article Q&A sheet (`ArticleChatSheet`), the image lightbox, the glossary, and the publish dialog are overlays on top of the list. The top bar and the sentence menu both open `ArticleChatSheet`, with the sentence menu pre-attaching the selected passage as a quote. The article options menu also copies the article as a Markdown document or as a JSON bundle with its metadata and enrichment for an agent.

An article opens whenever a cached body exists, even before enrichment finishes: the reader renders the raw tokenized text with saved vocabulary overlays and a compact banner that shows the live stage, the queued-while-offline state, or the failure with an inline retry. A missing body with a queued or processing article shows its queue state instead of a generic offline screen, and a missing body in local mode reports the stored status. Publish is hidden in local mode and disabled while offline in server mode, re-enrich and top-up are blocked without an active provider in local mode, and the word popover points to the model settings when no provider is configured. Reading progress is debounced and queued; re-enrich polling ignores an `enriched` status while a queued re-enrich request for that article is still pending.

The reader measures the first fully visible text line as the user scrolls down. It stores the furthest read boundary as a UTF-8 source offset in the progress row and resolves that offset against the current layout when reopened. The theme supplies a shaded background for the read portion. Progress sync carries the offset when connected, and Room restores it offline.

Every source type remembers its reading position the same way. The saved value is the first visible text row, so reopening the article restores that row to the top instead of skipping the rows above the fold, and reaching the end of the body stores the last token. A pending write is flushed when the app leaves the foreground. The top bar carries a compact resume control that appears once the viewport drops a few points behind the furthest position reached and returns the text to it, while a small floating control jumps back to the top as soon as the article header scrolls away.

Fullscreen reading hides the top bar and the system bars. The reading area keeps clear of the status bar, the display cutout, and the navigation bar, whose visible insets collapse to zero while the bars are hidden, and the top bar becomes a strip that carries only the exit control so no text sits under a system element.

## Theme and Typography

`DeepReaderTheme` provides four palettes (Light, Sepia, Dark, Sky Castle) as Material 3 color schemes plus a `LocalDeepReaderColors` extension for reader-specific tokens such as the accent color and underline colors. The theme wraps `MaterialTheme` with a shape scale and the Inter type scale.

Reader typefaces are bundled as TTF files in `res/font/`: PT Serif, Libre Baskerville, Merriweather, and Atkinson Hyperlegible. Font size and line height come from the synced reading settings, while theme, typeface, column width, and reading marks are device preferences. When the system animation scale is zero or battery saver is active, `LocalReducedMotion` disables shimmer, smooth scrolling, and expand transitions.

## Vehicle Motion Cues

Peripheral edge cues help reduce motion sickness while reading in a moving vehicle. The mode is stored as `MotionCuesMode` (`AUTOMATIC`, `ON`, `OFF`; default `AUTOMATIC`) in `DevicePrefsStore` and can be changed in Settings > Appearance or in the reader options menu (`MotionCuesMenuRow`).

- **Core (`ru.tinyops.deepreader.core.motioncues`)**: pure Kotlin processing with `SensorAxisRemapper` and `GravityFallbackFilter` for display-rotation mapping and accelerometer fallback, `VehicleMotionDetector` for `IDLE` / `VEHICLE_ACTIVE` detection, `MotionCuePhysics` for spring-damper cue offsets, and `MotionCuesEngine` coordinating sample processing and frame steps.
- **Sensors (`ui/motioncues/MotionSensorBridge.kt`)**: `AndroidMotionSensorBridge` (bound by `di/MotionCuesModule.kt`) reads `TYPE_LINEAR_ACCELERATION`, `TYPE_GRAVITY`, and optional `TYPE_GYROSCOPE`, falling back to `TYPE_ACCELEROMETER` filtered through `GravityFallbackFilter`.
- **Controller (`ui/motioncues/MotionCuesController.kt`)**: a Hilt singleton that combines `motionCuesMode` with foreground lifecycle (`onStart`/`onStop`), unregisters sensors in the background or when `OFF`, exposes `MotionCuesUiState` only for visibility and vehicle-state changes, and keeps live offsets in `readOffset()`. In `AUTOMATIC` mode it samples at `SENSOR_DELAY_UI` while idle and switches to `SENSOR_DELAY_GAME` when `VEHICLE_ACTIVE`; `ON` always uses `SENSOR_DELAY_GAME`.
- **Overlay (`ui/motioncues/VehicleMotionCuesOverlay.kt`)**: renders six non-touch-intercepting dual-tone dots (three per vertical edge, themed via `motionCueDotColors`) inside `WindowInsets.systemBars`. It advances physics on `withFrameNanos` and reads `controller.readOffset()` inside the `Canvas` draw scope so updates do not trigger recomposition. It intentionally ignores `LocalReducedMotion`.

## Settings

`SettingsScreen` is a hub of grouped section rows; each row opens its section as a separate page with a back arrow. The groups follow the operation mode: a standalone install hides the connected server group (Processing, Public Pages, Security, API & MCP, Server) entirely. Reading and appearance always read the seeded settings snapshot, so they stay editable before the first sync.

- **Reading**: CEFR level, the minimum difficulty that gets highlighted, vocabulary assistance, the Markdown budget warning threshold, the bot-wall signature list with a reset to the built-in set, and the reader typeface.
- **Appearance**: theme, font size, line spacing, column width, reading marks, vehicle motion cues (`MotionCuesMode`), and a live preview. Theme, typeface, column width, marks, and motion cues mode are device preferences; size and spacing sync.
- **LLM**: provider CRUD works offline in local mode against `local_providers` and the encrypted secret store, with a reasoning level per profile, a test-connection action, and prompt editors that fall back to the built-in defaults. Local mode also exposes the markdown.new toggle and budget, normalization, chunk size, retries, and request timeout.
- **Processing**: visible in server mode. Two independent choices decide who downloads (extracts) new links and who processes them (normalizes, summarizes, translates). The section also reports the active on-device provider when processing runs here, because the LLM section then manages the local profile list.
- **Audio**: the Whisper provider (presets, base URL, model, outline model, API key, test connection), transcript language, timestamp links, and the Wi-Fi-only option, plus the installed yt-dlp version with a one-tap update. The section appears in both modes because the audio config is device-scoped.
- **Public Pages**: the lifetime of newly published links, unlimited or 1 to 8760 hours, with a note that it applies only to links created afterwards.
- **Security**: passkey management in server mode: list, register, rename, and revoke, with an unsupported notice when the server reports no passkey support.
- **API & MCP**: server-mode personal API token management (list, create with one-time plaintext reveal, edit name or scope, revoke) via `ApiTokensRepository` and `/api/tokens*`, live `PUBLIC_API_ENABLED` and `MCP_ENABLED` status indicators, and the `/api/mcp` endpoint with a copyable bearer-token JSON configuration snippet.
- **Device**: account, server URL, connection test, sync, and background interval in server mode; the standalone notice and a Connect to Server action in local mode; the image prefetch toggles and, when the build carries a Sentry DSN, the error-report consent switch in both. The page hosts the mode switch dialogs.
- **Storage**: cache metrics (articles, bodies, pending writes, database, images, audio), the ZIP export and import card, and the maintenance actions. In standalone mode the cache action clears the image and audio caches only, because the cached bodies are the library itself; temporary audio of a transcription that is running right now is left untouched.
- **App log**: the log switch, the display level, a live viewer, and the diagnostic archive share action.
- **Server**: read-only deployment configuration from the last sync, grouped, with the timestamp of that sync. Server mode only.

The library status line follows the mode: server mode shows the sync state, local mode shows processing progress, the offline queue, or a missing-provider hint that opens the LLM section.

## Share Sheet

`ShareReceiverActivity` handles `ACTION_SEND` with `text/plain`. `SharePayloadParser` treats a bare link, or a short single-line share such as "Title - Site https://...", as a URL with the remaining text as the title; anything else becomes a text payload with the share subject as the title. A YouTube video link, in either shape, opens the sheet in YouTube mode with the canonical watch URL and is queued for transcription instead of being saved as a page. The activity shows a compact sheet over the sending app, lets the user switch mode, title, and URL, then stores the item before finishing. In local mode the article lands in Room and starts the on-device pipeline; in server mode it joins the outbox, and a transcript follows the same handoff as one produced from the library. Without a configured Whisper provider, YouTube mode is disabled and the sheet points to the audio settings. An unconfigured install gets a setup prompt instead.

## Telemetry

`SentryInitializer` installs the SDK only when the build baked in a DSN (`SENTRY_ANDROID_DSN`, falling back to `SENTRY_DSN`) **and** the user opted in to error reports. The switch lives in Settings > Device > Diagnostics and is off by default; it is hidden when the build carries no DSN. Consent is stored in `DevicePrefs`, applied during `Application.onCreate`, and toggled in the running process without a restart, so a declined install runs with no telemetry threads or clients. With consent, the SDK captures uncaught exceptions, ANRs, and native crashes, plus the redacted reports that the sync, reader, pipeline, vocabulary, share, and mode-migration layers raise. Sessions and default PII are off, traces are not sampled, and `beforeSend` / `beforeBreadcrumb` pass every event through `SentryScrubber`, which removes URLs, credentials, emails, article bodies, prompts, and other sensitive keys and truncates long strings. A failed SDK start, a failed consent write, and a failed consent read are written to the application log instead of failing silently.

Events carry an `area` tag (`api`, `db`, `sync`, `reader`, `vocab`, `auth`, `audio`, `ui`, `work`) and the level is always `error` for captured failures. Every report records the failing operation and the exception class, and only shape on top: sync and pipeline failures add payload keys, byte sizes, article status, and HTTP status rather than payload contents. Navigation breadcrumbs record route patterns without arguments, and HTTP breadcrumbs collapse numeric, UUID, and ULID path segments, so article and vocabulary identifiers never appear. A failed transcription reports its stage, HTTP status, chunk index and count, duration bucket, and exception class, never a URL, a title, or a transcript fragment. `SentryScrubber` also drops any value stored under an `audio` or `transcript` key. No logging exists around the provider clients, so no key, prompt, or transcript can reach a log line.

## Build and Release

`android/app/build.gradle.kts` reads the repository root:

- `VERSION` supplies `versionName`; `versionCode` is `major * 10000 + minor * 100 + patch`. Debug builds append `+<git short hash>`.
- `SENTRY_ANDROID_DSN` (or `SENTRY_DSN`) and `SENTRY_ENVIRONMENT` become `BuildConfig` fields.
- `PASSKEY_RP_ID` becomes the `asset_statements` resource that declares the app's web credentials origin to Android.
- `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` come from the environment, root `.env`, or `android/keystore.properties`. Release builds fail when the signing configuration is missing instead of falling back to the debug key.
- Debug builds keep `arm64-v8a` and `x86_64`; release builds ship only `arm64-v8a`, because each set of `youtubedl-android` binaries adds tens of megabytes. `useLegacyPackaging` extracts the native files to disk, which yt-dlp and FFmpeg require.

Release builds enable R8 code and resource shrinking with explicit keep rules in `proguard-rules.pro` for kotlinx.serialization, Retrofit, Room, Hilt workers (including the on-device pipeline, translation, and transcription workers), Credential Manager exceptions, Sentry, and the `youtubedl-android` and FFmpeg packages. The signed artifact is `android/app/build/outputs/apk/release/app-release.apk`.

Passkey sign-in and passkey management use Android Credential Manager (`data/auth/CredentialManagerPasskeyClient.kt`). When the server reports `passkey_enabled: true`, the Login screen offers discoverable passkey sign-in alongside password sign-in, and the Security settings section lists, registers, renames, and revokes passkeys. The build publishes `asset_statements` from `PASSKEY_RP_ID`, and the server side of the association (`PASSKEY_ANDROID_PACKAGE` and `PASSKEY_ANDROID_FINGERPRINTS`) is configured as described in [MOBILE.md](../MOBILE.md).
