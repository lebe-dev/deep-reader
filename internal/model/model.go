// Package model holds the shared domain types for Deep Reader.
//
// These types are the single contract shared across the storage, ingestion,
// enrichment, LLM and HTTP layers, and they mirror the API / IndexedDB shapes
// described in the architecture spec (§8 data model, §9 API). JSON tags are
// load-bearing: they are the wire format consumed by the PWA client, so do not
// rename them without updating the frontend contract.
package model

import (
	"encoding/json"
	"fmt"
	"strings"
	"time"
)

// Article status values stored in the articles.status column. They form an
// explicit two-stage pipeline — fetch (extract original content) then enrich
// (LLM annotation) — so the UI can show exactly which stage an article is in
// and, on failure, which stage failed. The in-flight states (StatusFetching,
// StatusEnriching) are persisted for the UI; a crash mid-stage is safe because
// the worker re-selects them as their preceding queue state (see ListWork).
const (
	// StatusQueued means the article record exists but its original content has
	// not been fetched yet. This is the state right after ingestion.
	StatusQueued = "queued"
	// StatusFetching means the fetch/extract stage is in flight.
	StatusFetching = "fetching"
	// StatusFetched means the original content has been fetched and tokenized
	// and the article is waiting for the enrichment stage. UI label: original
	// content received.
	StatusFetched = "fetched"
	// StatusEnriching means the enrichment (LLM) stage is in flight. UI label:
	// sent for processing.
	StatusEnriching = "enriching"
	// StatusEnriched means enrichment completed successfully and the payload is
	// available. This is the terminal success state. UI label: ready.
	StatusEnriched = "enriched"
	// StatusFetchFailed means the fetch stage failed; the reason is stored in
	// Article.Error. Retry re-runs the fetch stage.
	StatusFetchFailed = "fetch_failed"
	// StatusEnrichFailed means the enrichment stage failed after exhausting
	// retries; the reason is stored in Article.Error. Retry re-runs only the
	// enrichment stage (the fetched content is preserved).
	StatusEnrichFailed = "enrich_failed"
	// StatusTopupQueued marks an already-enriched article that the user asked to
	// "top up": only the token spans not yet covered by any sentence translation
	// are re-sent to the LLM and the result is merged into the existing
	// enrichment (see enrich.Pool.runTopUp). The existing enrichment blob is
	// preserved until the merge completes.
	StatusTopupQueued = "topup_queued"
	// StatusBlocked means the fetch succeeded but the retrieved content was
	// recognised as a bot-verification / captcha interstitial (e.g. Cloudflare,
	// Vercel Security Checkpoint) rather than the real article. It is detected in
	// the fetch stage before any LLM call, so no tokens are spent annotating a
	// challenge page. The reason is stored in Article.Error. It is terminal (the
	// worker does not pick it up); a manual retry re-runs the fetch stage in case
	// the wall has since cleared.
	StatusBlocked = "blocked"
)

// WorkStatuses is the set of statuses the enrichment worker picks up. It
// includes the in-flight states so a stuck article (server crashed mid-stage)
// is re-processed: queued/fetching need fetch, fetched/enriching need enrich;
// topup_queued needs an incremental (gap-filling) enrich.
var WorkStatuses = []string{StatusQueued, StatusFetching, StatusFetched, StatusEnriching, StatusTopupQueued}

// Re-enrichment modes for the user-triggered "improve translation" action (see
// ports.Store.ReEnrich). Full re-translates the whole article; Topup fills only
// the spans no sentence covers yet.
const (
	ReEnrichModeFull  = "full"
	ReEnrichModeTopup = "topup"
)

// CEFR proficiency levels. These are the legal values for Settings.CEFRLevel
// and Settings.MinDifficultyToHighlight, and for DifficultWord.CEFRLevel.
const (
	CEFRA2 = "A2"
	CEFRB1 = "B1"
	CEFRB2 = "B2"
	CEFRC1 = "C1"
	CEFRC2 = "C2"
)

// CEFRLevels is the ordered set of valid CEFR levels (ascending difficulty).
var CEFRLevels = []string{CEFRA2, CEFRB1, CEFRB2, CEFRC1, CEFRC2}

// Phrase types for Phrase.Type. A phrase is a contiguous token range that the
// reader UI treats as a single translatable unit.
const (
	// PhraseTypeIdiom is a non-compositional multi-word expression.
	PhraseTypeIdiom = "idiom"
	// PhraseTypePhrasalVerb is a verb + particle combination.
	PhraseTypePhrasalVerb = "phrasal_verb"
	// PhraseTypeTerm is a domain-specific term worth defining.
	PhraseTypeTerm = "term"
)

// PhraseTypes is the set of valid Phrase.Type values.
var PhraseTypes = []string{PhraseTypeIdiom, PhraseTypePhrasalVerb, PhraseTypeTerm}

// DefaultTargetLanguage is the MVP translation target. The schema keeps the
// field configurable, but the MVP hard-defaults to Russian.
const DefaultTargetLanguage = "ru"

// DefaultMarkdownWarnThreshold is the seeded value for Settings.MarkdownWarnThreshold:
// warn once today's remaining markdown.new conversions drop to this count or below.
// Must match the DEFAULT in migration 00006.
const DefaultMarkdownWarnThreshold = 5

// MaxMarkdownWarnThreshold is the accepted upper bound for the warn threshold.
const MaxMarkdownWarnThreshold = 100

// MaxEnrichmentPromptLen is the accepted upper bound (in bytes) for a custom
// enrichment prompt template submitted via PATCH /api/settings.
const MaxEnrichmentPromptLen = 8000

// MaxBotWallSignaturesLen is the accepted upper bound (in bytes) for the custom
// bot-wall signature list submitted via PATCH /api/settings.
const MaxBotWallSignaturesLen = 4000

// Chunk-size bounds for Settings.ChunkTokens, the user-tunable step-wise
// enrichment window. A value of 0 means "use the deployment default"
// (config.LLMChunkTokens); any non-zero value must fall within [Min, Max].
// The lower bound keeps a chunk large enough to hold a sentence or two; the
// upper bound keeps each completion short enough to avoid truncation.
const (
	MinChunkTokens = 50
	MaxChunkTokens = 2000
)

// Reader font-size presets for Settings.FontSize. These map (client-side) to
// concrete rem values; the backend only stores/validates the enum.
const (
	FontSizeS  = "s"
	FontSizeM  = "m"
	FontSizeL  = "l"
	FontSizeXL = "xl"
)

// FontSizes is the set of valid Settings.FontSize values. DefaultFontSize
// reproduces the previously hard-coded reader size and must match migration 00016.
var FontSizes = []string{FontSizeS, FontSizeM, FontSizeL, FontSizeXL}

// DefaultFontSize is the seeded value for Settings.FontSize.
const DefaultFontSize = FontSizeM

// Reader line-height presets for Settings.LineHeight. These map (client-side)
// to concrete unitless multipliers; the backend only stores/validates the enum.
const (
	LineHeightCompact = "compact"
	LineHeightNormal  = "normal"
	LineHeightRelaxed = "relaxed"
)

// LineHeights is the set of valid Settings.LineHeight values. DefaultLineHeight
// reproduces the previously hard-coded reader spacing and must match migration 00016.
var LineHeights = []string{LineHeightCompact, LineHeightNormal, LineHeightRelaxed}

// DefaultLineHeight is the seeded value for Settings.LineHeight.
const DefaultLineHeight = LineHeightNormal

