// Package ports defines the integration contract for Deep Reader: the Go
// interfaces that decouple the HTTP/api layer from its dependencies (storage,
// extraction, LLM, ingestion, enrichment), plus the exact concrete constructor
// signatures every implementer must provide.
//
// Conventions enforced across this package:
//   - context.Context is the first argument on every method that performs I/O.
//   - Domain types come from package model; this package adds only the small
//     value types (Usage, ExtractResult) that are not part of the persisted
//     domain model.
//   - Implementations live in sibling internal packages (store, extract, llm,
//     ingest, enrich) and the pure tokenizer in internal/tokenize. The api
//     package depends only on these interfaces, never on concrete types.
//
// # INTEGRATION CONTRACT
//
// Downstream agents MUST provide exactly these constructors and method sets so
// that cmd/server can wire the graph without adaptation. Signatures are binding.
//
// Storage (package internal/store):
//
//	func NewSQLite(ctx context.Context, cfg *config.Config) (*store.SQLite, error)
//	    // *store.SQLite implements ports.Store.
//	    // Opens the SQLite DB at cfg.DatabasePath, applies goose migrations
//	    // (embedded migrations run on open), seeds the singleton settings row if
//	    // absent, and configures the single-writer / read-pool connection model.
//	    // Also provide: func (s *store.SQLite) Close() error
//
// Extraction (package internal/extract):
//
//	func New(cfg *config.Config) *extract.Extractor
//	    // *extract.Extractor implements ports.Extractor.
//	    // Fetches the URL (scheme whitelist http/https, private-range/SSRF
//	    // guard, max body size, READABILITY_TIMEOUT) and runs go-readability.
//
// LLM (package internal/llm):
//
//	func New(cfg *config.Config) *llm.Client
//	    // *llm.Client implements ports.LLMClient.
//	    // Thin OpenAI-compatible wrapper using cfg.LLMAPIBaseURL/Key/Model and
//	    // cfg.LLMRequestTimeout. Retries/backoff are owned by the enrich Pool,
//	    // not the client (the client performs one attempt per Enrich call).
//
// Ingestion (package internal/ingest):
//
//	func New(cfg *config.Config, st ports.Store, worker ports.EnrichmentWorker, lem ports.Lemmatizer) *ingest.Ingestor
//	    // *ingest.Ingestor implements ports.Ingestor.
//	    // Add: normalize + dedup by URL hash, persist as queued, then
//	    // worker.Notify(). Retry: store.RetryArticle(id) then worker.Notify().
//
// Enrichment worker (package internal/enrich):
//
//	func NewPool(cfg *config.Config, st ports.Store, ex ports.Extractor, client ports.LLMClient, lem ports.Lemmatizer) *enrich.Pool
//	    // *enrich.Pool implements ports.EnrichmentWorker.
//	    // Start(ctx) launches cfg.LLMMaxConcurrent workers that drain
//	    // store.ListWork; Notify() wakes them. Per article it runs the fetch
//	    // stage (ex.Extract → tokenize → lemmatize → store.SaveContent) then the enrich
//	    // stage (client.Enrich → store.SaveEnrichment). On terminal failure it
//	    // SetStatus(fetch_failed|enrich_failed, err). Retries with backoff up to
//	    // cfg.LLMMaxRetries.
//
// Lemmatizer (package internal/lemma):
//
//	func New() (*lemma.Lemmatizer, error)
//	    // *lemma.Lemmatizer implements ports.Lemmatizer.
//	    // Wraps golem v4 + its embedded English dictionary (pure Go, no cgo).
//	    // Loads the dictionary once; safe for concurrent use afterwards.
//	    // Also provide: RunBackfill(ctx, store, log) for the startup repair pass.
//
// Tokenizer (package internal/tokenize):
//
//	func Tokenize(text string) []model.Token
//	    // Pure, deterministic. Splits on whitespace/punctuation, keeps exact
//	    // byte offsets (Token.Start/End index into text), treats contractions
//	    // (don't, it's) as a single token. No I/O, no context.
//
// HTTP / static (package internal/api):
//
//	func New(cfg *config.Config, st ports.Store, ing ports.Ingestor) *api.Server   // wiring TBD by api agent
//	    // The api package serves the embedded PWA via web.FS() (import
//	    // "deep-reader/web"); there is NO STATIC_DIR. /healthz and the public auth
//	    // endpoints (/api/config, /api/setup, /api/login) are unauthenticated; all
//	    // other /api/* routes require a valid session bearer token.
package ports

import (
	"context"
	"errors"
	"time"

	"deep-reader/internal/model"
)

