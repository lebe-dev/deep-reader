# Proposal

## Why

Deep Reader currently exposes only an internal session-authenticated API designed for its own web and mobile sync clients, with no scoped credentials or programmatic interface for external scripts and MCP clients. Adding an opt-in Public API and an MCP server with scoped bearer tokens lets users integrate their reading library and vocabulary with external workflows while keeping both interfaces disabled by default and isolated from account administration.

## What Changes

- Add two independent deployment feature flags, `PUBLIC_API_ENABLED` and `MCP_ENABLED`, both defaulting to `false`, and expose their enabled/disabled state via `GET /api/config` (`ServerInfo`).
- Add permanent, scoped API tokens (`read` and `write`, where `write` includes `read`) stored in SQLite as salted hashes with a unique per-token salt; plaintext secrets are returned once at creation and cannot be viewed again.
- Add session-authenticated token management endpoints (`/api/tokens`) to list, create, update (name and scope), and revoke API tokens.
- Add a versioned Public API under `/api/v1/*` authenticated by API bearer tokens and gated by `PUBLIC_API_ENABLED`:
  - Read operations: list/filter articles (with read-only reading progress), fetch article details (text, summary, enrichment, progress; raw `tokens` array omitted by default unless `?include_tokens=true`), list/search vocabulary, and read library stats.
  - Write operations: submit URLs or pasted text for processing, retry failed processing, trigger re-enrichment, toggle pin, publish and unpublish articles, and add or remove vocabulary entries.
  - Explicitly excluded: article deletion, writing reading progress, and article chat.
- Add a Streamable HTTP MCP server at `/api/mcp` authenticated by API bearer tokens and gated by `MCP_ENABLED`, exposing read and write tools aligned with the Public API and filtered by token scope.
- Add a new `API` tab in Web Settings (and a corresponding `API` section in Android Settings when in server mode) showing the live enabled/disabled status of Public API and MCP, token management with a one-time secret warning, and an MCP usage section with a copyable client configuration example.
- Update the `Server` settings view on Web and Android to display `PUBLIC_API_ENABLED` and `MCP_ENABLED`.
- Bump the shared minor version in `VERSION` (and matching frontend/Android version metadata) from `1.3.0` to `1.4.0`.

## Capabilities

### New Capabilities
- `api-tokens`: Lifecycle, salted-hash storage, bearer authentication, scope enforcement, and Settings UI management (Web and Android) for scoped API tokens.
- `public-api`: Opt-in versioned REST API under `/api/v1/*` for reading and managing articles (without deletion), vocabulary, and stats using scoped API tokens.
- `mcp-server`: Opt-in Streamable HTTP MCP endpoint at `/api/mcp` authenticated with scoped API tokens, exposing library and vocabulary tools plus in-app configuration guidance.

### Modified Capabilities
<!-- None; no existing OpenSpec capability files exist yet. -->

## Impact

- **Backend (`internal/config`, `internal/auth`, `internal/model`, `internal/ports`, `internal/store`, `internal/api`, new `internal/mcp`)**: New SQLite migration (`api_tokens` table), new salted token hashing/verification primitives, token CRUD handlers, `/api/v1/*` route group and handlers, `/api/mcp` handler (and Go MCP SDK or JSON-RPC Streamable HTTP implementation), updated `ServerInfo` wire payload, and `.env.example` / architecture docs updates.
- **Web Frontend (`frontend/`)**: New `API` tab in `Settings`, token management dialogs and one-time reveal warning, MCP usage section with endpoint and config snippet, updated `ServerSettings` and `types.ts` / `api.ts`.
- **Android (`android/core`, `android/app`)**: Updated `ServerInfo` and API token DTOs in `:core`, Retrofit endpoints and repository methods, new `API` settings section (server mode only), and updated `Server` settings section.
- **Versioning**: Minor version bump to `1.4.0` in `VERSION` and `frontend/package.json`.