// DefaultBotWallSignatures is the built-in set of lowercased substrings that
// flag a bot-verification / captcha interstitial (Cloudflare, Vercel Security
// Checkpoint, …) returned in place of the real article. The fetch stage matches
// content against these — combined with a short-body guard — before any LLM call
// so no tokens are spent annotating a challenge page. Users can override the list
// via Settings.BotWallSignatures; an empty override falls back to this set.
var DefaultBotWallSignatures = []string{
	"vercel security checkpoint",
	"we're verifying your browser",
	"website owner? click here to fix",
	"just a moment...",
	"checking your browser before accessing",
	"checking if the site connection is secure",
	"attention required! | cloudflare",
	"enable javascript and cookies to continue",
	"verify you are human",
	"verifying you are human",
	"please verify you are a human",
	"complete the security check to access",
	"ddos protection by cloudflare",
	"performance & security by cloudflare",
	"needs to review the security of your connection",
	"about press copyright contact us creators advertise developers",
	"youtube, a google company",
}

// ParseBotWallSignatures splits a newline-separated signature list into the
// normalised (trimmed, lowercased, non-empty) substrings used for matching. The
// stored format is one signature per line so it is easy to edit in a textarea.
func ParseBotWallSignatures(text string) []string {
	lines := strings.Split(text, "\n")
	out := make([]string, 0, len(lines))
	for _, line := range lines {
		sig := strings.ToLower(strings.TrimSpace(line))
		if sig != "" {
			out = append(out, sig)
		}
	}
	return out
}

// Content format values for Article.ContentFormat / ArticlePayload.ContentFormat.
// They tell the reader how to render OriginalText.
const (
	// ContentFormatPlain renders the token stream as prose (the default). An
	// empty ContentFormat is treated as plain.
	ContentFormatPlain = "plain"
	// ContentFormatMarkdown renders Markdown structure (headings, lists,
	// blockquotes, emphasis, code, tables) while keeping words interactive.
	ContentFormatMarkdown = "markdown"
)

// ContentFormats is the set of valid Article.ContentFormat values.
var ContentFormats = []string{ContentFormatPlain, ContentFormatMarkdown}

// Source type values for Article.SourceType / ArticleMeta.SourceType. They tell
// the library what kind of content the record holds, which drives the card icon
// and the content filter. An empty value is treated as SourceTypeArticle (every
// record predating the column).
const (
	// SourceTypeArticle is an ordinary page fetched and extracted as prose, and
	// pasted text. This is the default.
	SourceTypeArticle = "article"
	// SourceTypeComments is a discussion thread pulled from a comment source
	// (Hacker News today; see internal/comments) and rendered as Markdown.
	SourceTypeComments = "comments"
	// SourceTypeAudio is a speech transcript of a media item, submitted as text
	// by the client. It is always stored as Markdown so its timestamp links and
	// chapter headings render.
	SourceTypeAudio = "audio"
)

// SourceTypes is the set of valid Article.SourceType values.
var SourceTypes = []string{SourceTypeArticle, SourceTypeComments, SourceTypeAudio}

// Token is a single deterministic token produced by the tokenizer. Start and
// End are byte offsets into Article.OriginalText such that
// OriginalText[Start:End] == Text. Index is the token's position in the token
// slice and is the identifier used by enrichment references (TokenIndex,
// StartIndex/EndIndex).
type Token struct {
	Index int    `json:"index"`
	Text  string `json:"text"`
	Start int    `json:"start"`
	End   int    `json:"end"`
	// Lemma is the dictionary form of Text, produced by the lemmatizer in the
	// fetch stage (see WORD-CACHE-ARCH.md §4). It is OMITTED when it equals the
	// lowercased Text — the common case — so adding it costs little payload.
	// Consumers must therefore read it as `Lemma or lower(Text)`, never raw.
	Lemma string `json:"lemma,omitempty"`
}

// Article is the full server-side record: metadata, the extracted original
// text, the deterministic tokenization, and enrichment lifecycle fields. It is
// the source of truth; the client mirrors a subset of it.
type Article struct {
	ID           string  `json:"id"`
	SourceURL    string  `json:"source_url"`
	URLHash      string  `json:"url_hash"`
	Title        string  `json:"title"`
	Author       string  `json:"author"`
	SourceDomain string  `json:"source_domain"`
	Lang         string  `json:"lang"`
	OriginalText string  `json:"original_text"`
	Tokens       []Token `json:"tokens"`
	// ContentFormat is the structural format of OriginalText: ContentFormatPlain
	// (render the token stream as prose) or ContentFormatMarkdown (render Markdown
	// structure in the reader). URL articles are always plain (the extractor strips
	// Markdown); pasted text is classified at ingest. Empty is treated as plain.
	ContentFormat string `json:"content_format,omitempty"`
	// SourceType is the kind of content OriginalText holds: SourceTypeArticle
	// (the default), SourceTypeComments for a discussion thread, or
	// SourceTypeAudio for a submitted transcript. It is stamped by the fetch
	// stage from the extractor, or by text ingestion from the request.
	SourceType string `json:"source_type,omitempty"`
	// Summary is a short LLM-produced abstract of the article, generated as the
	// first step of the step-wise enrichment. Empty until summarized.
	Summary           string `json:"summary,omitempty"`
	Status            string `json:"status"`
	EnrichmentVersion int    `json:"enrichment_version"`
	Error             string `json:"error,omitempty"`
	// LLMModel is the effective model name that produced the enrichment, stamped
	// when the article is flipped to status=enriched. Empty until enriched.
	LLMModel string `json:"llm_model,omitempty"`
	// Pinned is a user flag keeping the article at the top of the library. It is
	// synced as ordinary metadata (toggling it bumps UpdatedAt).
	Pinned bool `json:"pinned"`
	// NeedsNormalization marks content imported as fetched that still has to run
	// the optional normalization pass before enrichment. The enrichment worker
	// clears it after the pass.
	NeedsNormalization bool      `json:"-"`
	CreatedAt          time.Time `json:"created_at"`
	EnrichedAt         time.Time `json:"enriched_at,omitzero"`
	UpdatedAt          time.Time `json:"updated_at"`
}

// Enrichment is the LLM-produced annotation layer for an article. All token
// references are indices into Article.Tokens.
type Enrichment struct {
	DifficultWords []DifficultWord `json:"difficult_words"`
	Phrases        []Phrase        `json:"phrases"`
	Sentences      []Sentence      `json:"sentences"`
	Glossary       []GlossaryItem  `json:"glossary"`
}

// TranslationSourceGlossary marks a DifficultWord whose translation was recovered
// from the article glossary because the model echoed the source word instead of
// translating it. An empty Source means the translation came straight from the
// model.
const TranslationSourceGlossary = "glossary"

// TranslationSourceVocab marks a DifficultWord whose translation came from the
// user's own collected vocabulary rather than from the model. It sits alongside
// TranslationSourceGlossary; the reader badges it as such (WORD-CACHE-ARCH.md
// §10.3).
const TranslationSourceVocab = "vocab"

// DifficultWord is a single token that is above the user's CEFR level, with its
// contextual translation. TokenIndex references Article.Tokens.
type DifficultWord struct {
	TokenIndex  int    `json:"token_index"`
	Lemma       string `json:"lemma"`
	Translation string `json:"translation"`
	CEFRLevel   string `json:"cefr_level"`
	// Source records where Translation came from. Empty for a model-supplied
	// translation; TranslationSourceGlossary when recovered from the glossary.
	Source string `json:"source,omitempty"`
}

