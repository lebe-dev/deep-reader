// TypeScript mirror of the backend data model (deep-reader-architecture.md §8/§9).
//
// JSON field names match the backend wire format (snake_case). All names are
// exported individually (named exports) per project conventions.

// ---------------------------------------------------------------------------
// Enums / unions
// ---------------------------------------------------------------------------

/**
 * Processing status of an article — an explicit two-stage pipeline (fetch then
 * enrich) so the UI can show which stage it is in and which stage failed.
 *
 * - `queued`        — created, waiting to fetch original content
 * - `fetching`      — fetch/extract in flight
 * - `fetched`       — original content received, waiting for processing
 * - `enriching`     — sent for processing (LLM) in flight
 * - `enriched`      — ready (terminal success)
 * - `fetch_failed`  — fetch stage failed (retry re-fetches)
 * - `enrich_failed` — processing stage failed (retry re-enriches; content kept)
 * - `blocked`       — fetched a bot-verification / captcha page, not the article
 *                     (detected before any LLM call; retry re-fetches)
 */
export type Status =
	| 'queued'
	| 'fetching'
	| 'fetched'
	| 'enriching'
	| 'enriched'
	| 'fetch_failed'
	| 'enrich_failed'
	| 'blocked'
	| 'topup_queued';

/**
 * Re-enrichment mode for the article-page "improve translation" tools:
 * `full` re-translates the whole article, `topup` fills only the spans no
 * sentence covers yet (model.ReEnrichMode*).
 */
export type ReEnrichMode = 'full' | 'topup';

/** CEFR proficiency levels (spec §8 `settings.cefr_level`). */
export type CefrLevel = 'A2' | 'B1' | 'B2' | 'C1' | 'C2';

/** Reader text-size preset (spec §8 `settings.font_size`). */
export type FontSize = 's' | 'm' | 'l' | 'xl';

/** Reader line-spacing preset (spec §8 `settings.line_height`). */
export type LineHeight = 'compact' | 'normal' | 'relaxed';

/** Kind of a marked-up multi-token phrase (spec §8 `enrichments.phrases.type`). */
export type PhraseType = 'idiom' | 'phrasal_verb' | 'term';

// ---------------------------------------------------------------------------
// Tokens (deterministic backend tokenization, spec §5 "Tokenize")
// ---------------------------------------------------------------------------

/**
 * A single token produced by the backend tokenizer. The tokenizer emits only
 * *word* tokens (whitespace and punctuation are split boundaries, not tokens),
 * so the array index equals `index`. `start`/`end` are *byte* offsets into the
 * UTF-8 encoding of `Article.original_text` (Go semantics), such that the
 * encoded `original_text[start:end]` equals `text`. Contractions (`don't`) and
 * compounds (`well-known`) are a single token. The reader reconstructs the
 * whitespace/punctuation between tokens from `original_text` using these
 * offsets.
 */
export interface Token {
	/** Position of this token within the tokens array. */
	index: number;
	/** Exact substring from the original text. */
	text: string;
	/** Start byte offset (inclusive) in the UTF-8 encoded original text. */
	start: number;
	/** End byte offset (exclusive) in the UTF-8 encoded original text. */
	end: number;
	/**
	 * Dictionary form of `text`, computed server-side in the fetch stage
	 * (WORD-CACHE-ARCH.md §4). It is OMITTED when it equals the lowercased
	 * `text` — the common case — so never read it raw: use `lemmaOf(token)`,
	 * which applies the `lemma ?? lower(text)` fallback the encoding requires.
	 */
	lemma?: string;
}

// ---------------------------------------------------------------------------
// Enrichment payload pieces (spec §8 `enrichments`)
// ---------------------------------------------------------------------------

/** A word above the user's level, translated in context. */
export interface DifficultWord {
	token_index: number;
	lemma: string;
	translation: string;
	cefr_level: CefrLevel;
	/** Origin of the translation; 'glossary' when recovered from the glossary. Absent for model translations. */
	source?: string;
}

