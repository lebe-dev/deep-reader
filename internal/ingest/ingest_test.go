package ingest_test

import (
	"context"
	"errors"
	"strings"
	"sync/atomic"
	"testing"
	"time"
	"unicode/utf8"

	"deep-reader/internal/config"
	"deep-reader/internal/ingest"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

// ---------------------------------------------------------------------------
// Fakes
// ---------------------------------------------------------------------------

// fakeStore is a minimal in-memory implementation of ports.Store for tests.
type fakeStore struct {
	ports.Store
	articles map[string]*model.Article // keyed by url_hash
	byID     map[string]*model.Article // keyed by id
	retried  []string                  // ids passed to RetryArticle
	requeued []string                  // ids passed to RequeueForVersion
}

func newFakeStore() *fakeStore {
	return &fakeStore{
		articles: make(map[string]*model.Article),
		byID:     make(map[string]*model.Article),
	}
}

func (f *fakeStore) GetArticleByHash(_ context.Context, urlHash string) (*model.Article, error) {
	a, ok := f.articles[urlHash]
	if !ok {
		return nil, ports.ErrNotFound
	}
	return a, nil
}

func (f *fakeStore) CreateArticle(_ context.Context, a *model.Article) error {
	if _, ok := f.articles[a.URLHash]; ok {
		return ports.ErrDuplicate
	}
	copy := *a
	f.articles[a.URLHash] = &copy
	f.byID[a.ID] = &copy
	return nil
}

func (f *fakeStore) RetryArticle(_ context.Context, id string) error {
	a, ok := f.byID[id]
	if !ok {
		return ports.ErrNotFound
	}
	if a.Status == model.StatusEnrichFailed {
		a.Status = model.StatusFetched
	} else {
		a.Status = model.StatusQueued
	}
	f.retried = append(f.retried, id)
	return nil
}

func (f *fakeStore) RequeueForVersion(_ context.Context, id string, enrichmentVersion int) (string, error) {
	a, ok := f.byID[id]
	if !ok {
		return "", ports.ErrNotFound
	}
	status := model.StatusQueued
	if strings.TrimSpace(a.OriginalText) != "" {
		status = model.StatusFetched
	}
	a.Status = status
	a.EnrichmentVersion = enrichmentVersion
	f.requeued = append(f.requeued, id)
	return status, nil
}

func (f *fakeStore) ReEnrich(_ context.Context, id, mode string) error {
	a, ok := f.byID[id]
	if !ok {
		return ports.ErrNotFound
	}
	if mode == model.ReEnrichModeTopup {
		a.Status = model.StatusTopupQueued
	} else {
		a.Status = model.StatusFetched
	}
	return nil
}

func (f *fakeStore) SetPinned(_ context.Context, id string, pinned bool) error {
	a, ok := f.byID[id]
	if !ok {
		return ports.ErrNotFound
	}
	a.Pinned = pinned
	return nil
}

func (f *fakeStore) SaveContent(_ context.Context, id string, c ports.ContentUpdate) error {
	a, ok := f.byID[id]
	if !ok {
		return ports.ErrNotFound
	}
	a.OriginalText = c.Text
	a.Tokens = c.Tokens
	a.Status = model.StatusFetched
	return nil
}

// Stub out the remaining ports.Store methods (not exercised by ingest tests).
func (f *fakeStore) GetSettings(_ context.Context) (model.Settings, error) {
	return model.Settings{}, nil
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
func (f *fakeStore) ListArticleMeta(_ context.Context, _ time.Time) ([]model.ArticleMeta, error) {
	return nil, nil
}
func (f *fakeStore) GetArticle(_ context.Context, id string) (*model.Article, error) {
	a, ok := f.byID[id]
	if !ok {
		return nil, ports.ErrNotFound
	}
	return a, nil
}
func (f *fakeStore) GetArticlePayload(_ context.Context, _ string) (*model.ArticlePayload, error) {
	return nil, ports.ErrNotFound
}
func (f *fakeStore) DeleteArticle(_ context.Context, _ string) error { return nil }
func (f *fakeStore) SetStatus(_ context.Context, _, _, _ string) error {
	return nil
}
func (f *fakeStore) SetProgressStage(_ context.Context, _, _ string) error {
	return nil
}
func (f *fakeStore) SetFailed(_ context.Context, _, _, _, _ string) error {
	return nil
}
func (f *fakeStore) GetArticleRaw(_ context.Context, _ string) (*model.ArticleRaw, error) {
	return nil, ports.ErrNotFound
}
func (f *fakeStore) SaveEnrichment(_ context.Context, _ string, _ model.Enrichment, _ time.Time, _ string) error {
	return nil
}
func (f *fakeStore) SaveEnrichmentProgress(_ context.Context, _ string, _ model.Enrichment) error {
	return nil
}
func (f *fakeStore) SaveSummary(_ context.Context, _, _ string) error           { return nil }
func (f *fakeStore) ListWork(_ context.Context, _ int) ([]model.Article, error) { return nil, nil }
func (f *fakeStore) UpsertProgress(_ context.Context, _ model.Progress) (bool, error) {
	return false, nil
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

// fakeWorker counts Notify calls.
type fakeWorker struct {
	notified atomic.Int32
}

func (f *fakeWorker) Start(_ context.Context) {}
func (f *fakeWorker) Notify()                 { f.notified.Add(1) }

// ---------------------------------------------------------------------------
// Helper
// ---------------------------------------------------------------------------

func defaultCfg() *config.Config {
	return &config.Config{
		EnrichmentVersion:  1,
		ReadabilityTimeout: 20 * time.Second,
		LLMAPIKey:          "test",
		DatabasePath:       "/tmp/test.db",
		HTTPPort:           8080,
		LLMMaxConcurrent:   2,
		LLMMaxRetries:      3,
		LLMRequestTimeout:  60 * time.Second,
		LogLevel:           "info",
		LogFormat:          "json",
	}
}

// ---------------------------------------------------------------------------
// Tests: Add — new URL
// ---------------------------------------------------------------------------

func TestAdd_NewURL(t *testing.T) {
	st := newFakeStore()
	wk := &fakeWorker{}
	cfg := defaultCfg()

	ing := ingest.New(cfg, st, wk, nil)

	rawURL := "https://example.com/article?utm_source=twitter#section"
	art, err := ing.Add(context.Background(), rawURL)
	if err != nil {
		t.Fatalf("Add: unexpected error: %v", err)
	}

	// Worker must have been notified once (so it picks up the fetch stage).
	if n := wk.notified.Load(); n != 1 {
		t.Errorf("worker notified: got %d, want 1", n)
	}

	// Add does not fetch: the article starts queued with no content/tokens yet.
	if art.Status != model.StatusQueued {
		t.Errorf("status: got %q, want %q", art.Status, model.StatusQueued)
	}
	if len(art.Tokens) != 0 {
		t.Errorf("tokens must be empty before fetch, got %d", len(art.Tokens))
	}

	// Article must be persisted under the normalized URL hash.
	hash := ingest.URLHash(mustNormalize(t, rawURL))
	stored, err := st.GetArticleByHash(context.Background(), hash)
	if err != nil {
		t.Fatalf("GetArticleByHash: %v", err)
	}
	if stored.ID != art.ID {
		t.Errorf("stored id mismatch: got %q, want %q", stored.ID, art.ID)
	}

	// EnrichmentVersion must match config.
	if art.EnrichmentVersion != cfg.EnrichmentVersion {
		t.Errorf("enrichment_version: got %d, want %d", art.EnrichmentVersion, cfg.EnrichmentVersion)
	}
}

func TestAddText_New(t *testing.T) {
	st := newFakeStore()
	wk := &fakeWorker{}
	cfg := defaultCfg()
	ing := ingest.New(cfg, st, wk, nil)

	const body = "First line is the title\nSecond paragraph with the body."
	art, err := ing.AddText(context.Background(), "", "", body, ports.AddTextOptions{})
	if err != nil {
		t.Fatalf("AddText: unexpected error: %v", err)
	}

	// Worker must be notified to run the enrich stage.
	if n := wk.notified.Load(); n != 1 {
		t.Errorf("worker notified: got %d, want 1", n)
	}

	// Text is ingested already fetched, with content/tokens populated.
	if art.Status != model.StatusFetched {
		t.Errorf("status: got %q, want %q", art.Status, model.StatusFetched)
	}
	if art.OriginalText != body {
		t.Errorf("original text not persisted: got %q", art.OriginalText)
	}
	if len(art.Tokens) == 0 {
		t.Error("tokens must be populated for text articles")
	}
	if art.Title != "First line is the title" {
		t.Errorf("derived title: got %q", art.Title)
	}
	// Plain prose is classified as plain (not Markdown) and stays an ordinary
	// article, the default content kind.
	if art.ContentFormat != model.ContentFormatPlain {
		t.Errorf("content format: got %q, want %q", art.ContentFormat, model.ContentFormatPlain)
	}
	if art.SourceType != model.SourceTypeArticle {
		t.Errorf("source type: got %q, want %q", art.SourceType, model.SourceTypeArticle)
	}

	// Persisted and retrievable under its content hash.
	stored, err := st.GetArticleByHash(context.Background(), art.URLHash)
	if err != nil {
		t.Fatalf("GetArticleByHash: %v", err)
	}
	if stored.ID != art.ID {
		t.Errorf("stored id mismatch: got %q, want %q", stored.ID, art.ID)
	}
}

func TestAddText_MarkdownFormat(t *testing.T) {
	st := newFakeStore()
	ing := ingest.New(defaultCfg(), st, &fakeWorker{}, nil)

	const body = "# Title\n\nIntro paragraph.\n\n- one\n- two\n- three"
	art, err := ing.AddText(context.Background(), "Title", "", body, ports.AddTextOptions{})
	if err != nil {
		t.Fatalf("AddText: unexpected error: %v", err)
	}
	if art.ContentFormat != model.ContentFormatMarkdown {
		t.Errorf("content format: got %q, want %q", art.ContentFormat, model.ContentFormatMarkdown)
	}
	// The Markdown is stored verbatim so the reader can render its structure.
	if art.OriginalText != body {
		t.Errorf("markdown not persisted verbatim: got %q", art.OriginalText)
	}
}

func TestAddText_SourceURL(t *testing.T) {
	st := newFakeStore()
	wk := &fakeWorker{}
	ing := ingest.New(defaultCfg(), st, wk, nil)

	// A valid source URL is normalized (utm_* stripped) and its host recorded.
	art, err := ing.AddText(context.Background(), "T", "https://Example.com/post?utm_source=x", "Body text", ports.AddTextOptions{})
	if err != nil {
		t.Fatalf("AddText: %v", err)
	}
	if art.SourceURL != "https://example.com/post" {
		t.Errorf("source URL: got %q, want %q", art.SourceURL, "https://example.com/post")
	}
	if art.SourceDomain != "example.com" {
		t.Errorf("source domain: got %q, want %q", art.SourceDomain, "example.com")
	}

	// An invalid source URL is rejected (no host) before a record is created.
	if _, err := ing.AddText(context.Background(), "", "not a url", "Other text", ports.AddTextOptions{}); err == nil {
		t.Fatal("AddText: expected error for invalid source URL")
	}

	// An empty source URL is fine — the article just has no source metadata.
	plain, err := ing.AddText(context.Background(), "", "", "Plain text", ports.AddTextOptions{})
	if err != nil {
		t.Fatalf("AddText (no URL): %v", err)
	}
	if plain.SourceURL != "" || plain.SourceDomain != "" {
		t.Errorf("expected empty source metadata, got url=%q domain=%q", plain.SourceURL, plain.SourceDomain)
	}
}

func TestAddText_DedupAndEmpty(t *testing.T) {
	st := newFakeStore()
	wk := &fakeWorker{}
	ing := ingest.New(defaultCfg(), st, wk, nil)

	first, err := ing.AddText(context.Background(), "Custom title", "", "Same content", ports.AddTextOptions{})
	if err != nil {
		t.Fatalf("AddText first: %v", err)
	}
	if first.Title != "Custom title" {
		t.Errorf("explicit title not used: got %q", first.Title)
	}

	// Same text → dedup hit returns the existing article.
	second, err := ing.AddText(context.Background(), "", "", "Same content", ports.AddTextOptions{})
	if err != nil {
		t.Fatalf("AddText second: %v", err)
	}
	if second.ID != first.ID {
		t.Errorf("dedup miss: got %q, want %q", second.ID, first.ID)
	}

	// Empty text is rejected before any record is created.
	if _, err := ing.AddText(context.Background(), "", "", "   ", ports.AddTextOptions{}); err == nil {
		t.Fatal("AddText: expected error for empty text")
	}
}

func TestAddText_FrontmatterStrippedAndMetaUsed(t *testing.T) {
	st := newFakeStore()
	ing := ingest.New(defaultCfg(), st, &fakeWorker{}, nil)

	const raw = "---\n" +
		"title: \"Taste in Tech\"\n" +
		"source: \"https://Example.com/post?utm_source=x#top\"\n" +
		"author:\n" +
		"  - \"[[Kyle Chayka]]\"\n" +
		"tags:\n" +
		"  - \"clippings\"\n" +
		"---\n\n" +
		"As a writer, it is a joy to read."

	art, err := ing.AddText(context.Background(), "", "", raw, ports.AddTextOptions{})
	if err != nil {
		t.Fatalf("AddText: %v", err)
	}
	if art.Title != "Taste in Tech" {
		t.Errorf("title: got %q, want %q", art.Title, "Taste in Tech")
	}
	if art.Author != "Kyle Chayka" {
		t.Errorf("author: got %q, want %q", art.Author, "Kyle Chayka")
	}
	if art.SourceURL != "https://example.com/post" {
		t.Errorf("source_url: got %q, want %q", art.SourceURL, "https://example.com/post")
	}
	if art.SourceDomain != "example.com" {
		t.Errorf("source_domain: got %q, want %q", art.SourceDomain, "example.com")
	}
	if art.OriginalText != "As a writer, it is a joy to read." {
		t.Errorf("original_text: got %q", art.OriginalText)
	}
	if art.ContentFormat != model.ContentFormatMarkdown {
		t.Errorf("content_format: got %q, want %q", art.ContentFormat, model.ContentFormatMarkdown)
	}

	// Explicit fields win over frontmatter metadata, and dedup matches stripped body.
	dup, err := ing.AddText(context.Background(), "Override", "https://other.example/a", raw, ports.AddTextOptions{Author: "Other"})
	if err != nil {
		t.Fatalf("AddText (dedup): %v", err)
	}
	if dup.ID != art.ID {
		t.Errorf("dedup miss: got %q, want %q", dup.ID, art.ID)
	}
}

func TestAddText_FrontmatterOnlyRejected(t *testing.T) {
	st := newFakeStore()
	ing := ingest.New(defaultCfg(), st, &fakeWorker{}, nil)

	const raw = "---\ntitle: Empty\n---\n"
	if _, err := ing.AddText(context.Background(), "", "", raw, ports.AddTextOptions{}); err == nil {
		t.Fatalf("expected error for frontmatter-only text")
	}
}

func TestAddText_AudioTranscript(t *testing.T) {
	st := newFakeStore()
	ing := ingest.New(defaultCfg(), st, &fakeWorker{}, nil)

	// A short transcript carries a single timestamp link, below the prose
	// heuristic's inline-signal threshold, so only the forced format keeps it
	// Markdown.
	const body = "Welcome to the talk.\n\n[00:00](https://youtu.be/abc?t=0) Intro."
	opts := ports.AddTextOptions{
		Author:     "  Example Channel  ",
		SourceType: model.SourceTypeAudio,
	}
	art, err := ing.AddText(context.Background(), "Talk", "https://www.YouTube.com/watch?v=abc&t=42", body, opts)
	if err != nil {
		t.Fatalf("AddText: %v", err)
	}
	if art.SourceType != model.SourceTypeAudio {
		t.Errorf("source type: got %q, want %q", art.SourceType, model.SourceTypeAudio)
	}
	if art.ContentFormat != model.ContentFormatMarkdown {
		t.Errorf("content format: got %q, want %q", art.ContentFormat, model.ContentFormatMarkdown)
	}
	if art.Author != "Example Channel" {
		t.Errorf("author: got %q, want %q", art.Author, "Example Channel")
	}
	if art.SourceDomain != "www.youtube.com" {
		t.Errorf("source domain: got %q, want %q", art.SourceDomain, "www.youtube.com")
	}

	// Identical text deduplicates to the same record, like pasted prose.
	dup, err := ing.AddText(context.Background(), "Other title", "", body, opts)
	if err != nil {
		t.Fatalf("AddText (dedup): %v", err)
	}
	if dup.ID != art.ID {
		t.Errorf("dedup miss: got %q, want %q", dup.ID, art.ID)
	}
	if len(st.byID) != 1 {
		t.Errorf("stored articles: got %d, want 1", len(st.byID))
	}
}

func TestAddText_AuthorCapped(t *testing.T) {
	st := newFakeStore()
	ing := ingest.New(defaultCfg(), st, &fakeWorker{}, nil)

	long := strings.Repeat("é", 250)
	art, err := ing.AddText(context.Background(), "T", "", "Body text", ports.AddTextOptions{Author: long})
	if err != nil {
		t.Fatalf("AddText: %v", err)
	}
	if !utf8.ValidString(art.Author) {
		t.Errorf("author is not valid UTF-8: %q", art.Author)
	}
	if n := utf8.RuneCountInString(art.Author); n != 200 {
		t.Errorf("author length: got %d runes, want 200", n)
	}
	if art.Author != strings.Repeat("é", 200) {
		t.Errorf("author was not capped at the first 200 runes")
	}

	stored, err := st.GetArticleByHash(context.Background(), art.URLHash)
	if err != nil {
		t.Fatalf("GetArticleByHash: %v", err)
	}
	if stored.Author != art.Author {
		t.Errorf("stored author: got %q, want %q", stored.Author, art.Author)
	}
}

func TestAddText_InvalidSourceType(t *testing.T) {
	st := newFakeStore()
	wk := &fakeWorker{}
	ing := ingest.New(defaultCfg(), st, wk, nil)

	for _, sourceType := range []string{"video", model.SourceTypeComments, "Audio"} {
		_, err := ing.AddText(context.Background(), "T", "", "Body text", ports.AddTextOptions{SourceType: sourceType})
		if err == nil {
			t.Fatalf("source_type %q: expected an error", sourceType)
		}
		if !strings.Contains(err.Error(), "unsupported source_type") {
			t.Errorf("source_type %q: error = %q, want it to mention unsupported source_type", sourceType, err)
		}
	}
	if len(st.byID) != 0 {
		t.Errorf("rejected source types stored %d articles, want 0", len(st.byID))
	}
	if n := wk.notified.Load(); n != 0 {
		t.Errorf("worker notified %d times for rejected requests, want 0", n)
	}
}

func TestAdd_InvalidURLCreatesNoRecord(t *testing.T) {
	st := newFakeStore()
	wk := &fakeWorker{}
	ing := ingest.New(defaultCfg(), st, wk, nil)

	if _, err := ing.Add(context.Background(), "/relative/path"); err == nil {
		t.Fatal("Add: expected error for URL without host")
	}
	if len(st.byID) != 0 {
		t.Errorf("no article should be created for an invalid URL, got %d", len(st.byID))
	}
	if n := wk.notified.Load(); n != 0 {
		t.Errorf("worker must not be notified on invalid URL, got %d", n)
	}
}

// ---------------------------------------------------------------------------
// Tests: Add — dedup (same hash, same enrichment version)
// ---------------------------------------------------------------------------

func TestAdd_DedupReturnExisting(t *testing.T) {
	st := newFakeStore()
	wk := &fakeWorker{}
	cfg := defaultCfg()

	ing := ingest.New(cfg, st, wk, nil)

	rawURL := "https://example.com/article"

	// First call: ingests normally.
	first, err := ing.Add(context.Background(), rawURL)
	if err != nil {
		t.Fatalf("first Add: %v", err)
	}

	// Reset counter for the second call.
	wk.notified.Store(0)

	// Second call with same URL and same enrichment version → dedup.
	second, err := ing.Add(context.Background(), rawURL)
	if err != nil {
		t.Fatalf("second Add (dedup): %v", err)
	}

	// Worker must NOT have been notified on dedup.
	if n := wk.notified.Load(); n != 0 {
		t.Errorf("worker notified on dedup: got %d, want 0", n)
	}

	// Returned article must be the same (same id).
	if first.ID != second.ID {
		t.Errorf("dedup: ids differ: first=%q second=%q", first.ID, second.ID)
	}
}

// A URL whose article was ingested at an older enrichment version is
// re-processed in place — and the content it already downloaded is reused, so
// the article resumes at the enrich stage rather than being re-fetched.
func TestAdd_VersionMismatchReusesDownloadedContent(t *testing.T) {
	st := newFakeStore()
	wk := &fakeWorker{}
	cfg := defaultCfg()
	ing := ingest.New(cfg, st, wk, nil)

	rawURL := "https://example.com/article"
	first, err := ing.Add(context.Background(), rawURL)
	if err != nil {
		t.Fatalf("first Add: %v", err)
	}

	// Simulate a completed pipeline at an older enrichment version.
	stored := st.byID[first.ID]
	stored.OriginalText = "Already downloaded body"
	stored.Status = model.StatusEnriched
	stored.EnrichmentVersion = cfg.EnrichmentVersion - 1

	wk.notified.Store(0)

	second, err := ing.Add(context.Background(), rawURL)
	if err != nil {
		t.Fatalf("second Add: %v", err)
	}

	if second.ID != first.ID {
		t.Errorf("ids differ: first=%q second=%q", first.ID, second.ID)
	}
	if second.Status != model.StatusFetched {
		t.Errorf("status: got %q, want %q (fetch stage must be skipped)", second.Status, model.StatusFetched)
	}
	if second.EnrichmentVersion != cfg.EnrichmentVersion {
		t.Errorf("enrichment_version: got %d, want %d", second.EnrichmentVersion, cfg.EnrichmentVersion)
	}
	if len(st.requeued) != 1 || st.requeued[0] != first.ID {
		t.Errorf("requeued: got %v, want [%s]", st.requeued, first.ID)
	}
	if st.byID[first.ID].OriginalText != "Already downloaded body" {
		t.Error("stored content must be preserved for reuse")
	}
	if n := wk.notified.Load(); n != 1 {
		t.Errorf("worker notified: got %d, want 1", n)
	}
}

// Without stored content there is nothing to reuse, so the article restarts
// from the fetch stage.
func TestAdd_VersionMismatchWithoutContentRefetches(t *testing.T) {
	st := newFakeStore()
	cfg := defaultCfg()
	ing := ingest.New(cfg, st, &fakeWorker{}, nil)

	rawURL := "https://example.com/article"
	first, err := ing.Add(context.Background(), rawURL)
	if err != nil {
		t.Fatalf("first Add: %v", err)
	}
	st.byID[first.ID].Status = model.StatusFetchFailed
	st.byID[first.ID].EnrichmentVersion = cfg.EnrichmentVersion - 1

	second, err := ing.Add(context.Background(), rawURL)
	if err != nil {
		t.Fatalf("second Add: %v", err)
	}
	if second.Status != model.StatusQueued {
		t.Errorf("status: got %q, want %q", second.Status, model.StatusQueued)
	}
}

// A newly added article is pinned so it lands at the top of the library.
func TestAdd_NewArticleIsPinned(t *testing.T) {
	st := newFakeStore()
	ing := ingest.New(defaultCfg(), st, &fakeWorker{}, nil)

	art, err := ing.Add(context.Background(), "https://example.com/pinned")
	if err != nil {
		t.Fatalf("Add: %v", err)
	}
	if !art.Pinned {
		t.Error("returned article must be pinned")
	}
	if stored := st.byID[art.ID]; !stored.Pinned {
		t.Error("persisted article must be pinned")
	}
}

func TestAddText_NewArticleIsPinned(t *testing.T) {
	st := newFakeStore()
	ing := ingest.New(defaultCfg(), st, &fakeWorker{}, nil)

	art, err := ing.AddText(context.Background(), "T", "", "Some pasted body text.", ports.AddTextOptions{})
	if err != nil {
		t.Fatalf("AddText: %v", err)
	}
	if !art.Pinned {
		t.Error("returned article must be pinned")
	}
	if stored := st.byID[art.ID]; !stored.Pinned {
		t.Error("persisted article must be pinned")
	}
}

// ---------------------------------------------------------------------------
// Tests: Retry
// ---------------------------------------------------------------------------

func TestRetry_RequeuesAndNotifies(t *testing.T) {
	st := newFakeStore()
	wk := &fakeWorker{}
	cfg := defaultCfg()

	ing := ingest.New(cfg, st, wk, nil)

	// First, ingest an article so we have an id to retry.
	art, err := ing.Add(context.Background(), "https://example.com/article")
	if err != nil {
		t.Fatalf("Add: %v", err)
	}

	// Reset worker counter.
	wk.notified.Store(0)

	if err := ing.Retry(context.Background(), art.ID); err != nil {
		t.Fatalf("Retry: %v", err)
	}

	// Store must have recorded the retry.
	if len(st.retried) == 0 || st.retried[len(st.retried)-1] != art.ID {
		t.Errorf("RetryArticle not called for id %q; retried=%v", art.ID, st.retried)
	}

	// Worker must have been notified.
	if n := wk.notified.Load(); n != 1 {
		t.Errorf("worker notified after retry: got %d, want 1", n)
	}
}

func TestRetry_NotFound(t *testing.T) {
	st := newFakeStore()
	wk := &fakeWorker{}
	cfg := defaultCfg()

	ing := ingest.New(cfg, st, wk, nil)

	err := ing.Retry(context.Background(), "nonexistent-id")
	if !errors.Is(err, ports.ErrNotFound) {
		t.Errorf("Retry unknown id: got %v, want ErrNotFound", err)
	}
}

// ---------------------------------------------------------------------------
// Tests: NormalizeURL
// ---------------------------------------------------------------------------

func TestNormalizeURL(t *testing.T) {
	tests := []struct {
		name    string
		input   string
		want    string
		wantErr bool
	}{
		{
			name:  "strips fragment",
			input: "https://example.com/path#section",
			want:  "https://example.com/path",
		},
		{
			name:  "strips utm params",
			input: "https://example.com/path?utm_source=twitter&utm_medium=social&id=42",
			want:  "https://example.com/path?id=42",
		},
		{
			name:  "strips utm and fragment",
			input: "https://example.com/path?utm_campaign=x#top",
			want:  "https://example.com/path",
		},
		{
			name:  "lowercases host",
			input: "https://EXAMPLE.COM/Path",
			want:  "https://example.com/Path",
		},
		{
			name:  "lowercases scheme",
			input: "HTTP://example.com/path",
			want:  "http://example.com/path",
		},
		{
			name:  "preserves non-utm query params",
			input: "https://example.com/?page=2&sort=asc",
			want:  "https://example.com/?page=2&sort=asc",
		},
		{
			name:  "no query no fragment",
			input: "https://example.com/article/hello-world",
			want:  "https://example.com/article/hello-world",
		},
		{
			name:    "empty URL",
			input:   "",
			wantErr: true,
		},
		{
			name:    "no host",
			input:   "/relative/path",
			wantErr: true,
		},
		{
			name:  "utm case-insensitive strip",
			input: "https://example.com/?UTM_SOURCE=x&keep=1",
			want:  "https://example.com/?keep=1",
		},
		{
			// A scheme-less URL (//host/path) parses with a host but no
			// scheme, so it would never be fetchable. Default it to https
			// rather than create a permanently stuck record.
			name:  "scheme-less URL defaults to https",
			input: "//example.com/foo",
			want:  "https://example.com/foo",
		},
		{
			name:  "scheme-less URL is normalized (host lowercased, utm/fragment stripped)",
			input: "//Example.com/Foo?utm_source=x#frag",
			want:  "https://example.com/Foo",
		},
		{
			// http stays http; only the missing scheme is defaulted.
			name:  "explicit http preserved",
			input: "http://example.com/path",
			want:  "http://example.com/path",
		},
		{
			// A non-HTTP(S) scheme can never be fetched by the HTTP pipeline,
			// so reject it at ingest time instead of stranding a record.
			name:    "ftp scheme rejected",
			input:   "ftp://example.com/file",
			wantErr: true,
		},
		{
			name:    "ws scheme rejected",
			input:   "ws://example.com/socket",
			wantErr: true,
		},
		{
			// javascript:/mailto: have no host and were already rejected; keep
			// asserting they stay rejected after the scheme validation.
			name:    "javascript scheme rejected",
			input:   "javascript:alert(1)",
			wantErr: true,
		},
		{
			name:    "mailto scheme rejected",
			input:   "mailto:foo@bar.com",
			wantErr: true,
		},
	}

	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			got, err := ingest.NormalizeURL(tc.input)
			if tc.wantErr {
				if err == nil {
					t.Errorf("NormalizeURL(%q): expected error, got %q", tc.input, got)
				}
				return
			}
			if err != nil {
				t.Fatalf("NormalizeURL(%q): unexpected error: %v", tc.input, err)
			}
			if got != tc.want {
				t.Errorf("NormalizeURL(%q):\n  got  %q\n  want %q", tc.input, got, tc.want)
			}
		})
	}
}