// Sentinel errors that Store implementations return and callers match with
// errors.Is. They are part of the integration contract: the api layer maps
// ErrNotFound to 404 and ErrDuplicate is consumed by ingestion dedup.
var (
	// ErrNotFound is returned when a requested entity does not exist.
	ErrNotFound = errors.New("not found")
	// ErrDuplicate is returned by CreateArticle when the url_hash already
	// exists. Ingestion treats this as a dedup signal, not a failure.
	ErrDuplicate = errors.New("duplicate")
	// ErrAlreadyInitialized is returned by CreateUser when the single built-in
	// account already exists. The setup flow maps it to 409 Conflict.
	ErrAlreadyInitialized = errors.New("already initialized")
)

// Store is the persistence boundary. The source of truth is SQLite; all methods
// that touch the DB take a context for cancellation/timeouts. Concrete
// constructor: store.NewSQLite(ctx, cfg) (*store.SQLite, error).
type Store interface {
	GetAudioConfig(ctx context.Context) (model.AudioConfig, error)
	UpdateAudioConfig(ctx context.Context, patch model.AudioConfigPatch) (model.AudioConfig, error)
	// IsInitialized reports whether the single built-in account has been created.
	// The service is "initialized" once a user exists; until then the client is
	// directed to the setup flow.
	IsInitialized(ctx context.Context) (bool, error)

	// CreateUser creates the single built-in account with the given username and
	// bcrypt password hash. It returns ErrAlreadyInitialized if an account
	// already exists (setup is a one-time operation).
	CreateUser(ctx context.Context, username, passwordHash string) error

	// GetUser returns the built-in account, or ErrNotFound if the service is not
	// yet initialized.
	GetUser(ctx context.Context) (*model.User, error)

	// CreateSession persists a login session keyed by the SHA-256 hash of its
	// bearer token, stamped with createdAt.
	CreateSession(ctx context.Context, tokenHash string, createdAt time.Time) error

	// SessionExists reports whether a session with the given token hash exists.
	// It is the hot path for the auth middleware.
	SessionExists(ctx context.Context, tokenHash string) (bool, error)

	// DeleteSession removes the session with the given token hash (logout). It is
	// a no-op if the session does not exist.
	DeleteSession(ctx context.Context, tokenHash string) error

	// CreatePasskey stores a newly registered WebAuthn credential and returns it
	// with its generated id and timestamps. It returns ErrDuplicate when a
	// credential with the same CredentialID is already registered, which is how
	// a re-registration of the same authenticator is rejected.
	CreatePasskey(ctx context.Context, p Passkey) (Passkey, error)

	// ListPasskeys returns every registered passkey, newest first. It never
	// returns nil on success, so the HTTP layer cannot serialize a null array.
	ListPasskeys(ctx context.Context) ([]Passkey, error)

	// GetPasskeyByCredentialID looks a passkey up by the raw WebAuthn credential
	// ID the authenticator asserted, or ErrNotFound. This is the discoverable
	// login path: the client sends no username, only the credential.
	GetPasskeyByCredentialID(ctx context.Context, credentialID []byte) (Passkey, error)

	// TouchPasskey persists the post-login credential state (the library updates
	// the signature counter and backup flags on every assertion) and stamps
	// last_used_at. Skipping it would leave the clone-detection counter frozen at
	// its registration value. Returns ErrNotFound for an unknown id.
	TouchPasskey(ctx context.Context, id string, credential []byte, usedAt time.Time) error

	// RenamePasskey sets the display label of a passkey. Returns ErrNotFound for
	// an unknown id.
	RenamePasskey(ctx context.Context, id, name string) error

	// DeletePasskey removes a passkey. Returns ErrNotFound for an unknown id.
	// The account keeps its password, so removing the last passkey can never
	// lock the user out.
	DeletePasskey(ctx context.Context, id string) error

	// CreateAPIToken persists a new personal API token. Returns ErrDuplicate if
	// a token with the same PublicID already exists.
	CreateAPIToken(ctx context.Context, token model.APIToken) error

	// ListAPITokens returns all API tokens as client-safe views, newest first.
	// It never returns nil on success.
	ListAPITokens(ctx context.Context) ([]model.APITokenView, error)

	// GetAPITokenByPublicID looks up a token by its public identifier, or
	// returns ErrNotFound.
	GetAPITokenByPublicID(ctx context.Context, publicID string) (*model.APIToken, error)

	// UpdateAPIToken updates non-nil fields (name and/or scope) and updatedAt
	// for the token with the given id, returning the updated view or ErrNotFound.
	UpdateAPIToken(ctx context.Context, id string, name *string, scope *model.APITokenScope, updatedAt time.Time) (*model.APITokenView, error)

	// DeleteAPIToken removes an API token by id, or returns ErrNotFound.
	DeleteAPIToken(ctx context.Context, id string) error

	// TouchAPITokenLastUsed stamps last_used_at with now if it is NULL or at
	// least one minute older than now. Throttled no-ops return nil.
	TouchAPITokenLastUsed(ctx context.Context, id string, now time.Time) error

	// GetSettings returns the singleton settings row, seeding defaults if it
	// was never written.
	GetSettings(ctx context.Context) (model.Settings, error)

	// UpdateSettings applies a partial patch (nil fields unchanged), stamps
	// UpdatedAt, and returns the resulting settings.
	UpdateSettings(ctx context.Context, patch model.SettingsPatch) (model.Settings, error)

	// ListLLMProviders returns all configured LLM connection profiles ordered by
	// creation time. The returned profiles include their secret API keys; callers
	// that hand them to the client MUST mask via LLMProvider.View.
	ListLLMProviders(ctx context.Context) ([]model.LLMProvider, error)

	// GetActiveLLMProvider returns the sole active profile, or ErrNotFound when no
	// profile is configured (e.g. a fresh deployment with no LLM_* env seed).
	GetActiveLLMProvider(ctx context.Context) (model.LLMProvider, error)

	// CreateLLMProvider inserts a new profile and returns it. When it is the first
	// profile in the table the store marks it active so the deployment always has
	// an active connection.
	CreateLLMProvider(ctx context.Context, p model.LLMProvider) (model.LLMProvider, error)

	// UpdateLLMProvider applies the input to the profile id and returns the result.
	// A nil input.APIKey leaves the stored key unchanged (write-only secret).
	// Returns ErrNotFound for an unknown id.
	UpdateLLMProvider(ctx context.Context, id string, in model.LLMProviderInput) (model.LLMProvider, error)

	// DeleteLLMProvider removes the profile id. If it was the active one the store
	// promotes the most-recently-created remaining profile to active. Returns
	// ErrNotFound for an unknown id.
	DeleteLLMProvider(ctx context.Context, id string) error

	// SetActiveLLMProvider makes profile id the sole active profile. Returns
	// ErrNotFound for an unknown id.
	SetActiveLLMProvider(ctx context.Context, id string) error

	// CreateArticle inserts a new article (typically status=pending). The
	// caller populates ID, URLHash, tokens, timestamps, etc. Returns
	// ErrDuplicate if URLHash already exists.
	CreateArticle(ctx context.Context, a *model.Article) error

	// ImportArticle persists a pre-extracted, optionally pre-enriched article
	// submitted through the import fast path and reports whether a new row was
	// created. The store assigns the ULID when it inserts.
	//
	// Deduplication is by Article.URLHash. An article that already exists is
	// never overwritten when it is enriched; when it is not enriched and the
	// import carries an enrichment, it is promoted to enriched with the
	// imported payload, keeping its id, timestamps and user state (pin,
	// progress, folded branches). Without an enrichment the existing record is
	// returned unchanged. The returned metadata reflects the stored row after
	// the call.
	ImportArticle(ctx context.Context, imp ArticleImport) (meta model.ArticleMeta, created bool, err error)

	// GetArticleByHash returns the article with the given url_hash, or
	// ErrNotFound. Used for ingestion dedup.
	GetArticleByHash(ctx context.Context, urlHash string) (*model.Article, error)

	// ListArticleMeta returns library metadata for articles updated at or after
	// `since`. Pass the zero time to list everything (full sync).
	ListArticleMeta(ctx context.Context, since time.Time) ([]model.ArticleMeta, error)

	// GetArticle returns the full server-side article record, or ErrNotFound.
	GetArticle(ctx context.Context, id string) (*model.Article, error)

	// GetArticlePayload returns the client-facing payload (tokens + enrichment),
	// or ErrNotFound. Enrichment is nil when the article is not yet enriched.
	GetArticlePayload(ctx context.Context, id string) (*model.ArticlePayload, error)

	// DeleteArticle removes the article (and its enrichment/progress) by id.
	// Returns ErrNotFound if it did not exist.
	DeleteArticle(ctx context.Context, id string) error

	// SetStatus updates an article's status and error text, stamping UpdatedAt
	// (and EnrichedAt when status==enriched is set via SaveEnrichment, not
	// here). errMsg is stored only for the *_failed states; pass "" otherwise.
	// It always clears any captured raw LLM response (see SetFailed).
	SetStatus(ctx context.Context, id, status, errMsg string) error

	// SetProgressStage updates an article's human-readable progress label (the
	// pipeline step it is currently in, e.g. "Translating (3/5)") and bumps
	// UpdatedAt so the change rides the next delta sync. The enrichment worker
	// calls it as it advances through stages so the UI can show progress during
	// processing. Pass "" to clear it. Returns ErrNotFound if the article does
	// not exist.
	SetProgressStage(ctx context.Context, id, stage string) error

	// SetFailed records a terminal stage failure: status (fetch_failed or
	// enrich_failed), the error message, and rawLLMResponse — the verbatim model
	// output captured when the enrichment response could not be decoded (empty
	// for fetch failures or non-decode errors). Stamps UpdatedAt. Returns
	// ErrNotFound if the article does not exist.
	SetFailed(ctx context.Context, id, status, errMsg, rawLLMResponse string) error

	// GetArticleRaw returns the raw LLM response (and error/status) captured for
	// an article, or ErrNotFound. Raw is empty when nothing was captured.
	GetArticleRaw(ctx context.Context, id string) (*model.ArticleRaw, error)

	// SaveContent persists fetched/extracted content for an article and advances
	// its status to fetched (clearing any prior error). Returns ErrNotFound if
	// the article was deleted while the fetch was in flight.
	SaveContent(ctx context.Context, id string, c ContentUpdate) error

	// SaveEnrichment persists the enrichment blob, sets status=enriched, sets
	// EnrichedAt=enrichedAt, and stamps UpdatedAt. Atomic with the status flip.
	// llmModel records the model that produced the enrichment; when empty the
	// stored llm_model is left untouched (so a resume/no-op save does not erase a
	// previously recorded model).
	SaveEnrichment(ctx context.Context, id string, e model.Enrichment, enrichedAt time.Time, llmModel string) error

	// SaveSummary persists the article's summary text (the first step of the
	// step-wise enrichment), stamping UpdatedAt without changing status. Returns
	// ErrNotFound if the article was deleted in the meantime.
	SaveSummary(ctx context.Context, id, summary string) error

	// SaveEnrichmentProgress persists a partial enrichment blob produced by an
	// intermediate step of the step-wise enrichment and recomputes the coverage
	// signal, but leaves status unchanged (enriching) — so an article interrupted
	// mid-enrichment is still re-selected by ListWork and resumed. The final step
	// uses SaveEnrichment to flip status to enriched. Returns ErrNotFound if the
	// article was deleted in the meantime.
	SaveEnrichmentProgress(ctx context.Context, id string, e model.Enrichment) error

	// ListWork returns up to `limit` articles awaiting pipeline work (any of
	// model.WorkStatuses), oldest first, for the worker to drain.
	ListWork(ctx context.Context, limit int) ([]model.Article, error)

	// UpsertProgress applies reading progress with LWW semantics on UpdatedAt.
	// It returns applied=true when the incoming record won (was stored) and
	// applied=false when an existing record had a newer-or-equal UpdatedAt.
	// It returns ErrNotFound when the article does not exist.
	UpsertProgress(ctx context.Context, p model.Progress) (applied bool, err error)

	// ListProgress returns progress records updated at or after `since`. Pass
	// the zero time for everything.
	ListProgress(ctx context.Context, since time.Time) ([]model.Progress, error)

	// UpsertThreadCollapse stores the folded comment branches of one article with
	// the same LWW-on-UpdatedAt rule as UpsertProgress: applied=true when the
	// incoming record won. It returns ErrNotFound when the article does not
	// exist, so a fold for an article deleted on another device is rejected
	// rather than resurrected as an orphan row.
	UpsertThreadCollapse(ctx context.Context, tc model.ThreadCollapse) (applied bool, err error)

	// ListThreadCollapse returns the folded-branch records updated at or after
	// `since`. Pass the zero time for everything. It never returns nil on
	// success, so the HTTP layer cannot serialize a null array.
	ListThreadCollapse(ctx context.Context, since time.Time) ([]model.ThreadCollapse, error)

	// GetArticleChat returns the stored Q&A conversation for articleID. When no
	// conversation row exists yet for an existing article, it returns an empty
	// ArticleChat with Messages initialized to an empty slice. Returns
	// ErrNotFound when the article itself does not exist.
	GetArticleChat(ctx context.Context, articleID string) (model.ArticleChat, error)

	// AppendArticleChat appends msgs to the article's conversation, caps the
	// retained history to model.MaxStoredChatMessages, stamps a monotonically
	// advancing UpdatedAt, and returns the updated record. Returns ErrNotFound
	// when the article does not exist.
	AppendArticleChat(ctx context.Context, articleID string, msgs ...model.ChatMessage) (model.ArticleChat, error)

	// UpsertArticleChat stores the full Q&A conversation state of an article
	// with LWW semantics on UpdatedAt (including an empty Messages slice when a
	// conversation is cleared). Returns ErrNotFound when the article does not
	// exist.
	UpsertArticleChat(ctx context.Context, chat model.ArticleChat) (applied bool, err error)

	// ListArticleChats returns per-article Q&A records updated at or after
	// `since`. On a full sync (zero `since`) cleared empty rows are omitted; on
	// a delta sync empty rows are included so conversation clears propagate.
	ListArticleChats(ctx context.Context, since time.Time) ([]model.ArticleChat, error)

	// RetryArticle resets a failed article to the queue state for the stage that
	// still has to run so the worker resumes from there, clearing error. An
	// article whose content is already stored goes back to fetched (re-enrich
	// only, never re-downloading it); one without content goes back to queued.
	// Returns ErrNotFound if the article does not exist.
	RetryArticle(ctx context.Context, id string) error

	// RequeueForVersion re-runs the pipeline for an existing article at a new
	// enrichment version: it drops the stale enrichment, stamps
	// enrichmentVersion, and queues the article at the earliest stage that still
	// has to run — fetched when the content is already stored (no re-download),
	// queued otherwise. It returns the resulting status. Returns ErrNotFound if
	// the article does not exist.
	RequeueForVersion(ctx context.Context, id string, enrichmentVersion int) (string, error)

	// ReEnrich queues an already-enriched article for re-enrichment. mode
	// model.ReEnrichModeFull resets status to fetched (re-translate the whole
	// article, keeping the fetched content); mode model.ReEnrichModeTopup sets
	// status to topup_queued and keeps the existing enrichment blob so the worker
	// can merge in only the missing spans. Returns ErrNotFound if the article
	// does not exist.
	ReEnrich(ctx context.Context, id, mode string) error

	// SetPinned sets the article's pinned flag (a user library flag) and bumps
	// UpdatedAt so the change is carried by the next delta sync. Returns
	// ErrNotFound if the article does not exist.
	SetPinned(ctx context.Context, id string, pinned bool) error

	// MarkdownUnitsUsedToday returns the number of markdown.new request units
	// consumed during the current UTC day, for surfacing remaining budget. It
	// returns 0 when no units have been spent today.
	MarkdownUnitsUsedToday(ctx context.Context) (int, error)

	// TryConsumeMarkdownUnits atomically reserves cost units against the current
	// UTC day, succeeding only if doing so keeps the day's total at or below
	// dailyLimit. A dailyLimit <= 0 means unlimited and always succeeds. It
	// reports whether the reservation was applied and the day's total afterwards
	// (unchanged when allowed is false).
	TryConsumeMarkdownUnits(ctx context.Context, cost, dailyLimit int) (allowed bool, usedAfter int, err error)

	// SaveLookups records translation-lookup events and recomputes the affected
	// vocabulary aggregates in one transaction. It is idempotent: an event whose
	// id — or whose (ArticleID, Kind, SpanStart) position — is already stored is
	// ignored. It returns how many events actually landed. Recording an event for
	// a previously deleted entry revives it (clears the tombstone).
	SaveLookups(ctx context.Context, events []model.LookupEvent) (accepted int, err error)

	// ListVocab returns vocabulary aggregates updated at or after `since`,
	// tombstones included so clients can apply deletions. Pass the zero time for
	// everything.
	ListVocab(ctx context.Context, since time.Time) ([]model.VocabEntry, error)

	// ListKnownVocab returns the live (non-tombstoned) aggregates used to steer
	// enrichment: the terms the LLM should skip and the reader should hint from
	// the dictionary. Kept separate from ListVocab so callers never filter
	// tombstones.
	ListKnownVocab(ctx context.Context) ([]model.VocabEntry, error)

	// DeleteVocabEntry soft-deletes the aggregate for entryKey by stamping
	// DeletedAt and bumping UpdatedAt, so the removal rides the next delta sync.
	// The underlying lookup_events are retained (the aggregate is rebuildable and
	// a later lookup revives the entry). It is a no-op for an unknown key.
	DeleteVocabEntry(ctx context.Context, entryKey string) error

	// PruneVocabTombstones deletes soft-deleted vocabulary entries older than the
	// retention window and reports how many rows it removed. It runs at startup.
	PruneVocabTombstones(ctx context.Context) (int, error)

	// ListArticlesForLemmaBackfill returns up to `limit` articles whose tokens
	// were annotated by an older lemmatizer generation (lemma_version < version),
	// oldest first, for the startup backfill in WORD-CACHE-ARCH.md §4.5.
	ListArticlesForLemmaBackfill(ctx context.Context, version, limit int) ([]model.Article, error)

	// SaveTokenLemmas overwrites an article's stored tokens with `tokens` and
	// stamps lemma_version, bumping UpdatedAt so clients re-fetch the payload.
	// `tokens` MUST be the existing slice with Lemma filled in — same length,
	// same indices, same offsets — because every enrichment reference indexes
	// into it.
	SaveTokenLemmas(ctx context.Context, id string, tokens []model.Token, version int) error

	// ReplacePublication publishes an article under p.Token, replacing any
	// publication the article already had, and returns the superseded token
	// (empty when there was none) so the caller can delete its page file.
	ReplacePublication(ctx context.Context, p model.Publication) (previousToken string, err error)

	// GetPublication returns the publication for token, or ErrNotFound. Expired
	// publications are still returned — the caller decides how to answer them.
	GetPublication(ctx context.Context, token string) (model.Publication, error)

	// GetPublicationByArticle returns the article's publication, or ErrNotFound
	// when the article is not published.
	GetPublicationByArticle(ctx context.Context, articleID string) (model.Publication, error)

	// DeletePublicationByArticle unpublishes an article and returns the token
	// whose page file the caller must delete. Returns ErrNotFound when the
	// article was not published.
	DeletePublicationByArticle(ctx context.Context, articleID string) (token string, err error)

	// PruneExpiredPublications deletes publications whose TTL elapsed at or
	// before cutoff and returns their tokens, so the caller can remove the
	// matching page files. Publications stored without an expiry are kept.
	PruneExpiredPublications(ctx context.Context, cutoff time.Time) ([]string, error)

	// ListPublicationTokens returns the tokens of all live publications, which
	// the caller diffs against the files on disk to sweep orphans.
	ListPublicationTokens(ctx context.Context) ([]string, error)

	// RefundMarkdownUnits returns cost previously-reserved units to the current
	// day's budget (e.g. when a markdown.new call ultimately failed and the work
	// fell back to local extraction). It never drives the counter below zero.
	RefundMarkdownUnits(ctx context.Context, cost int) error
}