/** An idiom / phrasal verb / domain term spanning a token range. */
export interface Phrase {
	start_index: number;
	end_index: number;
	type: PhraseType;
	/**
	 * The literal phrase text spanned by [start_index, end_index], echoed by the
	 * backend. The enrichment pipeline validates it against the token range, so
	 * the range is guaranteed to match these words (no over-wide term tooltips).
	 */
	text: string;
	/** Contextual translation or definition (backend wire field: `translation`). */
	translation: string;
}

/** A full-sentence translation spanning a token range. */
export interface Sentence {
	start_index: number;
	end_index: number;
	translation: string;
}

/** A domain term worth defining rather than translating. */
export interface GlossaryItem {
	term: string;
	definition: string;
}

/** The structured LLM enrichment result for an article (spec §8). */
export interface Enrichment {
	difficult_words: DifficultWord[];
	phrases: Phrase[];
	sentences: Sentence[];
	glossary: GlossaryItem[];
}

// ---------------------------------------------------------------------------
// Articles (spec §8 `articles`)
// ---------------------------------------------------------------------------

/**
 * Library list metadata (`GET /api/config` returns an array of these).
 * Does not include the heavy `tokens` / `enrichment` payload.
 */
export interface ArticleMeta {
	id: string;
	source_url: string;
	title: string;
	author: string;
	source_domain: string;
	/**
	 * What kind of content the record holds: `'comments'` for a discussion
	 * thread pulled from a comment source (Hacker News), `'audio'` for a video
	 * transcript, and `'article'` (the default, also when absent, for every
	 * record that predates the field) for an ordinary article or pasted text.
	 * Drives the library icon and filter.
	 */
	source_type?: 'article' | 'comments' | 'audio';
	lang: string;
	status: Status;
	/** User flag keeping the article at the top of the library. Synced as metadata. */
	pinned: boolean;
	enrichment_version: number;
	/** Present when `status` is `fetch_failed` or `enrich_failed`. */
	error?: string;
	created_at: string;
	enriched_at?: string;
	updated_at: string;
	/** Number of tokens in the article; used to compute reading progress percentage. */
	token_count: number;
	/**
	 * Fraction [0,1] of tokens covered by at least one sentence translation —
	 * the enrichment-completeness signal. A value below 1 means the LLM left
	 * part of the article unannotated. Zero until enriched.
	 */
	enrichment_coverage: number;
	/** Short LLM-produced abstract; empty until the article has been summarized. */
	summary?: string;
	/** Model name that produced the enrichment (e.g. "gpt-4o-mini"). Empty until enriched. */
	llm_model?: string;
	/**
	 * Human-readable label of the pipeline step the article is currently in
	 * (e.g. "Fetching content", "Translating (3/5)"), set by the enrichment
	 * worker. Empty for articles at rest (queued, enriched, or failed). Shown in
	 * the UI during processing.
	 */
	progress_stage?: string;
	/**
	 * Absolute link to the article's public page, present only while the article
	 * is published and its link has not expired. The library card and the reader
	 * show a globe affordance when it is set.
	 */
	public_url?: string;
}

/**
 * Full immutable article payload (`GET /api/articles/:id`): tokens plus the
 * enrichment structure. Cached aggressively client-side.
 */
export interface ArticlePayload {
	id: string;
	original_text: string;
	/**
	 * Structural format of `original_text`. `'markdown'` → the reader renders
	 * Markdown structure (headings, lists, blockquotes, emphasis, code, tables)
	 * while keeping words interactive; `'plain'` (the default, also when absent) →
	 * the token stream is rendered as prose.
	 */
	content_format?: 'plain' | 'markdown';
	/**
	 * What kind of content this is (see ArticleMeta.source_type). Only
	 * `'comments'` gets foldable branches in the reader: a heading in an
	 * ordinary article is a section, not a comment with replies under it.
	 * `'audio'` video transcripts are plain prose with timestamp links.
	 */
	source_type?: 'article' | 'comments' | 'audio';
	tokens: Token[];
	/** Short LLM-produced abstract shown in the reader. Empty until summarized. */
	summary?: string;
	enrichment: Enrichment;
	enrichment_version: number;
	status: Status;
	/** Fraction [0,1] of tokens covered by sentence translations. See ArticleMeta. */
	enrichment_coverage: number;
	/** Model name that produced the enrichment. See ArticleMeta.llm_model. */
	llm_model?: string;
	/** Current pipeline step during processing. See ArticleMeta.progress_stage. */
	progress_stage?: string;
}