// ---------------------------------------------------------------------------
// Tests: URLHash determinism
// ---------------------------------------------------------------------------

func TestURLHash_Deterministic(t *testing.T) {
	url := "https://example.com/article"
	h1 := ingest.URLHash(url)
	h2 := ingest.URLHash(url)
	if h1 != h2 {
		t.Errorf("URLHash not deterministic: %q vs %q", h1, h2)
	}
	if len(h1) != 64 {
		t.Errorf("URLHash length: got %d, want 64 (hex SHA-256)", len(h1))
	}
}

func TestURLHash_DifferentInputs(t *testing.T) {
	h1 := ingest.URLHash("https://example.com/a")
	h2 := ingest.URLHash("https://example.com/b")
	if h1 == h2 {
		t.Error("URLHash: different URLs produced same hash")
	}
}

// Note: extraction (and its HTML-entity decoding / error handling) now happens
// in the enrichment worker's fetch stage, not in ingest.Add — those behaviours
// are covered by the enrich package tests.

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

func mustNormalize(t *testing.T, rawURL string) string {
	t.Helper()
	n, err := ingest.NormalizeURL(rawURL)
	if err != nil {
		t.Fatalf("NormalizeURL(%q): %v", rawURL, err)
	}
	return n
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

func (f *fakeStore) ListKnownVocab(_ context.Context) ([]model.VocabEntry, error) {
	return nil, nil
}

// stubLemmatizer is a two-entry dictionary: enough to prove AddText runs the
// annotation pass without pulling the real dictionary into this package's tests.
type stubLemmatizer struct{ dict map[string]string }

func (s stubLemmatizer) Lemma(word string) string {
	lower := strings.ToLower(word)
	if l, ok := s.dict[lower]; ok {
		return l
	}
	return lower
}

func (s stubLemmatizer) Annotate(tokens []model.Token) []model.Token {
	for i := range tokens {
		lower := strings.ToLower(tokens[i].Text)
		if l := s.Lemma(tokens[i].Text); l != lower {
			tokens[i].Lemma = l
		}
	}
	return tokens
}

func TestAddText_AnnotatesTokensWithLemmas(t *testing.T) {
	st := newFakeStore()
	lem := stubLemmatizer{dict: map[string]string{"children": "child", "ran": "run"}}
	ing := ingest.New(defaultCfg(), st, &fakeWorker{}, lem)

	art, err := ing.AddText(context.Background(), "T", "", "The children ran home", ports.AddTextOptions{})
	if err != nil {
		t.Fatalf("AddText: %v", err)
	}

	byText := map[string]model.Token{}
	for _, tok := range art.Tokens {
		byText[tok.Text] = tok
	}
	if got := byText["children"].Lemma; got != "child" {
		t.Errorf("children lemma = %q, want child", got)
	}
	if got := byText["ran"].Lemma; got != "run" {
		t.Errorf("ran lemma = %q, want run", got)
	}
	// Omitted when it equals the lowercased text — that is what keeps the
	// payload cost small; consumers read `Lemma or lower(Text)`.
	if got := byText["home"].Lemma; got != "" {
		t.Errorf("home lemma = %q, want it omitted", got)
	}
}

func TestAddText_WithoutLemmatizerStillTokenizes(t *testing.T) {
	st := newFakeStore()
	ing := ingest.New(defaultCfg(), st, &fakeWorker{}, nil)

	art, err := ing.AddText(context.Background(), "T", "", "The children ran home", ports.AddTextOptions{})
	if err != nil {
		t.Fatalf("AddText: %v", err)
	}
	if len(art.Tokens) != 4 {
		t.Fatalf("got %d tokens, want 4", len(art.Tokens))
	}
	for _, tok := range art.Tokens {
		if tok.Lemma != "" {
			t.Errorf("token %q carries a lemma without a lemmatizer: %q", tok.Text, tok.Lemma)
		}
	}
}