type AudioConfigResolver interface {
	GetAudioConfig(ctx context.Context) (model.AudioConfig, error)
}

type AudioTester interface {
	TestConnection(ctx context.Context, cfg model.AudioConfig) model.AudioTestResult
}

type progressReporterKey struct{}

func WithProgressReporter(ctx context.Context, report func(string)) context.Context {
	return context.WithValue(ctx, progressReporterKey{}, report)
}

func ReportProgress(ctx context.Context, stage string) {
	if report, ok := ctx.Value(progressReporterKey{}).(func(string)); ok && report != nil {
		report(stage)
	}
}

// Lemmatizer maps an inflected English word form to its dictionary lemma. It
// returns the input unchanged (lowercased) when the form is unknown, so callers
// never have to special-case a miss. Implementations must be safe for
// concurrent use — the enrichment pool calls it from every worker.
//
// It is what makes the collected vocabulary behave like vocabulary rather than
// like a list of strings: see WORD-CACHE-ARCH.md §4.
//
// Concrete constructor: lemma.New() (*lemma.Lemmatizer, error).
type Lemmatizer interface {
	// Lemma returns the dictionary form of word, lowercased.
	Lemma(word string) string

	// Annotate fills Token.Lemma in place and returns the same slice, leaving
	// the field empty whenever the lemma equals the lowercased text. It never
	// re-tokenizes: token count, indices and byte offsets are preserved exactly,
	// because every enrichment reference indexes into this slice.
	Annotate(tokens []model.Token) []model.Token
}

