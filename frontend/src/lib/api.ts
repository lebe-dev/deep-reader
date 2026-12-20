// HTTP client for the Deep Reader backend (deep-reader-architecture.md §9).
//
// - Base URL: same origin when the PWA is served by the backend; otherwise the
//   `serverUrl` configured in the sync-state singleton.
// - Auth: shared bearer token from sync-state, sent as `Authorization: Bearer`.
// - When the network is absent, requests throw a typed `OfflineError` so callers
//   can fall back to IndexedDB / the outbox (spec §10).

import { browser } from '$app/environment';
import { getSyncState } from './db';
import { captureError } from './sentry';
import { httpRequest, type HttpResponse } from './platform/http';
import { isNative } from './platform';
import type {
	AudioConfigPatch,
	AudioConfigView,
	AudioTestRequest,
	AudioTestResult,
	AddArticleResponse,
	ApiTokenView,
	ArticleChat,
	ArticlePayload,
	ArticleRaw,
	AuthResponse,
	ChatAskRequest,
	ConfigResponse,
	CreateApiTokenRequest,
	CreateApiTokenResponse,
	Progress,
	ProgressUpdate,
	ThreadCollapse,
	ThreadCollapseUpdate,
	ReEnrichMode,
	Settings,
	SettingsPatch,
	LLMProviderView,
	LLMProviderInput,
	LookupEvent,
	PasskeyChallenge,
	PasskeyView,
	Publication,
	PublishRequest,
	SaveLookupsRequest,
	SaveLookupsResponse,
	TranslateRequest,
	TranslateResponse,
	UpdateApiTokenRequest
} from './types';

// ---------------------------------------------------------------------------
// Errors
// ---------------------------------------------------------------------------

/**
 * Thrown when a request cannot reach the network (offline / fetch failed).
 *
 * The original fetch rejection (a `TypeError` for DNS/TLS/CORS/mixed-content, or
 * any other connectivity failure) is preserved as `cause` so it is not lost when
 * a genuine connectivity bug masquerades as "offline".
 */
export class OfflineError extends Error {
	constructor(message = 'Network unavailable', options?: { cause?: unknown }) {
		super(message, options);
		this.name = 'OfflineError';
	}
}

/** Thrown for non-2xx HTTP responses. */
export class ApiError extends Error {
	readonly status: number;
	readonly body: string;
	constructor(status: number, body: string) {
		super(`API error ${status}`);
		this.name = 'ApiError';
		this.status = status;
		this.body = body;
	}
}

// ---------------------------------------------------------------------------
// Request plumbing
// ---------------------------------------------------------------------------

/** Resolve the API base URL. Same origin in the browser, else configured serverUrl. */
async function resolveBaseUrl(): Promise<string> {
	if (browser) {
		const state = await getSyncState();
		// When served by the backend the PWA lives on the same origin, so a
		// relative path is correct. A configured serverUrl overrides (e.g. dev).
		return state.serverUrl?.replace(/\/$/, '') ?? '';
	}
	return '';
}

/** Fetch cache modes (avoids relying on the DOM lib's RequestCache global). */
type FetchCache = 'default' | 'no-store' | 'reload' | 'no-cache' | 'force-cache' | 'only-if-cached';

/**
 * Whether a fetch rejection is a caller-initiated abort (an `AbortSignal` fired,
 * e.g. on navigation or a superseding request). Browsers throw a `DOMException`
 * with `name === 'AbortError'`; we match on the name so a stubbed/polyfilled
 * error works too. Aborts are not connectivity failures and must propagate
 * unchanged rather than being misread as "offline".
 */
function isAbortError(err: unknown): boolean {
	return (
		typeof err === 'object' && err !== null && (err as { name?: unknown }).name === 'AbortError'
	);
}

interface RequestOptions {
	method?: string;
	body?: unknown;
	/** Extra query params (omitted when undefined). */
	query?: Record<string, string | undefined>;
	signal?: AbortSignal;
	/** Overrides the fetch cache mode (e.g. 'no-store' to bypass the HTTP cache). */
	cache?: FetchCache;
}

