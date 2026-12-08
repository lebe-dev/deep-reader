# Model Temperature Capabilities Specification

## ADDED Requirements

### Requirement: Omit custom temperature before sending requests to fixed-temperature models

The model client SHALL determine before sending an HTTP request whether the target model supports custom `temperature` values and SHALL omit `temperature` from the request payload when unsupported.

#### Scenario: Known fixed-temperature model omits temperature on first request
- **WHEN** the backend sends a `Normalize` (`temperature=0`), `Summarize`/`Translate`/`Enrich` (`temperature=0.2`), or `StartChatStream` (`temperature=0.3`) request to `gpt-6-luna` (or `openai/gpt-6-luna`, `gpt-5*`, `o1*`, `o3*`, `o4*`) on a fresh server instance
- **THEN** the first HTTP request omits the `temperature` JSON field
- **AND** no HTTP `400 unsupported_value` retry occurs
- **AND** no `WARN` log event is emitted

#### Scenario: Standard temperature-supporting model retains configured temperature
- **WHEN** the backend sends a completion request to a model that supports custom temperature (such as `gpt-4o-mini` or `claude-sonnet-4`)
- **AND** the `(base_url, model)` pair has not previously rejected `temperature`
- **THEN** the request includes the operation's configured `temperature` value

### Requirement: Share capability resolution across completion and streaming paths

The model client SHALL apply the same pre-request capability checks and memoized fallback state across both non-streaming (`postChat`) and streaming (`StartChatStream`) chat completion calls.

#### Scenario: Streaming chat reuses model capability detection
- **WHEN** `StartChatStream` is invoked for `gpt-6-luna` or a model previously marked temperature-unsupported by `postChat`
- **THEN** the streaming request omits `temperature` on the first attempt

### Requirement: Handle uncataloged temperature rejections without Sentry warnings

The model client SHALL retain its reactive fallback when an uncataloged model rejects `temperature` with HTTP 400 or 422, memoize the capability for `(base_url, model)`, and log the discovery at `INFO` level.

#### Scenario: Uncataloged model rejects temperature once
- **WHEN** an uncataloged model returns HTTP 400 or 422 with a temperature-unsupported error body
- **THEN** the client records `(base_url, model)` in `noTemperature`, retries once without `temperature`, and logs the fallback at `INFO` level (not `WARN`)
- **AND** subsequent requests to that `(base_url, model)` omit `temperature` up front
