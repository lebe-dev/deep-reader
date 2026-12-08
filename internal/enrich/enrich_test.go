package enrich_test

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"log/slog"
	"reflect"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"deep-reader/internal/config"
	"deep-reader/internal/enrich"
	"deep-reader/internal/llm"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
	"deep-reader/internal/tokenize"
	"deep-reader/internal/youtube"
)

// ---------------------------------------------------------------------------
// Fake store
// ---------------------------------------------------------------------------

type fakeStore struct {
	ports.Store
	// knownVocab is what ListKnownVocab returns: the user's collected
	// vocabulary that narrows the prompt and drives the post-filter (§9).
	knownVocab    []model.VocabEntry
	knownVocabErr error

	mu       sync.Mutex
	articles map[string]*model.Article
	// enrichments stores the last enrichment saved per article.
	enrichments map[string]model.Enrichment
	// settings is returned by GetSettings.
	settings model.Settings
	// failedCalls counts SetFailed invocations (terminal *_failed transitions).
	failedCalls map[string]int
	// rawResponses records the raw LLM response captured per article via SetFailed.
	rawResponses map[string]string
	// stages records the ordered sequence of progress-stage labels set per
	// article via SetProgressStage, so tests can assert the worker reported them.
	stages map[string][]string
}

func newFakeStore(articles ...*model.Article) *fakeStore {
	s := &fakeStore{
		articles:     make(map[string]*model.Article),
		enrichments:  make(map[string]model.Enrichment),
		failedCalls:  make(map[string]int),
		rawResponses: make(map[string]string),
		stages:       make(map[string][]string),
		settings: model.Settings{
			CEFRLevel:                model.CEFRA2,
			TargetLanguage:           model.DefaultTargetLanguage,
			LLMModel:                 "test-model",
			MinDifficultyToHighlight: model.CEFRB1,
		},
	}
	for _, a := range articles {
		cp := *a
		s.articles[a.ID] = &cp
	}
	return s
}

func (f *fakeStore) GetSettings(_ context.Context) (model.Settings, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.settings, nil
}

func (f *fakeStore) UpdateSettings(_ context.Context, _ model.SettingsPatch) (model.Settings, error) {
	return model.Settings{}, nil
}

func (f *fakeStore) ListLLMProviders(_ context.Context) ([]model.LLMProvider, error) {
	return nil, nil
}

func (f *fakeStore) GetActiveLLMProvider(_ context.Context) (model.LLMProvider, error) {
	return model.LLMProvider{}, ports.ErrNotFound
}

func (f *fakeStore) CreateLLMProvider(_ context.Context, p model.LLMProvider) (model.LLMProvider, error) {
	return p, nil
}

func (f *fakeStore) UpdateLLMProvider(_ context.Context, _ string, _ model.LLMProviderInput) (model.LLMProvider, error) {
	return model.LLMProvider{}, nil
}

func (f *fakeStore) DeleteLLMProvider(_ context.Context, _ string) error {
	return nil
}

func (f *fakeStore) SetActiveLLMProvider(_ context.Context, _ string) error {
	return nil
}

func (f *fakeStore) CreateArticle(_ context.Context, a *model.Article) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	cp := *a
	f.articles[a.ID] = &cp
	return nil
}

func (f *fakeStore) GetArticleByHash(_ context.Context, _ string) (*model.Article, error) {
	return nil, ports.ErrNotFound
}

func (f *fakeStore) ListArticleMeta(_ context.Context, _ time.Time) ([]model.ArticleMeta, error) {
	return nil, nil
}

func (f *fakeStore) GetArticle(_ context.Context, id string) (*model.Article, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return nil, ports.ErrNotFound
	}
	cp := *a
	return &cp, nil
}

func (f *fakeStore) GetArticlePayload(_ context.Context, id string) (*model.ArticlePayload, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return nil, ports.ErrNotFound
	}
	p := &model.ArticlePayload{
		ID:     a.ID,
		Status: a.Status,
		Title:  a.Title,
		Tokens: a.Tokens,
	}
	if e, ok := f.enrichments[id]; ok {
		ec := e
		p.Enrichment = &ec
	}
	return p, nil
}

func (f *fakeStore) DeleteArticle(_ context.Context, id string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if _, ok := f.articles[id]; !ok {
		return ports.ErrNotFound
	}
	delete(f.articles, id)
	return nil
}

func (f *fakeStore) SetStatus(_ context.Context, id, status, errMsg string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return ports.ErrNotFound
	}
	a.Status = status
	a.Error = errMsg
	delete(f.rawResponses, id)
	return nil
}

func (f *fakeStore) SetProgressStage(_ context.Context, id, stage string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if _, ok := f.articles[id]; !ok {
		return ports.ErrNotFound
	}
	f.stages[id] = append(f.stages[id], stage)
	return nil
}

func (f *fakeStore) SetFailed(_ context.Context, id, status, errMsg, raw string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.failedCalls[id]++
	a, ok := f.articles[id]
	if !ok {
		return ports.ErrNotFound
	}
	a.Status = status
	a.Error = errMsg
	f.rawResponses[id] = raw
	return nil
}

func (f *fakeStore) GetArticleRaw(_ context.Context, id string) (*model.ArticleRaw, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return nil, ports.ErrNotFound
	}
	return &model.ArticleRaw{ID: a.ID, Status: a.Status, Error: a.Error, Raw: f.rawResponses[id]}, nil
}

func (f *fakeStore) SaveContent(_ context.Context, id string, c ports.ContentUpdate) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return ports.ErrNotFound
	}
	a.SourceURL = c.SourceURL
	a.Title = c.Title
	a.Author = c.Author
	a.SourceDomain = c.SourceDomain
	a.Lang = c.Lang
	a.OriginalText = c.Text
	a.Tokens = c.Tokens
	a.SourceType = c.SourceType
	a.ContentFormat = c.ContentFormat
	a.Status = model.StatusFetched
	a.Error = ""
	return nil
}

func (f *fakeStore) SaveEnrichment(_ context.Context, id string, e model.Enrichment, enrichedAt time.Time, llmModel string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return ports.ErrNotFound
	}
	a.Status = model.StatusEnriched
	a.EnrichedAt = enrichedAt
	// Mirror the store: keep the prior model when an empty model is passed.
	if llmModel != "" {
		a.LLMModel = llmModel
	}
	f.enrichments[id] = e
	return nil
}

func (f *fakeStore) SaveEnrichmentProgress(_ context.Context, id string, e model.Enrichment) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return ports.ErrNotFound
	}
	// Keep status unchanged (enriching) — only the enrichment blob is updated.
	_ = a
	f.enrichments[id] = e
	return nil
}

func (f *fakeStore) SaveSummary(_ context.Context, id, summary string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return ports.ErrNotFound
	}
	a.Summary = summary
	return nil
}

func (f *fakeStore) ListWork(_ context.Context, limit int) ([]model.Article, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	var out []model.Article
	for _, a := range f.articles {
		switch a.Status {
		case model.StatusQueued, model.StatusFetching, model.StatusFetched, model.StatusEnriching, model.StatusTopupQueued:
			out = append(out, *a)
			if len(out) >= limit {
				return out, nil
			}
		}
	}
	return out, nil
}

func (f *fakeStore) UpsertProgress(_ context.Context, _ model.Progress) (bool, error) {
	return true, nil
}

func (f *fakeStore) ListProgress(_ context.Context, _ time.Time) ([]model.Progress, error) {
	return nil, nil
}
func (f *fakeStore) UpsertThreadCollapse(_ context.Context, _ model.ThreadCollapse) (bool, error) {
	return false, nil
}
func (f *fakeStore) ListThreadCollapse(_ context.Context, _ time.Time) ([]model.ThreadCollapse, error) {
	return nil, nil
}
func (f *fakeStore) GetArticleChat(_ context.Context, id string) (model.ArticleChat, error) {
	return model.ArticleChat{ArticleID: id, Messages: []model.ChatMessage{}}, nil
}
func (f *fakeStore) AppendArticleChat(_ context.Context, id string, msgs ...model.ChatMessage) (model.ArticleChat, error) {
	return model.ArticleChat{ArticleID: id, Messages: msgs}, nil
}
func (f *fakeStore) UpsertArticleChat(_ context.Context, _ model.ArticleChat) (bool, error) {
	return false, nil
}
func (f *fakeStore) ListArticleChats(_ context.Context, _ time.Time) ([]model.ArticleChat, error) {
	return nil, nil
}

func (f *fakeStore) RequeueForVersion(_ context.Context, id string, enrichmentVersion int) (string, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return "", ports.ErrNotFound
	}
	status := model.StatusQueued
	if a.OriginalText != "" {
		status = model.StatusFetched
	}
	a.Status = status
	a.EnrichmentVersion = enrichmentVersion
	return status, nil
}

func (f *fakeStore) RetryArticle(_ context.Context, id string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return ports.ErrNotFound
	}
	if a.Status == model.StatusEnrichFailed {
		a.Status = model.StatusFetched
	} else {
		a.Status = model.StatusQueued
	}
	a.Error = ""
	return nil
}

func (f *fakeStore) ReEnrich(_ context.Context, id, mode string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return ports.ErrNotFound
	}
	if mode == "topup" {
		a.Status = model.StatusTopupQueued
	} else {
		a.Status = model.StatusFetched
	}
	a.Error = ""
	return nil
}

func (f *fakeStore) SetPinned(_ context.Context, id string, pinned bool) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	a, ok := f.articles[id]
	if !ok {
		return ports.ErrNotFound
	}
	a.Pinned = pinned
	return nil
}

func (f *fakeStore) MarkdownUnitsUsedToday(_ context.Context) (int, error) { return 0, nil }
func (f *fakeStore) TryConsumeMarkdownUnits(_ context.Context, _, _ int) (bool, int, error) {
	return true, 0, nil
}
func (f *fakeStore) RefundMarkdownUnits(_ context.Context, _ int) error { return nil }

func (f *fakeStore) ImportArticle(_ context.Context, imp ports.ArticleImport) (model.ArticleMeta, bool, error) {
	return model.ArticleMeta{
		ID:         imp.Article.ID,
		SourceURL:  imp.Article.SourceURL,
		Title:      imp.Article.Title,
		Status:     imp.Article.Status,
		TokenCount: len(imp.Article.Tokens),
	}, true, nil
}

func (f *fakeStore) ReplacePublication(context.Context, model.Publication) (string, error) {
	return "", nil
}

func (f *fakeStore) GetPublication(context.Context, string) (model.Publication, error) {
	return model.Publication{}, ports.ErrNotFound
}