async function request<T>(path: string, opts: RequestOptions = {}): Promise<T> {
	const base = await resolveBaseUrl();

	// On native there is no same-origin fallback: an empty base would target
	// `capacitor://localhost`. Until the user configures a serverUrl, treat every
	// request as offline so refreshAuth degrades gracefully and the root layout
	// routes to /connect (MOBILE-ARCH.md §7) instead of firing doomed requests.
	if (isNative() && base === '') throw new OfflineError('No server configured');

	const state = await getSyncState();

	const url = new URL(`${base}${path}`, browser ? window.location.origin : 'http://localhost');
	if (opts.query) {
		for (const [key, value] of Object.entries(opts.query)) {
			if (value !== undefined) url.searchParams.set(key, value);
		}
	}

	const headers: Record<string, string> = { Accept: 'application/json' };
	if (state.authToken) headers.Authorization = `Bearer ${state.authToken}`;
	if (opts.body !== undefined) headers['Content-Type'] = 'application/json';

	// A relative base must keep the request relative so it stays same-origin.
	const target = base === '' ? `${path}${url.search}` : url.toString();

	let res: HttpResponse;
	try {
		res = await httpRequest(target, {
			method: opts.method ?? 'GET',
			headers,
			body: opts.body === undefined ? undefined : JSON.stringify(opts.body),
			signal: opts.signal,
			cache: opts.cache
		});
	} catch (err) {
		// A caller-initiated abort is not a connectivity failure — propagate it
		// unchanged so callers can distinguish cancellation from "offline".
		if (isAbortError(err)) throw err;

		// Any other rejection (DNS/TLS/CORS/mixed-content/genuine offline) is a
		// network failure. If the browser still reports itself online the cause is
		// a real connectivity bug, not the user being offline — surface it to
		// Sentry so it does not silently hide as "offline". When truly offline we
		// expect this and stay quiet.
		if (typeof navigator !== 'undefined' && navigator.onLine) {
			captureError(err, { area: 'api', extra: { path } });
		}

		// Preserve the original rejection as the cause so the connectivity detail
		// survives even though callers branch on `instanceof OfflineError`.
		throw new OfflineError(undefined, { cause: err });
	}

	if (!res.ok) {
		const text = await res.text().catch(() => '');
		throw new ApiError(res.status, text);
	}

	if (res.status === 204) return undefined as T;
	const text = await res.text();
	if (!text) return undefined as T;
	return JSON.parse(text) as T;
}

// ---------------------------------------------------------------------------
// Read endpoints
// ---------------------------------------------------------------------------

/** `GET /api/config` — bootstrap / delta sync. Pass `since` for a delta cursor. */
export function getConfig(since?: string, signal?: AbortSignal): Promise<ConfigResponse> {
	return request<ConfigResponse>('/api/config', { query: { since }, signal });
}

export function getAudioConfig(): Promise<AudioConfigView> {
	return request<AudioConfigView>('/api/audio-config');
}

export function updateAudioConfig(patch: AudioConfigPatch): Promise<AudioConfigView> {
	return request<AudioConfigView>('/api/audio-config', { method: 'PATCH', body: patch });
}

export function testAudioConfig(input: AudioTestRequest): Promise<AudioTestResult> {
	return request<AudioTestResult>('/api/audio-config/test', { method: 'POST', body: input });
}

// ---------------------------------------------------------------------------
// Auth endpoints
// ---------------------------------------------------------------------------

/** `POST /api/setup` — first-run creation of the single built-in account. */
export function setup(
	username: string,
	password: string,
	signal?: AbortSignal
): Promise<AuthResponse> {
	return request<AuthResponse>('/api/setup', {
		method: 'POST',
		body: { username, password },
		signal
	});
}

/** `POST /api/login` — verify credentials and obtain a session token. */
export function login(
	username: string,
	password: string,
	signal?: AbortSignal
): Promise<AuthResponse> {
	return request<AuthResponse>('/api/login', {
		method: 'POST',
		body: { username, password },
		signal
	});
}

/** `POST /api/logout` — end the current session server-side. */
export function logout(signal?: AbortSignal): Promise<void> {
	return request<void>('/api/logout', { method: 'POST', signal });
}

// ---------------------------------------------------------------------------
// Passkey endpoints (WebAuthn)
// ---------------------------------------------------------------------------
//
// Both ceremonies are two calls: "begin" returns a challenge plus an opaque
// `ceremony_id`, and "finish" sends the authenticator's answer back with that
// same id. The id travels in the body rather than a cookie because the API is
// bearer-token based, and the login ceremony by definition runs before a token
// exists.

/** `GET /api/passkeys` — the registered passkeys, newest first. */
export function listPasskeys(signal?: AbortSignal): Promise<PasskeyView[]> {
	return request<PasskeyView[]>('/api/passkeys', { signal });
}

