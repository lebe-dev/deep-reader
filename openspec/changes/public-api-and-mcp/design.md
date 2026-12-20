# Design

## Context

Deep Reader is a single-user, single-binary Go service (`cmd/server`, Fiber v3, SQLite via `modernc.org/sqlite` + `goose` migrations) with an embedded SvelteKit PWA (`frontend/`) and a native Kotlin/Compose Android client (`android/`).

Today, all authenticated HTTP routes live under `/api/*` and are guarded by `Server.requireAuth`, which validates an interactive session bearer token by looking up its unsalted SHA-256 hash in the `sessions` table. Clients fetch their library and vocabulary through `GET /api/config` (bootstrap + delta sync); there is no standalone `GET /api/articles` or `GET /api/vocab` endpoint. Optional server capabilities (such as passkeys, publishing, and extraction) degrade per route without blocking startup and surface their availability via `GET /api/config`.

See `proposal.md` for motivation and `specs/*/spec.md` for behavioral requirements.

## Goals / Non-Goals

**Goals:**
- Provide permanent, scoped (`read`, `write`) API tokens stored as per-token salted hashes with O(1) lookup and constant-time verification.
- Keep session-authenticated internal endpoints strictly isolated from API tokens.
- Expose a clean, versioned `/api/v1/*` Public API and a Streamable HTTP `/api/mcp` server controlled by independent, default-off flags (`PUBLIC_API_ENABLED`, `MCP_ENABLED`).
- Surface feature status, token management (with one-time secret reveal warning), and MCP client setup examples in both Web PWA Settings and Android server-mode Settings.
- Keep the single-binary deployment simple with no external runtime services or sticky session state.

**Non-Goals:**
- Multi-user RBAC or fine-grained per-resource ACLs beyond `read` and `write`.
- Expiring tokens or automated token rotation.
- Exposing article deletion, reading-progress writes, or article Q&A chat over Public API or MCP.
- UI internationalization (both Web and Android remain English).
- Supporting API token management in Android standalone (local-only) mode.

## Decisions

### 1. Structured token format and salted hashing
- **Decision**: Issue API tokens in the format `dr_<public_id>_<secret>` where `<public_id>` is a 12-character URL-safe random identifier (9 bytes raw) and `<secret>` is a 32-byte (256-bit) random value encoded as base64url. For each token, generate a unique 32-byte random `salt` and compute `token_hash = hex(HMAC-SHA256(key=salt, data=secret))` (stored alongside hex `salt` and `prefix = "dr_" + public_id`).
- **Verification**: Parse `dr_<public_id>_<secret>`, fetch the single row by `public_id` (O(1) indexed lookup), recompute `HMAC-SHA256(salt, secret)`, and compare with `subtle.ConstantTimeCompare`. On match, update `last_used_at` (best-effort, throttled or direct write).
- **Rationale**: Combines per-token unique salt (preventing rainbow tables and cross-token hash correlation on DB leak) with O(1) lookup and a safe non-secret prefix (`dr_<public_id>...`) for UI identification. Because `<secret>` has 256 bits of cryptographic entropy, HMAC-SHA256 with a unique salt provides strong resistance without adding per-request bcrypt/argon2 CPU latency.
- **Alternatives considered**:
  - *Opaque token + salted hash without public ID*: Requires scanning and hashing against every stored token row on each request.
  - *Unsalted SHA-256 (like sessions)*: Does not satisfy the per-token unique salt requirement.

### 2. SQLite schema (`00032_api_tokens.sql`)
Add a new table `api_tokens`:
```sql
CREATE TABLE api_tokens (
    id           TEXT PRIMARY KEY,          -- ULID
    name         TEXT NOT NULL,             -- human label, 1..64 runes
    public_id    TEXT NOT NULL UNIQUE,      -- lookup key from dr_<public_id>_<secret>
    prefix       TEXT NOT NULL,             -- display prefix, e.g. "dr_<public_id>"
    salt         TEXT NOT NULL,             -- hex-encoded 32-byte random salt
    token_hash   TEXT NOT NULL,             -- hex-encoded HMAC-SHA256(salt, secret)
    scope        TEXT NOT NULL CHECK (scope IN ('read', 'write')),
    created_at   TEXT NOT NULL,             -- RFC3339 UTC
    updated_at   TEXT NOT NULL,             -- RFC3339 UTC
    last_used_at TEXT                       -- nullable RFC3339 UTC
);
```