// LLMClient is the boundary to the OpenAI-compatible provider. Concrete
// constructor: llm.New(cfg) *llm.Client.
type LLMClient interface {
	// Enrich performs a single enrichment call for the given article at the
	// supplied settings and options, returning the validated enrichment payload
	// and provider usage. It performs one attempt; retry and backoff are the
	// caller's (enrich.Pool's) responsibility.
	Enrich(ctx context.Context, a *model.Article, settings model.Settings, opts EnrichOptions) (*model.Enrichment, Usage, error)

	// EnrichSpans performs a single incremental ("top up") enrichment call: it
	// annotates only the supplied token spans (the ranges left uncovered by the
	// current sentence translations), leaving the rest of the article untouched.
	// The caller merges the returned partial enrichment into the existing one.
	// Like Enrich, it performs exactly one attempt.
	EnrichSpans(ctx context.Context, a *model.Article, settings model.Settings, opts EnrichOptions, spans []model.Span) (*model.Enrichment, Usage, error)

	// Summarize produces a short abstract of the article in the user's target
	// language. It is the first step of the step-wise enrichment; the resulting
	// summary is persisted and fed back as context into the per-chunk enrichment
	// calls. Like Enrich, it performs exactly one attempt.
	Summarize(ctx context.Context, a *model.Article, settings model.Settings) (string, Usage, error)

	// Normalize runs the content-normalization pass of the fetch stage: it strips
	// leftover navigation / chrome / boilerplate from the extracted article text
	// and returns the cleaned body. It runs after extraction and before
	// tokenization so the tokens — and therefore every downstream enrichment span
	// — are computed against the cleaned text. The implementation must fail open
	// (return the original text) when the model over-deletes or returns empty, so
	// a bad pass never destroys the article. Like Enrich, it performs exactly one
	// attempt.
	Normalize(ctx context.Context, title, text string, settings model.Settings) (string, Usage, error)

	// Translate produces one contextual translation for a word or phrase the
	// user saved manually in the reader (WORD-CACHE-ARCH.md §18). It is a small,
	// self-contained call: it never touches the article's enrichment, and the
	// implementation filters the model's answer (an invented CEFR level or
	// phrase type is dropped, an empty translation is an error). Like Enrich, it
	// performs exactly one attempt — the retry lives in the client's outbox.
	Translate(ctx context.Context, req model.TranslateRequest, settings model.Settings) (model.TranslateResponse, Usage, error)

	// StartChatStream opens a streaming Q&A completion for an article and
	// returns a ChatStream once the upstream provider responds with HTTP 200.
	// Pre-stream failures (missing provider, HTTP 4xx/5xx, network errors) are
	// returned directly before any SSE event is written to the client.
	StartChatStream(ctx context.Context, in ChatInput, settings model.Settings) (ChatStream, error)
}