/** `POST /api/passkeys/register/begin` — credential-creation challenge. */
export function beginPasskeyRegistration(signal?: AbortSignal): Promise<PasskeyChallenge> {
	return request<PasskeyChallenge>('/api/passkeys/register/begin', { method: 'POST', signal });
}

/** `POST /api/passkeys/register/finish` — store the new credential. */
export function finishPasskeyRegistration(
	ceremonyId: string,
	credential: unknown,
	name: string,
	signal?: AbortSignal
): Promise<PasskeyView> {
	return request<PasskeyView>('/api/passkeys/register/finish', {
		method: 'POST',
		body: { ceremony_id: ceremonyId, credential, name },
		signal
	});
}

/** `PATCH /api/passkeys/:id` — rename a passkey. */
export function renamePasskey(id: string, name: string, signal?: AbortSignal): Promise<void> {
	return request<void>(`/api/passkeys/${encodeURIComponent(id)}`, {
		method: 'PATCH',
		body: { name },
		signal
	});
}

/** `DELETE /api/passkeys/:id` — revoke a passkey. */
export function deletePasskey(id: string, signal?: AbortSignal): Promise<void> {
	return request<void>(`/api/passkeys/${encodeURIComponent(id)}`, { method: 'DELETE', signal });
}

// ---------------------------------------------------------------------------
// API token endpoints
// ---------------------------------------------------------------------------

/** `GET /api/tokens` — list personal API tokens (without secrets). */
export function listApiTokens(signal?: AbortSignal): Promise<ApiTokenView[]> {
	return request<ApiTokenView[]>('/api/tokens', { signal });
}

/** `POST /api/tokens` — create a personal API token and return its one-time secret. */
export function createApiToken(
	req: CreateApiTokenRequest,
	signal?: AbortSignal
): Promise<CreateApiTokenResponse> {
	return request<CreateApiTokenResponse>('/api/tokens', {
		method: 'POST',
		body: req,
		signal
	});
}

/** `PATCH /api/tokens/:id` — update an API token's name or scope. */
export function updateApiToken(
	id: string,
	req: UpdateApiTokenRequest,
	signal?: AbortSignal
): Promise<ApiTokenView> {
	return request<ApiTokenView>(`/api/tokens/${encodeURIComponent(id)}`, {
		method: 'PATCH',
		body: req,
		signal
	});
}

/** `DELETE /api/tokens/:id` — revoke an API token. */
export function deleteApiToken(id: string, signal?: AbortSignal): Promise<void> {
	return request<void>(`/api/tokens/${encodeURIComponent(id)}`, { method: 'DELETE', signal });
}

/** `POST /api/passkeys/login/begin` — discoverable assertion challenge (no auth). */
export function beginPasskeyLogin(signal?: AbortSignal): Promise<PasskeyChallenge> {
	return request<PasskeyChallenge>('/api/passkeys/login/begin', { method: 'POST', signal });
}

/** `POST /api/passkeys/login/finish` — exchange an assertion for a session token. */
export function finishPasskeyLogin(
	ceremonyId: string,
	credential: unknown,
	signal?: AbortSignal
): Promise<AuthResponse> {
	return request<AuthResponse>('/api/passkeys/login/finish', {
		method: 'POST',
		body: { ceremony_id: ceremonyId, credential },
		signal
	});
}

/**
 * `GET /api/articles/:id` — full article payload.
 *
 * Enriched payloads are served with a long immutable Cache-Control. A re-enrich
 * changes the content but keeps the same enrichment_version, so callers pass the
 * article's `version` (its updated_at) as a cache-busting query param: each
 * distinct version is a fresh URL the browser caches immutably, and a re-enrich
 * (which bumps updated_at) is fetched anew instead of served stale. When polling
 * mid-re-enrich, pass `{ noStore: true }` to bypass the HTTP cache entirely.
 */
export function getArticle(
	id: string,
	signal?: AbortSignal,
	opts?: { noStore?: boolean; version?: string }
): Promise<ArticlePayload> {
	return request<ArticlePayload>(`/api/articles/${encodeURIComponent(id)}`, {
		signal,
		query: { v: opts?.version },
		cache: opts?.noStore ? 'no-store' : undefined
	});
}