// Phrase is a contiguous token range [StartIndex, EndIndex] (inclusive) that
// forms an idiom, phrasal verb, or domain term, with its translation or
// definition.
//
// Text is the literal phrase the LLM claims to annotate, echoed back from the
// source. It is the validation anchor: the enrichment pipeline rejects a phrase
// whose Text does not match the words actually spanned by [StartIndex, EndIndex]
// (see enrich.validateEnrichment). This catches the common failure mode where
// the model picks a correct phrase but emits an over-wide or drifted token
// range, which would otherwise surface in the reader as a term tooltip showing
// a whole clause instead of the term.
type Phrase struct {
	StartIndex  int    `json:"start_index"`
	EndIndex    int    `json:"end_index"`
	Type        string `json:"type"`
	Text        string `json:"text"`
	Translation string `json:"translation"`
}

// Sentence is a contiguous token range [StartIndex, EndIndex] (inclusive) with
// a full-sentence translation, surfaced on long-tap / selection.
type Sentence struct {
	StartIndex  int    `json:"start_index"`
	EndIndex    int    `json:"end_index"`
	Translation string `json:"translation"`
}

// GlossaryItem is a domain term with a definition (as opposed to a plain
// translation) that the LLM deemed worth explaining.
type GlossaryItem struct {
	Term       string `json:"term"`
	Definition string `json:"definition"`
}

// Span is a contiguous, inclusive range of token indices [Start, End]. It is
// used to drive incremental ("top up") enrichment: the spans of tokens left
// uncovered by the current sentence translations are the only ranges re-sent to
// the LLM (see enrich.uncoveredSpans and llm.Client.EnrichSpans).
type Span struct {
	Start int `json:"start"`
	End   int `json:"end"`
}

// User is the single built-in account. PasswordHash is a bcrypt hash and is
// never serialised to the client (no JSON tags are sent over the wire for it;
// the type is server-side only).
type User struct {
	Username     string
	PasswordHash string
	// WebAuthnUserHandle is the stable, opaque 32-byte user handle passkeys are
	// registered against. The authenticator stores it alongside a discoverable
	// credential and echoes it back on login, so it is generated once when the
	// account is created and never rotated.
	WebAuthnUserHandle []byte
	CreatedAt          time.Time
	UpdatedAt          time.Time
}

// Settings is the singleton user-settings row. Persisted in the DB (not env),
// since these are user-tunable.
type Settings struct {
	CEFRLevel                string `json:"cefr_level"`
	TargetLanguage           string `json:"target_language"`
	LLMModel                 string `json:"llm_model"`
	MinDifficultyToHighlight string `json:"min_difficulty_to_highlight"`
	// MarkdownWarnThreshold is the remaining-conversions count at or below which
	// the client shows a low-budget warning banner. 0 disables the warning.
	MarkdownWarnThreshold int `json:"markdown_warn_threshold"`
	// EnrichmentPrompt is the user's custom enrichment system-prompt template.
	// Empty means use the built-in default (llm.DefaultEnrichmentPromptTemplate).
	EnrichmentPrompt string `json:"enrichment_prompt"`
	// SummaryPrompt is the user's custom summary system-prompt template (the
	// first step of the step-wise enrichment). Empty means use the built-in
	// default (llm.DefaultSummaryPromptTemplate).
	SummaryPrompt string `json:"summary_prompt"`
	// NormalizePrompt is the user's custom content-normalization system-prompt
	// template. The normalization step runs in the fetch stage (after extraction,
	// before tokenization) and strips navigation / chrome / boilerplate the
	// extractor leaked into the article body. Empty means use the built-in
	// default (normalize.DefaultPromptTemplate).
	NormalizePrompt string `json:"normalize_prompt"`
	// TranslatePrompt is the user's custom system-prompt template for the
	// on-demand translation of a single saved word or phrase (POST
	// /api/translate). Empty means use the built-in default
	// (llm.DefaultTranslatePromptTemplate).
	TranslatePrompt string `json:"translate_prompt"`
	// ChatPrompt is the user's custom system-prompt template for answering
	// questions about an article in the reader. Empty means use the built-in
	// default.
	ChatPrompt string `json:"chat_prompt"`
	// BotWallSignatures is the user's custom newline-separated list of bot-wall /
	// captcha substrings the fetch stage matches against to detect a challenge
	// page before any LLM call. Empty means use the built-in
	// DefaultBotWallSignatures.
	BotWallSignatures string `json:"bot_wall_signatures"`
	// ChunkTokens is the user-tunable step-wise enrichment window size (target
	// tokens per per-chunk LLM call). 0 means "use the deployment default"
	// (config.LLMChunkTokens); a non-zero value must be within
	// [MinChunkTokens, MaxChunkTokens]. Smaller chunks keep each completion
	// shorter (less truncation risk) at the cost of more requests per article.
	ChunkTokens int `json:"chunk_tokens"`
	// FontSize is the reader text-size preset (FontSize* constants). It controls
	// only presentation in the article reader and syncs across devices.
	FontSize string `json:"font_size"`
	// LineHeight is the reader line-spacing preset (LineHeight* constants). It
	// controls only presentation in the article reader and syncs across devices.
	LineHeight string `json:"line_height"`
	// VocabAssist governs the word cache's two reading-time behaviours together
	// (WORD-CACHE-ARCH.md §14): the LLM skips words the user has already looked
	// up, and the reader hints those words from the local dictionary instead.
	// They are one toggle on purpose — exclusion without the overlay would
	// silently remove help for exactly the words the user struggled with.
	// Capture and lemmatization are NOT gated, so re-enabling is instant.
	VocabAssist bool `json:"vocab_assist"`
	// SkipSummary turns off the summary step of the step-wise enrichment: the
	// worker goes straight to translating the chunks, saving one LLM call per
	// article. The summary is also what gives each chunk its cross-article
	// context and what the library card shows, so it is off by default.
	SkipSummary bool `json:"skip_summary"`
	// PublicPageTTLHours is how long a newly published public page stays
	// reachable, in hours. It is read at publish time and stamped into the
	// publication row, so editing it never changes links already handed out.
	// 0 means "no expiry"; any other value must be within
	// [MinPublicPageTTLHours, MaxPublicPageTTLHours].
	PublicPageTTLHours int       `json:"public_page_ttl_hours"`
	UpdatedAt          time.Time `json:"updated_at"`
}

// SettingsPatch is a partial update of Settings for PATCH /api/settings. Nil
// fields are left unchanged; non-nil fields are applied. UpdatedAt is set by
// the store on apply.
type SettingsPatch struct {
	CEFRLevel                *string `json:"cefr_level,omitempty"`
	TargetLanguage           *string `json:"target_language,omitempty"`
	LLMModel                 *string `json:"llm_model,omitempty"`
	MinDifficultyToHighlight *string `json:"min_difficulty_to_highlight,omitempty"`
	MarkdownWarnThreshold    *int    `json:"markdown_warn_threshold,omitempty"`
	EnrichmentPrompt         *string `json:"enrichment_prompt,omitempty"`
	SummaryPrompt            *string `json:"summary_prompt,omitempty"`
	NormalizePrompt          *string `json:"normalize_prompt,omitempty"`
	TranslatePrompt          *string `json:"translate_prompt,omitempty"`
	ChatPrompt               *string `json:"chat_prompt,omitempty"`
	BotWallSignatures        *string `json:"bot_wall_signatures,omitempty"`
	ChunkTokens              *int    `json:"chunk_tokens,omitempty"`
	FontSize                 *string `json:"font_size,omitempty"`
	LineHeight               *string `json:"line_height,omitempty"`
	VocabAssist              *bool   `json:"vocab_assist,omitempty"`
	SkipSummary              *bool   `json:"skip_summary,omitempty"`
	PublicPageTTLHours       *int    `json:"public_page_ttl_hours,omitempty"`
}

