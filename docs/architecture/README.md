# Architecture

Deep Reader is a self-hosted application for reading English-language articles and discussion threads with partial, proficiency-tuned translation and offline-first sync across web and mobile clients.

## System Overview

```mermaid
flowchart LR
    Web["Web PWA (SvelteKit)"] --> API["HTTP API (Fiber v3)"]
    Android["Android (Kotlin, Compose)"] --> API
    IOS["iOS (CapacitorJS)"] --> API
    API --> Store["SQLite Store"]
    API --> Pub["Public Pages (HTML files)"]
    Worker["Enrichment Worker Pool"] --> Store
    Worker --> Ext["Extractor Router (HN / markdown.new / Readability)"]
    Worker --> Provider["OpenAI-Compatible Provider"]
```

- **Backend**: Single Go binary (`cmd/server`) embedding the compiled frontend (`web/web.go`), using Fiber v3 for HTTP, SQLite (`modernc.org/sqlite` + `goose` migrations) for persistence, and background worker goroutines for content extraction and enrichment.
- **Frontend**: SvelteKit static SPA (`frontend/`) with client-side IndexedDB caching (`Dexie`), an offline write outbox, delta synchronization, and a custom Service Worker.
- **Android**: Native Kotlin and Jetpack Compose client (`android/`) with a Room cache, offline outbox, WorkManager background sync, and the same HTTP API.
- **iOS**: CapacitorJS shell (`frontend/ios/`) wrapping the same static frontend bundle and connecting to a remote Deep Reader server.

## Documents

- [backend.md](backend.md) - Go packages, dependency wiring, HTTP API, authentication, persistence, and background workers.
- [frontend.md](frontend.md) - SvelteKit application, offline storage, sync engine, Service Worker, accessibility, and the iOS platform layer.
- [android.md](android.md) - Native Android client modules, offline sync, Compose reader, theme, telemetry, and release build.
- [data-flows.md](data-flows.md) - Ingestion and enrichment pipeline, vocabulary capture, offline sync, and public page publishing.
