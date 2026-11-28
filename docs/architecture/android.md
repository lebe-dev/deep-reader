# Android Client

The Android client is a native Kotlin application in `android/` (`applicationId = "ru.tinyops.deepreader"`, `minSdk = 34`, `targetSdk = 36`). It talks to the same HTTP API as the web PWA and keeps a complete offline copy of the library in Room, so reading, vocabulary capture, and library edits work without a network connection.

```mermaid
flowchart LR
    UI["Compose UI (:app)"] --> VM["View models"]
    VM --> Repo["Repositories"]
    Repo --> Room["Room cache"]
    Repo --> Outbox["Outbox table"]
    Sync["SyncEngine"] --> Outbox
    Sync --> Room
    Sync --> API["HTTP API (Retrofit)"]
    Work["WorkManager"] --> Sync
    Core[":core domain"] -.-> VM
    Core -.-> Sync
```

## Modules

| Module | Kind | Responsibility |
|---|---|---|
| `:core` | Pure Kotlin/JVM | Wire models and serialization, reader engine, vocabulary engines, library and words utilities, publish utilities. No Android dependencies, so its tests run on the JVM. |
| `:app` | Android application | Compose UI, Hilt dependency graph, Room, Retrofit/OkHttp, DataStore, WorkManager, Sentry. |

`:core` holds the parts that are shared with the web and backend semantics:

- `core/model/` - DTOs matching `internal/model/model.go`, plus the enums and settings models.
- `core/serialization/` - `DeepReaderJson` configuration, null-to-empty-list serializers, and timestamp helpers.
- `core/reader/` - `MarkdownBlocks` (line-based Markdown parser that preserves token offsets), `ReaderUtils`, and `Utf8OffsetMapper`.
- `core/vocab/` - canonical entry keys, tap capture, reader overlay resolution, and the pending translation queue.
- `core/library/`, `core/words/`, `core/publish/` - sorting, filtering, progress, search, and public-page formatting rules.

The vocabulary normalization test reads `../internal/vocab/testdata/normalize_golden.json`, so Kotlin keys stay identical to the Go and TypeScript implementations.

## Application Shell

`DeepReaderApp` is the Hilt application: it installs Sentry when a DSN is configured and starts `SyncTriggers`. `MainActivity` renders edge-to-edge Compose content and reads `deepreader://article/<id>` and `deepreader://library` intents.

Navigation uses typed Compose routes (`ui/navigation/Routes.kt`): Connect, Setup, Login, Library, Reader, Words, and Settings. `AuthGate` maps the stored credentials to a start destination: no server goes to Connect, a server without an account goes to Setup, a server with an account but no token goes to Login, and a stored token boots straight into the Library, online or not. A `401` clears the session and returns the user to Login while leaving the outbox intact.

`AppScaffold` provides a bottom `NavigationBar` on compact widths and a `NavigationRail` on medium and expanded widths, with a top app bar carrying the app mark and the quick theme switcher.

## Data Layer

Room (`data/db/`, database `deep_reader.db`) stores:

| Table | Contents |
|---|---|
| `articles_meta` | Library rows: title, author, source, status, pin, progress stage, summary, model, coverage, public URL |
| `articles_payload` | Cached bodies: tokens, enrichment, source text and format |
| `progress` | Reading position and read flag per article |
| `thread_collapse` | Folded comment branches per article |
| `vocab_entries` | Saved vocabulary with surface forms and context |
| `outbox` | Queued offline mutations |
| `sync_state` | Sync cursor, settings snapshot, markdown budget, server info |

The schema ships without migrations because every table can be rebuilt from a full sync.

`EncryptedAuthStore` keeps the server URL, bearer token, username, and passkey flag in a Tink-encrypted DataStore file outside Room, so clearing the article cache never signs the user out. `DevicePrefsStore` keeps device-scoped preferences: reader theme, font, width, reading marks, last login name, and the background sync interval. Synced settings live in the `sync_state` snapshot instead; before the first sync delivers one, `SettingsRepository` falls back to `SettingsDefaults.defaultSettings()`, so the settings sections stay editable without a server.

Repositories (`data/repo/`) read Room flows for the UI and write optimistic state plus an outbox entry for every mutation. Retrofit (`data/api/`) resolves the server URL per request through `BaseUrlInterceptor`, attaches the bearer token in `AuthInterceptor`, and maps failures to `ApiError` variants (`OfflineError`, `UnauthorizedError`, `RateLimitedError`, `ClientError`, `ServerError`).

## Offline-First Sync

`SyncEngine` is the single entry point for synchronisation. Every run holds a mutex, drains the outbox first, and pulls the server delta second, so optimistic local writes are confirmed by the pull that follows them.