/**
 * `GET /api/articles/:id/raw` — the raw LLM response captured when enrichment
 * failed to decode the provider's answer. A debugging aid for `enrich_failed`
 * articles; `raw` is empty when nothing was captured.
 */
export function getArticleRaw(id: string, signal?: AbortSignal): Promise<ArticleRaw> {
	return request<ArticleRaw>(`/api/articles/${encodeURIComponent(id)}/raw`, {
		signal,
		cache: 'no-store'
	});
}

// ---------------------------------------------------------------------------
// Write endpoints
// ---------------------------------------------------------------------------

/** `POST /api/articles` — add an article by URL (dedup is transparent). */
export function addArticle(url: string, signal?: AbortSignal): Promise<AddArticleResponse> {
	return request<AddArticleResponse>('/api/articles', { method: 'POST', body: { url }, signal });
}

/**
 * `POST /api/articles` — add an article from pasted raw text. Both the title
 * and the source URL (a link back to the original article, stored as metadata)
 * are optional.
 */
export function addArticleText(
	text: string,
	title?: string,
	sourceUrl?: string,
	signal?: AbortSignal
): Promise<AddArticleResponse> {
	return request<AddArticleResponse>('/api/articles', {
		method: 'POST',
		body: { text, title: title ?? '', url: sourceUrl ?? '' },
		signal
	});
}

/** `DELETE /api/articles/:id` — remove an article from the library. */
export function deleteArticle(id: string, signal?: AbortSignal): Promise<void> {
	return request<void>(`/api/articles/${encodeURIComponent(id)}`, { method: 'DELETE', signal });
}

/** `POST /api/articles/:id/retry` — resume a failed article from the stage that failed. */
export function retryArticle(id: string, signal?: AbortSignal): Promise<AddArticleResponse> {
	return request<AddArticleResponse>(`/api/articles/${encodeURIComponent(id)}/retry`, {
		method: 'POST',
		signal
	});
}

/**
 * `POST /api/articles/:id/reenrich` — re-run enrichment for an enriched article.
 * `mode` "full" re-translates the whole article; "topup" fills only the spans no
 * sentence covers yet.
 */
export function reEnrichArticle(
	id: string,
	mode: ReEnrichMode,
	signal?: AbortSignal
): Promise<AddArticleResponse> {
	return request<AddArticleResponse>(`/api/articles/${encodeURIComponent(id)}/reenrich`, {
		method: 'POST',
		body: { mode },
		signal
	});
}

/** `PUT /api/articles/:id/collapse` — replace the folded comment branches (LWW). */
export function putThreadCollapse(tc: ThreadCollapse, signal?: AbortSignal): Promise<void> {
	const body: ThreadCollapseUpdate = {
		collapsed: tc.collapsed,
		updated_at: tc.updated_at
	};
	return request<void>(`/api/articles/${encodeURIComponent(tc.article_id)}/collapse`, {
		method: 'PUT',
		body,
		signal
	});
}

/** `PUT /api/articles/:id/progress` — update reading position / read flag (LWW). */
export function putProgress(p: Progress, signal?: AbortSignal): Promise<void> {
	const body: ProgressUpdate = {
		position: p.position,
		read_boundary: p.read_boundary,
		is_read: p.is_read,
		updated_at: p.updated_at
	};
	return request<void>(`/api/articles/${encodeURIComponent(p.article_id)}/progress`, {
		method: 'PUT',
		body,
		signal
	});
}

/** `PUT /api/articles/:id/pin` — toggle the library pin flag. */
export function pinArticle(id: string, pinned: boolean, signal?: AbortSignal): Promise<void> {
	return request<void>(`/api/articles/${encodeURIComponent(id)}/pin`, {
		method: 'PUT',
		body: { pinned },
		signal
	});
}

/**
 * `GET /api/articles/:id/publish` — the article's live share link.
 *
 * Resolves to `null` when the article is not published or its link already
 * expired; both cases are a 404 the caller should not treat as an error.
 */
export async function getPublication(
	id: string,
	signal?: AbortSignal
): Promise<Publication | null> {
	try {
		return await request<Publication>(`/api/articles/${encodeURIComponent(id)}/publish`, {
			signal
		});
	} catch (err) {
		if (err instanceof ApiError && err.status === 404) return null;
		throw err;
	}
}

/**
 * `POST /api/articles/:id/publish` — publish the article's translated text
 * under a fresh unguessable link. Re-publishing replaces the previous link.
 * Empty `title` / `description` fall back to the article's own.
 */
