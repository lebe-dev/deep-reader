# Architecture

Deep Reader is a self-hosted application for reading English-language articles and discussion threads with partial, proficiency-tuned translation and offline-first sync across web and mobile clients. The native Android client can also run entirely on the device without the backend.

## System Overview

```mermaid
flowchart LR
    Web["Web PWA (SvelteKit)"] --> API["HTTP API (Fiber v3)"]
    Android["Android (Kotlin, Compose)"] --> API
    Android --> Local["On-device pipeline (standalone)"]
    Android --> Audio["YouTube transcription (yt-dlp + FFmpeg, Whisper)"]
    IOS["iOS (CapacitorJS)"] --> API
    API --> Store["SQLite Store"]
    API --> Pub["Public Pages (HTML files)"]
    Worker["Enrichment Worker Pool"] --> Store
    Worker --> Ext["Extractor Router (HN / markdown.new / Readability)"]
    Worker --> Provider["OpenAI-Compatible Provider"]
    Local --> LocalExt["Extractors (HN Algolia / markdown.new / Readability4J)"]
    Local --> LocalProvider["OpenAI-Compatible Provider"]
```

- **Backend**: Single Go binary (`cmd/server`) embedding the compiled frontend (`web/web.go`), using Fiber v3 for HTTP, SQLite (`modernc.org/sqlite` + `goose` migrations) for persistence, and background worker goroutines for content extraction and enrichment.
- **Frontend**: SvelteKit static SPA (`frontend/`) with client-side IndexedDB caching (`Dexie`), an offline write outbox, delta synchronization, and a custom Service Worker.
- **Android**: Native Kotlin and Jetpack Compose client (`android/`) that runs standalone on the device or against a Deep Reader server. Room holds the library in both modes; standalone mode ingests and enriches articles with on-device extractors and a direct OpenAI-compatible client, while server mode uses the shared HTTP API with an offline outbox and WorkManager sync. A YouTube link is transcribed on the device into a video transcript with chapters and timestamp links.
- **iOS**: CapacitorJS shell (`frontend/ios/`) wrapping the same static frontend bundle and connecting to a remote Deep Reader server.

## Documents

- [backend.md](backend.md) - Go packages, dependency wiring, HTTP API, authentication, persistence, and background workers.
- [frontend.md](frontend.md) - SvelteKit application, offline storage, sync engine, Service Worker, accessibility, and the iOS platform layer.
- [android.md](android.md) - Native Android client modules, operating modes, Room schema, on-device pipeline, audio transcription, images, mode switching, backups, Compose reader, library, settings sections, theme, telemetry, and release build.
- [data-flows.md](data-flows.md) - Server and on-device ingestion and enrichment pipelines, audio transcription, vocabulary capture, offline sync, mode transitions, backup and restore, and public page publishing.
