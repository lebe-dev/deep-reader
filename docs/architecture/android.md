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
    Sync["SyncEngine"] --> Outbox
    Sync --> Room
    Sync --> API["HTTP API (Retrofit)"]
    Work["WorkManager"] --> Sync
    Core[":core domain"] -.-> VM
    Core -.-> Sync
    Core -.-> Pipe
```

## Modules

| Module | Kind | Responsibility |
|---|---|---|
| `:core` | Pure Kotlin/JVM | Wire models and serialization, reader engine, vocabulary engines, library and words utilities, publish utilities, and the deterministic pipeline engine. No Android dependencies, so its tests run on the JVM. |
| `:app` | Android application | Compose UI, Hilt dependency graph, Room, Retrofit/OkHttp, DataStore, WorkManager, Coil, Sentry. |

`:core` holds the parts that are shared with the web and backend semantics:

- `core/model/` - DTOs matching `internal/model/model.go`, plus the enums, settings models, and `SettingsDefaults`.
- `core/serialization/` - `DeepReaderJson` configuration, null-to-empty-list serializers, and timestamp helpers.
- `core/reader/` - `MarkdownBlocks` (line-based Markdown parser that preserves token offsets), `ReaderUtils`, and `Utf8OffsetMapper`.
- `core/vocab/` - canonical entry keys, tap capture, reader overlay resolution, and the pending translation queue.
- `core/library/`, `core/words/`, `core/publish/` - sorting, filtering, progress, search, and public-page formatting rules.
- `core/ingest/` - URL normalization and hashing, ULID generation, and title derivation.
- `core/tokenize/`, `core/lemma/` - byte-offset tokenizer and the bundled English lemmatizer.
- `core/markdown/`, `core/comments/` - Markdown cleanup and format detection, Hacker News thread rendering, and Markdown image URL discovery.
- `core/enrich/` - bot-wall detection, chunk splitting, known-vocabulary filtering, normalization guard, enrichment sanitizing and merging, and prompt building.
- `core/pipeline/` - built-in enrichment, summary, normalize, and translate prompts plus the default bot-wall signatures.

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

`DeepReaderApp` is the Hilt application: it installs Sentry when a DSN is configured, starts `SyncTriggers`, and provides the app-wide Coil image loader.

`MainActivity` renders edge-to-edge Compose content and reads `deepreader://article/<id>` and `deepreader://library` intents.

Navigation uses typed Compose routes (`ui/navigation/Routes.kt`): Connect, Setup, Login, Library, Reader, Words, and Settings. `SettingsRoute` carries an optional section name, so a hint can open the model settings directly.

`AppScaffold` provides a bottom `NavigationBar` on compact widths and a `NavigationRail` on medium and expanded widths, with a top app bar carrying the app mark and the quick theme switcher.

## Data Layer

Room (`data/db/`, database `deep_reader.db`, schema version 2) stores:

| Table | Contents |
|---|---|
| `articles_meta` | Library rows: title, author, source, status, pin, progress stage, summary, model, coverage, public URL, normalized `url_hash`, local `updated_at`, and the truncated provider output in `raw_response` |
| `articles_payload` | Cached bodies: tokens, enrichment, source text and format |
| `progress` | Reading position and read flag per article |
| `thread_collapse` | Folded comment branches per article |
| `vocab_entries` | Saved vocabulary with surface forms and context |
| `outbox` | Queued offline mutations for server mode |
| `sync_state` | Sync cursor, settings snapshot, markdown budget, server info |
| `local_providers` | Standalone model provider profiles without their keys |
| `markdown_usage` | Daily `markdown.new` conversion budget |
| `pending_translations` | Saved words and phrases waiting for an on-device translation |
| `local_lookup_dedupe` | Counted lookup spans, so repeated taps are idempotent |

Schema version 2 ships as an explicit `MIGRATION_1_2` (registered in `StorageModule`) that adds the three `articles_meta` columns, the `url_hash` index, and the four standalone tables. It keeps every existing row: the new columns start empty and the new tables are created empty. Destructive migrations are never enabled, because in standalone mode the database is the only copy of the library. The exported schema is `android/app/schemas/ru.tinyops.deepreader.data.db.DeepReaderDatabase/2.json`.