/** Convenience type: full server-side article (meta + payload + original). */
export interface Article extends ArticleMeta {
	original_text: string;
	tokens: Token[];
	enrichment?: Enrichment;
}

// ---------------------------------------------------------------------------
// Progress (spec §8 `progress`)
// ---------------------------------------------------------------------------

/** Reading progress for an article, LWW-merged on `updated_at`. */
export interface Progress {
	article_id: string;
	/** Reading position (token index or percent, per backend convention). */
	position: number;
	/** UTF-8 byte offset at the read boundary, or -1 when cleared. */
	read_boundary?: number;
	is_read: boolean;
	updated_at: string;
}

/**
 * The comment branches folded in one article, LWW-merged on `updated_at` just
 * like Progress.
 *
 * `collapsed` holds the token index of the first word of each folded author
 * line — the same identity the reader uses for a reading position. The set is
 * carried whole rather than as per-branch operations: a thread has a handful of
 * folds, so the merge stays one timestamp comparison, and an empty array is a
 * real state ("nothing is folded"), never "no change".
 */
export interface ThreadCollapse {
	article_id: string;
	collapsed: number[];
	updated_at: string;
}

/** Body of `PUT /api/articles/:id/collapse` (the id travels in the path). */
export type ThreadCollapseUpdate = Omit<ThreadCollapse, 'article_id'>;

// ---------------------------------------------------------------------------
// Settings (spec §8 `settings`)
// ---------------------------------------------------------------------------

/** User-editable settings singleton. */
export interface Settings {
	cefr_level: CefrLevel;
	/** Target translation language. MVP: hard `ru`, kept in schema. */
	target_language: string;
	llm_model: string;
	/** Minimum word level considered "difficult" (usually cefr_level + 1). */
	min_difficulty_to_highlight: CefrLevel;
	/** Show the low-budget banner when ≤ N markdown.new conversions remain (0 = off). */
	markdown_warn_threshold: number;
	/** Custom enrichment system-prompt template. Empty = use the server default. */
	enrichment_prompt: string;
	/** Custom summary system-prompt template. Empty = use the server default. */
	summary_prompt: string;
	/** Custom content-normalization system-prompt template. Empty = use the server default. */
	normalize_prompt: string;
	/** Custom single-term translation system-prompt template. Empty = use the server default. */
	translate_prompt: string;
	/** Custom article Q&A system-prompt template. Empty = use the server default. */
	chat_prompt: string;
	/** Custom bot-wall / captcha signatures (one per line). Empty = use the server defaults. */
	bot_wall_signatures: string;
	/** Step-wise enrichment window size (tokens per chunk). 0 = use the server default. */
	chunk_tokens: number;
	/** Reader text-size preset. Controls only the article-reader presentation. */
	font_size: FontSize;
	/** Reader line-spacing preset. Controls only the article-reader presentation. */
	line_height: LineHeight;
	/**
	 * Use the collected vocabulary while reading (WORD-CACHE-ARCH.md §14): the
	 * LLM skips words already looked up, and the reader hints them from the
	 * local dictionary instead. One toggle for both halves on purpose — the
	 * exclusion without the overlay would remove help for exactly the words the
	 * user struggled with. Capture keeps running either way.
	 */
	vocab_assist: boolean;
	/**
	 * Skip the summary step of the enrichment: the article is translated without
	 * first asking the LLM for a summary, saving one call per article at the cost
	 * of the cross-chunk context and of the library card's summary. Off by
	 * default.
	 */
	skip_summary: boolean;
	/**
	 * How long a newly published public page stays reachable, in hours. Read at
	 * publish time and stamped into the link, so changing it never affects links
	 * already shared. 0 means the link never expires.
	 */
	public_page_ttl_hours: number;
	updated_at: string;
}