// ChatInput carries the article context, prior turns, and new user question for
// a single streaming Q&A request.
type ChatInput struct {
	ArticleID    string
	ArticleTitle string
	Author       string
	Summary      string
	ArticleText  string
	History      []model.ChatMessage
	Question     string
	Quote        string
}

// ChatStream yields incremental text deltas from a streaming chat completion.
// Callers must always call Close when finished.
type ChatStream interface {
	// Next advances to the next non-empty text delta. Returns false when the
	// stream reaches completion or encounters an error (inspect Err).
	Next() (delta string, ok bool)
	// Err returns the terminal error, if any, after Next returns false.
	Err() error
	// Usage returns provider usage and the effective model name.
	Usage() Usage
	// Close releases the underlying HTTP response body.
	Close() error
}

// LLMProviderResolver supplies the active LLM connection at call time. The store
// satisfies it; llm.Client uses it to resolve the base URL, key, and model per
// request — so a profile edited in the UI takes effect on the next call without
// a restart — instead of binding the connection at construction. A resolver that
// returns ErrNotFound (no profile configured) signals the client to fall back to
// its env-derived defaults.
type LLMProviderResolver interface {
	GetActiveLLMProvider(ctx context.Context) (model.LLMProvider, error)
}

// EnrichOptions carries the per-request enrichment parameters that are not part
// of Settings. It replaced a bare enrichmentVersion int so that future
// per-request steering needs no further contract break.
type EnrichOptions struct {
	// EnrichmentVersion is substituted into the prompt template so prompt
	// changes can be traced by version number.
	EnrichmentVersion int
	// KnownTerms are the user's already-collected lemmas that the model is told
	// to skip (WORD-CACHE-ARCH.md §9). The caller has ALREADY narrowed it to
	// terms occurring in the tokens being sent, and capped it — the client must
	// not re-filter. It is empty when vocabulary-aware enrichment is off.
	//
	// It is a hint only: the authoritative filter is the Go post-filter in
	// enrich.sanitizeEnrichment, which runs on whatever the model answers.
	KnownTerms []string
}