`EncryptedAuthStore` keeps the server URL, bearer token, username, passkey flag, and operation mode in a Tink-encrypted (AES-256-GCM) DataStore file outside Room, so clearing the article cache never signs the user out. `EncryptedProviderSecretsStore` keeps the standalone provider API keys in a second encrypted file at `files/auth/provider_secrets.enc`; Room only holds a masked `key_preview` and a `has_key` flag, and the key material never reaches the outbox, a log line, a crash report, or a backup archive.

`DevicePrefsStore` keeps device-scoped preferences: reader theme, font, width, reading marks, legend dismissal, last login name, background sync interval, image prefetch toggles, and the on-device pipeline settings (`localMarkdownNewEnabled`, `localMarkdownBaseUrl`, `localMarkdownDailyLimit`, `localNormalizeEnabled`, `localChunkTokensDefault`, `localMaxRetries`, `localRequestTimeoutSeconds`). Synced settings live in the `sync_state` snapshot instead; before the first sync delivers one, `SettingsRepository` falls back to `SettingsDefaults.defaultSettings()`, so the settings sections stay editable without a server.

### Mode-aware repositories

View models observe Room flows as their single UI data source. Repositories branch on the stored mode only for write orchestration and side effects:

| Repository | `LOCAL` | `SERVER` |
|---|---|---|
| `ArticleRepository` | Writes Room only. `addByUrl` normalizes the link, deduplicates by `url_hash`, inserts a pinned `queued` row, and schedules the pipeline. `addText` derives the title, detects Markdown, tokenizes and lemmatizes, writes metadata and payload as `fetched`, and schedules the pipeline. Pin, delete, progress, and collapse stay local. `reEnrich` keeps the body readable: a top-up marks `topup_queued`, a full run clears only the annotations. | Writes Room plus an outbox entry for every mutation and schedules a drain. `addByUrl` and `addText` queue the request, while the library shows the pending item from the outbox. |
| `VocabRepository` | Inserts the `local_lookup_dedupe` span first and increments `count` only when the insert claims it. A term without a translation also joins `pending_translations` and schedules the translation worker. Deletion removes the entry and any pending row. | Merges the entry and queues a `lookup` or `manual_lookup` row in the same transaction; deletions queue `vocab_delete`. |
| `SettingsRepository` | Merges the patch into `sync_state.settings`, stamps `updated_at`, and writes no outbox row. | Merges the patch locally and queues a `settings` row. |
| `LlmProviderRepository` | Delegates to `LocalLlmProviderStore`: CRUD on `local_providers` plus the encrypted secret store, fully offline. | Calls the server provider endpoints, which stay online-only because keys never enter the outbox. |
| `PublishRepository` | Hidden in the UI; hosted public pages need a server. | Calls the publish endpoints. |

Retrofit (`data/api/`) resolves the server URL per request through `BaseUrlInterceptor`, attaches the bearer token in `AuthInterceptor`, and maps failures to `ApiError` variants (`OfflineError`, `UnauthorizedError`, `RateLimitedError`, `ClientError`, `ServerError`).

## Offline-First Sync

`SyncEngine` is the single entry point for server-mode synchronisation. Every run holds a mutex, drains the outbox first, and pulls the server delta second, so optimistic local writes are confirmed by the pull that follows them.