/** Partial settings patch body for `PATCH /api/settings`. */
export type SettingsPatch = Partial<
	Pick<
		Settings,
		| 'cefr_level'
		| 'target_language'
		| 'llm_model'
		| 'min_difficulty_to_highlight'
		| 'markdown_warn_threshold'
		| 'enrichment_prompt'
		| 'summary_prompt'
		| 'normalize_prompt'
		| 'translate_prompt'
		| 'chat_prompt'
		| 'bot_wall_signatures'
		| 'chunk_tokens'
		| 'font_size'
		| 'vocab_assist'
		| 'skip_summary'
		| 'line_height'
		| 'public_page_ttl_hours'
	>
>;

// ---------------------------------------------------------------------------
// Public pages — share an article's translated text under an unguessable link
// with a limited lifetime (Settings > Public Pages).
// ---------------------------------------------------------------------------

/** A live share link for one article, as returned by the publish endpoints. */
export interface Publication {
	/** The unguessable path segment that grants access. */
	token: string;
	/** Absolute link to hand out. */
	url: string;
	article_id: string;
	/** Page title, also used as og:title. */
	title: string;
	/** Page description, also used as og:description. */
	description: string;
	published_at: string;
	/** RFC3339 expiry; absent when the link never expires. */
	expires_at?: string;
}

/** Body of `POST /api/articles/:id/publish`. Empty fields fall back to the article's own. */
export interface PublishRequest {
	title: string;
	description: string;
}

// ---------------------------------------------------------------------------
// LLM provider profiles (Settings > LLM, backend-only)
// ---------------------------------------------------------------------------

/**
 * A user-managed LLM connection profile. The secret API key is never returned:
 * the server sends `key_preview` (masked) and `has_key` instead. The active
 * profile supplies the connection for every LLM call.
 */
export interface LLMProviderView {
	id: string;
	name: string;
	base_url: string;
	model: string;
	is_active: boolean;
	/** When set, every LLM call uses json_object directly, skipping json_schema. */
	force_json_object: boolean;
	/** Reasoning level sent as reasoning_effort on every LLM call. */
	reasoning_effort: string;
	has_key: boolean;
	key_preview: string;
	created_at: string;
	updated_at: string;
}

/**
 * Create/update payload for a provider. On update, omit `api_key` (or send null)
 * to keep the stored secret unchanged; send a string to replace it.
 */
export interface LLMProviderInput {
	name: string;
	base_url: string;
	model: string;
	force_json_object: boolean;
	reasoning_effort: string;
	api_key?: string | null;
}

// ---------------------------------------------------------------------------
// API response shapes (spec §9)
// ---------------------------------------------------------------------------

/**
 * Non-secret server deployment configuration returned on bootstrap.
 * Secrets (LLM_API_KEY, password hashes) are intentionally omitted.
 */
export interface ServerInfo {
	audio_configured: boolean;
	yt_dlp_available: boolean;
	ffmpeg_available: boolean;
	yt_dlp_max_duration_sec: number;
	yt_dlp_cookies_configured: boolean;
	yt_dlp_proxy_configured: boolean;
	http_port: number;
	database_path: string;
	trust_proxy: boolean;
	trusted_proxies: string[];
	login_max_attempts: number;
	login_attempt_window: string;
	login_lockout_duration: string;
	llm_api_base_url: string;
	llm_model: string;
	llm_max_concurrent: number;
	llm_request_timeout: string;
	llm_max_retries: number;
	/** Default step-wise enrichment window size (tokens per chunk). */
	llm_chunk_tokens: number;
	readability_timeout: string;
	enrichment_version: number;
	/** Built-in enrichment prompt template the client pre-fills / resets to. */
	enrichment_prompt_default: string;
	/** Built-in summary prompt template the client pre-fills / resets to. */
	summary_prompt_default: string;
	/** Built-in content-normalization prompt template the client pre-fills / resets to. */
	normalize_prompt_default: string;
	/** Built-in single-term translation prompt template the client pre-fills / resets to. */
	translate_prompt_default: string;
	/** Built-in article Q&A prompt template the client pre-fills / resets to. */
	chat_prompt_default: string;
	/** Built-in bot-wall / captcha signature list the client pre-fills / resets to. */
	bot_wall_signatures_default: string;
	markdown_enabled: boolean;
	markdown_base_url: string;
	markdown_timeout: string;
	markdown_daily_limit: number;
	markdown_cost_per_article: number;
	public_api_enabled: boolean;
	mcp_enabled: boolean;
	log_level: string;
	log_format: string;
	/** Masked backend Sentry DSN (asterisks); empty when unset. */
	sentry_dsn: string;
	/** Masked browser Sentry DSN (asterisks); empty when unset. */
	sentry_frontend_dsn: string;
	/** Sentry environment tag (verbatim); empty when unset. */
	sentry_environment: string;
	version: string;
}