### 3. Feature flag configuration and disabled responses
- **Decision**: Add `PublicAPIEnabled bool` (`PUBLIC_API_ENABLED`, default `false`) and `MCPEnabled bool` (`MCP_ENABLED`, default `false`) to `internal/config.Config` and `model.ServerInfo`.
- **Disabled behavior**: When a feature flag is `false`, middleware on `/api/v1/*` or `/api/mcp` immediately returns `503 Service Unavailable` with `{"error": "public API is disabled"}` / `{"error": "MCP is disabled"}`, matching how other optional capabilities in `internal/api` degrade when unconfigured.
- **Independence**: Neither flag implies the other. Token management (`/api/tokens/*`) remains available to authenticated session users regardless of flag state so tokens can be prepared before or after toggling env vars; the UI clearly shows the live Enabled/Disabled status of both features and displays a notice when both are disabled.

### 4. Route layout and authentication isolation
- **Session-only token management** (under existing `/api` `requireAuth` group):
  - `GET /api/tokens` -> list `ApiTokenView` (id, name, prefix, scope, created_at, updated_at, last_used_at)
  - `POST /api/tokens` -> `{name, scope}` -> `201` `{token: "dr_...", item: ApiTokenView}`
  - `PATCH /api/tokens/:id` -> `{name?, scope?}` -> `200` `ApiTokenView`
  - `DELETE /api/tokens/:id` -> `204`
- **Public API** (`/api/v1` registered directly on `app`, ahead of `/api` session middleware, with `requirePublicAPIEnabled` + `requireAPIToken` middleware):
  - Read (`read` or `write`):
    - `GET /api/v1/articles` (query: `status`, `source_type`, `pinned`, `q`, `limit`, `offset`; default `limit=50`, max `200`; joins read-only reading progress)
    - `GET /api/v1/articles/:id` (query: `include_tokens=true|false`, default `false`; includes metadata, read-only progress, original text, summary, enrichment, and `tokens` only when requested)
    - `GET /api/v1/vocab` (query: `q`, `limit`, `offset`; excludes deleted tombstones)
    - `GET /api/v1/stats`
  - Write (`write` only, guarded by `requireWriteScope`):
    - `POST /api/v1/articles` (reuses `ingestRateLimiter` and ingestion validation for URL or pasted text)
    - `POST /api/v1/articles/:id/retry`
    - `POST /api/v1/articles/:id/reenrich`
    - `PUT /api/v1/articles/:id/pin`
    - `POST /api/v1/articles/:id/publish`
    - `DELETE /api/v1/articles/:id/publish`
    - `POST /api/v1/vocab` (saves a word or phrase into `lookup_events` / `vocab_entries`, auto-lemmatizing words when `lemma` is omitted and optionally calling `s.llm.Translate` when `translate: true` and `translation` is empty, rate-limited by `translateRateLimiter` when translating)
    - `POST /api/v1/vocab/delete` (`{entry_key}` -> `204`, matching internal API because phrase keys contain spaces/punctuation)
- **MCP** (`/api/mcp` registered directly on `app` ahead of `/api` session middleware, with `requireMCPEnabled` + `requireAPIToken` middleware):
  - Handles `POST /api/mcp` (and returns `405` on unsupported methods or handles `DELETE` / `GET` cleanly per stateless Streamable HTTP).

### 5. Stateless Streamable HTTP MCP package (`internal/mcp`)
- **Decision**: Implement a dedicated, self-contained `internal/mcp` package speaking MCP Streamable HTTP (JSON-RPC 2.0 over `POST /api/mcp`, protocol versions `2025-03-26` and `2024-11-05`) rather than adding a heavy external MCP framework or stateful SSE session manager.
- **Supported JSON-RPC methods**:
  - `initialize` -> returns server name (`deep-reader`), `version.Version`, protocol version, and `capabilities: { tools: {} }`
  - `notifications/initialized` -> `202 Accepted` (no body)
  - `ping` -> `{}`
  - `tools/list` -> returns tool definitions with JSON Schema `inputSchema`, filtered by the authenticated token's scope (read-only tokens only see the 4 read tools; write tokens see all 12 tools)
  - `tools/call` -> validates scope (defense in depth), executes the tool against a shared backend service interface, and returns MCP tool content (`type: "text"` with structured JSON) or `isError: true` on domain errors