// Usage is the provider token-accounting for a single LLM call, logged for cost
// monitoring. Zero values are acceptable if the provider omits usage.
type Usage struct {
	PromptTokens     int `json:"prompt_tokens"`
	CompletionTokens int `json:"completion_tokens"`
	TotalTokens      int `json:"total_tokens"`
	// Model is the effective model name the request was sent with. It lets the
	// caller record which model produced a result without re-resolving the active
	// profile. Empty on a failed call that never issued a request.
	Model string `json:"model,omitempty"`
}

// Extractor is the article fetch+extract boundary. Concrete constructor:
// extract.New(cfg) *extract.Extractor.
type Extractor interface {
	// Extract fetches rawURL (with SSRF guards and timeout) and returns the
	// readability result. The returned CanonicalURL is what ingestion hashes
	// for dedup.
	Extract(ctx context.Context, rawURL string) (*ExtractResult, error)
}

// ExtractResult is the output of extraction: canonicalized URL plus the
// readability-extracted content and metadata.
type ExtractResult struct {
	CanonicalURL string
	Title        string
	Author       string
	Domain       string
	Lang         string
	HTML         string
	Text         string
	// SourceType is the kind of content Text holds: model.SourceTypeArticle (the
	// default, also when empty) or model.SourceTypeComments for a discussion
	// thread produced by a comment source. The fetch stage stamps it on the
	// article and skips the boilerplate-normalization and bot-wall passes for a
	// comment thread, whose text is assembled from an API and is already clean.
	SourceType string
	// ContentFormat is the structural format of Text: model.ContentFormatPlain
	// (the default, also when empty) or model.ContentFormatMarkdown when the
	// extractor produced Markdown the reader should render as structure.
	ContentFormat string
}