// LLMProvider is a user-managed LLM connection profile (Settings > LLM,
// backend-only). The active profile (IsActive) supplies the base URL, API key,
// and model for every LLM call at request time. APIKey is the secret: it is
// persisted as-is but never serialized to the client — the API returns
// LLMProviderView with a masked preview instead. Exactly one profile is active.
type LLMProvider struct {
	ID       string
	Name     string
	BaseURL  string
	APIKey   string
	Model    string
	IsActive bool
	// ForceJSONObject makes every LLM call for this profile use the json_object
	// response format directly, skipping json_schema and its one-shot fallback.
	// Enable it for providers that always reject json_schema (e.g. an OpenRouter
	// model whose data-policy/guardrail leaves no structured-outputs endpoint).
	ForceJSONObject bool
	// ReasoningEffort is the provider's reasoning level sent as reasoning_effort
	// on every call (for example "low", "medium", "high"). Providers name their
	// levels differently, so the value is free-form and not validated against a
	// fixed list. Empty means DefaultReasoningEffort.
	ReasoningEffort string
	CreatedAt       time.Time
	UpdatedAt       time.Time
}

// DefaultReasoningEffort is the reasoning level used when a profile does not
// choose one.
const DefaultReasoningEffort = "medium"

// NormalizeReasoningEffort returns the trimmed level, substituting
// DefaultReasoningEffort for a blank value.
func NormalizeReasoningEffort(value string) string {
	value = strings.TrimSpace(value)
	if value == "" {
		return DefaultReasoningEffort
	}
	return value
}

// LLMProviderView is the client-facing projection of an LLMProvider. It carries
// a masked key preview and a HasKey flag instead of the raw secret, so the API
// can list profiles without ever exposing the stored key.
type LLMProviderView struct {
	ID              string    `json:"id"`
	Name            string    `json:"name"`
	BaseURL         string    `json:"base_url"`
	Model           string    `json:"model"`
	IsActive        bool      `json:"is_active"`
	ForceJSONObject bool      `json:"force_json_object"`
	ReasoningEffort string    `json:"reasoning_effort"`
	HasKey          bool      `json:"has_key"`
	KeyPreview      string    `json:"key_preview"`
	CreatedAt       time.Time `json:"created_at"`
	UpdatedAt       time.Time `json:"updated_at"`
}

// View returns the masked, client-safe projection of the provider.
func (p LLMProvider) View() LLMProviderView {
	return LLMProviderView{
		ID:              p.ID,
		Name:            p.Name,
		BaseURL:         p.BaseURL,
		Model:           p.Model,
		IsActive:        p.IsActive,
		ForceJSONObject: p.ForceJSONObject,
		ReasoningEffort: NormalizeReasoningEffort(p.ReasoningEffort),
		HasKey:          p.APIKey != "",
		KeyPreview:      MaskSecret(p.APIKey),
		CreatedAt:       p.CreatedAt,
		UpdatedAt:       p.UpdatedAt,
	}
}

// LLMProviderInput is the create/update payload for a provider. On update a nil
// APIKey leaves the stored key unchanged (the secret is write-only); a non-nil
// value replaces it (an empty string clears it). On create a nil APIKey means
// no key (valid for keyless local providers such as Ollama).
type LLMProviderInput struct {
	Name            string  `json:"name"`
	BaseURL         string  `json:"base_url"`
	Model           string  `json:"model"`
	ForceJSONObject bool    `json:"force_json_object"`
	ReasoningEffort string  `json:"reasoning_effort"`
	APIKey          *string `json:"api_key,omitempty"`
}

// Validate checks the non-secret fields required for a usable connection. It is
// called for both create and update; the API maps a non-nil result to 400.
func (in LLMProviderInput) Validate() error {
	if strings.TrimSpace(in.Name) == "" {
		return fmt.Errorf("name is required")
	}
	base := strings.TrimSpace(in.BaseURL)
	if base == "" {
		return fmt.Errorf("base_url is required")
	}
	if !strings.HasPrefix(base, "http://") && !strings.HasPrefix(base, "https://") {
		return fmt.Errorf("base_url must start with http:// or https://")
	}
	if strings.TrimSpace(in.Model) == "" {
		return fmt.Errorf("model is required")
	}
	return nil
}

// MaskSecret returns a display-safe preview of a secret: bullets followed by the
// last 4 characters, or "" when empty. Secrets of 4 characters or fewer are
// fully masked so no meaningful prefix leaks.
func MaskSecret(s string) string {
	if s == "" {
		return ""
	}
	const visible = 4
	if len(s) <= visible {
		return strings.Repeat("•", len(s))
	}
	return "••••" + s[len(s)-visible:]
}

// Progress is the reading progress for a single article. It is synced with LWW
// semantics keyed on UpdatedAt.
type Progress struct {
	ArticleID string    `json:"article_id"`
	Position  int       `json:"position"`
	IsRead    bool      `json:"is_read"`
	UpdatedAt time.Time `json:"updated_at"`
	// ReadBoundary is a UTF-8 byte offset, or -1 when explicitly cleared.
	ReadBoundary *int32 `json:"read_boundary,omitempty"`
}

// ThreadCollapse is the set of comment branches the user folded in one article,
// synced with the same LWW-on-UpdatedAt rules as Progress. Collapsed holds the
// token index of the first word of each folded author line — the identity the
// reader already uses for a position inside an article.
//
// It is a whole-set record, not a per-branch one: a thread has a handful of
// folds at most, and shipping the set as a unit keeps the merge a single
// timestamp comparison instead of a per-branch tombstone protocol.
type ThreadCollapse struct {
	ArticleID string    `json:"article_id"`
	Collapsed []int     `json:"collapsed"`
	UpdatedAt time.Time `json:"updated_at"`
}

// MaxCollapsedBranches caps the folded-branch set accepted by the API. The
// deepest threads run to a few thousand comments, so a set larger than this is
// not a reading state but a client bug or an abusive payload.
const MaxCollapsedBranches = 5000

// Chat message roles stored in ArticleChat.Messages.
const (
	ChatRoleUser      = "user"
	ChatRoleAssistant = "assistant"
)

// Validation and window bounds for per-article Q&A chat.
const (
	// MaxChatQuestionLen caps a single user question in bytes.
	MaxChatQuestionLen = 2000
	// MaxChatQuoteLen caps an optional quoted passage attached to a question.
	MaxChatQuoteLen = 2000
	// MaxChatMessageContentLen caps a stored chat message body in bytes.
	MaxChatMessageContentLen = 32000
	// MaxStoredChatMessages caps the messages retained per article.
	MaxStoredChatMessages = 100
	// MaxChatHistoryMessages caps prior turns included in a single provider call.
	MaxChatHistoryMessages = 20
	// MaxChatArticleContextBytes caps how much of OriginalText is included in the
	// prompt context so long threads or transcripts stay within model limits.
	MaxChatArticleContextBytes = 120000
)

// ChatMessage is one turn in an article's Q&A thread.
type ChatMessage struct {
	ID        string    `json:"id"`
	Role      string    `json:"role"`
	Content   string    `json:"content"`
	Quote     string    `json:"quote,omitempty"`
	Model     string    `json:"model,omitempty"`
	CreatedAt time.Time `json:"created_at"`
}

// ArticleChat holds the synced Q&A conversation for a single article, merged
// across clients by last-write-wins on UpdatedAt. An empty Messages slice with
// a newer UpdatedAt represents a cleared conversation.
type ArticleChat struct {
	ArticleID string        `json:"article_id"`
	Messages  []ChatMessage `json:"messages"`
	UpdatedAt time.Time     `json:"updated_at"`
}

