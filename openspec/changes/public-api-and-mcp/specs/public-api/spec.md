# Spec Delta

## Purpose

Provides an opt-in, versioned REST API under `/api/v1/*` authenticated by scoped bearer API tokens so external scripts and integrations can read library content, submit articles, manage publication state, and maintain vocabulary without access to account administration or article deletion.

## ADDED Requirements

### Requirement: Public API feature flag gating
The system SHALL control access to all `/api/v1/*` routes using the `PUBLIC_API_ENABLED` environment flag, which MUST default to `false` and operate independently of `MCP_ENABLED`.

#### Scenario: Public API disabled by default
- **WHEN** `PUBLIC_API_ENABLED` is unset or `false` and a client requests any `/api/v1/*` route
- **THEN** the system rejects the request with HTTP 404 or 503 indicating that the Public API is disabled, regardless of whether `MCP_ENABLED` is `true`

#### Scenario: Public API enabled accepts valid API tokens
- **WHEN** `PUBLIC_API_ENABLED` is `true` and a client sends a valid bearer API token to `/api/v1/stats`
- **THEN** the system authenticates the token and returns the library statistics with HTTP 200

### Requirement: Bearer authentication and scope enforcement on Public API
The system SHALL authenticate `/api/v1/*` requests using API bearer tokens and SHALL enforce `read` vs `write` scopes on every route.

#### Scenario: Missing or invalid bearer token is rejected
- **WHEN** a client calls any `/api/v1/*` route without a valid API bearer token
- **THEN** the system responds with HTTP 401

#### Scenario: Read-only token is blocked from write endpoints
- **WHEN** a client sends a `read`-scoped API token to a write endpoint such as `POST /api/v1/articles` or `POST /api/v1/vocab`
- **THEN** the system rejects the request with HTTP 403

### Requirement: Reading articles and reading progress via Public API
The system SHALL allow `read` and `write` tokens to list articles with filtering and pagination, retrieve article details including read-only reading progress, and omit raw token arrays by default unless explicitly requested.

#### Scenario: Listing articles with filters and progress
- **WHEN** a client calls `GET /api/v1/articles` with optional `status`, `source_type`, `pinned`, `q`, `limit`, and `offset` query parameters
- **THEN** the system returns matching article metadata entries including each article's read-only reading progress

#### Scenario: Fetching article details omits raw tokens by default
- **WHEN** a client calls `GET /api/v1/articles/:id` without `include_tokens=true`
- **THEN** the system returns article metadata, reading progress, original text, summary, and enrichment glossary/annotations without the raw `tokens` array

#### Scenario: Fetching article details includes raw tokens when requested
- **WHEN** a client calls `GET /api/v1/articles/:id?include_tokens=true`
- **THEN** the system includes the article's `tokens` array in the response

### Requirement: Managing articles without deletion via Public API
The system SHALL allow `write`-scoped tokens to submit new articles (by URL or pasted text), retry failed processing, trigger re-enrichment, toggle pin status, and publish or unpublish articles, and SHALL NOT expose article deletion, reading progress writes, or article chat.

#### Scenario: Submitting a URL or pasted text for processing
- **WHEN** a client with a `write` token calls `POST /api/v1/articles` with a valid URL or pasted text payload
- **THEN** the system queues the article through the ingestion pipeline (subject to ingestion rate limiting) and returns its identifier and status

#### Scenario: Retrying, re-enriching, pinning, and publishing an article
- **WHEN** a client with a `write` token calls `POST /api/v1/articles/:id/retry`, `POST /api/v1/articles/:id/reenrich`, `PUT /api/v1/articles/:id/pin`, `POST /api/v1/articles/:id/publish`, or `DELETE /api/v1/articles/:id/publish`
- **THEN** the system performs the corresponding article state change and returns the updated status or publication link

#### Scenario: Excluded operations are not exposed
- **WHEN** a client calls `DELETE /api/v1/articles/:id`, `PUT /api/v1/articles/:id/progress`, or `/api/v1/articles/:id/chat`
- **THEN** the system does not expose those routes and returns HTTP 404 or 405

### Requirement: Vocabulary and library stats via Public API
The system SHALL allow `read` and `write` tokens to read library statistics and list/search active vocabulary entries, and SHALL allow `write` tokens to add and delete vocabulary entries.

#### Scenario: Listing active vocabulary entries
- **WHEN** a client calls `GET /api/v1/vocab` with optional search (`q`), `limit`, and `offset` parameters
- **THEN** the system returns non-deleted vocabulary entries matching the query

#### Scenario: Adding and deleting a vocabulary entry
- **WHEN** a client with a `write` token calls `POST /api/v1/vocab` to save a word or phrase, or `POST /api/v1/vocab/delete` with an `entry_key`
- **THEN** the system persists the new lookup/vocabulary entry (translating it if requested and a model provider is configured) or soft-deletes the entry by `entry_key`