- **Outbox**: mutations are appended as `lookup`, `progress`, `collapse`, `settings`, `add_article`, `add_text`, `delete_article`, `retry`, `reenrich`, `pin`, `manual_lookup`, and `vocab_delete`. Progress and thread collapse are replayed as full state, so a redelivery is a no-op.
- **Drain order**: batched `lookup` events go first (up to 200 per request), then the remaining entries in insertion order. An undecodable payload or a `4xx` response drops the entry; `5xx`, `429`, and offline failures retain it and stop the run.
- **Pull**: `GET /api/config?since=<cursor>` returns the delta. A run without a cursor is a full sync and also removes local articles that are absent from the response; a delta run treats absence as unchanged. Progress and thread collapse are applied with last-write-wins on their client timestamps, and vocabulary removals arrive as explicit tombstones. The pull carries the local-only `url_hash`, `updated_at`, `raw_response`, and `error` columns across a server response.
- **Payload freshness**: after the snapshot is committed, bodies of `enriched` articles are fetched when they are missing, when `enrichment_version` changed, or when the cached `enriched_at` no longer matches the metadata row. Prefetch stops at the first offline failure.
- **Triggers**: app foreground, network regained, user actions, mode changes, and WorkManager jobs. In server mode a trigger runs `SyncEngine`; in local mode it wakes the on-device pipeline when queued work exists and never calls the server. `OutboxDrainWorker` is enqueued as unique work with `KEEP` (re-enqueued if writes arrive during a pull), a connected-network constraint, and 30-second exponential backoff. `PeriodicSyncWorker` uses the interval from device preferences (default 30 minutes, minimum 15) and is cancelled on sign out and on a switch to standalone mode.
- **Connectivity**: `NetworkMonitor` exposes reachability and metered status. A non-captive network that reports INTERNET or uses a Wi-Fi, Ethernet, VPN, or cellular transport counts as online, so a self-hosted server on a LAN, a VPN peer, or a local model endpoint stays reachable without public internet validation; actual request failures still map to `ApiError.OfflineError`.
- **Status**: `SyncStatusMonitor` combines connectivity, the running flag, and the outbox row count into `Offline`, `Syncing`, `Pending(n)`, or `Synced` for the UI.

## On-Device Pipeline

Standalone mode runs the same two-stage pipeline as the server: `queued -> fetching -> fetched -> enriching -> enriched`, plus `topup_queued`, `blocked`, `fetch_failed`, and `enrich_failed`. Articles produced on the device carry the same `ArticleMeta`, `ArticlePayload`, token, and enrichment shape as server-produced ones.

`LocalPipelineScheduler` queues unique one-time work `deep_reader_local_pipeline` and `deep_reader_local_translation` with `KEEP` and a connected-network constraint, and exposes `isPipelineRunning` for the library status line. `cancelAllLocalWork()` stops both jobs when the library moves to a server.

### Fetch and enrich stages

`LocalPipelineWorker` processes work-status articles pinned-first, then oldest-first:

- **Fetch stage** (`queued`, `fetching`): sets the progress stage, extracts the page through `LocalExtractorRouter` with stage-appropriate retries, checks the result against the user's or built-in bot-wall signatures (skipped for comment threads), decodes HTML entities, optionally cleans the body through the model provider (`localNormalizeEnabled`, skipped for comment threads), tokenizes and lemmatizes on `Dispatchers.IO`, saves metadata and payload as `fetched`, prefetches Markdown images, and continues into enrichment.
- **Enrich stage** (`fetched`, `enriching`): generates a summary unless `skipSummary` is set or a summary exists, loads the known vocabulary when `vocabAssist` is on, splits the tokens into chunks sized by `settings.chunkTokens` or `localChunkTokensDefault`, and annotates each uncovered chunk with exponential backoff capped by `localMaxRetries`. Every completed chunk is committed to Room with a `Translating (done/total)` stage, so a cancelled or interrupted run resumes from the first uncovered chunk instead of repeating finished work.
- **Top-up stage** (`topup_queued`): widens the uncovered spans to whole sentences, annotates only the gaps, and merges the answer into the stored enrichment without dropping prior annotations.
- **Failure handling**: a permanent error or an exhausted retry budget keeps the completed chunks, sets `enrich_failed`, and stores the error and the truncated provider output in `articles_meta` for offline inspection. A retry resumes at the failed chunk, and a fetch failure of a text-only row becomes `fetch_failed`.

The run is promoted to a foreground data-sync service while it works (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, the merged `SystemForegroundService` with `foregroundServiceType="dataSync"`), which keeps a multi-minute enrichment alive through Doze; when the system refuses the promotion, the pipeline continues as a constrained background job. The low-importance notification shows the current stage and offers a cancel action.

