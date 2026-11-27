# Architecture

Deep Reader is a self-hosted application for reading English-language articles and discussion threads with partial, proficiency-tuned translation and offline-first sync across web and mobile clients.

## System Overview

```mermaid
flowchart LR
    Web["Web PWA (SvelteKit)"] --> API["HTTP API (Fiber v3)"]
    Mobile["iOS / Android (CapacitorJS)"] --> API
    API --> Store["SQLite Store"]
    API --> Pub["Public Pages (HTML files)"]
    Worker["Enrichment Worker Pool"] --> Store
    Worker --> Ext["Extractor Router (HN / markdown.new / Readability)"]
    Worker --> Provider["OpenAI-Compatible Provider"]
```

- **Backend**: Single Go binary (`cmd/server`) embedding the compiled frontend (`web/web.go`), using Fiber v3 for HTTP, SQLite (`modernc.org/sqlite` + `goose` migrations) for persistence, and background worker goroutines for content extraction and enrichment.
- **Frontend**: SvelteKit static SPA (`frontend/`) with client-side IndexedDB caching (`Dexie`), an offline write outbox, delta synchronization, and a custom Service Worker.
- **Mobile**: CapacitorJS native shells (`frontend/ios/`, `frontend/android/`) wrapping the same static frontend bundle and connecting to a remote Deep Reader server.

## Documents

- [backend.md](backend.md) - Go packages, dependency wiring, HTTP API, authentication, persistence, and background workers.
- [frontend.md](frontend.md) - SvelteKit application, offline storage, sync engine, Service Worker, accessibility, and mobile platform layer.
- [data-flows.md](data-flows.md) - Ingestion and enrichment pipeline, vocabulary capture, offline sync, and public page publishing.