export function publishArticle(
	id: string,
	body: PublishRequest,
	signal?: AbortSignal
): Promise<Publication> {
	return request<Publication>(`/api/articles/${encodeURIComponent(id)}/publish`, {
		method: 'POST',
		body,
		signal
	});
}

/** `DELETE /api/articles/:id/publish` — revoke the share link immediately. */
export function unpublishArticle(id: string, signal?: AbortSignal): Promise<void> {
	return request<void>(`/api/articles/${encodeURIComponent(id)}/publish`, {
		method: 'DELETE',
		signal
	});
}

/** `PATCH /api/settings` — update user settings (partial). */
export function patchSettings(partial: SettingsPatch, signal?: AbortSignal): Promise<Settings> {
	return request<Settings>('/api/settings', { method: 'PATCH', body: partial, signal });
}

// ---------------------------------------------------------------------------
// Vocabulary — the word cache (WORD-CACHE-ARCH.md §7.1). The read side is the
// /api/config delta; only the writes need their own calls.
// ---------------------------------------------------------------------------

/**
 * `POST /api/lookups` — record a batch of translation lookups.
 *
 * Fully idempotent server-side (a repeated event id, or a repeat of the same
 * article/kind/position, is ignored), so the caller may retry a batch freely.
 * The returned `accepted` count is useful in tests and ignored by the sync
 * engine.
 */
export async function saveLookups(
	events: LookupEvent[],
	signal?: AbortSignal
): Promise<SaveLookupsResponse> {
	const body: SaveLookupsRequest = { events };
	const res = await request<SaveLookupsResponse>('/api/lookups', {
		method: 'POST',
		body,
		signal
	});
	return res ?? { accepted: 0 };
}

/**
 * `POST /api/vocab/delete` — soft-delete one vocabulary entry.
 *
 * The key travels in the body because it contains spaces and punctuation
 * (phrases). Deleting an unknown key is a no-op, so this is safe to retry.
 */
export function deleteVocabEntry(entryKey: string, signal?: AbortSignal): Promise<void> {
	return request<void>('/api/vocab/delete', {
		method: 'POST',
		body: { entry_key: entryKey },
		signal
	});
}

/**
 * `POST /api/translate` — translate one word or phrase the user saved manually.
 *
 * A manually saved term has no translation anywhere (the LLM never annotated
 * it), so this is the only client-triggered LLM call in the app. It is issued
 * from the outbox drain rather than from the reader, which is what gives the
 * offline path for free: the save is recorded locally either way and the
 * translation catches up when a connection exists.
 */
export async function translateTerm(
	req: TranslateRequest,
	signal?: AbortSignal
): Promise<TranslateResponse> {
	const res = await request<TranslateResponse>('/api/translate', {
		method: 'POST',
		body: req,
		signal
	});
	return res ?? { translation: '' };
}

// ---------------------------------------------------------------------------
// LLM provider profiles (backend-only; never goes through the offline outbox).
// ---------------------------------------------------------------------------

/** `GET /api/llm-providers` — list connection profiles (API keys masked). */
export async function listLLMProviders(signal?: AbortSignal): Promise<LLMProviderView[]> {
	const res = await request<{ providers: LLMProviderView[] }>('/api/llm-providers', { signal });
	return res?.providers ?? [];
}

/** `POST /api/llm-providers` — create a profile. The first one becomes active. */
export function createLLMProvider(
	input: LLMProviderInput,
	signal?: AbortSignal
): Promise<LLMProviderView> {
	return request<LLMProviderView>('/api/llm-providers', { method: 'POST', body: input, signal });
}

/** `PATCH /api/llm-providers/:id` — update a profile (omit api_key to keep it). */
export function updateLLMProvider(
	id: string,
	input: LLMProviderInput,
	signal?: AbortSignal
): Promise<LLMProviderView> {
	return request<LLMProviderView>(`/api/llm-providers/${encodeURIComponent(id)}`, {
		method: 'PATCH',
		body: input,
		signal
	});
}

/** `DELETE /api/llm-providers/:id` — remove a profile. */
export function deleteLLMProvider(id: string, signal?: AbortSignal): Promise<void> {
	return request<void>(`/api/llm-providers/${encodeURIComponent(id)}`, {
		method: 'DELETE',
		signal
	});
}