func (f *fakeStore) GetPublicationByArticle(context.Context, string) (model.Publication, error) {
	return model.Publication{}, ports.ErrNotFound
}

func (f *fakeStore) DeletePublicationByArticle(context.Context, string) (string, error) {
	return "", ports.ErrNotFound
}

func (f *fakeStore) PruneExpiredPublications(context.Context, time.Time) ([]string, error) {
	return nil, nil
}

func (f *fakeStore) ListPublicationTokens(context.Context) ([]string, error) { return nil, nil }

func (f *fakeStore) IsInitialized(_ context.Context) (bool, error)   { return true, nil }
func (f *fakeStore) CreateUser(_ context.Context, _, _ string) error { return nil }
func (f *fakeStore) GetUser(_ context.Context) (*model.User, error)  { return nil, ports.ErrNotFound }
func (f *fakeStore) CreateSession(_ context.Context, _ string, _ time.Time) error {
	return nil
}
func (f *fakeStore) SessionExists(_ context.Context, _ string) (bool, error) { return false, nil }
func (f *fakeStore) DeleteSession(_ context.Context, _ string) error         { return nil }

// Passkeys are irrelevant to this package; the stubs only satisfy ports.Store.
func (f *fakeStore) CreatePasskey(context.Context, ports.Passkey) (ports.Passkey, error) {
	return ports.Passkey{}, nil
}
func (f *fakeStore) ListPasskeys(context.Context) ([]ports.Passkey, error) { return nil, nil }
func (f *fakeStore) GetPasskeyByCredentialID(context.Context, []byte) (ports.Passkey, error) {
	return ports.Passkey{}, ports.ErrNotFound
}
func (f *fakeStore) TouchPasskey(context.Context, string, []byte, time.Time) error { return nil }
func (f *fakeStore) RenamePasskey(context.Context, string, string) error           { return nil }
func (f *fakeStore) DeletePasskey(context.Context, string) error                   { return nil }

func (f *fakeStore) CreateAPIToken(context.Context, model.APIToken) error { return nil }
func (f *fakeStore) ListAPITokens(context.Context) ([]model.APITokenView, error) {
	return nil, nil
}
func (f *fakeStore) GetAPITokenByPublicID(context.Context, string) (*model.APIToken, error) {
	return nil, ports.ErrNotFound
}
func (f *fakeStore) UpdateAPIToken(context.Context, string, *string, *model.APITokenScope, time.Time) (*model.APITokenView, error) {
	return nil, ports.ErrNotFound
}
func (f *fakeStore) DeleteAPIToken(context.Context, string) error                   { return nil }
func (f *fakeStore) TouchAPITokenLastUsed(context.Context, string, time.Time) error { return nil }

// status is a helper for tests to read article status without the mutex.
func (f *fakeStore) status(id string) string {
	f.mu.Lock()
	defer f.mu.Unlock()
	if a, ok := f.articles[id]; ok {
		return a.Status
	}
	return ""
}

// errMsg is a helper for tests to read the stored error message.
func (f *fakeStore) errMsg(id string) string {
	f.mu.Lock()
	defer f.mu.Unlock()
	if a, ok := f.articles[id]; ok {
		return a.Error
	}
	return ""
}

// savedEnrichment returns the enrichment last saved for id, or false if none.
func (f *fakeStore) savedEnrichment(id string) (model.Enrichment, bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	e, ok := f.enrichments[id]
	return e, ok
}

// exists reports whether the article id is still present.
func (f *fakeStore) exists(id string) bool {
	f.mu.Lock()
	defer f.mu.Unlock()
	_, ok := f.articles[id]
	return ok
}

// failedCount returns how many times a *_failed status was set for id.
func (f *fakeStore) failedCount(id string) int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.failedCalls[id]
}

// rawResponse returns the raw LLM response captured for id via SetFailed.
func (f *fakeStore) rawResponse(id string) string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.rawResponses[id]
}

// stageList returns a copy of the ordered progress-stage labels recorded for id
// via SetProgressStage.
func (f *fakeStore) stageList(id string) []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]string(nil), f.stages[id]...)
}

// originalText returns the stored original text for id.
func (f *fakeStore) originalText(id string) string {
	f.mu.Lock()
	defer f.mu.Unlock()
	if a, ok := f.articles[id]; ok {
		return a.OriginalText
	}
	return ""
}

// contentKind is a helper for tests to read the stored source type and content
// format the fetch stage stamped on an article.
func (f *fakeStore) contentKind(id string) (sourceType, format string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if a, ok := f.articles[id]; ok {
		return a.SourceType, a.ContentFormat
	}
	return "", ""
}

// ---------------------------------------------------------------------------
// Fake extractor
// ---------------------------------------------------------------------------

// fakeExtractor is a configurable fake of ports.Extractor. The zero value
// returns a canned two-token result; set result or err to override. It records
// the number of Extract calls.
type fakeExtractor struct {
	mu     sync.Mutex
	calls  int
	result *ports.ExtractResult
	err    error
}

func (f *fakeExtractor) Extract(_ context.Context, rawURL string) (*ports.ExtractResult, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.calls++
	if f.err != nil {
		return nil, f.err
	}
	if f.result != nil {
		return f.result, nil
	}
	return &ports.ExtractResult{
		CanonicalURL: rawURL,
		Title:        "Test Article",
		Author:       "Author",
		Domain:       "example.com",
		Lang:         "en",
		Text:         "Hello world",
	}, nil
}

func (f *fakeExtractor) callCount() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.calls
}

// ---------------------------------------------------------------------------
// Fake LLM client
// ---------------------------------------------------------------------------

// fakeError implements the retryable error interface mirroring llm.APIError.
type fakeError struct {
	msg       string
	retryable bool
}

func (e *fakeError) Error() string   { return e.msg }
func (e *fakeError) Retryable() bool { return e.retryable }

// fakeLLM is a configurable fake that can inject errors a fixed number of
// times before returning a success result.
type fakeLLM struct {
	mu sync.Mutex
	// callCount tracks the number of Enrich invocations.
	callCount int
	// failN is the number of leading calls that should fail with failErr.
	failN   int
	failErr error
	// result is what to return on success.
	result *model.Enrichment
	// onEnrich, if set, runs at the start of each Enrich call. Used by tests to
	// inject side effects (e.g. deleting the article mid-enrichment).
	onEnrich func()
	// spanResult is returned by EnrichSpans on success; when nil, result is used.
	spanResult *model.Enrichment
	// spanCalls counts EnrichSpans invocations and lastSpans captures the most
	// recent spans argument.
	spanCalls int
	lastSpans []model.Span
	// summaryCalls counts Summarize invocations; summaryErr, when set, makes
	// Summarize fail.
	summaryCalls int
	summaryErr   error
	// normalizeCalls counts Normalize invocations. normalizeFunc, when set,
	// transforms the input text (simulating boilerplate removal); normalizeErr,
	// when set, makes Normalize fail.
	normalizeCalls int
	normalizeFunc  func(string) string
	normalizeErr   error
	// spanFunc, when set, computes the EnrichSpans result from the requested
	// spans (used by the step-wise multi-chunk test).
	spanFunc func([]model.Span) *model.Enrichment
	// enrichDelay, when set, makes each EnrichSpans call sleep before touching
	// the fake's state — outside the mutex, so concurrent callers overlap the
	// way real slow LLM calls do (used by the worker-claim test).
	enrichDelay time.Duration
	// lastOpts records the options of the most recent call, so tests can assert
	// what known-term list the prompt carried (WORD-CACHE-ARCH.md §9.2).
	lastOpts ports.EnrichOptions
}

func (f *fakeLLM) EnrichSpans(_ context.Context, _ *model.Article, _ model.Settings, opts ports.EnrichOptions, spans []model.Span) (*model.Enrichment, ports.Usage, error) {
	if f.enrichDelay > 0 {
		time.Sleep(f.enrichDelay)
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	f.callCount++
	f.spanCalls++
	f.lastSpans = spans
	f.lastOpts = opts
	if f.onEnrich != nil {
		f.onEnrich()
	}
	if f.callCount <= f.failN {
		return nil, ports.Usage{}, f.failErr
	}
	if f.spanFunc != nil {
		return f.spanFunc(spans), ports.Usage{PromptTokens: 5, CompletionTokens: 5, TotalTokens: 10}, nil
	}
	res := f.spanResult
	if res == nil {
		res = f.result
	}
	return res, ports.Usage{PromptTokens: 5, CompletionTokens: 5, TotalTokens: 10}, nil
}

// spanCallCount returns how many times EnrichSpans was invoked.
func (f *fakeLLM) spanCallCount() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.spanCalls
}

func (f *fakeLLM) Enrich(_ context.Context, _ *model.Article, _ model.Settings, opts ports.EnrichOptions) (*model.Enrichment, ports.Usage, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.callCount++
	f.lastOpts = opts
	if f.onEnrich != nil {
		f.onEnrich()
	}
	if f.callCount <= f.failN {
		return nil, ports.Usage{}, f.failErr
	}
	return f.result, ports.Usage{
		PromptTokens:     10,
		CompletionTokens: 20,
		TotalTokens:      30,
	}, nil
}

func (f *fakeLLM) calls() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.callCount
}

// Summarize is a no-op fake: it returns a fixed summary without touching
// callCount/failN, so the per-chunk EnrichSpans failure injection is unaffected.
// Tests that need summary failures can override summaryErr.
func (f *fakeLLM) Summarize(_ context.Context, _ *model.Article, _ model.Settings) (string, ports.Usage, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.summaryCalls++
	if f.summaryErr != nil {
		return "", ports.Usage{}, f.summaryErr
	}
	return "test summary", ports.Usage{PromptTokens: 3, CompletionTokens: 3, TotalTokens: 6}, nil
}

// Translate satisfies ports.LLMClient. The enrichment pool never calls it (the
// on-demand term translation is driven straight from the API layer), so the
// fake answers with a fixed stub rather than growing another knob.
func (f *fakeLLM) Translate(_ context.Context, req model.TranslateRequest, _ model.Settings) (model.TranslateResponse, ports.Usage, error) {
	return model.TranslateResponse{Translation: "перевод " + req.Text}, ports.Usage{}, nil
}

func (f *fakeLLM) StartChatStream(_ context.Context, _ ports.ChatInput, _ model.Settings) (ports.ChatStream, error) {
	return nil, errors.New("not used")
}