// ChatAskRequest is the POST /api/articles/:id/chat request body.
type ChatAskRequest struct {
	Question string `json:"question"`
	Quote    string `json:"quote,omitempty"`
}

// ChatPutRequest is the PUT /api/articles/:id/chat request body used to sync
// or clear an article's conversation state with LWW semantics.
type ChatPutRequest struct {
	Messages  []ChatMessage `json:"messages"`
	UpdatedAt time.Time     `json:"updated_at"`
}

// ArticleMeta is the library-listing projection of an Article returned by
// GET /api/config. It deliberately omits the heavy original_text / tokens /
// enrichment payload.
type ArticleMeta struct {
	ID           string `json:"id"`
	SourceURL    string `json:"source_url"`
	Title        string `json:"title"`
	Author       string `json:"author"`
	SourceDomain string `json:"source_domain"`
	// SourceType is the content kind (see Article.SourceType): "article",
	// "comments", or "audio". The library shows the matching icon and filters
	// on it.
	SourceType string `json:"source_type,omitempty"`
	Status     string `json:"status"`
	// Pinned keeps the article at the top of the library (see Article.Pinned).
	Pinned            bool      `json:"pinned"`
	CreatedAt         time.Time `json:"created_at"`
	EnrichedAt        time.Time `json:"enriched_at,omitzero"`
	EnrichmentVersion int       `json:"enrichment_version"`
	TokenCount        int       `json:"token_count"`
	// EnrichmentCoverage is the fraction [0,1] of tokens covered by at least one
	// sentence translation — the completeness signal the UI shows so the reader
	// can tell when the LLM stopped annotating partway through. Zero until the
	// article is enriched. See store.sentenceCoverage for the definition.
	EnrichmentCoverage float64 `json:"enrichment_coverage"`
	// Summary is the short LLM-produced abstract shown as a quick preview on the
	// library card. Empty until the article has been summarized.
	Summary string `json:"summary,omitempty"`
	// LLMModel is the model name that enriched the article (see Article.LLMModel).
	// Empty until enriched.
	LLMModel string `json:"llm_model,omitempty"`
	// ProgressStage is a short, human-readable label of the pipeline step the
	// article is currently in (e.g. "Fetching content", "Translating (3/5)"),
	// set by the enrichment worker. Empty for articles at rest (queued, enriched,
	// or failed). The UI shows it during processing.
	ProgressStage string `json:"progress_stage,omitempty"`
	// PublicToken is the share token of the article's live publication, empty
	// when it is not published (or its link already expired). It stays
	// server-side: the API turns it into PublicURL, which is what the client
	// can actually open.
	PublicToken string `json:"-"`
	// PublicURL is the absolute link to the article's public page, empty when it
	// is not published. The library and the reader show a globe affordance when
	// it is set.
	PublicURL string `json:"public_url,omitempty"`
}

// ArticlePayload is the full enriched-article response from
// GET /api/articles/:id. Enrichment may be nil if the article is not yet
// enriched (in which case the handler typically returns 409, but Status
// communicates the state either way).
type ArticlePayload struct {
	ID           string  `json:"id"`
	Status       string  `json:"status"`
	Title        string  `json:"title"`
	Author       string  `json:"author"`
	Lang         string  `json:"lang"`
	OriginalText string  `json:"original_text"`
	Tokens       []Token `json:"tokens"`
	// ContentFormat mirrors Article.ContentFormat so the reader knows whether to
	// render OriginalText as Markdown. Empty is treated as plain.
	ContentFormat string `json:"content_format,omitempty"`
	// SourceType mirrors Article.SourceType. The reader needs it to tell a
	// comment thread from an ordinary Markdown article: only a thread gets the
	// foldable branches (a heading in an article is a section, not a comment).
	SourceType string `json:"source_type,omitempty"`
	// Summary is the article abstract produced by the first enrichment step,
	// shown in the reader. Empty until summarized.
	Summary           string      `json:"summary,omitempty"`
	Enrichment        *Enrichment `json:"enrichment,omitempty"`
	EnrichmentVersion int         `json:"enrichment_version"`
	// EnrichmentCoverage mirrors ArticleMeta.EnrichmentCoverage so the reader
	// page header can show completeness without a separate library lookup.
	EnrichmentCoverage float64 `json:"enrichment_coverage"`
	// LLMModel mirrors ArticleMeta.LLMModel so the reader can show which model
	// produced the enrichment. Empty until enriched.
	LLMModel string `json:"llm_model,omitempty"`
	// ProgressStage mirrors ArticleMeta.ProgressStage so the reader's
	// processing screen can show the current pipeline step. Empty when the
	// article is at rest.
	ProgressStage string `json:"progress_stage,omitempty"`
}

// ArticleRaw is the raw LLM output captured when the enrichment stage failed to
// decode the provider's response, returned by GET /api/articles/:id/raw so the
// UI can show the unparsed answer for inspection. Raw is empty when nothing was
// captured (e.g. a fetch failure, a network/HTTP error, or a successful enrich).
type ArticleRaw struct {
	ID     string `json:"id"`
	Status string `json:"status"`
	// Error is the failure message stored on the article (Article.Error).
	Error string `json:"error,omitempty"`
	// Raw is the verbatim model output that failed to decode.
	Raw string `json:"raw"`
}

// ServerInfo holds the non-secret deployment configuration sent to the client
// on bootstrap. Secrets (LLM_API_KEY, password hashes) are intentionally omitted.
type ServerInfo struct {
	AudioConfigured        bool   `json:"audio_configured"`
	YtDlpAvailable         bool   `json:"yt_dlp_available"`
	FFmpegAvailable        bool   `json:"ffmpeg_available"`
	YtDlpMaxDurationSec    int    `json:"yt_dlp_max_duration_sec"`
	YtDlpCookiesConfigured bool   `json:"yt_dlp_cookies_configured"`
	YtDlpProxyConfigured   bool   `json:"yt_dlp_proxy_configured"`
	HTTPPort               int    `json:"http_port"`
	DatabasePath           string `json:"database_path"`

	TrustProxy     bool     `json:"trust_proxy"`
	TrustedProxies []string `json:"trusted_proxies"`

	LoginMaxAttempts     int    `json:"login_max_attempts"`
	LoginAttemptWindow   string `json:"login_attempt_window"`
	LoginLockoutDuration string `json:"login_lockout_duration"`

	LLMAPIBaseURL     string `json:"llm_api_base_url"`
	LLMModel          string `json:"llm_model"`
	LLMMaxConcurrent  int    `json:"llm_max_concurrent"`
	LLMRequestTimeout string `json:"llm_request_timeout"`
	LLMMaxRetries     int    `json:"llm_max_retries"`
	LLMChunkTokens    int    `json:"llm_chunk_tokens"`

	ReadabilityTimeout string `json:"readability_timeout"`
	EnrichmentVersion  int    `json:"enrichment_version"`
	// EnrichmentPromptDefault is the built-in enrichment prompt template the
	// client pre-fills the editor with and resets to. It is non-secret.
	EnrichmentPromptDefault string `json:"enrichment_prompt_default"`
	// SummaryPromptDefault is the built-in summary prompt template the client
	// pre-fills the editor with and resets to. It is non-secret.
	SummaryPromptDefault string `json:"summary_prompt_default"`
	// NormalizePromptDefault is the built-in content-normalization prompt template
	// the client pre-fills the editor with and resets to. It is non-secret.
	NormalizePromptDefault string `json:"normalize_prompt_default"`
	// TranslatePromptDefault is the built-in single-term translation prompt
	// template the client pre-fills the editor with and resets to. It is
	// non-secret.
	TranslatePromptDefault string `json:"translate_prompt_default"`
	// ChatPromptDefault is the built-in article Q&A system-prompt template the
	// client pre-fills the editor with and resets to.
	ChatPromptDefault string `json:"chat_prompt_default"`
	// BotWallSignaturesDefault is the built-in newline-separated bot-wall /
	// captcha signature list the client pre-fills the editor with and resets to.
	BotWallSignaturesDefault string `json:"bot_wall_signatures_default"`

	MarkdownEnabled        bool   `json:"markdown_enabled"`
	MarkdownBaseURL        string `json:"markdown_base_url"`
	MarkdownTimeout        string `json:"markdown_timeout"`
	MarkdownDailyLimit     int    `json:"markdown_daily_limit"`
	MarkdownCostPerArticle int    `json:"markdown_cost_per_article"`

	LogLevel  string `json:"log_level"`
	LogFormat string `json:"log_format"`

	// SentryDSN and SentryFrontendDSN are MASKED for display in the settings UI —
	// the raw values never leave the server. SentryEnvironment is shown verbatim.
	// Empty strings mean the variable is unset. (The functional, unmasked browser
	// DSN is delivered separately via ConfigResponse.Sentry.)
	SentryDSN         string `json:"sentry_dsn"`
	SentryFrontendDSN string `json:"sentry_frontend_dsn"`
	SentryEnvironment string `json:"sentry_environment"`

	PublicAPIEnabled bool `json:"public_api_enabled"`
	MCPEnabled       bool `json:"mcp_enabled"`

	Version string `json:"version"`
}

