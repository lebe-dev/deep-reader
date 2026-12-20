# Spec Delta

## Purpose

Exposes Deep Reader's library and vocabulary over a Streamable HTTP Model Context Protocol (MCP) endpoint at `/api/mcp` authenticated by scoped bearer API tokens, with in-app usage documentation and configuration examples.

## ADDED Requirements

### Requirement: MCP feature flag gating
The system SHALL serve the MCP endpoint at `/api/mcp` only when `MCP_ENABLED` is `true`, defaulting to `false` and operating independently of `PUBLIC_API_ENABLED`.

#### Scenario: MCP disabled by default
- **WHEN** `MCP_ENABLED` is unset or `false` and a client sends a request to `/api/mcp`
- **THEN** the system rejects the request with HTTP 404 or 503 indicating that MCP is disabled, even if `PUBLIC_API_ENABLED` is `true`

#### Scenario: MCP enabled serves Streamable HTTP requests
- **WHEN** `MCP_ENABLED` is `true` and an MCP client sends a valid Streamable HTTP JSON-RPC `initialize` request with a valid bearer API token to `POST /api/mcp`
- **THEN** the system responds with a valid MCP initialization result advertising the server info and tool capabilities

### Requirement: Bearer authentication and scope-filtered MCP tools
The system SHALL authenticate `/api/mcp` requests via `Authorization: Bearer <token>`, hide write tools from `tools/list` for `read`-only tokens, and reject unauthorized write tool invocations.

#### Scenario: Missing or invalid bearer token on MCP endpoint
- **WHEN** a client sends a request to `/api/mcp` without a valid API bearer token
- **THEN** the system rejects the request with HTTP 401

#### Scenario: Read-only token sees only read tools
- **WHEN** a client authenticated with a `read`-scoped API token calls `tools/list` on `/api/mcp`
- **THEN** the response includes only read tools (`list_articles`, `get_article`, `list_vocabulary`, `get_stats`) and omits all write tools

#### Scenario: Read-only token calling a write tool is rejected
- **WHEN** a client authenticated with a `read`-scoped API token invokes a write tool such as `add_article` or `add_vocab` via `tools/call`
- **THEN** the system denies execution with a permission error and performs no state mutation

### Requirement: MCP read and write tool set
The system SHALL provide read tools (`list_articles`, `get_article`, `list_vocabulary`, `get_stats`) and write tools (`add_article`, `retry_article`, `reenrich_article`, `pin_article`, `publish_article`, `unpublish_article`, `add_vocab`, `delete_vocab`), excluding article deletion, progress writes, and article chat.

#### Scenario: Reading an article via MCP omits raw byte-offset tokens
- **WHEN** a client invokes `get_article` with a valid article identifier
- **THEN** the tool returns metadata, read-only reading progress, readable text, summary, and glossary annotations without raw token offset arrays

#### Scenario: Managing articles and vocabulary via MCP write tools
- **WHEN** a client authenticated with a `write`-scoped token invokes `add_article`, `retry_article`, `reenrich_article`, `pin_article`, `publish_article`, `unpublish_article`, `add_vocab`, or `delete_vocab`
- **THEN** the server executes the corresponding operation using the same validation and ingestion rate limiting rules as the Public API and returns structured tool output

### Requirement: MCP usage guidance in Settings UI
The system SHALL include an MCP section on the Settings `API` page (Web and Android server mode) showing the server's `/api/mcp` endpoint URL, the current enabled/disabled status, and a copyable client configuration example using bearer token authentication.

#### Scenario: Viewing MCP setup instructions in Settings
- **WHEN** a user opens the `API` tab in Settings
- **THEN** the MCP section displays the resolved `/api/mcp` endpoint URL, the live `MCP_ENABLED` status, and a copyable JSON configuration snippet showing `Authorization: Bearer <YOUR_TOKEN>`