export interface AudioConfigView {
	base_url: string;
	model: string;
	outline_model: string;
	has_key: boolean;
	key_preview: string;
	language: string;
	include_timestamps: boolean;
	is_configured: boolean;
	yt_dlp_available: boolean;
	ffmpeg_available: boolean;
	updated_at: string;
}

export interface AudioConfigPatch {
	base_url?: string;
	model?: string;
	outline_model?: string;
	api_key?: string;
	language?: string;
	include_timestamps?: boolean;
}

export interface AudioTestRequest {
	base_url: string;
	model: string;
	api_key?: string;
	language?: string;
}

export interface AudioTestResult {
	status: 'ok' | 'unauthorized' | 'model_not_found' | 'unreachable' | 'error';
	message?: string;
}

/**
 * markdown.new daily request-unit budget (spec §11 "Стоимость и rate limiting").
 * Surfaced so the UI can show remaining capacity and warn before the free-plan
 * limit is hit. When markdown.new is disabled, `enabled` is false.
 */
export interface MarkdownBudget {
	enabled: boolean;
	/** Request-unit budget per UTC day (0 = unlimited). */
	daily_limit: number;
	/** Request units one article conversion costs. */
	cost_per_article: number;
	/** Request units consumed so far today. */
	units_used: number;
	/** Units left today (daily_limit - units_used, clamped at 0). */
	units_remaining: number;
	/** How many more conversions today's budget allows. */
	articles_remaining: number;
}

/**
 * Authentication state carried by `GET /api/config` — the only endpoint
 * reachable before login. The client routes on it: `/setup` when not
 * initialized, `/login` when initialized but unauthenticated, into the app when
 * authenticated.
 */
export interface AuthStatus {
	/** True once the single built-in account has been created. */
	initialized: boolean;
	/** True when the request carried a valid session token. */
	authenticated: boolean;
	/**
	 * Whether the deployment has a usable WebAuthn relying party configured
	 * (`PASSKEY_*` env). Every passkey affordance is hidden when false, so a
	 * server without an RP ID never offers a flow that can only fail.
	 *
	 * Optional on the wire: a server older than the passkey feature omits it.
	 */
	passkey_enabled?: boolean;
}

// ---------------------------------------------------------------------------
// Passkeys (WebAuthn)
// ---------------------------------------------------------------------------

/** One registered passkey, as listed by `GET /api/passkeys`. */
export interface PasskeyView {
	id: string;
	name: string;
	/** RFC3339 timestamp of registration. */
	created_at: string;
	/** RFC3339 timestamp of the last successful login, null if never used. */
	last_used_at: string | null;
}

/**
 * Response of both passkey "begin" endpoints: the opaque ceremony handle plus
 * the raw WebAuthn options object.
 *
 * `options` is deliberately untyped here — it is passed straight to the WebAuthn
 * conversion helpers, which are the only code that understands its shape.
 */
export interface PasskeyChallenge {
	ceremony_id: string;
	options: unknown;
}

/** Response of `POST /api/setup` and `POST /api/login`. */
export interface AuthResponse {
	/** Opaque session bearer token to store and send as `Authorization: Bearer`. */
	token: string;
	username: string;
}

// ---------------------------------------------------------------------------
// API tokens
// ---------------------------------------------------------------------------