- **Rationale**: Stateless Streamable HTTP works cleanly across container restarts and reverse proxies without sticky sessions, integrates directly with Fiber v3 without `net/http` adapter friction, keeps the single binary small, and gives full control over per-token scope filtering.
- **Alternatives considered**:
  - *Official Go MCP SDK over `net/http` adaptor*: Adds external dependency churn and requires bridging Fiber v3 (`fasthttp`) to `net/http` plus custom per-request session filtering.
  - *Legacy SSE transport (`/sse` + `/messages`)*: Deprecated in favor of Streamable HTTP and requires stateful in-memory connection registries.

### 6. Shared UI design (Web PWA and Android)
- **Web (`frontend/src/lib/components/settings/ApiSettings.svelte`)**:
  - Added as a new `API` tab in `frontend/src/routes/settings/+page.svelte` (between `Security` and `Device`).
  - Card 1: **Feature Status** showing badges for `Public API (PUBLIC_API_ENABLED)` and `MCP (MCP_ENABLED)` read from synced `ServerInfo`, with a brief env configuration note when disabled.
  - Card 2: **API Tokens** (online-only, like `PasskeySettings.svelte`): list of tokens (name, masked prefix, scope badge, created/last-used dates), Edit dialog (name + scope), Revoke confirmation dialog, Create dialog (name + Read only / Write selector), and a One-Time Token Reveal dialog with explicit warning and Copy button.
  - Card 3: **MCP** section: displays the resolved `<origin>/api/mcp` endpoint URL with a Copy button and a copyable JSON configuration snippet using `Authorization: Bearer <YOUR_TOKEN>`.
  - `ServerSettings.svelte` adds `PUBLIC_API_ENABLED` and `MCP_ENABLED` rows.
- **Android (`android/core` and `android/app`)**:
  - `:core` adds `publicApiEnabled` and `mcpEnabled` to `ServerInfo` (default `false` for backward compatibility with older servers) and API token DTOs.
  - `:app` adds `Api` section to the connected-server group in `SettingsScreen` (hidden in `LOCAL` mode), backed by `ApiSettingsViewModel` and `ApiTokensRepository` calling `/api/tokens*`, plus the MCP endpoint and copyable JSON example, and adds both flags to `ServerSettingsScreen`.
- **Versioning**: Bump `VERSION` and `frontend/package.json` to `1.4.0` (Android `versionName` and `versionCode` derive automatically from `VERSION`).

## Risks / Trade-offs

- **Risk**: `last_used_at` writes on every API/MCP request could contend with SQLite write locks under high read concurrency.
  - **Mitigation**: Update `last_used_at` only if it is null or older than 1 minute (checked against the loaded token row), keeping read-heavy workloads mostly read-only in SQLite.
- **Risk**: Older servers queried by Android 1.4.0 will omit `public_api_enabled` and `mcp_enabled` from `ServerInfo`.
  - **Mitigation**: Default both fields to `false` in Kotlin `ServerInfo` deserialization so older servers continue working seamlessly.
- **Risk**: A caller could pass an API token to an internal `/api/*` endpoint or a session token to `/api/v1/*` or `/api/mcp`.
  - **Mitigation**: Separate lookup tables (`sessions` vs `api_tokens`) and separate middleware (`requireAuth` vs `requireAPIToken`) ensure strict isolation between session credentials and API tokens.
- **Risk**: MCP client implementations vary slightly in Streamable HTTP headers (`Accept`, `Mcp-Session-Id`).
  - **Mitigation**: Accept standard `application/json` and `application/json, text/event-stream` `Accept` headers on `POST /api/mcp`, always returning `application/json` JSON-RPC responses cleanly per the Streamable HTTP specification.

## Migration Plan

1. Database migration `00032_api_tokens.sql` runs automatically via `goose` on server startup; it is purely additive and reversible (`DROP TABLE api_tokens`).
2. Both `PUBLIC_API_ENABLED` and `MCP_ENABLED` default to `false`, so upgrading existing deployments introduces zero newly exposed attack surface until the operator opts in via environment variables.
3. Rollback requires only reverting to the previous binary (and optionally running `goose down` for migration `00032`).