// AuthStatus is the authentication state the client needs to route the user:
// to /setup when the service is not yet initialized, to /login when it is but
// the request is unauthenticated, or into the app when authenticated. It is
// carried by GET /api/config (the only endpoint reachable before login).
type AuthStatus struct {
	// Initialized is true once the single built-in account has been created.
	Initialized bool `json:"initialized"`
	// Authenticated is true when the request carried a valid session token.
	Authenticated bool `json:"authenticated"`
	// PasskeyEnabled reports whether the deployment has a usable WebAuthn relying
	// party configured (PASSKEY_* env). The client hides every passkey affordance
	// when it is false, so a deployment without an RP ID never offers a flow that
	// can only fail.
	PasskeyEnabled bool `json:"passkey_enabled"`
}

// ConfigResponse is the single bootstrap/delta-sync response from
// GET /api/config. Cursor is the authoritative value the client persists and
// passes back as ?since= on its next sync; ServerTime is the same instant kept
// under its historical name for backward compatibility.
//
// Wire contract (delta sync): the PWA reads Cursor (`cursor`), stores it, and
// echoes it as ?since= next time. The contract is intentionally coupled to the
// client's delete reconciliation: the client must only reconcile server-side
// deletions on a FULL sync (no cursor / empty ?since=), never on a delta. A
// delta response carries only rows changed since the cursor, so treating its
// absent rows as deletions would mass-delete the library. Do not populate Cursor
// on the backend without the matching client guard (and vice versa).
//
// Auth is always populated. When the caller is not authenticated (or the service
// is not initialized) the heavy library fields are left empty — the client only
// needs Auth to decide where to route — so unauthenticated callers never receive
// library data.
type ConfigResponse struct {
	Auth           AuthStatus     `json:"auth"`
	Settings       Settings       `json:"settings"`
	Articles       []ArticleMeta  `json:"articles"`
	Progress       []Progress     `json:"progress"`
	MarkdownBudget MarkdownBudget `json:"markdown_budget"`
	// Vocab carries the vocabulary aggregate rows changed at or after the sync
	// cursor, tombstones included (DeletedAt set). Unlike Articles, absence from
	// the response NEVER means deletion — removals travel as explicit tombstones
	// (WORD-CACHE-ARCH.md §7.2).
	Vocab []VocabEntry `json:"vocab"`
	// Collapsed carries the folded comment branches per article, changed at or
	// after the sync cursor. Like Progress it merges by LWW on UpdatedAt.
	Collapsed []ThreadCollapse `json:"collapsed"`
	// Chats carries per-article Q&A threads changed at or after the sync cursor,
	// merged by LWW on UpdatedAt (including cleared empty threads on delta sync).
	Chats      []ArticleChat `json:"chats"`
	ServerInfo ServerInfo    `json:"server_info"`
	// Sentry carries the non-secret browser Sentry configuration. It is present
	// even for unauthenticated callers so error reporting works on the /login and
	// /setup pages; DSN is empty when frontend reporting is disabled.
	Sentry SentryConfig `json:"sentry"`
	// Cursor is the next-sync cursor the client persists and echoes as ?since=.
	// It is the same instant as ServerTime; the field exists so the wire name
	// (`cursor`) matches what the PWA sync engine reads. Because timestamps are
	// stored at second resolution and ListArticleMeta/ListProgress select with
	// updated_at >= since (inclusive), a cursor at second T re-includes any row
	// stamped at exactly T — the client de-dups idempotently (bulkPut / progress
	// LWW), closing the same-second lost-update window a strict > comparison left.
	Cursor     time.Time `json:"cursor"`
	ServerTime time.Time `json:"server_time"`
}

// SentryConfig is the browser Sentry configuration delivered to the client on
// bootstrap. The DSN is public by design (browser SDKs embed it), so this
// carries no secret. An empty DSN means frontend error reporting is disabled.
type SentryConfig struct {
	DSN         string `json:"dsn"`
	Environment string `json:"environment"`
	Release     string `json:"release"`
}

// SetupRequest is the POST /api/setup body: the credentials for the single
// built-in account, set once during first-run initialization.
type SetupRequest struct {
	Username string `json:"username"`
	Password string `json:"password"`
}

// LoginRequest is the POST /api/login body.
type LoginRequest struct {
	Username string `json:"username"`
	Password string `json:"password"`
}

// AuthResponse is returned by POST /api/setup and POST /api/login. Token is the
// opaque session bearer token the client stores and sends as Authorization:
// Bearer on subsequent requests.
type AuthResponse struct {
	Token    string `json:"token"`
	Username string `json:"username"`
}

// ── Passkeys (WebAuthn) ─────────────────────────────────────────────────────

// MaxPasskeyNameLen bounds the user-supplied label of a passkey. It is a display
// string only; the bound keeps a runaway client from filling the row.
const MaxPasskeyNameLen = 64

// PasskeyView is the client-facing description of one registered passkey. The
// credential material itself (public key, credential ID) never leaves the
// server — the client only ever needs to list, rename and delete.
type PasskeyView struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	// CreatedAt is when the passkey was registered.
	CreatedAt time.Time `json:"created_at"`
	// LastUsedAt is when it last completed a login, nil if it never has.
	LastUsedAt *time.Time `json:"last_used_at"`
}

// PasskeyChallenge is the response of both "begin" endpoints. Options is the
// verbatim WebAuthn options object (protocol.CredentialCreation or
// protocol.CredentialAssertion) the client hands to navigator.credentials.
//
// CeremonyID identifies the server-side challenge state for the matching
// "finish" call. Deep Reader is a bearer-token API with no cookies, and the
// login ceremony by definition runs before any token exists, so the ceremony
// handle travels in the body instead. It is an opaque 256-bit random value,
// single-use, and expires with the challenge.
type PasskeyChallenge struct {
	CeremonyID string `json:"ceremony_id"`
	Options    any    `json:"options"`
}