// Normalize is a configurable fake for the fetch-stage normalization step. By
// default it is a pass-through (returns the text unchanged) so existing fetch
// tests tokenize the same content. Tests can inject a transform via
// normalizeFunc or an error via normalizeErr; it never touches callCount/failN.
func (f *fakeLLM) Normalize(_ context.Context, _ string, text string, _ model.Settings) (string, ports.Usage, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.normalizeCalls++
	if f.normalizeErr != nil {
		return "", ports.Usage{}, f.normalizeErr
	}
	if f.normalizeFunc != nil {
		text = f.normalizeFunc(text)
	}
	return text, ports.Usage{PromptTokens: 2, CompletionTokens: 2, TotalTokens: 4}, nil
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

func testCfg(maxConcurrent, maxRetries int) *config.Config {
	return &config.Config{
		HTTPPort:           8080,
		DatabasePath:       "/tmp/test.db",
		LLMAPIBaseURL:      "http://localhost",
		LLMAPIKey:          "key",
		LLMModel:           "test",
		LLMMaxConcurrent:   maxConcurrent,
		LLMRequestTimeout:  5 * time.Second,
		LLMMaxRetries:      maxRetries,
		LLMChunkTokens:     500,
		ReadabilityTimeout: 10 * time.Second,
		EnrichmentVersion:  1,
		LogLevel:           "info",
		LogFormat:          "json",
	}
}

// wordTokens builds n identical "word" tokens with consistent byte offsets.
func wordTokens(n int) []model.Token {
	tokens := make([]model.Token, n)
	for i := range tokens {
		tokens[i] = model.Token{Index: i, Text: "word", Start: i * 5, End: i*5 + 4}
	}
	return tokens
}

// tokensFromWords builds word tokens from the given words with sequential byte
// offsets (one separating space between consecutive tokens).
func tokensFromWords(words ...string) []model.Token {
	tokens := make([]model.Token, len(words))
	off := 0
	for i, w := range words {
		tokens[i] = model.Token{Index: i, Text: w, Start: off, End: off + len(w)}
		off += len(w) + 1
	}
	return tokens
}

func makeArticle(id string, tokenCount int) *model.Article {
	return &model.Article{
		ID:     id,
		Title:  "Test Article",
		Status: model.StatusFetched,
		Tokens: wordTokens(tokenCount),
	}
}

// goodEnrichment returns a valid enrichment for an article with tokenCount >= 2.
func goodEnrichment(tokenCount int) *model.Enrichment {
	if tokenCount < 2 {
		tokenCount = 2
	}
	return &model.Enrichment{
		DifficultWords: []model.DifficultWord{
			{TokenIndex: 0, Lemma: "word", Translation: "слово", CEFRLevel: model.CEFRB2},
		},
		Phrases: []model.Phrase{
			{
				StartIndex:  0,
				EndIndex:    tokenCount - 1,
				Type:        model.PhraseTypeIdiom,
				Text:        strings.TrimSpace(strings.Repeat("word ", tokenCount)),
				Translation: "фраза",
			},
		},
		Sentences: []model.Sentence{
			{StartIndex: 0, EndIndex: tokenCount - 1, Translation: "предложение"},
		},
		Glossary: []model.GlossaryItem{
			{Term: "term", Definition: "definition"},
		},
	}
}

// goodEnrichmentNoPhrase returns a valid enrichment without phrases — used by
// fetch-stage tests whose tokens come from the real tokenizer (so a canned
// phrase text would not match the fetched words and fail validation).
func goodEnrichmentNoPhrase(tokenCount int) *model.Enrichment {
	if tokenCount < 2 {
		tokenCount = 2
	}
	return &model.Enrichment{
		DifficultWords: []model.DifficultWord{
			{TokenIndex: 0, Lemma: "word", Translation: "слово", CEFRLevel: model.CEFRB2},
		},
		Sentences: []model.Sentence{
			{StartIndex: 0, EndIndex: tokenCount - 1, Translation: "предложение"},
		},
		Glossary: []model.GlossaryItem{
			{Term: "term", Definition: "definition"},
		},
	}
}

// runPool starts the pool, calls notify, and waits until either the condition
// fn is true or a timeout is reached. Returns whether fn was satisfied.
func runPool(t *testing.T, pool *enrich.Pool, deadline time.Duration, fn func() bool) bool {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	poolDone := make(chan struct{})
	go func() {
		defer close(poolDone)
		pool.Start(ctx)
	}()

	// Poll until condition is met or deadline is reached.
	dl := time.Now().Add(deadline)
	for time.Now().Before(dl) {
		if fn() {
			cancel()
			<-poolDone
			return true
		}
		time.Sleep(5 * time.Millisecond)
	}
	cancel()
	<-poolDone
	return fn()
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

// TestSuccess verifies that a pending article is enriched and saved correctly.
func TestSuccess(t *testing.T) {
	article := makeArticle("article-1", 5)
	st := newFakeStore(article)
	llm := &fakeLLM{
		result: goodEnrichment(5),
	}
	pool := enrich.NewPool(testCfg(1, 3), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-1") == model.StatusEnriched
	})

	if !ok {
		t.Fatalf("expected status=enriched, got %q", st.status("article-1"))
	}
	e, saved := st.savedEnrichment("article-1")
	if !saved {
		t.Fatal("expected enrichment to be saved")
	}
	if len(e.DifficultWords) != 1 {
		t.Errorf("expected 1 difficult word, got %d", len(e.DifficultWords))
	}
	if len(e.Sentences) != 1 {
		t.Errorf("expected 1 sentence, got %d", len(e.Sentences))
	}
}

// TestProgressStagesReported verifies the worker reports the translation
// progress stages as it enriches an article: a "Summarizing" step followed by
// "Translating (n/total)" labels that advance to a final done==total.
func TestProgressStagesReported(t *testing.T) {
	article := makeArticle("article-stages", 5)
	st := newFakeStore(article)
	llm := &fakeLLM{result: goodEnrichment(5)}
	pool := enrich.NewPool(testCfg(1, 3), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-stages") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched, got %q", st.status("article-stages"))
	}

	stages := st.stageList("article-stages")
	if len(stages) == 0 {
		t.Fatal("expected progress stages to be reported, got none")
	}

	var sawSummarizing, sawTranslating bool
	for _, s := range stages {
		if s == "Summarizing" {
			sawSummarizing = true
		}
		if strings.HasPrefix(s, "Translating (") {
			sawTranslating = true
		}
	}
	if !sawSummarizing {
		t.Errorf("expected a Summarizing stage, got %v", stages)
	}
	if !sawTranslating {
		t.Errorf("expected at least one Translating stage, got %v", stages)
	}

	// The final translation label must show every chunk done (done == total),
	// signalling completion rather than stopping partway.
	last := stages[len(stages)-1]
	var done, total int
	if _, err := fmt.Sscanf(last, "Translating (%d/%d)", &done, &total); err != nil {
		t.Fatalf("final stage %q is not a Translating label: %v", last, err)
	}
	if total == 0 || done != total {
		t.Errorf("final translation stage %q: want done==total>0", last)
	}
}

// TestTransientErrorRetriesThenSucceeds verifies that a transient error causes
// retries and the article ends up enriched on the final successful attempt.
func TestTransientErrorRetriesThenSucceeds(t *testing.T) {
	article := makeArticle("article-2", 3)
	st := newFakeStore(article)
	// Fail 2 times with a retryable error, then succeed.
	llm := &fakeLLM{
		failN:   2,
		failErr: &fakeError{msg: "rate limit", retryable: true},
		result:  goodEnrichment(3),
	}
	pool := enrich.NewPool(testCfg(1, 5), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 10*time.Second, func() bool {
		return st.status("article-2") == model.StatusEnriched
	})

	if !ok {
		t.Fatalf("expected status=enriched after transient retries, got %q", st.status("article-2"))
	}
	if llm.calls() < 3 {
		t.Errorf("expected at least 3 LLM calls (2 fails + 1 success), got %d", llm.calls())
	}
}

// TestPermanentErrorMarksFailed verifies that a non-retryable error causes the
// article to be marked as failed without exhausting retries.
func TestPermanentErrorMarksFailed(t *testing.T) {
	article := makeArticle("article-3", 3)
	st := newFakeStore(article)
	llm := &fakeLLM{
		failN:   100, // always fail
		failErr: &fakeError{msg: "bad request", retryable: false},
	}
	pool := enrich.NewPool(testCfg(1, 5), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-3") == model.StatusEnrichFailed
	})

	if !ok {
		t.Fatalf("expected status=failed, got %q", st.status("article-3"))
	}
	if llm.calls() != 1 {
		t.Errorf("expected exactly 1 LLM call for permanent error, got %d", llm.calls())
	}
	if st.errMsg("article-3") == "" {
		t.Error("expected error message to be stored")
	}
}

// TestDecodeErrorPersistsRawResponse verifies that when the LLM call fails with
// an llm.DecodeError (the response could not be parsed), the article is marked
// enrich_failed and the raw model output is persisted for inspection.
func TestDecodeErrorPersistsRawResponse(t *testing.T) {
	article := makeArticle("article-raw", 3)
	st := newFakeStore(article)
	const raw = `{"sentences": [ {"start_index": 0, "end_` // truncated JSON
	client := &fakeLLM{
		failN:   100,
		failErr: &llm.DecodeError{Raw: raw, Err: errors.New("llm: unmarshal enrichment content: unexpected end of JSON input")},
	}
	pool := enrich.NewPool(testCfg(1, 5), st, &fakeExtractor{}, client, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-raw") == model.StatusEnrichFailed
	})
	if !ok {
		t.Fatalf("expected status=enrich_failed, got %q", st.status("article-raw"))
	}
	if got := st.rawResponse("article-raw"); got != raw {
		t.Errorf("raw response: got %q, want %q", got, raw)
	}
}

// TestExhaustedRetriesMarksFailed verifies that after LLMMaxRetries retryable
// errors the article ends up as failed.
func TestExhaustedRetriesMarksFailed(t *testing.T) {
	article := makeArticle("article-4", 3)
	st := newFakeStore(article)
	maxRetries := 2
	// Always fail with a retryable error — more failures than maxRetries.
	llm := &fakeLLM{
		failN:   maxRetries + 10,
		failErr: &fakeError{msg: "server error", retryable: true},
		result:  goodEnrichment(3),
	}
	pool := enrich.NewPool(testCfg(1, maxRetries), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 10*time.Second, func() bool {
		return st.status("article-4") == model.StatusEnrichFailed
	})

	if !ok {
		t.Fatalf("expected status=failed after exhausting retries, got %q", st.status("article-4"))
	}
	// Should have attempted maxRetries+1 total calls (initial + retries).
	if llm.calls() != maxRetries+1 {
		t.Errorf("expected %d LLM calls, got %d", maxRetries+1, llm.calls())
	}
}