/** Permission scope granted to a personal API token. */
export type ApiTokenScope = 'read' | 'write';

/** One API token without its secret, as returned by list and update endpoints. */
export interface ApiTokenView {
	id: string;
	name: string;
	prefix: string;
	scope: ApiTokenScope;
	created_at: string;
	updated_at: string;
	last_used_at: string | null;
}

/** `POST /api/tokens` request body. */
export interface CreateApiTokenRequest {
	name: string;
	scope: ApiTokenScope;
}

/** `POST /api/tokens` response; `token` is the one-time plaintext secret. */
export interface CreateApiTokenResponse {
	token: string;
	item: ApiTokenView;
}

/** `PATCH /api/tokens/:id` request body. */
export interface UpdateApiTokenRequest {
	name?: string;
	scope?: ApiTokenScope;
}

/**
 * `GET /api/config` bootstrap/delta-sync response.
 *
 * When the caller is unauthenticated only `auth` and `server_time` are
 * populated; the library fields are present only on an authenticated response.
 */
export interface ConfigResponse {
	auth: AuthStatus;
	settings: Settings;
	articles: ArticleMeta[];
	progress: Progress[];
	/**
	 * Folded comment branches per article, changed at or after the cursor. Like
	 * `progress` it merges by LWW on `updated_at`.
	 */
	collapsed?: ThreadCollapse[];
	/** Per-article Q&A conversations changed at or after the cursor, merged by LWW on `updated_at`. */
	chats?: ArticleChat[];
	/** markdown.new daily request-unit budget. */
	markdown_budget: MarkdownBudget;
	/**
	 * Vocabulary aggregate rows changed at or after the cursor, tombstones
	 * included (`deleted_at` set). Unlike `articles`, absence from this list
	 * NEVER means deletion — removals travel as explicit tombstones
	 * (WORD-CACHE-ARCH.md §7.2).
	 */
	vocab?: VocabEntry[];
	/** Non-secret server deployment configuration. */
	server_info: ServerInfo;
	/** Browser Sentry config; `dsn` empty when frontend reporting is disabled. */
	sentry: SentryConfig;
	/** Server cursor to pass back as `?since=` on the next delta sync. */
	cursor?: string;
}

/**
 * Browser Sentry configuration delivered on bootstrap. The DSN is public by
 * design (browser SDKs embed it), so this carries no secret. An empty `dsn`
 * means frontend error reporting is disabled.
 */
export interface SentryConfig {
	dsn: string;
	environment: string;
	release: string;
}

// ---------------------------------------------------------------------------
// Article Q&A conversations
// ---------------------------------------------------------------------------

export type ChatRole = 'user' | 'assistant';

export interface ChatMessage {
	id: string;
	role: ChatRole;
	content: string;
	quote?: string;
	model?: string;
	created_at: string;
}

export interface ArticleChat {
	article_id: string;
	messages: ChatMessage[];
	updated_at: string;
}

export interface ChatAskRequest {
	question: string;
	quote?: string;
}

/**
 * `GET /api/articles/:id/raw` response — the verbatim LLM output captured when
 * the enrichment stage failed to decode the provider's answer. `raw` is empty
 * when nothing was captured (e.g. a fetch failure or a network/HTTP error).
 */
export interface ArticleRaw {
	id: string;
	status: Status;
	/** Stored failure message (same as `ArticleMeta.error`). */
	error?: string;
	/** Verbatim model output that failed to decode. */
	raw: string;
}

/** `POST /api/articles` and `POST /api/articles/:id/retry` response. */
export interface AddArticleResponse {
	id: string;
	status: Status;
}

/** `PUT /api/articles/:id/progress` request body. */
export interface ProgressUpdate {
	position: number;
	/** UTF-8 byte offset at the read boundary, or -1 when cleared. */
	read_boundary?: number;
	is_read: boolean;
	updated_at: string;
}

// ---------------------------------------------------------------------------
// Vocabulary — the word cache (WORD-CACHE-ARCH.md §3)
// ---------------------------------------------------------------------------

/** What a lookup recorded: a single word, or a multi-token phrase. */
export type LookupKind = 'word' | 'phrase';

