# Spec Delta

## Purpose

Manages permanent, scoped bearer API tokens with salted-hash persistence and Settings UI controls across Web and Android clients so external integrations can authenticate without using interactive account sessions.

## ADDED Requirements

### Requirement: Salted hash storage for API tokens
The system SHALL store every API token as a cryptographic hash computed with a unique random per-token salt and SHALL never persist the plaintext secret.

#### Scenario: Creating a token persists only salted hash metadata
- **WHEN** a user creates a new API token via the session-authenticated token endpoint
- **THEN** the system generates a unique random salt and stores the token identifier, display prefix, salt, salted hash, name, scope, and timestamps without storing the plaintext token

#### Scenario: Verifying a bearer token uses constant-time hash comparison
- **WHEN** an external client presents a bearer API token to an API-token-authenticated endpoint
- **THEN** the system resolves the token record, computes the hash using the stored per-token salt, compares hashes in constant time, and updates the token's last-used timestamp on success

### Requirement: One-time plaintext token reveal
The system SHALL return the plaintext API token exactly once in the creation response and SHALL never return it again on subsequent reads or updates.

#### Scenario: Plaintext token returned on creation only
- **WHEN** a user creates a new API token
- **THEN** the creation response includes the full plaintext token and token metadata, and subsequent list or update responses return only metadata and the masked display prefix

#### Scenario: Settings UI warns before dismissing the created token
- **WHEN** a user creates a new API token in Web or Android Settings
- **THEN** the UI displays the plaintext token with a copy action and an explicit warning that the token cannot be viewed again after closing the dialog

### Requirement: Token permission scopes and editing
The system SHALL support `read` (read-only) and `write` (read and write) token scopes and SHALL allow editing a token's name and scope after creation without rotating or revealing its secret.

#### Scenario: Editing token permissions after creation
- **WHEN** an authenticated user updates an existing API token's name or scope from `read` to `write` (or `write` to `read`)
- **THEN** the system persists the updated metadata, keeps the existing token hash valid, and applies the new scope immediately on subsequent requests

#### Scenario: Invalid scope is rejected
- **WHEN** a request to create or update a token supplies a scope other than `read` or `write`
- **THEN** the system rejects the request with HTTP 400

### Requirement: Permanent tokens until revocation
The system SHALL issue non-expiring API tokens that remain valid until explicitly revoked by an authenticated session user.

#### Scenario: Revoking a token immediately blocks further use
- **WHEN** an authenticated user revokes an API token
- **THEN** the system deletes the token record and any subsequent request presenting that bearer token is rejected with HTTP 401

### Requirement: Isolation from session-only administration routes
The system SHALL restrict token management and internal account administration endpoints to interactive user sessions and SHALL reject API tokens on those endpoints.

#### Scenario: API token cannot access session-only routes
- **WHEN** a caller sends a valid API bearer token to `/api/tokens`, `/api/settings`, `/api/passkeys`, or `/api/llm-providers`
- **THEN** the system rejects the request with HTTP 401

### Requirement: Feature flag status and API Settings UI
The system SHALL expose `PUBLIC_API_ENABLED` and `MCP_ENABLED` status through `/api/config` and SHALL display both feature statuses and token management controls in the Settings `API` tab on Web and in server-mode Android Settings.

#### Scenario: Feature status reflects deployment flags in UI
- **WHEN** a user opens Settings `API` or Settings `Server` in Web or Android server mode
- **THEN** the UI displays whether Public API and MCP are currently enabled or disabled on the server, and shows a notice when both features are disabled

#### Scenario: Android standalone mode hides server API settings
- **WHEN** the Android client operates in standalone local mode
- **THEN** the `API` settings section is hidden alongside other connected-server settings