`LocalTranslationWorker` drains `pending_translations` in batches of 20. A successful answer updates `vocab_entries` so open reader popovers and My Words update live; a retryable error or a missing provider keeps the row for the next run; a permanently rejected row is dropped after three attempts, leaving the saved word without its translation.

### Extraction and model adapters

The adapters live in `data/local/` and use the plain OkHttp client, so no Deep Reader token is ever sent to an external host:

- **`LocalExtractorRouter`** routes a Hacker News permalink to `HackerNewsExtractor` and every other URL to `ExtractorChain`.
- **`HackerNewsExtractor`** reads the whole thread from the Algolia items API and renders it as Markdown. A thread that cannot be fetched never falls back to a web article extractor.
- **`ExtractorChain`** uses `markdown.new` while the daily budget lasts, reserving and refunding a unit around the call, and falls back to `ReadabilityExtractor`. A disabled preference or an exhausted budget goes straight to Readability.
- **`ReadabilityExtractor`** fetches the page with a capped body and redirect chain, resolves the canonical URL, and extracts title, byline, language, and prose with `Readability4J` and `Jsoup`.
- **`ChatCompletionsClient`** resolves the active profile and key on every call, sends `POST {baseUrl}/chat/completions`, and omits the `Authorization` header for keyless local endpoints. It reproduces the server compatibility layer: a one-shot `json_object` fallback when a provider rejects `json_schema`, a one-shot retry without `temperature` (remembered per base URL and model), a bounded response, a capped error body for the raw-response dialog, and retryable versus permanent error classification. `normalize` and `translate` apply the same fail-open and sanitizing rules as the server.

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

`BackupExporter` streams one article entry at a time, so peak heap follows the largest single body instead of the library size. The archive never contains the session token, the server URL, the account name, or provider API keys; provider profiles come back with `has_key = false` and the UI asks for the keys again. Failure diagnostics, pending translations, the outbox, the sync cursor, and the markdown budget are not archived.

`BackupImporter` validates the manifest, rejects unknown or unsafe entry names and oversized entries (64 MiB per entry, 4 GiB per archive), and previews the contents before writing. Merge deduplicates articles by `url_hash` (falling back to the stored id), keeps a locally enriched body, fills a missing or lower-coverage one, resolves progress and folded branches by timestamp, and merges vocabulary by entry key with the higher count, the union of surface forms, and the newest detail. Replace clears the library tables and restores the archive inside a single transaction, so a damaged file leaves the previous library untouched.

## Reader

`ReaderFlattener` turns a cached article into the rows of a `LazyColumn`: header, legend, summary, body blocks, glossary, and end-of-article actions. Plain articles are split into paragraphs on blank lines; Markdown articles go through `MarkdownBlocks` and `nestBlocks`; comment threads additionally go through `groupComments`, and folded branches keep only their author line.

`TokenText` renders one block as an annotated string and reports taps through `TextLayoutResult` hit testing. It draws dotted and solid word marks with `drawBehind`, highlights the active token, opens links, and exposes accessible custom actions for the marked words and sentence menu. Word popovers, the sentence sheet, the image lightbox, the glossary, and the publish dialog are overlays on top of the list.

An article opens whenever a cached body exists, even before enrichment finishes: the reader renders the raw tokenized text with saved vocabulary overlays and a compact banner that shows the live stage, the queued-while-offline state, or the failure with an inline retry. A missing body with a queued or processing article shows its queue state instead of a generic offline screen, and a missing body in local mode reports the stored status. Publish is hidden in local mode and disabled while offline in server mode, re-enrich and top-up are blocked without an active provider in local mode, and the word popover points to the model settings when no provider is configured. Reading progress is debounced and queued; re-enrich polling ignores an `enriched` status while a queued re-enrich request for that article is still pending.

## Theme and Typography

`DeepReaderTheme` provides three palettes (Light, Sepia, Dark) as Material 3 color schemes plus a `LocalDeepReaderColors` extension for reader-specific tokens such as the accent color and underline colors. The theme wraps `MaterialTheme` with a shape scale and the Inter type scale.