/** How a term entered the vocabulary — passive capture, or a deliberate save. */
export type LookupSource = 'tap' | 'manual';

/**
 * One recorded translation lookup: the user tapped a word or phrase in the
 * reader and saw its translation. Events are append-only and deduplicated
 * server-side by `(article_id, kind, span_start)` — one event per distinct
 * position — so re-tapping the same word never inflates the counter.
 */
export interface LookupEvent {
	/** Client-generated uuid; makes a retried delivery a no-op. */
	id: string;
	/** `kind:target_lang:normalized-lemma` — see `buildEntryKey`. */
	entry_key: string;
	kind: LookupKind;
	article_id: string;
	/** Denormalized snapshot: the vocabulary outlives the article. */
	article_title: string;
	/** Token index of the word, or the first token of the phrase. */
	span_start: number;
	/** Last token of the phrase; equal to `span_start` for a word. */
	span_end: number;
	/** Exact text as it appeared in the article. */
	surface: string;
	/** Resolved dictionary form the entry key was built from. */
	lemma: string;
	/** Translation exactly as shown in the popover. */
	translation: string;
	cefr_level?: string;
	phrase_type?: string;
	/** Covering sentence, truncated. Empty when no sentence covers the token. */
	context: string;
	/**
	 * How the term entered the vocabulary: `tap` (the user opened an annotated
	 * word's translation) or `manual` (the user saved a word the LLM never
	 * annotated). Omitted means `tap`, matching the backend default.
	 */
	source?: LookupSource;
	/** Client clock, RFC3339. */
	occurred_at: string;
}

/**
 * The aggregate of every `LookupEvent` sharing an `entry_key` — the row the
 * /words screen renders and the reader overlay matches against. It is derived
 * server-side state; the local copy mirrors it (plus optimistic rows for taps
 * that have not been flushed yet).
 */
export interface VocabEntry {
	entry_key: string;
	kind: LookupKind;
	/** Display form: the lemma for a word, the verbatim text for a phrase. */
	lemma: string;
	target_lang: string;
	/**
	 * Normalized inflections actually observed, most recent first (capped).
	 * Matching is by lemma; these are the out-of-vocabulary fallback and the
	 * "встречалось как" display (§3.4).
	 */
	surface_forms: string[];
	/** Distinct positions this entry was looked up at. */
	count: number;
	first_seen: string;
	last_seen: string;
	latest_translation: string;
	latest_cefr_level?: string;
	latest_phrase_type?: string;
	latest_context: string;
	latest_article_id: string;
	latest_article_title: string;
	/** The newest event's source; `manual` marks a deliberately saved term. */
	latest_source?: LookupSource;
	/** Tombstone. Present and non-empty means the entry was deleted. */
	deleted_at?: string;
	/** Server clock — the delta-sync cursor field. */
	updated_at: string;
}

/** `POST /api/lookups` request body. */
export interface SaveLookupsRequest {
	events: LookupEvent[];
}

/** `POST /api/lookups` response. */
export interface SaveLookupsResponse {
	/** Events that actually landed; duplicates are ignored, so this may be less. */
	accepted: number;
}

/**
 * `POST /api/translate` request body: one term the user saved from the reader,
 * with the sentence it appeared in. The target language, CEFR level and prompt
 * all come from the server's settings — the client sends only what the server
 * cannot know.
 */
export interface TranslateRequest {
	kind: LookupKind;
	/** Surface form exactly as it appears in the article. */
	text: string;
	/** Dictionary form derived from the token lemmas. May be empty. */
	lemma: string;
	/** Covering sentence, so the translation matches the sense used HERE. */
	context: string;
}

/** `POST /api/translate` response — exactly the fields a LookupEvent needs. */
export interface TranslateResponse {
	translation: string;
	/** Words only, and only when the model returned a valid CEFR level. */
	cefr_level?: string;
	/** Phrases only, and only when the model returned a valid phrase type. */
	phrase_type?: string;
}

/** `POST /api/vocab/delete` request body. */
export interface DeleteVocabRequest {
	entry_key: string;
}