// PasskeyFinishRequest is the body of both "finish" endpoints: the ceremony
// handle from the matching "begin" call plus the raw credential the browser (or
// the native passkey plugin) produced. Credential is kept as raw JSON because
// the WebAuthn library parses and validates it itself — re-modelling it here
// would only add a place for the two shapes to drift.
type PasskeyFinishRequest struct {
	CeremonyID string          `json:"ceremony_id"`
	Credential json.RawMessage `json:"credential"`
	// Name is the label for a newly registered passkey (registration only).
	// Empty falls back to a generated default.
	Name string `json:"name"`
}

// PasskeyRenameRequest is the PATCH /api/passkeys/:id body.
type PasskeyRenameRequest struct {
	Name string `json:"name"`
}

// MarkdownBudget reports the markdown.new daily request-unit budget so the
// client can show remaining capacity and warn before it runs out. It is part of
// ConfigResponse. When markdown.new extraction is disabled, Enabled is false and
// the remaining fields are zero.
type MarkdownBudget struct {
	// Enabled is true when markdown.new is the active primary extractor.
	Enabled bool `json:"enabled"`
	// DailyLimit is the request-unit budget per UTC day (0 means unlimited).
	DailyLimit int `json:"daily_limit"`
	// CostPerArticle is the request units one conversion consumes.
	CostPerArticle int `json:"cost_per_article"`
	// UnitsUsed is the request units consumed so far today.
	UnitsUsed int `json:"units_used"`
	// UnitsRemaining is DailyLimit - UnitsUsed, clamped at zero.
	UnitsRemaining int `json:"units_remaining"`
	// ArticlesRemaining is how many more conversions today's budget allows
	// (UnitsRemaining / CostPerArticle).
	ArticlesRemaining int `json:"articles_remaining"`
}

// AddArticleRequest is the POST /api/articles body. Either URL (fetch an
// article from the web) or Text (ingest pasted raw content directly) is
// provided. When Text is set, Title is an optional human-friendly heading,
// Author an optional credit capped at 200 runes, and SourceType an optional
// content kind: empty or "article" for prose, "audio" for a transcript (always
// stored as Markdown). Any other SourceType is rejected.
type AddArticleRequest struct {
	URL        string `json:"url"`
	Text       string `json:"text"`
	Title      string `json:"title"`
	Author     string `json:"author,omitempty"`
	SourceType string `json:"source_type,omitempty"`
}

// AddArticleResponse is the POST /api/articles response. Deduplication is
// transparent: a duplicate URL returns the existing article's id/status.
type AddArticleResponse struct {
	ID     string `json:"id"`
	Status string `json:"status"`
}

// MaxImportArticleTextLen bounds OriginalText accepted by
// POST /api/articles/import. It matches the extractor's HTTP body cap, so an
// imported article can never be larger than one the server fetched itself.
const MaxImportArticleTextLen = 10 << 20

// ImportArticleRequest is the POST /api/articles/import body: an article a
// client already extracted (and optionally enriched) locally, uploaded so
// moving a library onto a server does not repeat the provider spend.
//
// SourceURL is optional. When set it is normalized and hashed exactly like an
// ingested link; when empty the record is deduplicated by a hash of
// OriginalText, exactly like pasted text. OriginalText is stored verbatim
// because the token byte offsets point into it.
type ImportArticleRequest struct {
	// ID is an optional client-supplied ULID. A client that keeps a local copy
	// of the article can pass the same id so its library row survives the
	// upload without a second reconciliation step. Empty asks the server for a
	// fresh ULID.
	ID        string `json:"id,omitempty"`
	SourceURL string `json:"source_url"`
	Title     string `json:"title"`
	Author    string `json:"author"`
	Lang      string `json:"lang"`
	// SourceDomain is the display domain of the article; when empty and
	// SourceURL is set it is derived from the URL host.
	SourceDomain string `json:"source_domain"`
	// SourceType is SourceTypeArticle (the default, also when empty),
	// SourceTypeComments, or SourceTypeAudio.
	SourceType string `json:"source_type"`
	// ContentFormat is ContentFormatPlain (the default, also when empty) or
	// ContentFormatMarkdown.
	ContentFormat string  `json:"content_format"`
	OriginalText  string  `json:"original_text"`
	Tokens        []Token `json:"tokens"`
	// Enrichment, when present, stores the article as enriched. Without it the
	// article is stored as fetched so server workers can enrich it later.
	Enrichment *Enrichment `json:"enrichment,omitempty"`
	// Normalize asks the server to run its optional normalization pass before
	// enriching an imported fetched article. It is ignored when Enrichment is
	// present.
	Normalize bool `json:"normalize,omitempty"`
	// EnrichmentVersion is the enrichment ruleset version that produced
	// Enrichment. Zero or less requests the deployment's current version.
	EnrichmentVersion int `json:"enrichment_version"`
	// EnrichmentCoverage is the fraction [0,1] of tokens covered by sentence
	// translations, as computed by the importing client.
	EnrichmentCoverage float64 `json:"enrichment_coverage"`
	Summary            string  `json:"summary"`
	// LLMModel is the provider model that produced the enrichment.
	LLMModel string `json:"llm_model"`
	Pinned   bool   `json:"pinned"`
	// CreatedAt and EnrichedAt are optional RFC3339 timestamps preserved from
	// the source library. The server clock fills them when absent.
	CreatedAt  time.Time `json:"created_at"`
	EnrichedAt time.Time `json:"enriched_at"`
}

// ExtractArticleRequest is the POST /api/articles/extract body. The endpoint
// runs only the fetch stage for a client that will process the content itself,
// so no article row is created.
type ExtractArticleRequest struct {
	URL string `json:"url"`
}

// ExtractArticleResponse is the content the server fetched for a client.
//
// Text is the extractor output before HTML entity decoding, normalization,
// tokenization, and enrichment. The caller applies those steps locally, which
// keeps token offsets aligned with the text it finally stores.
type ExtractArticleResponse struct {
	CanonicalURL  string `json:"canonical_url"`
	Title         string `json:"title"`
	Author        string `json:"author"`
	SourceDomain  string `json:"source_domain"`
	Lang          string `json:"lang"`
	Text          string `json:"text"`
	SourceType    string `json:"source_type"`
	ContentFormat string `json:"content_format"`
}

// ReEnrichRequest is the POST /api/articles/:id/reenrich body. Mode selects a
// full re-translate (ReEnrichModeFull) or an incremental gap fill
// (ReEnrichModeTopup).
type ReEnrichRequest struct {
	Mode string `json:"mode"`
}

// ── Vocabulary (word cache) ───────────────────────────────────────────────────
//
// See WORD-CACHE-ARCH.md: every word or phrase the reader taps for a translation
// is recorded. The event log is the truth; VocabEntry is the derived aggregate
// the UI and the reader overlay read.

// Lookup kinds.
const (
	LookupKindWord   = "word"
	LookupKindPhrase = "phrase"
)

// Lookup sources — how the term entered the vocabulary.
const (
	// LookupSourceTap is the passive capture of WORD-CACHE-ARCH.md §5: the user
	// tapped a word the enrichment had already annotated and saw its
	// translation. It is what an empty Source means, so events written before
	// manual saving existed keep their meaning.
	LookupSourceTap = "tap"
	// LookupSourceManual is an explicit save from the reader's action menu: the
	// user picked a word or phrase the LLM never annotated. Its translation is
	// fetched on demand (POST /api/translate) rather than read off the article.
	LookupSourceManual = "manual"
)