Reader typefaces are bundled as TTF files in `res/font/`: PT Serif, Libre Baskerville, Merriweather, and Atkinson Hyperlegible. Font size and line height come from the synced reading settings, while theme, typeface, column width, and reading marks are device preferences. When the system animation scale is zero, `LocalReducedMotion` disables shimmer, smooth scrolling, and expand transitions.

## Settings

`SettingsScreen` shows a scrollable tab row whose sections follow the operation mode: a standalone install hides the public pages, security, and server tabs. Reading and appearance always read the seeded settings snapshot, so they stay editable before the first sync.

- **Model**: provider CRUD works offline in local mode against `local_providers` and the encrypted secret store, with a test-connection action and prompt editors that fall back to the built-in defaults. Local mode also exposes the markdown.new toggle and budget, normalization, chunk size, retries, and request timeout.
- **Device**: account, server URL, connection test, sync, and background interval in server mode; the standalone notice and a Connect to Server action in local mode; the image prefetch toggles in both. Both modes host the mode switch dialogs.
- **Storage**: cache metrics, the ZIP export and import card, and the maintenance actions. In standalone mode the only cache action is the image cache, because the cached bodies are the library itself.

The library status line follows the mode: server mode shows the sync state, local mode shows processing progress, the offline queue, or a missing-provider hint that opens the model section.

## Share Sheet

`ShareReceiverActivity` handles `ACTION_SEND` with `text/plain`. `SharePayloadParser` treats a bare link, or a short single-line share such as "Title - Site https://...", as a URL with the remaining text as the title; anything else becomes a text payload with the share subject as the title. The activity shows a compact sheet over the sending app, lets the user switch mode, title, and URL, then stores the item before finishing. In local mode the article lands in Room and starts the on-device pipeline; in server mode it joins the outbox. An unconfigured install gets a setup prompt instead.

## Telemetry

`SentryInitializer` installs the SDK only when `SENTRY_ANDROID_DSN` produced a build config value; without a DSN the app runs with no telemetry threads or clients. Sessions and default PII are off, traces are not sampled, and `beforeSend` / `beforeBreadcrumb` pass every event through `SentryScrubber`, which removes URLs, credentials, emails, article bodies, prompts, and other sensitive keys and truncates long strings.

Events carry an `area` tag (`api`, `db`, `sync`, `local_pipeline`, `reader`, `vocab`, `auth`, `ui`, `work`). Sync and pipeline failures report counts and payload shape (`kind`, `payload_keys`, `payload_bytes`) rather than payload contents, and navigation breadcrumbs record route patterns without arguments. No logging exists around the provider client, so no key or prompt can reach a log line.

## Build and Release

`android/app/build.gradle.kts` reads the repository root:

- `VERSION` supplies `versionName`; `versionCode` is `major * 10000 + minor * 100 + patch`. Debug builds append `+<git short hash>`.
- `SENTRY_ANDROID_DSN` and `SENTRY_ENVIRONMENT` become `BuildConfig` fields.
- `PASSKEY_RP_ID` becomes the `asset_statements` resource that declares the app's web credentials origin to Android.
- `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` come from the environment, root `.env`, or `android/keystore.properties`. Without them the release build is signed with the debug key and Gradle prints a warning.

Release builds enable R8 code and resource shrinking with explicit keep rules in `proguard-rules.pro` for kotlinx.serialization, Retrofit, Room, Hilt workers (including the on-device pipeline and translation workers), Credential Manager exceptions, and Sentry. The signed artifact is `android/app/build/outputs/apk/release/app-release.apk`.

Passkey sign-in and passkey management use Android Credential Manager (`data/auth/CredentialManagerPasskeyClient.kt`). When the server reports `passkey_enabled: true`, the Login screen offers discoverable passkey sign-in alongside password sign-in, and the Security settings section lists, registers, renames, and revokes passkeys. The build publishes `asset_statements` from `PASSKEY_RP_ID`, and the server side of the association (`PASSKEY_ANDROID_PACKAGE` and `PASSKEY_ANDROID_FINGERPRINTS`) is configured as described in [MOBILE.md](../MOBILE.md).