// TestInvalidIndicesDropped verifies that an out-of-range difficult word is
// silently dropped (not retried-then-failed) while the valid annotations in the
// same chunk are kept and the article still completes. This is the tolerant
// behaviour that replaced the all-or-nothing validation gate: one bad entry no
// longer dooms the whole article.
func TestInvalidIndicesDropped(t *testing.T) {
	tokenCount := 3
	article := makeArticle("article-5", tokenCount)
	st := newFakeStore(article)

	// One valid difficult word + one out-of-range word + a valid sentence.
	llm := &fakeLLM{
		result: &model.Enrichment{
			DifficultWords: []model.DifficultWord{
				{TokenIndex: 0, Lemma: "word", Translation: "слово", CEFRLevel: model.CEFRB1},
				{TokenIndex: tokenCount + 5, Lemma: "x", Translation: "x", CEFRLevel: model.CEFRB1},
			},
			Sentences: []model.Sentence{
				{StartIndex: 0, EndIndex: tokenCount - 1, Translation: "предложение"},
			},
		},
	}
	pool := enrich.NewPool(testCfg(1, 2), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 10*time.Second, func() bool {
		return st.status("article-5") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched (bad entry dropped, not failed), got %q", st.status("article-5"))
	}
	e, saved := st.savedEnrichment("article-5")
	if !saved {
		t.Fatal("expected enrichment to be saved")
	}
	if len(e.DifficultWords) != 1 || e.DifficultWords[0].TokenIndex != 0 {
		t.Errorf("expected only the valid difficult word kept, got %+v", e.DifficultWords)
	}
}

// TestPhraseBoundsDropped verifies that a phrase with start_index > end_index is
// dropped while the article still completes.
func TestPhraseBoundsDropped(t *testing.T) {
	tokenCount := 5
	article := makeArticle("article-6", tokenCount)
	st := newFakeStore(article)

	llm := &fakeLLM{
		result: &model.Enrichment{
			Phrases: []model.Phrase{
				{StartIndex: 3, EndIndex: 1, Type: model.PhraseTypeIdiom, Translation: "x"},
			},
			Sentences: []model.Sentence{
				{StartIndex: 0, EndIndex: tokenCount - 1, Translation: "предложение"},
			},
		},
	}
	pool := enrich.NewPool(testCfg(1, 1), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 10*time.Second, func() bool {
		return st.status("article-6") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched for dropped start>end phrase, got %q", st.status("article-6"))
	}
	e, _ := st.savedEnrichment("article-6")
	if len(e.Phrases) != 0 {
		t.Errorf("expected inverted phrase dropped, got %+v", e.Phrases)
	}
}

// TestSentenceBoundsDropped verifies that a sentence with start_index > end_index
// is dropped. With no other valid sentence the chunk stays uncovered, but the
// article still leaves the queue as enriched (a later top-up can fill the gap).
func TestSentenceBoundsDropped(t *testing.T) {
	tokenCount := 4
	article := makeArticle("article-7", tokenCount)
	st := newFakeStore(article)

	llm := &fakeLLM{
		result: &model.Enrichment{
			Sentences: []model.Sentence{
				{StartIndex: 2, EndIndex: 0, Translation: "x"},
			},
		},
	}
	pool := enrich.NewPool(testCfg(1, 1), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 10*time.Second, func() bool {
		return st.status("article-7") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched for dropped sentence start>end, got %q", st.status("article-7"))
	}
	e, _ := st.savedEnrichment("article-7")
	if len(e.Sentences) != 0 {
		t.Errorf("expected inverted sentence dropped, got %+v", e.Sentences)
	}
}

// TestPhraseTextMismatchDropped verifies that a phrase whose echoed Text does
// not match the words actually spanned by [StartIndex, EndIndex] is dropped
// (an over-wide / drifted token range), so the reader never shows a Term tooltip
// spanning a whole clause — while the article still completes.
func TestPhraseTextMismatchDropped(t *testing.T) {
	article := makeArticle("article-phrasetext", 4) // tokens are all "word"
	st := newFakeStore(article)

	// Valid indices, non-empty translation — but Text claims a single term the
	// 4-token range does not spell.
	llm := &fakeLLM{
		result: &model.Enrichment{
			Phrases: []model.Phrase{
				{StartIndex: 0, EndIndex: 3, Type: model.PhraseTypeTerm, Text: "semaphore", Translation: "семафор"},
			},
			Sentences: []model.Sentence{
				{StartIndex: 0, EndIndex: 3, Translation: "предложение"},
			},
		},
	}
	pool := enrich.NewPool(testCfg(1, 1), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 10*time.Second, func() bool {
		return st.status("article-phrasetext") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched for dropped phrase text/range mismatch, got %q", st.status("article-phrasetext"))
	}
	e, _ := st.savedEnrichment("article-phrasetext")
	if len(e.Phrases) != 0 {
		t.Errorf("expected drifted phrase dropped, got %+v", e.Phrases)
	}
}

// TestArticleDeletedDuringEnrichment verifies the TOCTOU race where an article
// is deleted after the worker fetched it but before the enrichment is saved.
// SaveEnrichment then reports ErrNotFound; the worker must treat this as a
// benign condition: no retry, and no attempt to mark the (gone) article failed.
func TestArticleDeletedDuringEnrichment(t *testing.T) {
	article := makeArticle("article-deleted", 3)
	st := newFakeStore(article)
	llm := &fakeLLM{
		result: goodEnrichment(3),
		// Delete the article during the LLM call, so the subsequent
		// SaveEnrichment hits a missing parent row (FK / not found).
		onEnrich: func() { _ = st.DeleteArticle(context.Background(), "article-deleted") },
	}
	pool := enrich.NewPool(testCfg(1, 3), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return llm.calls() >= 1 && !st.exists("article-deleted")
	})
	if !ok {
		t.Fatal("expected the article to be processed once and gone")
	}

	// Give the worker a moment to finish processing the (now missing) article.
	time.Sleep(50 * time.Millisecond)

	// The LLM must have been called exactly once: a missing article is a
	// permanent condition, not a retryable one.
	if llm.calls() != 1 {
		t.Errorf("expected exactly 1 LLM call, got %d", llm.calls())
	}
	// A failed status must NOT be recorded for a deleted article (the in-flight
	// enriching flip may happen, but the missing article is a benign condition).
	if n := st.failedCount("article-deleted"); n != 0 {
		t.Errorf("expected no failed status for deleted article, got %d", n)
	}
	// No enrichment should have been persisted.
	if _, saved := st.savedEnrichment("article-deleted"); saved {
		t.Error("expected no enrichment saved for deleted article")
	}
}

// TestNotifyWakesWorker verifies that Notify() causes the worker to pick up a
// pending article that was added after Start.
func TestNotifyWakesWorker(t *testing.T) {
	// Start with an empty store.
	st := newFakeStore()
	llm := &fakeLLM{result: goodEnrichment(2)}
	pool := enrich.NewPool(testCfg(1, 3), st, &fakeExtractor{}, llm, nil)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	poolDone := make(chan struct{})
	go func() {
		defer close(poolDone)
		pool.Start(ctx)
	}()

	// Add an article after the pool is running and notify.
	time.Sleep(20 * time.Millisecond)
	article := makeArticle("article-notify", 2)
	if err := st.CreateArticle(ctx, article); err != nil {
		t.Fatalf("create article: %v", err)
	}
	pool.Notify()

	// Wait for enrichment.
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		if st.status("article-notify") == model.StatusEnriched {
			cancel()
			<-poolDone
			return
		}
		time.Sleep(5 * time.Millisecond)
	}
	cancel()
	<-poolDone
	if st.status("article-notify") != model.StatusEnriched {
		t.Fatalf("article was not enriched after Notify: status=%q", st.status("article-notify"))
	}
}

// TestContextCancellationStopsWorkers verifies that cancelling the context
// causes Start to return.
func TestContextCancellationStopsWorkers(t *testing.T) {
	st := newFakeStore()
	llm := &fakeLLM{result: goodEnrichment(2)}
	pool := enrich.NewPool(testCfg(2, 3), st, &fakeExtractor{}, llm, nil)

	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		defer close(done)
		pool.Start(ctx)
	}()

	cancel()
	select {
	case <-done:
		// good
	case <-time.After(2 * time.Second):
		t.Fatal("Start did not return after context cancellation")
	}
}

// TestNotifyIsNonBlocking verifies that calling Notify multiple times rapidly
// does not block.
func TestNotifyIsNonBlocking(t *testing.T) {
	st := newFakeStore()
	llm := &fakeLLM{result: goodEnrichment(2)}
	pool := enrich.NewPool(testCfg(1, 0), st, &fakeExtractor{}, llm, nil)

	// Should not block even with many calls.
	done := make(chan struct{})
	go func() {
		defer close(done)
		for i := 0; i < 1000; i++ {
			pool.Notify()
		}
	}()

	select {
	case <-done:
	case <-time.After(time.Second):
		t.Fatal("Notify blocked unexpectedly")
	}
}

// ---------------------------------------------------------------------------
// Unit tests for sanitizeEnrichment (drop invalid entries, keep valid ones).
// sanitizeEnrichment is the single accept/reject authority for LLM-produced
// annotations (validateEnrichment was deleted as dead code); these tests cover
// every reject predicate it used to enforce — OOB / negative index, start>end,
// empty translation, empty phrase text, and phrase-text/range drift.
// ---------------------------------------------------------------------------

// TestSanitizeEnrichmentDropsInvalidKeepsValid verifies that every invalid
// annotation kind is dropped while the valid ones in the same payload survive,
// and that glossary passes through untouched.
func TestSanitizeEnrichmentDropsInvalidKeepsValid(t *testing.T) {
	tokens := tokensFromWords("counting", "semaphores", "are", "useful")
	in := model.Enrichment{
		DifficultWords: []model.DifficultWord{
			{TokenIndex: 1, Lemma: "semaphore", Translation: "семафор", CEFRLevel: model.CEFRB2}, // valid
			{TokenIndex: 1, Lemma: "x", Translation: "  ", CEFRLevel: model.CEFRB2},              // empty translation
			{TokenIndex: 99, Lemma: "y", Translation: "y", CEFRLevel: model.CEFRB2},              // OOB
			{TokenIndex: -1, Lemma: "z", Translation: "z", CEFRLevel: model.CEFRB2},              // negative
		},
		Phrases: []model.Phrase{
			{StartIndex: 0, EndIndex: 1, Type: model.PhraseTypeTerm, Text: "counting semaphores", Translation: "счётный семафор"}, // valid
			{StartIndex: 0, EndIndex: 1, Type: model.PhraseTypeTerm, Text: "semaphore", Translation: "семафор"},                   // text mismatch
			{StartIndex: 3, EndIndex: 1, Type: model.PhraseTypeTerm, Text: "x", Translation: "x"},                                 // start>end
			{StartIndex: 0, EndIndex: 1, Type: model.PhraseTypeTerm, Text: "counting semaphores", Translation: " "},               // empty translation
			{StartIndex: 0, EndIndex: 1, Type: model.PhraseTypeTerm, Text: "  ", Translation: "счётный семафор"},                  // empty text
		},
		Sentences: []model.Sentence{
			{StartIndex: 0, EndIndex: 3, Translation: "Семафоры полезны"}, // valid
			{StartIndex: 2, EndIndex: 0, Translation: "x"},                // start>end
			{StartIndex: 0, EndIndex: 3, Translation: "   "},              // empty translation
			{StartIndex: 0, EndIndex: 99, Translation: "x"},               // OOB
		},
		Glossary: []model.GlossaryItem{{Term: "semaphore", Definition: "a sync primitive"}},
	}

	got := enrich.SanitizeEnrichment(in, tokens)

	if len(got.DifficultWords) != 1 || got.DifficultWords[0].TokenIndex != 1 || got.DifficultWords[0].Translation != "семафор" {
		t.Errorf("difficult words: want only the valid one, got %+v", got.DifficultWords)
	}
	if len(got.Phrases) != 2 || got.Phrases[0].Text != "counting semaphores" || got.Phrases[1].Text != "counting semaphores" {
		t.Errorf("phrases: want valid and backfilled phrases, got %+v", got.Phrases)
	}
	if len(got.Sentences) != 1 || got.Sentences[0].Translation != "Семафоры полезны" {
		t.Errorf("sentences: want only the valid one, got %+v", got.Sentences)
	}
	if len(got.Glossary) != 1 {
		t.Errorf("glossary should pass through unchanged, got %+v", got.Glossary)
	}
}

// TestSanitizeEnrichmentEchoedTranslation verifies that a word whose translation
// merely echoes the source is dropped, unless the glossary explains the term — in
// which case it is recovered with the glossary definition and marked as such.
func TestSanitizeEnrichmentEchoedTranslation(t *testing.T) {
	tokens := tokensFromWords("semaphore", "mutex", "useful")
	in := model.Enrichment{
		DifficultWords: []model.DifficultWord{
			{TokenIndex: 0, Lemma: "semaphore", Translation: "Semaphore", CEFRLevel: model.CEFRB2}, // echo, but in glossary
			{TokenIndex: 1, Lemma: "mutex", Translation: "mutex", CEFRLevel: model.CEFRB2},         // echo, not in glossary
			{TokenIndex: 2, Lemma: "useful", Translation: "полезный", CEFRLevel: model.CEFRB2},     // valid
		},
		Glossary: []model.GlossaryItem{{Term: "semaphore", Definition: "примитив синхронизации"}},
	}

	got := enrich.SanitizeEnrichment(in, tokens)

	if len(got.DifficultWords) != 2 {
		t.Fatalf("want 2 words (glossary-recovered + valid), got %+v", got.DifficultWords)
	}
	rec := got.DifficultWords[0]
	if rec.TokenIndex != 0 || rec.Translation != "примитив синхронизации" || rec.Source != model.TranslationSourceGlossary {
		t.Errorf("glossary recovery wrong: %+v", rec)
	}
	if got.DifficultWords[1].TokenIndex != 2 || got.DifficultWords[1].Source != "" {
		t.Errorf("valid word should pass through unmarked: %+v", got.DifficultWords[1])
	}
}

// TestSanitizeEnrichmentDoesNotMutateInput verifies sanitize returns fresh
// slices and leaves the caller's enrichment untouched.
func TestSanitizeEnrichmentDoesNotMutateInput(t *testing.T) {
	tokens := wordTokens(3)
	in := model.Enrichment{
		DifficultWords: []model.DifficultWord{
			{TokenIndex: 0, Lemma: "word", Translation: "слово", CEFRLevel: model.CEFRB2},
			{TokenIndex: 50, Lemma: "x", Translation: "x", CEFRLevel: model.CEFRB2},
		},
	}
	_ = enrich.SanitizeEnrichment(in, tokens)
	if len(in.DifficultWords) != 2 {
		t.Errorf("input was mutated: %+v", in.DifficultWords)
	}
}

func TestSanitizeEnrichmentRecoversChunkIndicesAndRanges(t *testing.T) {
	tokens := tokensFromWords("first", "chunk", "ends", "before", "that", "second", "chunk", "starts", "here")
	in := model.Enrichment{
		DifficultWords: []model.DifficultWord{{TokenIndex: 0, Lemma: "second", Translation: "второй"}},
		Phrases:        []model.Phrase{{StartIndex: 1, EndIndex: 1, Text: "second chunk", Translation: "второй фрагмент"}, {StartIndex: 2, EndIndex: 2, Translation: "начинается"}},
		Sentences:      []model.Sentence{{StartIndex: 0, EndIndex: 4, Translation: "Второй фрагмент начинается здесь"}},
	}
	got, report := enrich.SanitizeEnrichmentWithReport(in, tokens, []model.Span{{Start: 5, End: 8}}, nil, "ru")
	if report.RebasedChunkOffsets != 1 || report.RealignedPhrases != 1 || report.BackfilledPhraseTxt != 1 || report.ClampedSentenceEnds != 1 || report.InvalidDropped() != 0 {
		t.Fatalf("unexpected report: %+v", report)
	}
	if len(got.DifficultWords) != 1 || got.DifficultWords[0].TokenIndex != 5 || len(got.Phrases) != 2 || got.Phrases[0].StartIndex != 5 || got.Phrases[1].Text != "starts" || len(got.Sentences) != 1 || got.Sentences[0].EndIndex != 8 {
		t.Fatalf("unexpected recovered annotations: %+v", got)
	}
}

func TestSanitizeEnrichmentRealignsPhraseIntoSpan(t *testing.T) {
	tokens := tokensFromWords("before", "second", "chunk", "ends")
	in := model.Enrichment{Phrases: []model.Phrase{{StartIndex: 0, EndIndex: 1, Text: "second chunk", Translation: "второй фрагмент"}}}
	got, report := enrich.SanitizeEnrichmentWithReport(in, tokens, []model.Span{{Start: 1, End: 3}}, nil, "ru")
	if report.RealignedPhrases != 1 || report.InvalidDropped() != 0 || len(got.Phrases) != 1 || got.Phrases[0].StartIndex != 1 || got.Phrases[0].EndIndex != 2 {
		t.Fatalf("unexpected phrase recovery: %+v, %+v", got, report)
	}
}

func TestSanitizeEnrichmentReportsInvalidSeparately(t *testing.T) {
	tokens := tokensFromWords("first", "second", "third")
	in := model.Enrichment{DifficultWords: []model.DifficultWord{
		{TokenIndex: 1, Lemma: "second", Translation: "второй"},
		{TokenIndex: 2, Lemma: "third", Translation: " "},
	}}
	got, report := enrich.SanitizeEnrichmentWithReport(in, tokens, nil, nil, "ru")
	if len(got.DifficultWords) != 1 || report.EmptyTranslation != 1 || report.InvalidDropped() != 1 || report.KeptWords != 1 {
		t.Fatalf("unexpected sanitization: %+v, %+v", got, report)
	}
}

func TestSanitizeEnrichmentKnownFilteringIsNotInvalid(t *testing.T) {
	tokens := tokensFromWords("resilient", "matters")
	in := model.Enrichment{
		DifficultWords: []model.DifficultWord{{TokenIndex: 0, Lemma: "resilient", Translation: "устойчивый"}},
		Sentences:      []model.Sentence{{StartIndex: 0, EndIndex: 1, Translation: "Устойчивость важна"}},
	}
	got, report := enrich.SanitizeEnrichmentWithReport(in, tokens, nil, []model.VocabEntry{vocabWord("resilient", 3)}, "ru")
	if report.KnownWordsFiltered != 1 || report.InvalidDropped() != 0 || len(got.DifficultWords) != 0 || len(got.Sentences) != 1 {
		t.Fatalf("unexpected known-word filtering: %+v, %+v", got, report)
	}
}

func TestSanitizeDiagnosticsSeverity(t *testing.T) {
	tokens := tokensFromWords("first", "second")
	logOutput := func(e model.Enrichment) string {
		var output bytes.Buffer
		logger := slog.New(slog.NewTextHandler(&output, &slog.HandlerOptions{Level: slog.LevelInfo}))
		_, report := enrich.SanitizeEnrichmentWithReport(e, tokens, nil, nil, "ru")
		enrich.LogSanitizeReport(logger, report, len(tokens), len(e.Sentences))
		return output.String()
	}
	known := model.Enrichment{Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 1, Translation: "раз два"}}}
	if got := logOutput(known); got != "" {
		t.Fatalf("valid input logged diagnostic: %s", got)
	}
	partial := model.Enrichment{Sentences: known.Sentences, DifficultWords: []model.DifficultWord{{TokenIndex: 0, Translation: " "}}}
	if got := logOutput(partial); !strings.Contains(got, "level=INFO") || !strings.Contains(got, "empty_translation=1") {
		t.Fatalf("partial loss log: %s", got)
	}
	severe := model.Enrichment{Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 1, Translation: " "}}}
	if got := logOutput(severe); !strings.Contains(got, "level=WARN") || !strings.Contains(got, "kept_sentences=0") {
		t.Fatalf("severe loss log: %s", got)
	}
}