/** `POST /api/llm-providers/:id/activate` — make a profile the active connection. */
export function activateLLMProvider(id: string, signal?: AbortSignal): Promise<void> {
	return request<void>(`/api/llm-providers/${encodeURIComponent(id)}/activate`, {
		method: 'POST',
		signal
	});
}

// ---------------------------------------------------------------------------
// Article Q&A endpoints
// ---------------------------------------------------------------------------

export function getArticleChat(id: string, signal?: AbortSignal): Promise<ArticleChat> {
	return request<ArticleChat>(`/api/articles/${encodeURIComponent(id)}/chat`, { signal });
}

export function putArticleChat(
	chat: ArticleChat,
	signal?: AbortSignal
): Promise<{ applied: boolean }> {
	return request<{ applied: boolean }>(
		`/api/articles/${encodeURIComponent(chat.article_id)}/chat`,
		{
			method: 'PUT',
			body: { messages: chat.messages, updated_at: chat.updated_at },
			signal
		}
	);
}

export interface ChatStreamHandlers {
	onDelta: (delta: string) => void;
	onDone: (chat: ArticleChat) => void;
}

/**
 * Streams an article Q&A response over Server-Sent Events using standard
 * `fetch` so both web browsers and iOS WKWebView receive incremental chunks
 * and honour `AbortSignal` cancellation.
 */
export async function streamArticleChat(
	articleId: string,
	req: ChatAskRequest,
	handlers: ChatStreamHandlers,
	signal?: AbortSignal
): Promise<void> {
	const base = await resolveBaseUrl();
	if (isNative() && base === '') throw new OfflineError('No server configured');

	const state = await getSyncState();
	const path = `/api/articles/${encodeURIComponent(articleId)}/chat`;
	const target = base === '' ? path : `${base}${path}`;

	const headers: Record<string, string> = {
		Accept: 'text/event-stream',
		'Content-Type': 'application/json'
	};
	if (state.authToken) headers.Authorization = `Bearer ${state.authToken}`;

	let res: Response;
	try {
		res = await fetch(target, {
			method: 'POST',
			headers,
			body: JSON.stringify(req),
			signal
		});
	} catch (err) {
		if (isAbortError(err)) throw err;
		if (typeof navigator !== 'undefined' && navigator.onLine) {
			captureError(err, { area: 'api', extra: { path } });
		}
		throw new OfflineError(undefined, { cause: err });
	}

	if (!res.ok) {
		const text = await res.text().catch(() => '');
		throw new ApiError(res.status, text);
	}

	if (!res.body) {
		throw new ApiError(502, 'Streaming response body unavailable');
	}

	const reader = res.body.getReader();
	const decoder = new TextDecoder();
	let buffer = '';
	let eventName = 'message';
	let dataLines: string[] = [];

	function dispatchFrame() {
		if (dataLines.length === 0) {
			eventName = 'message';
			return;
		}
		const rawData = dataLines.join('\n');
		const currentEvent = eventName;
		eventName = 'message';
		dataLines = [];

		const parsed = JSON.parse(rawData) as {
			delta?: string;
			chat?: ArticleChat;
			error?: string;
		};
		if (currentEvent === 'delta' && typeof parsed.delta === 'string') {
			handlers.onDelta(parsed.delta);
		} else if (currentEvent === 'done' && parsed.chat) {
			handlers.onDone(parsed.chat);
		} else if (currentEvent === 'error') {
			throw new Error(parsed.error || 'The model stream was interrupted; try again.');
		}
	}

	try {
		while (true) {
			const { value, done } = await reader.read();
			if (done) break;
			buffer += decoder.decode(value, { stream: true });
			let nl = buffer.indexOf('\n');
			while (nl !== -1) {
				const line = buffer.slice(0, nl).replace(/\r$/, '');
				buffer = buffer.slice(nl + 1);
				if (line === '') {
					dispatchFrame();
				} else if (line.startsWith('event:')) {
					eventName = line.slice(6).trim();
				} else if (line.startsWith('data:')) {
					dataLines.push(line.slice(5).trimStart());
				}
				nl = buffer.indexOf('\n');
			}
		}
		buffer += decoder.decode();
		if (buffer.trim() !== '') {
			for (const rawLine of buffer.split('\n')) {
				const line = rawLine.replace(/\r$/, '');
				if (line.startsWith('event:')) eventName = line.slice(6).trim();
				else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart());
			}
		}
		dispatchFrame();
	} finally {
		reader.releaseLock();
	}
}