// LookupSources is the set of valid LookupEvent.Source values.
var LookupSources = []string{LookupSourceTap, LookupSourceManual}

// LookupEvent is one recorded translation lookup: the user tapped a word or
// phrase in the reader and saw its translation. Events are append-only and
// deduplicated by (ArticleID, Kind, SpanStart) — one event per distinct
// position — so re-tapping the same word never inflates the counter.
type LookupEvent struct {
	ID           string `json:"id"`
	EntryKey     string `json:"entry_key"`
	Kind         string `json:"kind"`
	ArticleID    string `json:"article_id"`
	ArticleTitle string `json:"article_title"`
	SpanStart    int    `json:"span_start"`
	SpanEnd      int    `json:"span_end"`
	Surface      string `json:"surface"`
	Lemma        string `json:"lemma"`
	Translation  string `json:"translation"`
	CEFRLevel    string `json:"cefr_level,omitempty"`
	PhraseType   string `json:"phrase_type,omitempty"`
	Context      string `json:"context"`
	// Source is LookupSourceTap (passive capture) or LookupSourceManual (saved
	// deliberately from the reader's action menu). Empty is read as tap.
	Source     string    `json:"source,omitempty"`
	OccurredAt time.Time `json:"occurred_at"`
}

// VocabEntry is the aggregate of every LookupEvent sharing an EntryKey — the row
// the /words screen renders and the reader overlay matches against. It is
// derived state: the store recomputes it from lookup_events whenever events
// land. DeletedAt is a tombstone (the entry rides the delta sync so other
// devices learn about the removal).
type VocabEntry struct {
	EntryKey   string `json:"entry_key"`
	Kind       string `json:"kind"`
	Lemma      string `json:"lemma"`
	TargetLang string `json:"target_lang"`
	// SurfaceForms are the normalized inflections observed for this entry, most
	// recent first (capped at MaxSurfaceForms). Matching is by lemma; these are
	// the out-of-vocabulary fallback and the "seen as" display.
	SurfaceForms       []string  `json:"surface_forms"`
	Count              int       `json:"count"`
	FirstSeen          time.Time `json:"first_seen"`
	LastSeen           time.Time `json:"last_seen"`
	LatestTranslation  string    `json:"latest_translation"`
	LatestCEFRLevel    string    `json:"latest_cefr_level,omitempty"`
	LatestPhraseType   string    `json:"latest_phrase_type,omitempty"`
	LatestContext      string    `json:"latest_context"`
	LatestArticleID    string    `json:"latest_article_id"`
	LatestArticleTitle string    `json:"latest_article_title"`
	// LatestSource mirrors the newest event's Source, so /words can tell a word
	// that collected itself from one the user saved deliberately.
	LatestSource string    `json:"latest_source,omitempty"`
	DeletedAt    time.Time `json:"deleted_at,omitzero"`
	UpdatedAt    time.Time `json:"updated_at"`
}

// MaxSurfaceForms caps how many observed inflections an aggregate retains, most
// recent first. It bounds the row size that rides the /api/config delta.
const MaxSurfaceForms = 10

// MaxLookupBatch is the largest number of events POST /api/lookups accepts in
// one request. Larger batches are rejected rather than truncated.
const MaxLookupBatch = 200

// SaveLookupsRequest is the POST /api/lookups body.
type SaveLookupsRequest struct {
	Events []LookupEvent `json:"events"`
}

// SaveLookupsResponse reports how many events actually landed — duplicates (by
// id or by position) are silently ignored, so Accepted may be below len(Events).
type SaveLookupsResponse struct {
	Accepted int `json:"accepted"`
}

// Length caps for a translate request. Text and Lemma bound a term; Context is
// the covering sentence, which the client already truncates to 300 characters.
const (
	MaxTranslateTextLen    = 200
	MaxTranslateContextLen = 500
)

// TranslateRequest is the POST /api/translate body: one word or phrase the user
// saved from the reader, with the sentence it appeared in. The target language,
// CEFR level and prompt all come from Settings — the client sends only what it
// cannot know.
type TranslateRequest struct {
	// Kind is LookupKindWord or LookupKindPhrase. It selects what the model is
	// asked for: a CEFR level for a word, a phrase type for a phrase.
	Kind string `json:"kind"`
	// Text is the surface form exactly as it appears in the article.
	Text string `json:"text"`
	// Lemma is the dictionary form the client derived from the token lemmas.
	// Empty is acceptable; the model then works from Text alone.
	Lemma string `json:"lemma"`
	// Context is the covering sentence, so the translation matches the sense the
	// word carries HERE rather than its most common one. May be empty.
	Context string `json:"context"`
}

// TranslateResponse is the on-demand translation of one saved term. It carries
// exactly the fields a LookupEvent needs, so the client can fill in the event it
// queued and post it unchanged.
type TranslateResponse struct {
	Translation string `json:"translation"`
	// CEFRLevel is set for words only, and only when the model returns a valid
	// level (see CEFRLevels).
	CEFRLevel string `json:"cefr_level,omitempty"`
	// PhraseType is set for phrases only, and only when the model returns a
	// valid type (see PhraseTypes).
	PhraseType string `json:"phrase_type,omitempty"`
}

// Public-page TTL bounds for Settings.PublicPageTTLHours. 0 is accepted
// separately and means "no expiry"; a non-zero value must fall within these
// bounds. The upper bound is one year — long enough for any sharing purpose,
// short enough that a forgotten link does not live forever by accident.
const (
	MinPublicPageTTLHours = 1
	MaxPublicPageTTLHours = 8760
)

// DefaultPublicPageTTLHours is the seeded value for Settings.PublicPageTTLHours
// (three days). Must match the DEFAULT in migration 00024.
const DefaultPublicPageTTLHours = 72

// Accepted lengths for the publication metadata submitted with a publish
// request. They bound what ends up in the page's <title> and og:description.
const (
	MaxPublicationTitleLen       = 300
	MaxPublicationDescriptionLen = 1000
)

// Publication is a share link for one article: an unguessable token, the Open
// Graph metadata stamped into the generated page, and the moment the link stops
// working. The rendered page lives on disk as <token>.html; this record is the
// gate that decides whether it may still be served.
type Publication struct {
	// Token is the URL path segment that grants access. It is the whole secret.
	Token string `json:"token"`
	// URL is the absolute public link, assembled by the API from the request
	// origin. It is not persisted.
	URL         string    `json:"url,omitempty"`
	ArticleID   string    `json:"article_id"`
	Title       string    `json:"title"`
	Description string    `json:"description"`
	PublishedAt time.Time `json:"published_at"`
	// ExpiresAt is when the link stops working. Zero means it never expires
	// (published while Settings.PublicPageTTLHours was 0).
	ExpiresAt time.Time `json:"expires_at,omitzero"`
}

// Expired reports whether the publication's TTL has elapsed as of now. A
// publication with no expiry never expires.
func (p Publication) Expired(now time.Time) bool {
	return !p.ExpiresAt.IsZero() && !now.Before(p.ExpiresAt)
}

// PublishRequest is the POST /api/articles/:id/publish body. Both fields are
// pre-filled client-side from the article (title, summary) and editable before
// publishing; an empty field falls back to the article's own value.
type PublishRequest struct {
	Title       string `json:"title"`
	Description string `json:"description"`
}

// DeleteVocabRequest is the POST /api/vocab/delete body. The key travels in the
// body rather than the path because it contains spaces and arbitrary
// punctuation (phrases), which percent-encoding into a path segment would turn
// into a needless escaping-bug surface.
type DeleteVocabRequest struct {
	EntryKey string `json:"entry_key"`
}