// ---------------------------------------------------------------------------
// Unit tests for expandSpansToSentences.
// ---------------------------------------------------------------------------

// TestExpandSpansToSentences verifies a mid-sentence gap is widened to the
// enclosing sentence boundaries.
func TestExpandSpansToSentences(t *testing.T) {
	// Three 3-word sentences (token indices 0-8).
	text := "one two three. four five six. seven eight nine."
	tokens := tokenize.Tokenize(text)

	// A gap covering the middle of the second sentence (tokens 4-4) must expand
	// to the whole second sentence (tokens 3-5).
	got := enrich.ExpandSpansToSentences(text, tokens, []model.Span{{Start: 4, End: 4}})
	want := []model.Span{{Start: 3, End: 5}}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("expand mid-sentence gap = %v, want %v", got, want)
	}
}

// TestExpandSpansToSentencesCoalesces verifies overlapping/adjacent expansions
// merge into a single span.
func TestExpandSpansToSentencesCoalesces(t *testing.T) {
	text := "one two three. four five six. seven eight nine."
	tokens := tokenize.Tokenize(text)

	// Two gaps in adjacent sentences expand to [0-2] and [3-5], which are
	// adjacent and must coalesce into [0-5].
	got := enrich.ExpandSpansToSentences(text, tokens, []model.Span{{Start: 1, End: 1}, {Start: 4, End: 4}})
	want := []model.Span{{Start: 0, End: 5}}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("expand+coalesce = %v, want %v", got, want)
	}
}