- **Outbox**: mutations are appended as `lookup`, `progress`, `collapse`, `settings`, `add_article`, `add_text`, `delete_article`, `retry`, `reenrich`, `pin`, `manual_lookup`, and `vocab_delete`. Progress and thread collapse are replayed as full state, so a redelivery is a no-op.
- **Drain order**: batched `lookup` events go first (up to 200 per request), then the remaining entries in insertion order. An undecodable payload or a `4xx` response drops the entry; `5xx`, `429`, and offline failures retain it and stop the run.
- **Pull**: `GET /api/config?since=<cursor>` returns the delta. A run without a cursor is a full sync and also removes local articles that are absent from the response; a delta run treats absence as unchanged. Progress and thread collapse are applied with last-write-wins on their client timestamps, and vocabulary removals arrive as explicit tombstones.
- **Payload freshness**: after the snapshot is committed, bodies of `enriched` articles are fetched when they are missing, when `enrichment_version` changed, or when the cached `enriched_at` no longer matches the metadata row. Prefetch stops at the first offline failure.
- **Triggers**: app foreground, network regained, user actions, and WorkManager jobs. `OutboxDrainWorker` is enqueued as unique work with `KEEP` (re-enqueued if writes arrive during a pull), a connected-network constraint, and 30-second exponential backoff. `PeriodicSyncWorker` uses the interval from device preferences (default 30 minutes, minimum 15) and is cancelled on sign out.
- **Connectivity**: `NetworkMonitor` exposes reachability and metered status. A non-captive network that reports INTERNET or uses a Wi-Fi, Ethernet, VPN, or cellular transport counts as online, so a self-hosted server on a LAN, a VPN peer, or a local model endpoint stays reachable without public internet validation; actual request failures still map to `ApiError.OfflineError`.
- **Status**: `SyncStatusMonitor` combines connectivity, the running flag, and the outbox row count into `Offline`, `Syncing`, `Pending(n)`, or `Synced` for the UI.

## Reader

`ReaderFlattener` turns a cached article into the rows of a `LazyColumn`: header, legend, summary, body blocks, glossary, and end-of-article actions. Plain articles are split into paragraphs on blank lines; Markdown articles go through `MarkdownBlocks` and `nestBlocks`; comment threads additionally go through `groupComments`, and folded branches keep only their author line.

`TokenText` renders one block as an annotated string and reports taps through `TextLayoutResult` hit testing. It draws dotted and solid word marks with `drawBehind`, highlights the active token, opens links, and exposes accessible custom actions for the marked words and sentence menu. Word popovers, the sentence sheet, the image lightbox, the glossary, and the publish dialog are overlays on top of the list. Reading progress is debounced and queued to the outbox; re-enrich polling ignores an `enriched` status while a queued re-enrich request for that article is still pending.

## Theme and Typography

`DeepReaderTheme` provides three palettes (Light, Sepia, Dark) as Material 3 color schemes plus a `LocalDeepReaderColors` extension for reader-specific tokens such as the accent color and underline colors. The theme wraps `MaterialTheme` with a shape scale and the Inter type scale.

Reader typefaces are bundled as TTF files in `res/font/`: PT Serif, Libre Baskerville, Merriweather, and Atkinson Hyperlegible. Font size and line height come from the synced reading settings, while theme, typeface, column width, and reading marks are device preferences. When the system animation scale is zero, `LocalReducedMotion` disables shimmer, smooth scrolling, and expand transitions.

## Share Sheet

`ShareReceiverActivity` handles `ACTION_SEND` with `text/plain`. `SharePayloadParser` treats a bare link, or a short single-line share such as "Title - Site https://...", as a URL with the remaining text as the title; anything else becomes a text payload with the share subject as the title. The activity shows a compact sheet over the sending app, lets the user switch mode, title, and URL, then queues the item in the outbox, schedules a drain, and finishes. A signed-out user gets a prompt to open the app instead.

## Telemetry

`SentryInitializer` installs the SDK only when `SENTRY_ANDROID_DSN` produced a build config value; without a DSN the app runs with no telemetry threads or clients. Sessions and default PII are off, traces are not sampled, and `beforeSend` / `beforeBreadcrumb` pass every event through `SentryScrubber`, which removes URLs, credentials, emails, article bodies, prompts, and other sensitive keys and truncates long strings.

Events carry an `area` tag (`api`, `db`, `sync`, `reader`, `vocab`, `auth`, `ui`, `work`). Sync failures report counts and payload shape (`kind`, `payload_keys`, `payload_bytes`) rather than payload contents, and navigation breadcrumbs record route patterns without arguments.

## Build and Release

`android/app/build.gradle.kts` reads the repository root:

- `VERSION` supplies `versionName`; `versionCode` is `major * 10000 + minor * 100 + patch`. Debug builds append `+<git short hash>`.
- `SENTRY_ANDROID_DSN` and `SENTRY_ENVIRONMENT` become `BuildConfig` fields.
- `PASSKEY_RP_ID` becomes the `asset_statements` resource that declares the app's web credentials origin to Android.
- `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` come from the environment, root `.env`, or `android/keystore.properties`. Without them the release build is signed with the debug key and Gradle prints a warning.

Release builds enable R8 code and resource shrinking with explicit keep rules in `proguard-rules.pro` for kotlinx.serialization, Retrofit, Room, Hilt workers, Credential Manager exceptions, and Sentry. The signed artifact is `android/app/build/outputs/apk/release/app-release.apk`.

Passkey sign-in and passkey management use Android Credential Manager (`data/auth/CredentialManagerPasskeyClient.kt`). When the server reports `passkey_enabled: true`, the Login screen offers discoverable passkey sign-in alongside password sign-in, and the Security settings section lists, registers, renames, and revokes passkeys. The build publishes `asset_statements` from `PASSKEY_RP_ID`, and the server side of the association (`PASSKEY_ANDROID_PACKAGE` and `PASSKEY_ANDROID_FINGERPRINTS`) is configured as described in [MOBILE.md](../MOBILE.md).
