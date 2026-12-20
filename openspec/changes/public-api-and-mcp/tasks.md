# Tasks

## 1. Configuration, Crypto, and Storage Foundation

- [x] 1.1 Add `PUBLIC_API_ENABLED` and `MCP_ENABLED` (default `false`) to `internal/config`, `.env.example`, and `model.ServerInfo` (wired through `serverInfoFromConfig` in `internal/api/handlers.go`), with unit tests in `internal/config/config_test.go` verifying defaults and env parsing (`go test ./internal/config/...`).
- [x] 1.2 Implement structured API token generation (`dr_<public_id>_<secret>`), per-token 32-byte random salt generation, and constant-time HMAC-SHA256 hashing/verification in `internal/auth`, with unit tests covering unique salts, valid/invalid secret checks, and malformed token rejection (`go test ./internal/auth/...`).
- [x] 1.3 Add SQLite migration `internal/store/migrations/00032_api_tokens.sql`, domain types in `internal/model` (`APIToken`, `APITokenScope`, `APITokenView`, create/update wire types), `ports.Store` methods (`CreateAPIToken`, `ListAPITokens`, `GetAPITokenByPublicID`, `UpdateAPIToken`, `DeleteAPIToken`, `TouchAPITokenLastUsed`), and SQLite store implementation with tests covering CRUD, unique `public_id`, scope constraints, and throttled `last_used_at` updates (`go test ./internal/store/...`).

## 2. Backend Token Management and Public API (`/api/tokens`, `/api/v1/*`)

- [x] 2.1 Add session-authenticated token management handlers (`GET /api/tokens`, `POST /api/tokens`, `PATCH /api/tokens/:id`, `DELETE /api/tokens/:id`) in `internal/api`, verifying one-time plaintext reveal on creation, name/scope editing without secret rotation, revocation, and rejection of API tokens on session-only routes (`go test ./internal/api/... -run TestAPITokens`).
- [x] 2.2 Add API bearer authentication middleware (`requireAPIToken`, `requireWriteScope`) and feature-flag gating (`requirePublicAPIEnabled`) in `internal/api`, with tests verifying 503 when disabled, 401 on missing/invalid/revoked/session tokens, 403 for `read` tokens on write routes, and independence from `MCP_ENABLED` (`go test ./internal/api/... -run TestPublicAPIAuth`).
- [x] 2.3 Implement `/api/v1/*` read and write handlers (`GET /api/v1/articles`, `GET /api/v1/articles/:id` with optional `?include_tokens=true`, `GET /api/v1/vocab`, `GET /api/v1/stats`, `POST /api/v1/articles`, `POST /api/v1/articles/:id/retry`, `POST /api/v1/articles/:id/reenrich`, `PUT /api/v1/articles/:id/pin`, `POST /api/v1/articles/:id/publish`, `DELETE /api/v1/articles/:id/publish`, `POST /api/v1/vocab`, `POST /api/v1/vocab/delete`) and verify excluded routes (`DELETE /api/v1/articles/:id`, progress writes, chat) are not registered, with handler tests in `internal/api` (`go test ./internal/api/... -run TestPublicAPI`).

## 3. Backend MCP Server (`/api/mcp`) and Backend Architecture Docs

- [x] 3.1 Implement stateless Streamable HTTP MCP handler in `internal/mcp` supporting `initialize`, `notifications/initialized`, `ping`, `tools/list`, and `tools/call` for the 4 read tools (`list_articles`, `get_article`, `list_vocabulary`, `get_stats`) and 8 write tools (`add_article`, `retry_article`, `reenrich_article`, `pin_article`, `publish_article`, `unpublish_article`, `add_vocab`, `delete_vocab`), with unit tests covering protocol framing, scope-filtered `tools/list`, and write-tool denial for `read` tokens (`go test ./internal/mcp/...`).
- [x] 3.2 Mount `POST /api/mcp` in `internal/api/api.go` behind `requireMCPEnabled` and `requireAPIToken`, wire shared backend operations (including ingestion/translation rate limits), and add integration tests in `internal/api` verifying flag independence, bearer auth, and end-to-end tool execution (`go test ./internal/api/... -run TestMCP`).
- [x] 3.3 Update `docs/architecture/backend.md` to document `PUBLIC_API_ENABLED`, `MCP_ENABLED`, `api_tokens`, `/api/tokens/*`, `/api/v1/*`, and `/api/mcp`, and run `just test-backend` and `just lint-backend`.

## 4. Web Frontend Settings UI

- [x] 4.1 Update `frontend/src/lib/types.ts` and `frontend/src/lib/api.ts` with `public_api_enabled` and `mcp_enabled` on `ServerInfo`, plus API token types and client functions (`listApiTokens`, `createApiToken`, `updateApiToken`, `deleteApiToken`), with unit tests in `frontend/src/lib/api.test.ts` (`just test-frontend`).
- [x] 4.2 Create `frontend/src/lib/components/settings/ApiSettings.svelte` with live Public API and MCP status badges, disabled-features notice, token list/create/edit/revoke dialogs, one-time plaintext token reveal dialog with copy action and warning, and MCP setup section showing `<origin>/api/mcp` and a copyable bearer-token JSON config snippet.
- [x] 4.3 Wire the `API` tab into `frontend/src/routes/settings/+page.svelte`, add `PUBLIC_API_ENABLED` and `MCP_ENABLED` rows to `frontend/src/lib/components/settings/ServerSettings.svelte`, update `docs/architecture/frontend.md`, and run `just lint-frontend` and `just test-frontend`.

## 5. Android Server-Mode Support

- [x] 5.1 Update `:core` models (`ServerInfo` with default-`false` `publicApiEnabled` and `mcpEnabled`, plus API token DTOs) and serialization tests (`./gradlew :core:test`).
- [x] 5.2 Add Retrofit endpoints in `DeepReaderApi` and `ApiTokensRepository` for `/api/tokens*`, and add `PUBLIC_API_ENABLED` and `MCP_ENABLED` rows to `ServerSettingsScreen` with unit tests (`just test-android`).
- [x] 5.3 Add `ApiSettingsScreen`, `ApiSettingsViewModel`, string resources, and navigation route in the connected-server Settings group (hidden in standalone `LOCAL` mode) covering feature statuses, token create/edit/revoke with one-time secret reveal warning, and MCP endpoint + copyable JSON snippet; update `docs/architecture/android.md` and run `just lint-android` and `just test-android`.

## 6. Version Bump and Full Verification

- [x] 6.1 Bump the minor version from `1.3.0` to `1.4.0` in `VERSION` and `frontend/package.json` (and lockfile if needed) and verify `just build` succeeds cleanly.
- [x] 6.2 Run full verification (`just lint` and `just test`) and confirm all backend, frontend, and Android checks pass.