// TestExpandSpansToSentencesNoText verifies the guard: with no source text the
// spans are returned unchanged (boundaries cannot be detected).
func TestExpandSpansToSentencesNoText(t *testing.T) {
	tokens := wordTokens(5)
	in := []model.Span{{Start: 1, End: 2}}
	if got := enrich.ExpandSpansToSentences("", tokens, in); !reflect.DeepEqual(got, in) {
		t.Fatalf("no-text expand = %v, want %v unchanged", got, in)
	}
}

// BackoffDuration tests
func TestBackoffDurationGrowth(t *testing.T) {
	cases := []struct {
		attempt  int
		expected time.Duration
	}{
		{1, 2 * time.Second},
		{2, 4 * time.Second},
		{3, 8 * time.Second},
		{4, 16 * time.Second},
	}
	for _, tc := range cases {
		got := enrich.BackoffDuration(tc.attempt, 2*time.Second, 60*time.Second)
		if got != tc.expected {
			t.Errorf("attempt %d: expected %v, got %v", tc.attempt, tc.expected, got)
		}
	}
}

func TestBackoffDurationCap(t *testing.T) {
	cap := 10 * time.Second
	got := enrich.BackoffDuration(10, 2*time.Second, cap)
	if got != cap {
		t.Errorf("expected capped value %v, got %v", cap, got)
	}
}

// TestIsRetryable tests the retryable detection logic.
func TestIsRetryable(t *testing.T) {
	retryable := &fakeError{retryable: true}
	notRetryable := &fakeError{retryable: false}
	plain := errors.New("plain error")

	if !enrich.IsRetryable(retryable) {
		t.Error("expected retryable=true for fakeError{retryable:true}")
	}
	if enrich.IsRetryable(notRetryable) {
		t.Error("expected retryable=false for fakeError{retryable:false}")
	}
	if enrich.IsRetryable(plain) {
		t.Error("expected retryable=false for plain error")
	}
	if enrich.IsRetryable(nil) {
		t.Error("expected retryable=false for nil")
	}
}

// ---------------------------------------------------------------------------
// Fetch-stage tests
// ---------------------------------------------------------------------------

// queuedArticle returns an article in the queued state with a source URL but no
// content yet — the input to the fetch stage.
func queuedArticle(id, sourceURL string) *model.Article {
	return &model.Article{ID: id, SourceURL: sourceURL, Status: model.StatusQueued}
}

// TestFetchThenEnrich verifies the full pipeline: a queued article is fetched
// (content saved, status fetched) and then enriched (status enriched).
func TestFetchThenEnrich(t *testing.T) {
	st := newFakeStore(queuedArticle("article-fetch", "https://example.com/a"))
	ex := &fakeExtractor{}
	llm := &fakeLLM{result: goodEnrichmentNoPhrase(2)}
	pool := enrich.NewPool(testCfg(1, 3), st, ex, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-fetch") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched, got %q", st.status("article-fetch"))
	}
	if ex.callCount() != 1 {
		t.Errorf("extractor calls: got %d, want 1", ex.callCount())
	}
	if got := st.originalText("article-fetch"); got != "Hello world" {
		t.Errorf("original text: got %q, want %q", got, "Hello world")
	}
	if _, saved := st.savedEnrichment("article-fetch"); !saved {
		t.Error("expected enrichment to be saved")
	}
}

// TestFetchDecodesHTMLEntities verifies the fetch stage decodes HTML entities
// before tokenizing, keeping token byte offsets consistent with the stored text.
func TestFetchDecodesHTMLEntities(t *testing.T) {
	st := newFakeStore(queuedArticle("article-entities", "https://example.com/a"))
	ex := &fakeExtractor{result: &ports.ExtractResult{
		CanonicalURL: "https://example.com/a",
		Title:        "Let&rsquo;s talk &mdash; musings",
		Text:         "First &amp; foremost it&rsquo;s loaded.",
		Domain:       "example.com",
		Lang:         "en",
	}}
	llm := &fakeLLM{result: &model.Enrichment{}}
	pool := enrich.NewPool(testCfg(1, 3), st, ex, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-entities") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched, got %q", st.status("article-entities"))
	}
	want := "First & foremost it’s loaded."
	if got := st.originalText("article-entities"); got != want {
		t.Errorf("decoded text:\n got %q\nwant %q", got, want)
	}
}

// TestFetchNormalizesBeforeTokenizing verifies the fetch stage runs the LLM
// normalization pass on the extracted body — stripping leftover nav / chrome —
// and tokenizes the cleaned text, so the stored OriginalText is the normalized
// version. It also asserts Normalize was called exactly once.
func TestFetchNormalizesBeforeTokenizing(t *testing.T) {
	st := newFakeStore(queuedArticle("article-normalize", "https://example.com/a"))
	ex := &fakeExtractor{result: &ports.ExtractResult{
		CanonicalURL: "https://example.com/a",
		Title:        "Gemma model",
		Text:         "Skip to content\nThe model runs on any laptop with sixteen gigabytes of memory.\nMinimize to nav\nPrev story",
		Domain:       "example.com",
		Lang:         "en",
	}}
	const cleaned = "The model runs on any laptop with sixteen gigabytes of memory."
	llm := &fakeLLM{
		result: &model.Enrichment{},
		// Simulate the model returning only the article sentence.
		normalizeFunc: func(string) string { return cleaned },
	}
	pool := enrich.NewPool(testCfg(1, 3), st, ex, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-normalize") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched, got %q", st.status("article-normalize"))
	}
	if got := st.originalText("article-normalize"); got != cleaned {
		t.Errorf("normalized original text:\n got %q\nwant %q", got, cleaned)
	}
	if llm.normalizeCalls != 1 {
		t.Errorf("normalize calls: got %d, want 1", llm.normalizeCalls)
	}
}

// TestFetchNormalizeFailureKeepsOriginal verifies normalization is best-effort:
// when the LLM normalize call returns a non-retryable error, the fetch stage
// falls back to the unnormalized extracted text rather than failing the fetch.
func TestFetchNormalizeFailureKeepsOriginal(t *testing.T) {
	st := newFakeStore(queuedArticle("article-normfail", "https://example.com/a"))
	const raw = "Some article body here."
	ex := &fakeExtractor{result: &ports.ExtractResult{
		CanonicalURL: "https://example.com/a",
		Title:        "Title",
		Text:         raw,
		Domain:       "example.com",
		Lang:         "en",
	}}
	llm := &fakeLLM{
		result:       &model.Enrichment{},
		normalizeErr: &fakeError{msg: "normalize boom", retryable: false},
	}
	pool := enrich.NewPool(testCfg(1, 3), st, ex, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-normfail") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched, got %q", st.status("article-normfail"))
	}
	if got := st.originalText("article-normfail"); got != raw {
		t.Errorf("expected unnormalized text kept on normalize failure:\n got %q\nwant %q", got, raw)
	}
}

// TestFetchFailedMarksFetchFailed verifies a non-retryable extractor error marks
// the article fetch_failed and never calls the LLM.
func TestFetchFailedMarksFetchFailed(t *testing.T) {
	st := newFakeStore(queuedArticle("article-badfetch", "https://example.com/a"))
	ex := &fakeExtractor{err: &fakeError{msg: "blocked host", retryable: false}}
	llm := &fakeLLM{result: goodEnrichment(2)}
	pool := enrich.NewPool(testCfg(1, 5), st, ex, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-badfetch") == model.StatusFetchFailed
	})
	if !ok {
		t.Fatalf("expected status=fetch_failed, got %q", st.status("article-badfetch"))
	}
	if llm.calls() != 0 {
		t.Errorf("LLM must not be called when fetch fails: got %d calls", llm.calls())
	}
	if ex.callCount() != 1 {
		t.Errorf("extractor calls for permanent error: got %d, want 1", ex.callCount())
	}
	if st.errMsg("article-badfetch") == "" {
		t.Error("expected error message to be stored")
	}
}

func TestYouTubeUnconfiguredFailsFetchWithoutRetry(t *testing.T) {
	st := newFakeStore(queuedArticle("video-unconfigured", "https://youtu.be/dQw4w9WgXcQ"))
	ex := &fakeExtractor{err: youtube.ErrAudioNotConfigured}
	pool := enrich.NewPool(testCfg(1, 5), st, ex, &fakeLLM{}, nil)
	if !runPool(t, pool, 3*time.Second, func() bool { return st.status("video-unconfigured") == model.StatusFetchFailed }) {
		t.Fatal("fetch did not fail")
	}
	if ex.callCount() != 1 || !strings.Contains(st.errMsg("video-unconfigured"), "Audio settings") {
		t.Fatalf("calls=%d error=%q", ex.callCount(), st.errMsg("video-unconfigured"))
	}
}

type stageExtractor struct{}

func (stageExtractor) Extract(ctx context.Context, raw string) (*ports.ExtractResult, error) {
	ports.ReportProgress(ctx, "Transcribing (1/1)")
	return &ports.ExtractResult{CanonicalURL: raw, Title: "Video", Domain: "youtube.com", Lang: "en", Text: "spoken words", SourceType: model.SourceTypeAudio, ContentFormat: model.ContentFormatMarkdown}, nil
}

func TestFetchPersistsAudioProgressStage(t *testing.T) {
	st := newFakeStore(queuedArticle("video-stage", "https://youtu.be/dQw4w9WgXcQ"))
	pool := enrich.NewPool(testCfg(1, 0), st, stageExtractor{}, &fakeLLM{result: &model.Enrichment{}}, nil)
	if !runPool(t, pool, 3*time.Second, func() bool { return st.status("video-stage") == model.StatusEnriched }) {
		t.Fatal("video not enriched")
	}
	st.mu.Lock()
	defer st.mu.Unlock()
	if !slices.Contains(st.stages["video-stage"], "Transcribing (1/1)") {
		t.Fatalf("missing progress: %v", st.stages["video-stage"])
	}
}