// Passkey is one stored WebAuthn credential registered against the single
// built-in account.
//
// Credential holds the JSON-marshalled webauthn.Credential exactly as the
// WebAuthn library produced it — public key, transports, flags and signature
// counter. Storing the library's own struct rather than re-modelling its fields
// means a library upgrade that adds a field needs no migration here, and the
// store never has to understand WebAuthn semantics.
type Passkey struct {
	// ID is a ULID used in the REST paths, so a raw credential ID never has to
	// appear in a URL.
	ID string
	// Name is the user-facing label ("MacBook", "iPhone").
	Name string
	// CredentialID is the raw WebAuthn credential ID, unique across passkeys.
	CredentialID []byte
	// Credential is the JSON-marshalled webauthn.Credential.
	Credential []byte
	CreatedAt  time.Time
	// LastUsedAt is nil until the passkey completes its first login.
	LastUsedAt *time.Time
}

// ArticleImport carries a pre-extracted, optionally pre-enriched article
// submitted through the import fast path (Store.ImportArticle). The store
// assigns the ULID when the record leaves ID empty and keeps a client-supplied
// one otherwise; it derives the status from Enrichment.
type ArticleImport struct {
	// Article holds the metadata and content to store. URLHash must already be
	// computed with the same rule as the ingestion pipeline. ID is assigned
	// when empty; Status and UpdatedAt are derived by the store.
	Article model.Article
	// Enrichment is nil when the import carries no enrichment, in which case
	// the article is stored as fetched.
	Enrichment *model.Enrichment
	// EnrichmentCoverage is the fraction [0,1] of tokens covered by sentence
	// ranges, as reported by the importing client.
	EnrichmentCoverage float64
	// LemmaVersion is the lemmatizer generation that annotated the tokens. Zero
	// leaves the article for the startup lemma backfill to annotate.
	LemmaVersion int
}