// TestFetchContextCanceledNotMarkedFailed verifies graceful-shutdown handling in
// the fetch stage: when Extract returns context.Canceled (the worker's context
// was cancelled mid-call), the article must NOT be persisted as fetch_failed and
// SetFailed must never fire — otherwise a clean shutdown would manufacture false
// failures and Sentry noise. The article stays in its in-flight/queued state and
// is re-selected on the next boot.
func TestFetchContextCanceledNotMarkedFailed(t *testing.T) {
	st := newFakeStore(queuedArticle("article-fetchcancel", "https://example.com/a"))
	ex := &fakeExtractor{err: context.Canceled}
	llm := &fakeLLM{result: goodEnrichment(2)}
	pool := enrich.NewPool(testCfg(1, 5), st, ex, llm, nil)

	// Wait until the worker has run the extract at least once, then assert it
	// never recorded a failed status.
	runPool(t, pool, 2*time.Second, func() bool {
		return ex.callCount() >= 1
	})

	if n := st.failedCount("article-fetchcancel"); n != 0 {
		t.Errorf("context.Canceled must not mark fetch_failed, got %d SetFailed calls", n)
	}
	if got := st.status("article-fetchcancel"); got == model.StatusFetchFailed {
		t.Errorf("article must not be in fetch_failed after cancellation, got %q", got)
	}
	if llm.calls() != 0 {
		t.Errorf("LLM must not run after a cancelled fetch, got %d calls", llm.calls())
	}
}

// TestTopUpContextCanceledNotMarkedFailed verifies graceful-shutdown handling in
// the incremental (top-up) enrich stage: when EnrichSpans returns
// context.Canceled, the article must NOT be persisted as enrich_failed and
// SetFailed must never fire, so a clean shutdown leaves it topup-queued/enriching
// for the next boot rather than synthesising a failure.
func TestTopUpContextCanceledNotMarkedFailed(t *testing.T) {
	const id = "article-topupcancel"
	article := makeArticle(id, 6)
	article.Status = model.StatusTopupQueued
	st := newFakeStore(article)
	// Existing enrichment covers only [0,2]; tokens [3,5] are an uncovered gap, so
	// a top-up will issue an EnrichSpans call.
	st.enrichments[id] = model.Enrichment{
		DifficultWords: []model.DifficultWord{word(0)},
		Sentences:      []model.Sentence{sentence(0, 2)},
	}
	llm := &fakeLLM{
		failN:   100, // always fail
		failErr: context.Canceled,
	}
	pool := enrich.NewPool(testCfg(1, 5), st, &fakeExtractor{}, llm, nil)

	runPool(t, pool, 2*time.Second, func() bool {
		return llm.spanCallCount() >= 1
	})

	if n := st.failedCount(id); n != 0 {
		t.Errorf("context.Canceled must not mark enrich_failed, got %d SetFailed calls", n)
	}
	if got := st.status(id); got == model.StatusEnrichFailed {
		t.Errorf("article must not be in enrich_failed after cancellation, got %q", got)
	}
}

// TestDetectBotWall covers the bot-wall/captcha detector in isolation: a known
// signature in a short body is flagged, while real content and long bodies that
// merely mention a signature term are not.
func TestDetectBotWall(t *testing.T) {
	longArticle := strings.Repeat("word ", enrich.BotWallMaxWordsForTest()+10)

	cases := []struct {
		name   string
		result *ports.ExtractResult
		want   bool
	}{
		{
			name: "vercel security checkpoint",
			result: &ports.ExtractResult{
				Title: "Converted Content",
				Text:  "We're verifying your browser\nWebsite owner? Click here to fix\nVercel Security Checkpoint\nlhr1::1780563122",
			},
			want: true,
		},
		{
			name: "cloudflare just a moment",
			result: &ports.ExtractResult{
				Title: "Just a moment...",
				Text:  "Checking your browser before accessing the site.",
			},
			want: true,
		},
		{
			name:   "signature in title only",
			result: &ports.ExtractResult{Title: "Attention Required! | Cloudflare", Text: "Please wait."},
			want:   true,
		},
		{
			name:   "real article",
			result: &ports.ExtractResult{Title: "On AI safety", Text: "This essay argues that alignment is hard and important."},
			want:   false,
		},
		{
			name:   "youtube footer regression",
			result: &ports.ExtractResult{Title: "Converted Content", Text: "About Press Copyright Contact us Creators Advertise Developers YouTube, a Google company"},
			want:   true,
		},
		{
			name:   "long article mentioning cloudflare is not flagged",
			result: &ports.ExtractResult{Title: "How Cloudflare works", Text: longArticle + " ddos protection by cloudflare"},
			want:   false,
		},
		{
			name:   "nil result",
			result: nil,
			want:   false,
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			reason := enrich.DetectBotWall(tc.result, model.DefaultBotWallSignatures)
			if got := reason != ""; got != tc.want {
				t.Errorf("DetectBotWall flagged=%v (reason=%q), want %v", got, reason, tc.want)
			}
		})
	}
}

// TestBotWallSignaturesFor verifies the override/default resolution: a non-empty
// custom list (one signature per line) wins, an empty override falls back to the
// built-in defaults, and a custom signature is matched while the defaults are not.
func TestBotWallSignaturesFor(t *testing.T) {
	def := enrich.BotWallSignaturesFor(model.Settings{})
	if len(def) != len(model.DefaultBotWallSignatures) {
		t.Errorf("empty override: got %d signatures, want defaults (%d)", len(def), len(model.DefaultBotWallSignatures))
	}

	custom := enrich.BotWallSignaturesFor(model.Settings{BotWallSignatures: "Are You A Robot?\n\n  blocked by acme  \n"})
	want := []string{"are you a robot?", "blocked by acme"}
	if len(custom) != len(want) || custom[0] != want[0] || custom[1] != want[1] {
		t.Errorf("custom override: got %v, want %v", custom, want)
	}

	page := &ports.ExtractResult{Title: "Are you a robot?", Text: "Please confirm."}
	if enrich.DetectBotWall(page, model.DefaultBotWallSignatures) != "" {
		t.Error("custom-only signature must not match the default list")
	}
	if enrich.DetectBotWall(page, custom) == "" {
		t.Error("custom signature should match")
	}
}

// TestBotWallMarksBlocked verifies that when the fetch returns a captcha/bot-wall
// page the article is marked blocked, no content is saved, and the LLM is never
// called — the whole point of detecting it before the enrichment stage.
func TestBotWallMarksBlocked(t *testing.T) {
	st := newFakeStore(queuedArticle("article-captcha", "https://example.com/a"))
	ex := &fakeExtractor{result: &ports.ExtractResult{
		CanonicalURL: "https://example.com/a",
		Title:        "Converted Content",
		Text:         "We're verifying your browser\nVercel Security Checkpoint\nlhr1::1780563122",
		Domain:       "example.com",
		Lang:         "en",
	}}
	llm := &fakeLLM{result: goodEnrichment(2)}
	pool := enrich.NewPool(testCfg(1, 5), st, ex, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-captcha") == model.StatusBlocked
	})
	if !ok {
		t.Fatalf("expected status=blocked, got %q", st.status("article-captcha"))
	}
	if llm.calls() != 0 {
		t.Errorf("LLM must not be called for a bot-wall page: got %d calls", llm.calls())
	}
	if ex.callCount() != 1 {
		t.Errorf("extractor calls: got %d, want 1 (no retry on bot-wall)", ex.callCount())
	}
	if _, saved := st.savedEnrichment("article-captcha"); saved {
		t.Error("no enrichment should be saved for a blocked article")
	}
	if st.errMsg("article-captcha") == "" {
		t.Error("expected a reason to be stored in the error field")
	}
}

// TestRecoversInflightStatuses verifies an article stuck in an in-flight state
// (e.g. the server crashed mid-stage) is re-selected and driven to completion:
// fetching re-fetches, enriching re-enriches.
func TestRecoversInflightStatuses(t *testing.T) {
	// Both articles end up with 2 tokens (the default extractor yields a
	// two-token "Hello world"), so a single enrichment result is valid for both.
	fetching := queuedArticle("article-stuck-fetch", "https://example.com/a")
	fetching.Status = model.StatusFetching
	enriching := makeArticle("article-stuck-enrich", 2)
	enriching.Status = model.StatusEnriching
	st := newFakeStore(fetching, enriching)
	ex := &fakeExtractor{}
	// No phrase: the two articles have different token texts (fetched "Hello
	// world" vs. canned "word word"), so a single phrase text could not match
	// both. Phrase text validation is covered by TestPhraseTextMismatchDropped.
	llm := &fakeLLM{result: goodEnrichmentNoPhrase(2)}
	pool := enrich.NewPool(testCfg(1, 3), st, ex, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-stuck-fetch") == model.StatusEnriched &&
			st.status("article-stuck-enrich") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected both stuck articles enriched, got fetch=%q enrich=%q",
			st.status("article-stuck-fetch"), st.status("article-stuck-enrich"))
	}
}

// ── Vocabulary (word cache) stubs ─────────────────────────────────────────────

func (f *fakeStore) SaveLookups(_ context.Context, _ []model.LookupEvent) (int, error) {
	return 0, nil
}
func (f *fakeStore) ListVocab(_ context.Context, _ time.Time) ([]model.VocabEntry, error) {
	return nil, nil
}
func (f *fakeStore) DeleteVocabEntry(_ context.Context, _ string) error  { return nil }
func (f *fakeStore) PruneVocabTombstones(_ context.Context) (int, error) { return 0, nil }
func (f *fakeStore) ListArticlesForLemmaBackfill(_ context.Context, _, _ int) ([]model.Article, error) {
	return nil, nil
}
func (f *fakeStore) SaveTokenLemmas(_ context.Context, _ string, _ []model.Token, _ int) error {
	return nil
}

// ListKnownVocab returns the live aggregates the enrichment narrowing and
// post-filter consume; tests set knownVocab to steer them.
func (f *fakeStore) ListKnownVocab(_ context.Context) ([]model.VocabEntry, error) {
	return f.knownVocab, f.knownVocabErr
}

// lastEnrichOptions returns the options passed to the most recent LLM call.
func (f *fakeLLM) lastEnrichOptions() ports.EnrichOptions {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.lastOpts
}

// TestFetchClientTimeoutMarksFetchFailed pins the distinction between a real
// cancellation and an HTTP client timeout. A slow site makes the extract error
// wrap context.DeadlineExceeded while the worker's context is still alive; that
// is a genuine fetch failure and must surface as fetch_failed — historically it
// was mistaken for a graceful shutdown and left the article silently stuck in
// "fetching" forever, which the UI shows as endless processing.
func TestFetchClientTimeoutMarksFetchFailed(t *testing.T) {
	st := newFakeStore(queuedArticle("article-fetchtimeout", "https://example.com/a"))
	ex := &fakeExtractor{
		err: fmt.Errorf("extract: fetch %q: %w", "https://example.com/a", context.DeadlineExceeded),
	}
	llm := &fakeLLM{result: goodEnrichment(2)}
	pool := enrich.NewPool(testCfg(1, 0), st, ex, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-fetchtimeout") == model.StatusFetchFailed
	})
	if !ok {
		t.Fatalf("a client timeout must mark fetch_failed, got %q", st.status("article-fetchtimeout"))
	}
	if st.errMsg("article-fetchtimeout") == "" {
		t.Error("expected the timeout error message to be stored")
	}
}

// TestTopUpClientTimeoutMarksEnrichFailed is the top-up twin of the fetch test
// above: an EnrichSpans error wrapping context.DeadlineExceeded with a live
// worker context is a failed LLM call, not a shutdown, and must surface as
// enrich_failed instead of leaving the article stuck in "enriching".
func TestTopUpClientTimeoutMarksEnrichFailed(t *testing.T) {
	const id = "article-topuptimeout"
	article := makeArticle(id, 6)
	article.Status = model.StatusTopupQueued
	st := newFakeStore(article)
	// Existing enrichment covers only [0,2]; tokens [3,5] are an uncovered gap, so
	// the top-up will issue an EnrichSpans call.
	st.enrichments[id] = model.Enrichment{
		DifficultWords: []model.DifficultWord{word(0)},
		Sentences:      []model.Sentence{sentence(0, 2)},
	}
	llm := &fakeLLM{
		failN:   100, // always fail
		failErr: fmt.Errorf("llm: http: %w", context.DeadlineExceeded),
	}
	pool := enrich.NewPool(testCfg(1, 0), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status(id) == model.StatusEnrichFailed
	})
	if !ok {
		t.Fatalf("a client timeout must mark enrich_failed, got %q", st.status(id))
	}
}

// TestWorkersDoNotDoubleProcessSameArticle: ListWork deliberately returns
// in-flight statuses (so a crash-stranded article is re-selected), which means
// every worker's batch can contain the article another worker is busy with.
// The claim registry must make the second worker skip it — otherwise two
// workers annotate the same article concurrently, double-spending LLM tokens
// and racing each other's status writes.
func TestWorkersDoNotDoubleProcessSameArticle(t *testing.T) {
	article := makeArticle("article-shared", 5)
	st := newFakeStore(article)
	llm := &fakeLLM{
		result: goodEnrichment(5),
		// Long enough for the second worker to wake, list the same article, and
		// (correctly) skip it while the first worker is still mid-call.
		enrichDelay: 500 * time.Millisecond,
	}
	pool := enrich.NewPool(testCfg(2, 0), st, &fakeExtractor{}, llm, nil)

	// Start wakes one worker via the pool's initial Notify; nudge the second
	// worker while the first is still inside the slow EnrichSpans call.
	go func() {
		time.Sleep(100 * time.Millisecond)
		pool.Notify()
	}()

	ok := runPool(t, pool, 5*time.Second, func() bool {
		return st.status("article-shared") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched, got %q", st.status("article-shared"))
	}
	if got := llm.spanCallCount(); got != 1 {
		t.Errorf("EnrichSpans calls = %d, want 1 — the same article was processed by more than one worker", got)
	}
}

// TestClaimLifecycle unit-tests the claim registry directly: a held claim
// rejects a second claim, and releasing it makes the article claimable again.
func TestClaimLifecycle(t *testing.T) {
	pool := enrich.NewPool(testCfg(2, 0), newFakeStore(), &fakeExtractor{}, &fakeLLM{}, nil)

	if !pool.TryClaimForTest("a1") {
		t.Fatal("first claim must succeed")
	}
	if pool.TryClaimForTest("a1") {
		t.Error("second claim on a held article must fail")
	}
	if !pool.TryClaimForTest("a2") {
		t.Error("claim on a different article must succeed")
	}
	pool.ReleaseClaimForTest("a1")
	if !pool.TryClaimForTest("a1") {
		t.Error("claim after release must succeed")
	}
}

// TestFetchCommentThreadKeepsMarkdownVerbatim covers the comment-source path of
// the fetch stage: a thread arrives already assembled as Markdown, so it must be
// stored exactly as the source rendered it — no normalization pass (which would
// flatten the author headings and reply nesting that carry the discussion
// structure) and no second entity decode — and the article must be stamped as a
// comment thread so the library can badge and filter it.
func TestFetchAudioKeepsMarkdownVerbatim(t *testing.T) {
	const transcript = "## [00:00](https://youtu.be/dQw4w9WgXcQ?t=0) Intro\n\n[00:02](https://youtu.be/dQw4w9WgXcQ?t=2) Talk about &amp; entities."
	st := newFakeStore(queuedArticle("article-audio", "https://youtu.be/dQw4w9WgXcQ"))
	ex := &fakeExtractor{result: &ports.ExtractResult{CanonicalURL: "https://www.youtube.com/watch?v=dQw4w9WgXcQ", Title: "Talk", Domain: "youtube.com", Lang: "en", Text: transcript, SourceType: model.SourceTypeAudio, ContentFormat: model.ContentFormatMarkdown}}
	llm := &fakeLLM{result: &model.Enrichment{}}
	pool := enrich.NewPool(testCfg(1, 0), st, ex, llm, nil)
	if !runPool(t, pool, 3*time.Second, func() bool { return st.status("article-audio") == model.StatusEnriched }) {
		t.Fatalf("status: %s", st.status("article-audio"))
	}
	if got := st.originalText("article-audio"); got != transcript {
		t.Fatalf("transcript changed: %q", got)
	}
	if llm.normalizeCalls != 0 {
		t.Fatalf("audio normalized %d times", llm.normalizeCalls)
	}
	if source, format := st.contentKind("article-audio"); source != model.SourceTypeAudio || format != model.ContentFormatMarkdown {
		t.Fatalf("kind: %s %s", source, format)
	}
}

func TestFetchCommentThreadKeepsMarkdownVerbatim(t *testing.T) {
	const thread = "## alice\n\nUse the &amp; entity here.\n\n### bob\n\n> *Use the &amp; entity here.*\n\nAgreed."
	st := newFakeStore(queuedArticle("article-thread", "https://news.ycombinator.com/item?id=1"))
	ex := &fakeExtractor{result: &ports.ExtractResult{
		CanonicalURL:  "https://news.ycombinator.com/item?id=1",
		Title:         "A thread",
		Author:        "alice",
		Domain:        "news.ycombinator.com",
		Lang:          "en",
		Text:          thread,
		SourceType:    model.SourceTypeComments,
		ContentFormat: model.ContentFormatMarkdown,
	}}
	llm := &fakeLLM{result: &model.Enrichment{}}
	pool := enrich.NewPool(testCfg(1, 3), st, ex, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-thread") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched, got %q", st.status("article-thread"))
	}
	if got := st.originalText("article-thread"); got != thread {
		t.Errorf("stored thread text:\n got %q\nwant %q", got, thread)
	}
	if llm.normalizeCalls != 0 {
		t.Errorf("normalize calls: got %d, want 0 (a thread has no chrome to strip)", llm.normalizeCalls)
	}
	sourceType, format := st.contentKind("article-thread")
	if sourceType != model.SourceTypeComments {
		t.Errorf("source type: got %q, want %q", sourceType, model.SourceTypeComments)
	}
	if format != model.ContentFormatMarkdown {
		t.Errorf("content format: got %q, want %q", format, model.ContentFormatMarkdown)
	}
}

// TestImportedFetchedArticleIsNormalizedBeforeEnrichment verifies the server
// runs the optional normalization pass when a client uploaded text without it.
func TestImportedFetchedArticleIsNormalizedBeforeEnrichment(t *testing.T) {
	raw := "raw navigation text"
	a := &model.Article{
		ID:                 "imported",
		Title:              "Imported",
		OriginalText:       raw,
		Tokens:             tokenize.Tokenize(raw),
		Status:             model.StatusFetched,
		NeedsNormalization: true,
	}
	st := newFakeStore(a)
	llm := &fakeLLM{
		result:        &model.Enrichment{},
		normalizeFunc: func(string) string { return "clean article text" },
	}
	pool := enrich.NewPool(testCfg(1, 0), st, &fakeExtractor{}, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("imported") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched, got %q", st.status("imported"))
	}
	if llm.normalizeCalls != 1 {
		t.Errorf("normalize calls = %d, want 1", llm.normalizeCalls)
	}
	if got := st.originalText("imported"); got != "clean article text" {
		t.Errorf("stored text = %q, want the normalized text", got)
	}
}

// TestFetchCommentThreadSkipsBotWallDetection verifies the captcha guard does
// not run for a comment thread: the text comes from a site API, so a short
// thread that happens to discuss bot walls must not be marked blocked.
func TestFetchCommentThreadSkipsBotWallDetection(t *testing.T) {
	st := newFakeStore(queuedArticle("article-thread-wall", "https://news.ycombinator.com/item?id=2"))
	ex := &fakeExtractor{result: &ports.ExtractResult{
		CanonicalURL:  "https://news.ycombinator.com/item?id=2",
		Title:         "Cloudflare again",
		Domain:        "news.ycombinator.com",
		Lang:          "en",
		Text:          "## alice\n\nVercel Security Checkpoint keeps telling me we're verifying your browser.",
		SourceType:    model.SourceTypeComments,
		ContentFormat: model.ContentFormatMarkdown,
	}}
	llm := &fakeLLM{result: &model.Enrichment{}}
	pool := enrich.NewPool(testCfg(1, 3), st, ex, llm, nil)

	ok := runPool(t, pool, 3*time.Second, func() bool {
		return st.status("article-thread-wall") == model.StatusEnriched
	})
	if !ok {
		t.Fatalf("expected status=enriched, got %q", st.status("article-thread-wall"))
	}
}