// ContentUpdate carries the extracted content the worker writes back to an
// article after a successful fetch stage (see Store.SaveContent).
type ContentUpdate struct {
	SourceURL    string
	Title        string
	Author       string
	SourceDomain string
	Lang         string
	Text         string
	Tokens       []model.Token
	// SourceType and ContentFormat carry the extractor's classification of the
	// content (see ExtractResult). Empty values are persisted as the plain
	// article defaults.
	SourceType    string
	ContentFormat string
}

// AddTextOptions carries the optional metadata of a text-ingestion request.
// Author is a display credit (trimmed and capped by the implementation).
// SourceType selects the content kind: empty or model.SourceTypeArticle for
// pasted prose, model.SourceTypeAudio for a transcript. Any other value is
// rejected.
type AddTextOptions struct {
	Author     string
	SourceType string
}

// Ingestor orchestrates the ingestion pipeline. Concrete constructor:
// ingest.New(cfg, store, worker, lemmatizer) *ingest.Ingestor.
type Ingestor interface {
	// Add ingests rawURL: normalize, dedup, persist as queued, notify the
	// worker. Fetch and enrichment happen asynchronously in the worker. On a
	// dedup hit it returns the existing article without re-spending. The
	// returned article carries its current status.
	Add(ctx context.Context, rawURL string) (*model.Article, error)

	// AddText ingests pasted raw text directly (no fetch stage): it tokenizes
	// the text, persists the article in status=fetched, and notifies the worker
	// to run enrichment. title is optional. opts carries the optional author and
	// the content kind; an audio transcript is always stored as Markdown. On a
	// dedup hit it returns the existing article. The returned article carries
	// its current status.
	AddText(ctx context.Context, title, sourceURL, text string, opts AddTextOptions) (*model.Article, error)

	// Retry resumes a failed article from the stage that failed (re-fetch or
	// re-enrich) and notifies the worker. Returns ErrNotFound for an unknown id.
	Retry(ctx context.Context, id string) error

	// ReEnrich re-runs enrichment for an already-enriched article and notifies
	// the worker. mode is model.ReEnrichModeFull (re-translate everything) or
	// model.ReEnrichModeTopup (fill only the uncovered spans). Returns
	// ErrNotFound for an unknown id.
	ReEnrich(ctx context.Context, id, mode string) error
}

// EnrichmentWorker is the async enrichment worker pool. Concrete constructor:
// enrich.NewPool(cfg, store, extractor, llm, lemmatizer) *enrich.Pool.
type EnrichmentWorker interface {
	// Start launches the worker pool and blocks until ctx is cancelled (run it
	// in its own goroutine). It drains pending articles and reacts to Notify.
	Start(ctx context.Context)

	// Notify signals that new pending work may be available (e.g. after an
	// ingest or reenrich). Non-blocking and safe to call from any goroutine; a
	// no-op if a wake is already queued.
	Notify()
}
