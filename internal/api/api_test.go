package api

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"net/http"
	"path/filepath"
	"strings"
	"testing"
	"testing/fstest"
	"time"
	"unicode/utf8"

	"github.com/gofiber/fiber/v3"

	"deep-reader/internal/auth"
	"deep-reader/internal/config"
	"deep-reader/internal/ingest"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
	"deep-reader/internal/store"
	"deep-reader/internal/version"
)

const testToken = "secret-token"

// Sentry config the test server advertises via GET /api/config. The backend DSN
// is masked for display; the frontend DSN is sent verbatim in ConfigResponse and
// masked in ServerInfo.
const (
	testSentryBackendDSN = "https://secretkey@example.ingest.sentry.io/9"
	testSentryDSN        = "https://public@example.ingest.sentry.io/1"
	testSentryEnv        = "test"
)

// --- fakes -----------------------------------------------------------------

// fakeStore is an in-memory ports.Store for handler tests. Each field lets a
// test stub the behaviour of one method; unset behaviours return zero values.
type fakeStore struct {
	audioConfig model.AudioConfig
	// Vocabulary (word cache) recording — see WORD-CACHE-ARCH.md §7.
	savedLookups     []model.LookupEvent
	saveLookupsErr   error
	vocab            []model.VocabEntry
	vocabErr         error
	vocabSince       time.Time
	deletedVocabKeys []string
	deleteVocabErr   error

	settings       model.Settings
	updateSettings func(model.SettingsPatch) (model.Settings, error)
	metas          []model.ArticleMeta
	// Folded comment branches: what ListThreadCollapse returns, what the last
	// upsert carried, and the outcome it reports.
	collapsed       []model.ThreadCollapse
	lastCollapse    model.ThreadCollapse
	collapseApplied bool
	collapseErr     error
	chats           []model.ArticleChat
	chatByArticle   map[string]model.ArticleChat
	lastChat        model.ArticleChat
	chatApplied     bool
	chatErr         error
	progress        []model.Progress
	payload         *model.ArticlePayload
	getPayloadErr   error
	rawResult       *model.ArticleRaw
	rawErr          error
	deleteErr       error
	retryErr        error
	reEnrichErr     error
	upsertApplied   bool
	upsertErr       error
	lastUpsert      model.Progress
	lastSinceMeta   time.Time
	markdownUsed    int
	markdownErr     error
	setPinnedErr    error
	lastPinID       string
	lastPinned      bool

	// article backs GetArticle; nil means the library has no such article.
	article *model.Article

	// Publications (public pages), keyed by share token.
	pubs                  map[string]model.Publication
	replacePublicationErr error

	// Passkeys (WebAuthn credentials).
	passkeys         []ports.Passkey
	createPasskeyErr error
	listPasskeysErr  error
	renamedTo        string

	// sessionErr, when set, makes SessionExists fail — simulating a DB outage so
	// auth must surface a 5xx rather than masking it as a 401.
	sessionErr error

	// panicOnIsInitialized, when set, makes IsInitialized panic with this value —
	// used to exercise the recover middleware (GET /api/config calls it first).
	panicOnIsInitialized string

	// llm providers
	providers []model.LLMProvider

	// import fast path
	importErr    error
	importStatus string
	lastImport   ports.ArticleImport

	// auth
	initialized   bool
	sessions      map[string]bool
	user          *model.User
	createUserErr error
}

func (f *fakeStore) GetAudioConfig(context.Context) (model.AudioConfig, error) {
	if f.audioConfig.BaseURL == "" {
		return model.AudioConfig{BaseURL: model.DefaultAudioBaseURL, Model: model.DefaultAudioModel, Language: model.DefaultAudioLanguage, IncludeTimestamps: true}, nil
	}
	return f.audioConfig, nil
}

func (f *fakeStore) UpdateAudioConfig(ctx context.Context, patch model.AudioConfigPatch) (model.AudioConfig, error) {
	c, _ := f.GetAudioConfig(ctx)
	if patch.BaseURL != nil {
		c.BaseURL = *patch.BaseURL
	}
	if patch.Model != nil {
		c.Model = *patch.Model
	}
	if patch.OutlineModel != nil {
		c.OutlineModel = *patch.OutlineModel
	}
	if patch.APIKey != nil {
		c.APIKey = *patch.APIKey
	}
	if patch.Language != nil {
		c.Language = *patch.Language
	}
	if patch.IncludeTimestamps != nil {
		c.IncludeTimestamps = *patch.IncludeTimestamps
	}
	if err := c.Validate(); err != nil {
		return model.AudioConfig{}, err
	}
	f.audioConfig = c
	return c, nil
}

func (f *fakeStore) GetSettings(context.Context) (model.Settings, error) { return f.settings, nil }

func (f *fakeStore) UpdateSettings(_ context.Context, p model.SettingsPatch) (model.Settings, error) {
	if f.updateSettings != nil {
		return f.updateSettings(p)
	}
	return f.settings, nil
}

func (f *fakeStore) ListLLMProviders(context.Context) ([]model.LLMProvider, error) {
	return f.providers, nil
}

func (f *fakeStore) GetActiveLLMProvider(context.Context) (model.LLMProvider, error) {
	for _, p := range f.providers {
		if p.IsActive {
			return p, nil
		}
	}
	return model.LLMProvider{}, ports.ErrNotFound
}

func (f *fakeStore) CreateLLMProvider(_ context.Context, p model.LLMProvider) (model.LLMProvider, error) {
	if p.ID == "" {
		p.ID = "prov-" + p.Name
	}
	p.IsActive = len(f.providers) == 0
	f.providers = append(f.providers, p)
	return p, nil
}

func (f *fakeStore) UpdateLLMProvider(_ context.Context, id string, in model.LLMProviderInput) (model.LLMProvider, error) {
	for i := range f.providers {
		if f.providers[i].ID != id {
			continue
		}
		f.providers[i].Name = in.Name
		f.providers[i].BaseURL = in.BaseURL
		f.providers[i].Model = in.Model
		if in.APIKey != nil {
			f.providers[i].APIKey = *in.APIKey
		}
		return f.providers[i], nil
	}
	return model.LLMProvider{}, ports.ErrNotFound
}

func (f *fakeStore) DeleteLLMProvider(_ context.Context, id string) error {
	for i := range f.providers {
		if f.providers[i].ID == id {
			f.providers = append(f.providers[:i], f.providers[i+1:]...)
			return nil
		}
	}
	return ports.ErrNotFound
}

func (f *fakeStore) SetActiveLLMProvider(_ context.Context, id string) error {
	found := false
	for i := range f.providers {
		if f.providers[i].ID == id {
			found = true
		}
	}
	if !found {
		return ports.ErrNotFound
	}
	for i := range f.providers {
		f.providers[i].IsActive = f.providers[i].ID == id
	}
	return nil
}

func (f *fakeStore) CreateArticle(context.Context, *model.Article) error { return nil }
func (f *fakeStore) GetArticleByHash(context.Context, string) (*model.Article, error) {
	return nil, ports.ErrNotFound
}

func (f *fakeStore) ListArticleMeta(_ context.Context, since time.Time) ([]model.ArticleMeta, error) {
	f.lastSinceMeta = since
	return f.metas, nil
}

func (f *fakeStore) GetArticle(context.Context, string) (*model.Article, error) {
	if f.article == nil {
		return nil, ports.ErrNotFound
	}
	return f.article, nil
}

func (f *fakeStore) GetArticlePayload(context.Context, string) (*model.ArticlePayload, error) {
	if f.getPayloadErr != nil {
		return nil, f.getPayloadErr
	}
	return f.payload, nil
}

func (f *fakeStore) DeleteArticle(context.Context, string) error { return f.deleteErr }
func (f *fakeStore) SetStatus(context.Context, string, string, string) error {
	return nil
}

func (f *fakeStore) SetProgressStage(context.Context, string, string) error {
	return nil
}

func (f *fakeStore) SetFailed(context.Context, string, string, string, string) error {
	return nil
}

func (f *fakeStore) GetArticleRaw(context.Context, string) (*model.ArticleRaw, error) {
	if f.rawErr != nil {
		return nil, f.rawErr
	}
	return f.rawResult, nil
}

func (f *fakeStore) SaveEnrichment(context.Context, string, model.Enrichment, time.Time, string) error {
	return nil
}
func (f *fakeStore) SaveEnrichmentProgress(context.Context, string, model.Enrichment) error {
	return nil
}
func (f *fakeStore) SaveSummary(context.Context, string, string) error              { return nil }
func (f *fakeStore) SaveContent(context.Context, string, ports.ContentUpdate) error { return nil }
func (f *fakeStore) ListWork(context.Context, int) ([]model.Article, error)         { return nil, nil }

func (f *fakeStore) UpsertProgress(_ context.Context, p model.Progress) (bool, error) {
	f.lastUpsert = p
	return f.upsertApplied, f.upsertErr
}

func (f *fakeStore) ListProgress(context.Context, time.Time) ([]model.Progress, error) {
	return f.progress, nil
}

func (f *fakeStore) UpsertThreadCollapse(_ context.Context, tc model.ThreadCollapse) (bool, error) {
	f.lastCollapse = tc
	return f.collapseApplied, f.collapseErr
}

func (f *fakeStore) ListThreadCollapse(context.Context, time.Time) ([]model.ThreadCollapse, error) {
	return f.collapsed, nil
}

func (f *fakeStore) GetArticleChat(_ context.Context, id string) (model.ArticleChat, error) {
	if f.chatErr != nil {
		return model.ArticleChat{}, f.chatErr
	}
	if chat, ok := f.chatByArticle[id]; ok {
		return chat, nil
	}
	if f.payload != nil && f.payload.ID == id {
		return model.ArticleChat{ArticleID: id, Messages: []model.ChatMessage{}}, nil
	}
	if f.article != nil && f.article.ID == id {
		return model.ArticleChat{ArticleID: id, Messages: []model.ChatMessage{}}, nil
	}
	return model.ArticleChat{}, ports.ErrNotFound
}

func (f *fakeStore) AppendArticleChat(_ context.Context, id string, msgs ...model.ChatMessage) (model.ArticleChat, error) {
	if f.chatErr != nil {
		return model.ArticleChat{}, f.chatErr
	}
	existing := f.chatByArticle[id]
	combined := append([]model.ChatMessage{}, existing.Messages...)
	for i, m := range msgs {
		if m.ID == "" {
			m.ID = fmt.Sprintf("msg-%d", len(combined)+i+1)
		}
		if m.CreatedAt.IsZero() {
			m.CreatedAt = time.Now().UTC().Truncate(time.Second)
		}
		combined = append(combined, m)
	}
	out := model.ArticleChat{
		ArticleID: id,
		Messages:  combined,
		UpdatedAt: time.Now().UTC().Truncate(time.Second),
	}
	if f.chatByArticle == nil {
		f.chatByArticle = map[string]model.ArticleChat{}
	}
	f.chatByArticle[id] = out
	f.lastChat = out
	return out, nil
}

func (f *fakeStore) UpsertArticleChat(_ context.Context, chat model.ArticleChat) (bool, error) {
	f.lastChat = chat
	if f.chatErr != nil {
		return false, f.chatErr
	}
	if f.chatByArticle == nil {
		f.chatByArticle = map[string]model.ArticleChat{}
	}
	f.chatByArticle[chat.ArticleID] = chat
	return f.chatApplied, nil
}

func (f *fakeStore) ListArticleChats(context.Context, time.Time) ([]model.ArticleChat, error) {
	if f.chats != nil {
		return f.chats, nil
	}
	return []model.ArticleChat{}, nil
}
func (f *fakeStore) RetryArticle(context.Context, string) error { return f.retryErr }

func (f *fakeStore) RequeueForVersion(context.Context, string, int) (string, error) {
	return model.StatusFetched, nil
}

func (f *fakeStore) ReEnrich(context.Context, string, string) error { return f.reEnrichErr }

func (f *fakeStore) SetPinned(_ context.Context, id string, pinned bool) error {
	f.lastPinID = id
	f.lastPinned = pinned
	return f.setPinnedErr
}

func (f *fakeStore) MarkdownUnitsUsedToday(context.Context) (int, error) {
	return f.markdownUsed, f.markdownErr
}

func (f *fakeStore) TryConsumeMarkdownUnits(context.Context, int, int) (bool, int, error) {
	return true, 0, nil
}

func (f *fakeStore) RefundMarkdownUnits(context.Context, int) error { return nil }

func (f *fakeStore) ImportArticle(_ context.Context, imp ports.ArticleImport) (model.ArticleMeta, bool, error) {
	if f.importErr != nil {
		return model.ArticleMeta{}, false, f.importErr
	}
	f.lastImport = imp
	status := imp.Article.Status
	if f.importStatus != "" {
		status = f.importStatus
	}
	return model.ArticleMeta{
		ID:         imp.Article.ID,
		SourceURL:  imp.Article.SourceURL,
		Title:      imp.Article.Title,
		Status:     status,
		TokenCount: len(imp.Article.Tokens),
	}, true, nil
}

// ── Publications ──

func (f *fakeStore) ReplacePublication(_ context.Context, p model.Publication) (string, error) {
	if f.replacePublicationErr != nil {
		return "", f.replacePublicationErr
	}
	previous := ""
	for token, existing := range f.pubs {
		if existing.ArticleID == p.ArticleID {
			previous = token
			delete(f.pubs, token)
		}
	}
	if f.pubs == nil {
		f.pubs = map[string]model.Publication{}
	}
	f.pubs[p.Token] = p
	return previous, nil
}

func (f *fakeStore) GetPublication(_ context.Context, token string) (model.Publication, error) {
	p, ok := f.pubs[token]
	if !ok {
		return model.Publication{}, ports.ErrNotFound
	}
	return p, nil
}

func (f *fakeStore) GetPublicationByArticle(_ context.Context, articleID string) (model.Publication, error) {
	for _, p := range f.pubs {
		if p.ArticleID == articleID {
			return p, nil
		}
	}
	return model.Publication{}, ports.ErrNotFound
}

func (f *fakeStore) DeletePublicationByArticle(_ context.Context, articleID string) (string, error) {
	for token, p := range f.pubs {
		if p.ArticleID == articleID {
			delete(f.pubs, token)
			return token, nil
		}
	}
	return "", ports.ErrNotFound
}

func (f *fakeStore) PruneExpiredPublications(_ context.Context, cutoff time.Time) ([]string, error) {
	var pruned []string
	for token, p := range f.pubs {
		if p.Expired(cutoff) {
			pruned = append(pruned, token)
			delete(f.pubs, token)
		}
	}
	return pruned, nil
}

func (f *fakeStore) ListPublicationTokens(context.Context) ([]string, error) {
	tokens := make([]string, 0, len(f.pubs))
	for token := range f.pubs {
		tokens = append(tokens, token)
	}
	return tokens, nil
}

func (f *fakeStore) IsInitialized(context.Context) (bool, error) {
	if f.panicOnIsInitialized != "" {
		panic(f.panicOnIsInitialized)
	}
	return f.initialized, nil
}

func (f *fakeStore) CreateUser(_ context.Context, username, hash string) error {
	if f.createUserErr != nil {
		return f.createUserErr
	}
	f.user = &model.User{Username: username, PasswordHash: hash}
	f.initialized = true
	return nil
}

func (f *fakeStore) GetUser(context.Context) (*model.User, error) {
	if f.user == nil {
		return nil, ports.ErrNotFound
	}
	return f.user, nil
}

func (f *fakeStore) CreateSession(_ context.Context, tokenHash string, _ time.Time) error {
	if f.sessions == nil {
		f.sessions = map[string]bool{}
	}
	f.sessions[tokenHash] = true
	return nil
}

func (f *fakeStore) SessionExists(_ context.Context, tokenHash string) (bool, error) {
	if f.sessionErr != nil {
		return false, f.sessionErr
	}
	return f.sessions[tokenHash], nil
}

func (f *fakeStore) DeleteSession(_ context.Context, tokenHash string) error {
	delete(f.sessions, tokenHash)
	return nil
}

// ── Passkeys ────────────────────────────────────────────────────────────────

func (f *fakeStore) CreatePasskey(_ context.Context, p ports.Passkey) (ports.Passkey, error) {
	if f.createPasskeyErr != nil {
		return ports.Passkey{}, f.createPasskeyErr
	}
	p.ID = fmt.Sprintf("pk-%d", len(f.passkeys)+1)
	p.CreatedAt = time.Now().UTC().Truncate(time.Second)
	f.passkeys = append(f.passkeys, p)
	return p, nil
}

func (f *fakeStore) ListPasskeys(context.Context) ([]ports.Passkey, error) {
	if f.listPasskeysErr != nil {
		return nil, f.listPasskeysErr
	}
	return append([]ports.Passkey{}, f.passkeys...), nil
}

func (f *fakeStore) GetPasskeyByCredentialID(_ context.Context, credentialID []byte) (ports.Passkey, error) {
	for _, p := range f.passkeys {
		if bytes.Equal(p.CredentialID, credentialID) {
			return p, nil
		}
	}
	return ports.Passkey{}, ports.ErrNotFound
}

func (f *fakeStore) TouchPasskey(_ context.Context, id string, credential []byte, usedAt time.Time) error {
	for i := range f.passkeys {
		if f.passkeys[i].ID == id {
			f.passkeys[i].Credential = credential
			f.passkeys[i].LastUsedAt = &usedAt
			return nil
		}
	}
	return ports.ErrNotFound
}

func (f *fakeStore) RenamePasskey(_ context.Context, id, name string) error {
	for i := range f.passkeys {
		if f.passkeys[i].ID == id {
			f.passkeys[i].Name = name
			f.renamedTo = name
			return nil
		}
	}
	return ports.ErrNotFound
}

func (f *fakeStore) DeletePasskey(_ context.Context, id string) error {
	for i := range f.passkeys {
		if f.passkeys[i].ID == id {
			f.passkeys = append(f.passkeys[:i], f.passkeys[i+1:]...)
			return nil
		}
	}
	return ports.ErrNotFound
}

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

// fakeIngestor is an in-memory ports.Ingestor.
type fakeIngestor struct {
	add          func(string) (*model.Article, error)
	addText      func(string, string, string, ports.AddTextOptions) (*model.Article, error)
	retry        func(string) error
	reEnrich     func(string, string) error
	lastAddURL   string
	lastAddText  [3]string
	lastTextOpts ports.AddTextOptions
	lastReEnrich [2]string
}

func (f *fakeIngestor) Add(_ context.Context, rawURL string) (*model.Article, error) {
	f.lastAddURL = rawURL
	if f.add != nil {
		return f.add(rawURL)
	}
	return &model.Article{ID: "art-1", Status: model.StatusQueued}, nil
}

func (f *fakeIngestor) AddText(_ context.Context, title, sourceURL, text string, opts ports.AddTextOptions) (*model.Article, error) {
	f.lastAddText = [3]string{title, sourceURL, text}
	f.lastTextOpts = opts
	if f.addText != nil {
		return f.addText(title, sourceURL, text, opts)
	}
	return &model.Article{ID: "art-1", Status: model.StatusFetched}, nil
}

func (f *fakeIngestor) Retry(_ context.Context, id string) error {
	if f.retry != nil {
		return f.retry(id)
	}
	return nil
}

func (f *fakeIngestor) ReEnrich(_ context.Context, id, mode string) error {
	f.lastReEnrich = [2]string{id, mode}
	if f.reEnrich != nil {
		return f.reEnrich(id, mode)
	}
	return nil
}

// noopWorker satisfies ports.EnrichmentWorker for tests that wire the real
// ingestor; it discards notifications.
type noopWorker struct{}

func (noopWorker) Start(context.Context) {}
func (noopWorker) Notify()               {}

// --- helpers ---------------------------------------------------------------

func newTestServer(t *testing.T, st ports.Store, ing ports.Ingestor) *Server {
	t.Helper()
	return newTestServerCfg(t, st, ing, nil)
}

// newTestServerCfg builds a test server like newTestServer but lets a test tweak
// the config (e.g. enable markdown.new) before construction.
func newTestServerCfg(t *testing.T, st ports.Store, ing ports.Ingestor, tweak func(*config.Config), opts ...Option) *Server {
	t.Helper()
	cfg := &config.Config{
		HTTPPort:          8080,
		LogLevel:          "info",
		LogFormat:         "json",
		SentryDSN:         testSentryBackendDSN,
		SentryFrontendDSN: testSentryDSN,
		SentryEnvironment: testSentryEnv,
	}
	if tweak != nil {
		tweak(cfg)
	}
	// Seed the common case: an initialized service with a valid session for
	// testToken, so existing protected-route tests authenticate with that bearer.
	// Auth-flow tests (setup/login) reset these fields after construction.
	if fs, ok := st.(*fakeStore); ok {
		fs.initialized = true
		if fs.sessions == nil {
			fs.sessions = map[string]bool{}
		}
		fs.sessions[auth.HashToken(testToken)] = true
	}
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	return New(cfg, st, ing, append([]Option{WithStaticFS(testSiteFS()), WithLogger(log)}, opts...)...)
}

// newTestStore builds a real SQLite store with an initialized account and a
// valid session for testToken.
func newTestStore(t *testing.T) (*config.Config, *store.SQLite) {
	t.Helper()
	cfg := &config.Config{
		HTTPPort:          8080,
		LogLevel:          "info",
		LogFormat:         "json",
		EnrichmentVersion: 2,
		DatabasePath:      filepath.Join(t.TempDir(), "api.db"),
	}
	st, err := store.NewSQLite(context.Background(), cfg)
	if err != nil {
		t.Fatalf("NewSQLite: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	if err := st.CreateUser(context.Background(), "tester", "not-a-real-hash"); err != nil {
		t.Fatalf("CreateUser: %v", err)
	}
	if err := st.CreateSession(context.Background(), auth.HashToken(testToken), time.Now().UTC()); err != nil {
		t.Fatalf("CreateSession: %v", err)
	}
	return cfg, st
}

// newTestServerWithStore builds a server over a real SQLite store, so the
// import endpoint is exercised end to end: persistence, deduplication and the
// GET payload all go through the database rather than a fake.
func newTestServerWithStore(t *testing.T) (*Server, *store.SQLite) {
	t.Helper()
	cfg, st := newTestStore(t)
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	return New(cfg, st, &fakeIngestor{}, WithStaticFS(testSiteFS()), WithLogger(log)), st
}

// newTestServerWithIngest builds a server over a real SQLite store wired to the
// real ingestor, so text ingestion is exercised end to end through HTTP.
func newTestServerWithIngest(t *testing.T) (*Server, *store.SQLite) {
	t.Helper()
	cfg, st := newTestStore(t)
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	ing := ingest.New(cfg, st, noopWorker{}, nil)
	return New(cfg, st, ing, WithStaticFS(testSiteFS()), WithLogger(log)), st
}

func doReq(t *testing.T, s *Server, method, target string, body any, token string) *http.Response {
	t.Helper()
	var r io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			t.Fatalf("marshal body: %v", err)
		}
		r = bytes.NewReader(b)
	}
	req, err := http.NewRequest(method, target, r)
	if err != nil {
		t.Fatalf("new request: %v", err)
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := s.App().Test(req, fiber.TestConfig{Timeout: 5 * time.Second})
	if err != nil {
		t.Fatalf("app.Test: %v", err)
	}
	return resp
}

func decode[T any](t *testing.T, resp *http.Response) T {
	t.Helper()
	var v T
	if err := json.NewDecoder(resp.Body).Decode(&v); err != nil {
		t.Fatalf("decode body: %v", err)
	}
	return v
}

// --- tests -----------------------------------------------------------------

func TestHealthzNoAuth(t *testing.T) {
	s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
	resp := doReq(t, s, http.MethodGet, "/healthz", nil, "")
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("healthz status = %d, want 200", resp.StatusCode)
	}
}

func TestAPIAuth(t *testing.T) {
	// /api/stats is behind requireAuth; only a valid session token passes.
	s := newTestServer(t, &fakeStore{}, &fakeIngestor{})

	cases := []struct {
		name  string
		token string
		want  int
	}{
		{"no token", "", http.StatusUnauthorized},
		{"bad token", "wrong", http.StatusUnauthorized},
		{"good token", testToken, http.StatusOK},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			resp := doReq(t, s, http.MethodGet, "/api/stats", nil, tc.token)
			if resp.StatusCode != tc.want {
				t.Fatalf("stats status = %d, want %d", resp.StatusCode, tc.want)
			}
		})
	}
}

// TestGetArticleRaw verifies GET /api/articles/:id/raw returns the captured raw
// LLM response, and maps a missing article to 404.
func TestGetArticleRaw(t *testing.T) {
	t.Run("success", func(t *testing.T) {
		st := &fakeStore{
			rawResult: &model.ArticleRaw{
				ID:     "a1",
				Status: model.StatusEnrichFailed,
				Error:  "llm: unmarshal enrichment content: unexpected end of JSON input",
				Raw:    `{"sentences": [ {"start_index": 0, "end_`,
			},
		}
		s := newTestServer(t, st, &fakeIngestor{})

		resp := doReq(t, s, http.MethodGet, "/api/articles/a1/raw", nil, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		got := decode[model.ArticleRaw](t, resp)
		if got.Raw != st.rawResult.Raw {
			t.Errorf("raw = %q, want %q", got.Raw, st.rawResult.Raw)
		}
		if got.Error == "" {
			t.Error("expected error message in response")
		}
	})

	t.Run("not found", func(t *testing.T) {
		st := &fakeStore{rawErr: ports.ErrNotFound}
		s := newTestServer(t, st, &fakeIngestor{})

		resp := doReq(t, s, http.MethodGet, "/api/articles/missing/raw", nil, testToken)
		if resp.StatusCode != http.StatusNotFound {
			t.Fatalf("status = %d, want 404", resp.StatusCode)
		}
	})
}

// TestConfigPublicAuthFlag verifies /api/config is reachable without a token and
// reports the setup/auth flags so the client can route to /setup or /login.
func TestConfigPublicAuthFlag(t *testing.T) {
	t.Run("uninitialized", func(t *testing.T) {
		st := &fakeStore{}
		s := newTestServer(t, st, &fakeIngestor{})
		st.initialized = false
		st.sessions = map[string]bool{}

		resp := doReq(t, s, http.MethodGet, "/api/config", nil, "")
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		got := decode[model.ConfigResponse](t, resp)
		if got.Auth.Initialized || got.Auth.Authenticated {
			t.Errorf("auth = %+v, want both false", got.Auth)
		}
	})

	t.Run("initialized but unauthenticated", func(t *testing.T) {
		st := &fakeStore{metas: []model.ArticleMeta{{ID: "a1"}}}
		s := newTestServer(t, st, &fakeIngestor{})

		resp := doReq(t, s, http.MethodGet, "/api/config", nil, "")
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		got := decode[model.ConfigResponse](t, resp)
		if !got.Auth.Initialized || got.Auth.Authenticated {
			t.Errorf("auth = %+v, want initialized && !authenticated", got.Auth)
		}
		if len(got.Articles) != 0 {
			t.Errorf("unauthenticated config leaked %d articles", len(got.Articles))
		}
	})

	t.Run("authenticated", func(t *testing.T) {
		st := &fakeStore{metas: []model.ArticleMeta{{ID: "a1"}}}
		s := newTestServer(t, st, &fakeIngestor{})

		resp := doReq(t, s, http.MethodGet, "/api/config", nil, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		got := decode[model.ConfigResponse](t, resp)
		if !got.Auth.Initialized || !got.Auth.Authenticated {
			t.Errorf("auth = %+v, want both true", got.Auth)
		}
		if len(got.Articles) != 1 {
			t.Errorf("articles = %d, want 1", len(got.Articles))
		}
	})
}

// TestConfigSentry verifies the browser Sentry block is delivered via
// /api/config to BOTH unauthenticated and authenticated callers (so reporting
// works on /login and /setup), carrying the configured DSN/environment and the
// server version as the release.
func TestConfigSentry(t *testing.T) {
	assertSentry := func(t *testing.T, got model.SentryConfig) {
		t.Helper()
		if got.DSN != testSentryDSN {
			t.Errorf("sentry.dsn = %q, want %q", got.DSN, testSentryDSN)
		}
		if got.Environment != testSentryEnv {
			t.Errorf("sentry.environment = %q, want %q", got.Environment, testSentryEnv)
		}
		if got.Release != version.Version {
			t.Errorf("sentry.release = %q, want %q", got.Release, version.Version)
		}
	}

	t.Run("unauthenticated", func(t *testing.T) {
		st := &fakeStore{metas: []model.ArticleMeta{{ID: "a1"}}}
		s := newTestServer(t, st, &fakeIngestor{})

		resp := doReq(t, s, http.MethodGet, "/api/config", nil, "")
		got := decode[model.ConfigResponse](t, resp)
		assertSentry(t, got.Sentry)
	})

	t.Run("authenticated", func(t *testing.T) {
		st := &fakeStore{metas: []model.ArticleMeta{{ID: "a1"}}}
		s := newTestServer(t, st, &fakeIngestor{})

		resp := doReq(t, s, http.MethodGet, "/api/config", nil, testToken)
		got := decode[model.ConfigResponse](t, resp)
		assertSentry(t, got.Sentry)

		// ServerInfo carries the same vars for the settings UI, but with MASKED
		// DSNs — the raw secrets must never appear there.
		si := got.ServerInfo
		if strings.Contains(si.SentryDSN, "secretkey") || !strings.Contains(si.SentryDSN, "*") {
			t.Errorf("server_info.sentry_dsn = %q, want masked", si.SentryDSN)
		}
		if strings.Contains(si.SentryFrontendDSN, "public@") || !strings.Contains(si.SentryFrontendDSN, "*") {
			t.Errorf("server_info.sentry_frontend_dsn = %q, want masked", si.SentryFrontendDSN)
		}
		if si.SentryEnvironment != testSentryEnv {
			t.Errorf("server_info.sentry_environment = %q, want %q", si.SentryEnvironment, testSentryEnv)
		}
	})
}

func TestMaskSecret(t *testing.T) {
	tests := []struct {
		name string
		in   string
		want string
	}{
		{"empty stays empty", "", ""},
		{"short fully masked", "abcd", "****"},
		{"reveals last four", "abcdefgh", "****efgh"},
		{"caps the asterisk run", "0123456789abcdefghijklmnop", "************mnop"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			if got := maskSecret(tc.in); got != tc.want {
				t.Errorf("maskSecret(%q) = %q, want %q", tc.in, got, tc.want)
			}
		})
	}
}

func TestSetup(t *testing.T) {
	t.Run("first run creates user and returns token", func(t *testing.T) {
		st := &fakeStore{}
		s := newTestServer(t, st, &fakeIngestor{})
		st.initialized = false
		st.sessions = map[string]bool{}

		body := model.SetupRequest{Username: "alice", Password: "hunter2!!"}
		resp := doReq(t, s, http.MethodPost, "/api/setup", body, "")
		if resp.StatusCode != http.StatusCreated {
			t.Fatalf("status = %d, want 201", resp.StatusCode)
		}
		got := decode[model.AuthResponse](t, resp)
		if got.Token == "" || got.Username != "alice" {
			t.Fatalf("response = %+v", got)
		}
		// The returned token must authenticate subsequent requests.
		ok, _ := st.SessionExists(context.Background(), auth.HashToken(got.Token))
		if !ok {
			t.Error("issued token was not persisted as a session")
		}
		if st.user == nil || st.user.Username != "alice" || st.user.PasswordHash == "hunter2!!" {
			t.Errorf("user not stored with a hashed password: %+v", st.user)
		}
	})

	t.Run("rejects short password", func(t *testing.T) {
		st := &fakeStore{}
		s := newTestServer(t, st, &fakeIngestor{})
		st.initialized = false

		body := model.SetupRequest{Username: "alice", Password: "short"}
		resp := doReq(t, s, http.MethodPost, "/api/setup", body, "")
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
	})

	t.Run("conflict when already initialized", func(t *testing.T) {
		st := &fakeStore{createUserErr: ports.ErrAlreadyInitialized}
		s := newTestServer(t, st, &fakeIngestor{})

		body := model.SetupRequest{Username: "alice", Password: "hunter2!!"}
		resp := doReq(t, s, http.MethodPost, "/api/setup", body, "")
		if resp.StatusCode != http.StatusConflict {
			t.Fatalf("status = %d, want 409", resp.StatusCode)
		}
	})
}

func TestLogin(t *testing.T) {
	hash, err := auth.HashPassword("hunter2!!")
	if err != nil {
		t.Fatalf("hash: %v", err)
	}

	t.Run("valid credentials issue a token", func(t *testing.T) {
		st := &fakeStore{user: &model.User{Username: "alice", PasswordHash: hash}}
		s := newTestServer(t, st, &fakeIngestor{})

		body := model.LoginRequest{Username: "alice", Password: "hunter2!!"}
		resp := doReq(t, s, http.MethodPost, "/api/login", body, "")
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		got := decode[model.AuthResponse](t, resp)
		if got.Token == "" {
			t.Fatal("expected a token")
		}
		ok, _ := st.SessionExists(context.Background(), auth.HashToken(got.Token))
		if !ok {
			t.Error("issued token was not persisted as a session")
		}
	})

	t.Run("wrong password is 401", func(t *testing.T) {
		st := &fakeStore{user: &model.User{Username: "alice", PasswordHash: hash}}
		s := newTestServer(t, st, &fakeIngestor{})

		body := model.LoginRequest{Username: "alice", Password: "nope"}
		resp := doReq(t, s, http.MethodPost, "/api/login", body, "")
		if resp.StatusCode != http.StatusUnauthorized {
			t.Fatalf("status = %d, want 401", resp.StatusCode)
		}
	})

	t.Run("unknown user is 401", func(t *testing.T) {
		st := &fakeStore{}
		s := newTestServer(t, st, &fakeIngestor{})
		st.user = nil

		body := model.LoginRequest{Username: "bob", Password: "whatever1"}
		resp := doReq(t, s, http.MethodPost, "/api/login", body, "")
		if resp.StatusCode != http.StatusUnauthorized {
			t.Fatalf("status = %d, want 401", resp.StatusCode)
		}
	})

	t.Run("brute-force lockout after repeated failures", func(t *testing.T) {
		st := &fakeStore{user: &model.User{Username: "alice", PasswordHash: hash}}
		s := newTestServer(t, st, &fakeIngestor{})
		// Enable the guard with a small threshold (the test cfg disables it).
		s.loginGuard = newLoginGuard(3, 15*time.Minute, 15*time.Minute)

		bad := model.LoginRequest{Username: "alice", Password: "nope"}
		for i := range 3 {
			resp := doReq(t, s, http.MethodPost, "/api/login", bad, "")
			if resp.StatusCode != http.StatusUnauthorized {
				t.Fatalf("failure %d: status = %d, want 401", i+1, resp.StatusCode)
			}
		}

		// The 4th attempt is locked out, even with the *correct* password.
		good := model.LoginRequest{Username: "alice", Password: "hunter2!!"}
		resp := doReq(t, s, http.MethodPost, "/api/login", good, "")
		if resp.StatusCode != http.StatusTooManyRequests {
			t.Fatalf("locked attempt: status = %d, want 429", resp.StatusCode)
		}
		if ra := resp.Header.Get("Retry-After"); ra == "" {
			t.Error("expected a Retry-After header on lockout")
		}
	})

	t.Run("pre-setup attempts count toward lockout", func(t *testing.T) {
		// No user yet (GetUser -> ErrNotFound). A script hammering /login before
		// setup must still be throttled rather than getting unlimited free tries.
		st := &fakeStore{}
		s := newTestServer(t, st, &fakeIngestor{})
		st.user = nil
		s.loginGuard = newLoginGuard(3, 15*time.Minute, 15*time.Minute)

		attempt := model.LoginRequest{Username: "anyone", Password: "whatever1"}
		for i := range 3 {
			resp := doReq(t, s, http.MethodPost, "/api/login", attempt, "")
			if resp.StatusCode != http.StatusUnauthorized {
				t.Fatalf("pre-setup attempt %d: status = %d, want 401", i+1, resp.StatusCode)
			}
		}
		// The 4th attempt is now locked out (429) — the ErrNotFound branch records
		// failures too.
		resp := doReq(t, s, http.MethodPost, "/api/login", attempt, "")
		if resp.StatusCode != http.StatusTooManyRequests {
			t.Fatalf("post-threshold pre-setup attempt: status = %d, want 429", resp.StatusCode)
		}
	})

	t.Run("successful login resets the failure streak", func(t *testing.T) {
		st := &fakeStore{user: &model.User{Username: "alice", PasswordHash: hash}}
		s := newTestServer(t, st, &fakeIngestor{})
		s.loginGuard = newLoginGuard(3, 15*time.Minute, 15*time.Minute)

		bad := model.LoginRequest{Username: "alice", Password: "nope"}
		for range 2 {
			doReq(t, s, http.MethodPost, "/api/login", bad, "")
		}
		// A success clears the 2 prior failures.
		good := model.LoginRequest{Username: "alice", Password: "hunter2!!"}
		if resp := doReq(t, s, http.MethodPost, "/api/login", good, ""); resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		// Two more failures must NOT lock out (streak was reset to zero).
		for i := range 2 {
			resp := doReq(t, s, http.MethodPost, "/api/login", bad, "")
			if resp.StatusCode != http.StatusUnauthorized {
				t.Fatalf("post-reset failure %d: status = %d, want 401", i+1, resp.StatusCode)
			}
		}
	})
}

func TestLogout(t *testing.T) {
	st := &fakeStore{}
	s := newTestServer(t, st, &fakeIngestor{})

	resp := doReq(t, s, http.MethodPost, "/api/logout", nil, testToken)
	if resp.StatusCode != http.StatusNoContent {
		t.Fatalf("status = %d, want 204", resp.StatusCode)
	}
	// The session must be gone after logout.
	if ok, _ := st.SessionExists(context.Background(), auth.HashToken(testToken)); ok {
		t.Error("session still present after logout")
	}
	// And a subsequent protected request with the same token is rejected.
	resp2 := doReq(t, s, http.MethodGet, "/api/stats", nil, testToken)
	if resp2.StatusCode != http.StatusUnauthorized {
		t.Fatalf("post-logout stats status = %d, want 401", resp2.StatusCode)
	}
}

func TestConfigReturnsSettingsAndArticles(t *testing.T) {
	boundary := int32(42)
	st := &fakeStore{
		settings: model.Settings{CEFRLevel: model.CEFRB1, TargetLanguage: "ru"},
		metas: []model.ArticleMeta{
			{ID: "a1", Title: "One", Status: model.StatusEnriched},
			{ID: "a2", Title: "Two", Status: model.StatusQueued},
		},
		progress:  []model.Progress{{ArticleID: "a1", Position: 5, ReadBoundary: &boundary}},
		collapsed: []model.ThreadCollapse{{ArticleID: "a1", Collapsed: []int{4}}},
	}
	s := newTestServer(t, st, &fakeIngestor{})

	resp := doReq(t, s, http.MethodGet, "/api/config", nil, testToken)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
	got := decode[model.ConfigResponse](t, resp)
	if got.Settings.CEFRLevel != model.CEFRB1 {
		t.Errorf("cefr = %q, want B1", got.Settings.CEFRLevel)
	}
	if len(got.Articles) != 2 {
		t.Errorf("articles = %d, want 2", len(got.Articles))
	}
	if len(got.Progress) != 1 || got.Progress[0].ReadBoundary == nil || *got.Progress[0].ReadBoundary != boundary {
		t.Errorf("progress = %+v, want one record with read_boundary %d", got.Progress, boundary)
	}
	if len(got.Collapsed) != 1 || len(got.Collapsed[0].Collapsed) != 1 {
		t.Errorf("collapsed = %v, want the folded branches of a1", got.Collapsed)
	}
	if got.ServerTime.IsZero() {
		t.Error("server_time should be set")
	}
}

func TestConfigSinceParsing(t *testing.T) {
	st := &fakeStore{}
	s := newTestServer(t, st, &fakeIngestor{})

	when := "2026-01-02T15:04:05Z"
	resp := doReq(t, s, http.MethodGet, "/api/config?since="+when, nil, testToken)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
	want, _ := time.Parse(time.RFC3339, when)
	if !st.lastSinceMeta.Equal(want) {
		t.Errorf("since passed to store = %v, want %v", st.lastSinceMeta, want)
	}

	bad := doReq(t, s, http.MethodGet, "/api/config?since=not-a-time", nil, testToken)
	if bad.StatusCode != http.StatusBadRequest {
		t.Errorf("bad since status = %d, want 400", bad.StatusCode)
	}
}

func TestAddArticle(t *testing.T) {
	ing := &fakeIngestor{
		add: func(string) (*model.Article, error) {
			return &model.Article{ID: "new-id", Status: model.StatusQueued}, nil
		},
	}
	s := newTestServer(t, &fakeStore{}, ing)

	resp := doReq(t, s, http.MethodPost, "/api/articles", model.AddArticleRequest{URL: "https://example.com/x"}, testToken)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("status = %d, want 201", resp.StatusCode)
	}
	got := decode[model.AddArticleResponse](t, resp)
	if got.ID != "new-id" || got.Status != model.StatusQueued {
		t.Errorf("got %+v, want {new-id pending}", got)
	}
	if ing.lastAddURL != "https://example.com/x" {
		t.Errorf("ingestor got url %q", ing.lastAddURL)
	}
}

func TestAddArticleMissingURL(t *testing.T) {
	s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
	resp := doReq(t, s, http.MethodPost, "/api/articles", model.AddArticleRequest{URL: ""}, testToken)
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("status = %d, want 400", resp.StatusCode)
	}
}

func TestAddArticleServerError(t *testing.T) {
	// Add no longer fetches, so transport/extract failures don't surface here;
	// any non-URL error from Add maps to a 500.
	ing := &fakeIngestor{
		add: func(string) (*model.Article, error) { return nil, errors.New("boom") },
	}
	s := newTestServer(t, &fakeStore{}, ing)
	resp := doReq(t, s, http.MethodPost, "/api/articles", model.AddArticleRequest{URL: "https://example.com/x"}, testToken)
	if resp.StatusCode != http.StatusInternalServerError {
		t.Fatalf("status = %d, want 500", resp.StatusCode)
	}
}

// TestAddArticleTextAudio posts a short transcript through the text path and
// verifies the stored record keeps its author and audio kind, and is forced to
// Markdown even though a single timestamp link is below the prose heuristic's
// threshold.
func TestAddArticleTextAudio(t *testing.T) {
	s, st := newTestServerWithIngest(t)
	ctx := context.Background()

	const body = "Welcome to the talk.\n\n[00:00](https://youtu.be/abc?t=0) Intro."
	payload := model.AddArticleRequest{
		Text:       body,
		URL:        "https://www.youtube.com/watch?v=abc",
		Title:      "Talk",
		Author:     "Example Channel",
		SourceType: model.SourceTypeAudio,
	}

	resp := doReq(t, s, http.MethodPost, "/api/articles", payload, testToken)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("status = %d, want 201", resp.StatusCode)
	}
	created := decode[model.AddArticleResponse](t, resp)

	stored, err := st.GetArticleByHash(ctx, ingest.URLHash("text:"+body))
	if err != nil {
		t.Fatalf("GetArticleByHash: %v", err)
	}
	if stored.ID != created.ID {
		t.Errorf("stored id = %q, want %q", stored.ID, created.ID)
	}
	if stored.Author != "Example Channel" {
		t.Errorf("author = %q, want %q", stored.Author, "Example Channel")
	}
	if stored.SourceType != model.SourceTypeAudio {
		t.Errorf("source_type = %q, want %q", stored.SourceType, model.SourceTypeAudio)
	}
	if stored.ContentFormat != model.ContentFormatMarkdown {
		t.Errorf("content_format = %q, want %q", stored.ContentFormat, model.ContentFormatMarkdown)
	}
	if stored.SourceDomain != "www.youtube.com" {
		t.Errorf("source_domain = %q, want %q", stored.SourceDomain, "www.youtube.com")
	}
	if stored.URLHash != ingest.URLHash("text:"+body) {
		t.Errorf("url_hash = %q, want the text hash", stored.URLHash)
	}

	// Re-posting the same transcript is transparently deduplicated.
	dup := doReq(t, s, http.MethodPost, "/api/articles", payload, testToken)
	if dup.StatusCode != http.StatusCreated {
		t.Fatalf("duplicate status = %d, want 201", dup.StatusCode)
	}
	if again := decode[model.AddArticleResponse](t, dup); again.ID != created.ID {
		t.Errorf("duplicate id = %q, want %q", again.ID, created.ID)
	}
	metas, err := st.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 1 {
		t.Errorf("library has %d articles, want 1", len(metas))
	}
}

// TestAddArticleTextRejectsUnsupportedSourceType covers the values the text path
// does not accept: discussion threads are produced by the fetch pipeline, and
// unknown kinds must not reach storage.
func TestAddArticleTextRejectsUnsupportedSourceType(t *testing.T) {
	s, st := newTestServerWithIngest(t)

	for _, sourceType := range []string{"video", model.SourceTypeComments} {
		resp := doReq(t, s, http.MethodPost, "/api/articles", model.AddArticleRequest{
			Text:       "Body text",
			SourceType: sourceType,
		}, testToken)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("source_type %q: status = %d, want 400", sourceType, resp.StatusCode)
		}
		if got := decode[apiError](t, resp); got.Error != "unsupported source_type" {
			t.Errorf("source_type %q: error = %q, want %q", sourceType, got.Error, "unsupported source_type")
		}
	}

	metas, err := st.ListArticleMeta(context.Background(), time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 0 {
		t.Errorf("rejected requests stored %d articles, want 0", len(metas))
	}
}

// TestAddArticleTextDefaultsToArticle keeps the pre-audio contract: an omitted
// source_type stores an article and leaves format detection to the prose
// heuristic.
func TestAddArticleTextDefaultsToArticle(t *testing.T) {
	s, st := newTestServerWithIngest(t)

	const body = "Plain pasted prose without any structure."
	resp := doReq(t, s, http.MethodPost, "/api/articles", model.AddArticleRequest{Text: body}, testToken)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("status = %d, want 201", resp.StatusCode)
	}

	stored, err := st.GetArticleByHash(context.Background(), ingest.URLHash("text:"+body))
	if err != nil {
		t.Fatalf("GetArticleByHash: %v", err)
	}
	if stored.SourceType != model.SourceTypeArticle {
		t.Errorf("source_type = %q, want %q", stored.SourceType, model.SourceTypeArticle)
	}
	if stored.ContentFormat != model.ContentFormatPlain {
		t.Errorf("content_format = %q, want %q", stored.ContentFormat, model.ContentFormatPlain)
	}
	if stored.Author != "" {
		t.Errorf("author = %q, want empty", stored.Author)
	}
}

// TestAddArticleTextAuthorCapped checks the 200-rune author bound over HTTP: a
// long multi-byte label is truncated without splitting a rune.
func TestAddArticleTextAuthorCapped(t *testing.T) {
	s, st := newTestServerWithIngest(t)

	const body = "Spoken words."
	long := strings.Repeat("é", 250)
	resp := doReq(t, s, http.MethodPost, "/api/articles", model.AddArticleRequest{
		Text:   body,
		Author: long,
	}, testToken)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("status = %d, want 201", resp.StatusCode)
	}

	stored, err := st.GetArticleByHash(context.Background(), ingest.URLHash("text:"+body))
	if err != nil {
		t.Fatalf("GetArticleByHash: %v", err)
	}
	if !utf8.ValidString(stored.Author) {
		t.Errorf("author is not valid UTF-8: %q", stored.Author)
	}
	if n := utf8.RuneCountInString(stored.Author); n != 200 {
		t.Errorf("author length = %d runes, want 200", n)
	}
}

// importBodyText is the text importPayload tokenizes. The token offsets in
// importPayload index exactly this string.
const importBodyText = "Hello world. A second sentence."

// importPayload builds a valid POST /api/articles/import body for an enriched
// web article.
func importPayload() model.ImportArticleRequest {
	return model.ImportArticleRequest{
		SourceURL:     "https://example.com/story?utm_source=feed#top",
		Title:         "Story",
		Author:        "Ann",
		Lang:          "en",
		SourceDomain:  "example.com",
		SourceType:    model.SourceTypeArticle,
		ContentFormat: model.ContentFormatPlain,
		OriginalText:  importBodyText,
		Tokens: []model.Token{
			{Index: 0, Text: "Hello", Start: 0, End: 5},
			{Index: 1, Text: "world", Start: 6, End: 11},
			{Index: 2, Text: "A", Start: 13, End: 14},
			{Index: 3, Text: "second", Start: 15, End: 21},
			{Index: 4, Text: "sentence", Start: 22, End: 30},
		},
		Enrichment: &model.Enrichment{
			DifficultWords: []model.DifficultWord{
				{TokenIndex: 1, Lemma: "world", Translation: "mir", CEFRLevel: model.CEFRB1},
			},
			Phrases: []model.Phrase{
				{StartIndex: 2, EndIndex: 3, Type: model.PhraseTypeTerm, Text: "A second", Translation: "vtoroy"},
			},
			Sentences: []model.Sentence{
				{StartIndex: 0, EndIndex: 1, Translation: "Privet mir"},
				{StartIndex: 2, EndIndex: 4, Translation: "Vtoroe predlozhenie"},
			},
			Glossary: []model.GlossaryItem{{Term: "world", Definition: "the earth"}},
		},
		EnrichmentVersion:  2,
		EnrichmentCoverage: 1,
		Summary:            "A short summary.",
		LLMModel:           "phone-model",
		Pinned:             true,
	}
}

// TestImportArticleEnrichedWebArticle imports a pre-enriched article and reads
// it back through the normal reader payload, proving the text, tokens,
// enrichment and summary survive without any worker running.
func TestImportArticleEnrichedWebArticle(t *testing.T) {
	s, st := newTestServerWithStore(t)
	ctx := context.Background()

	body := importPayload()
	createdAt := time.Date(2026, 3, 1, 10, 0, 0, 0, time.UTC)
	enrichedAt := time.Date(2026, 3, 1, 10, 5, 0, 0, time.UTC)
	body.CreatedAt = createdAt
	body.EnrichedAt = enrichedAt

	resp := doReq(t, s, http.MethodPost, "/api/articles/import", body, testToken)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("status = %d, want 201", resp.StatusCode)
	}
	meta := decode[model.ArticleMeta](t, resp)
	if meta.ID == "" {
		t.Fatal("response id is empty")
	}
	if meta.Status != model.StatusEnriched {
		t.Errorf("status = %q, want %q", meta.Status, model.StatusEnriched)
	}
	if meta.TokenCount != len(body.Tokens) {
		t.Errorf("token count = %d, want %d", meta.TokenCount, len(body.Tokens))
	}
	if meta.Summary != body.Summary || meta.LLMModel != body.LLMModel {
		t.Errorf("summary/model = %q/%q", meta.Summary, meta.LLMModel)
	}
	if meta.EnrichmentVersion != body.EnrichmentVersion {
		t.Errorf("enrichment version = %d, want %d", meta.EnrichmentVersion, body.EnrichmentVersion)
	}
	if meta.EnrichmentCoverage != body.EnrichmentCoverage {
		t.Errorf("coverage = %v, want %v", meta.EnrichmentCoverage, body.EnrichmentCoverage)
	}
	if !meta.Pinned {
		t.Error("pinned = false, want true")
	}
	if !meta.CreatedAt.Equal(createdAt) || !meta.EnrichedAt.Equal(enrichedAt) {
		t.Errorf("timestamps = %v/%v, want the imported %v/%v", meta.CreatedAt, meta.EnrichedAt, createdAt, enrichedAt)
	}

	// The stored hash follows the ingestion rule, so a later POST /api/articles
	// for the same link deduplicates against this import.
	stored, err := st.GetArticle(ctx, meta.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	wantHash := ingest.URLHash("https://example.com/story")
	if stored.URLHash != wantHash {
		t.Errorf("url_hash = %q, want %q", stored.URLHash, wantHash)
	}
	if stored.SourceURL != "https://example.com/story" {
		t.Errorf("source_url = %q, want the normalized URL", stored.SourceURL)
	}

	read := doReq(t, s, http.MethodGet, "/api/articles/"+meta.ID, nil, testToken)
	if read.StatusCode != http.StatusOK {
		t.Fatalf("GET payload status = %d, want 200", read.StatusCode)
	}
	payload := decode[model.ArticlePayload](t, read)
	if payload.OriginalText != body.OriginalText {
		t.Errorf("original_text = %q", payload.OriginalText)
	}
	if len(payload.Tokens) != len(body.Tokens) {
		t.Errorf("tokens = %d, want %d", len(payload.Tokens), len(body.Tokens))
	}
	if payload.Summary != body.Summary {
		t.Errorf("payload summary = %q", payload.Summary)
	}
	if payload.Enrichment == nil {
		t.Fatal("payload enrichment is nil")
	}
	if len(payload.Enrichment.Sentences) != len(body.Enrichment.Sentences) {
		t.Errorf("sentences = %d, want %d", len(payload.Enrichment.Sentences), len(body.Enrichment.Sentences))
	}

	// The import rides the normal library listing, so a fresh client sync sees it.
	cfg := doReq(t, s, http.MethodGet, "/api/config", nil, testToken)
	if cfg.StatusCode != http.StatusOK {
		t.Fatalf("config status = %d, want 200", cfg.StatusCode)
	}
	got := decode[model.ConfigResponse](t, cfg)
	if len(got.Articles) != 1 || got.Articles[0].ID != meta.ID {
		t.Errorf("config articles = %+v, want the imported article", got.Articles)
	}
}

// TestImportArticleTextDeduplication imports pasted text twice: the second
// import is a dedup hit keyed on the text hash POST /api/articles uses.
func TestImportArticleTextDeduplication(t *testing.T) {
	s, st := newTestServerWithStore(t)
	ctx := context.Background()

	body := importPayload()
	body.SourceURL = ""
	body.SourceDomain = ""

	first := doReq(t, s, http.MethodPost, "/api/articles/import", body, testToken)
	if first.StatusCode != http.StatusCreated {
		t.Fatalf("first status = %d, want 201", first.StatusCode)
	}
	created := decode[model.ArticleMeta](t, first)

	second := body
	second.Title = "A different title"
	second.Enrichment = nil
	again := doReq(t, s, http.MethodPost, "/api/articles/import", second, testToken)
	if again.StatusCode != http.StatusOK {
		t.Fatalf("second status = %d, want 200", again.StatusCode)
	}
	deduped := decode[model.ArticleMeta](t, again)
	if deduped.ID != created.ID {
		t.Errorf("second id = %q, want %q", deduped.ID, created.ID)
	}
	if deduped.Status != model.StatusEnriched {
		t.Errorf("second status = %q, want the enriched record preserved", deduped.Status)
	}

	// The text-only hash matches the pasted-text rule, so both entry points
	// deduplicate against each other.
	stored, err := st.GetArticle(ctx, created.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	if want := ingest.URLHash("text:" + importBodyText); stored.URLHash != want {
		t.Errorf("url_hash = %q, want %q", stored.URLHash, want)
	}

	metas, err := st.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 1 {
		t.Errorf("library has %d articles, want 1", len(metas))
	}
}

// TestImportArticleAudioSourceType verifies the import path accepts a transcript
// as audio and preserves its Markdown format.
func TestImportArticleAudioSourceType(t *testing.T) {
	s, st := newTestServerWithStore(t)
	ctx := context.Background()

	body := importPayload()
	body.SourceType = model.SourceTypeAudio
	body.ContentFormat = model.ContentFormatMarkdown

	resp := doReq(t, s, http.MethodPost, "/api/articles/import", body, testToken)
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("status = %d, want 201", resp.StatusCode)
	}
	meta := decode[model.ArticleMeta](t, resp)
	if meta.SourceType != model.SourceTypeAudio {
		t.Errorf("meta source_type = %q, want %q", meta.SourceType, model.SourceTypeAudio)
	}

	stored, err := st.GetArticle(ctx, meta.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	if stored.SourceType != model.SourceTypeAudio {
		t.Errorf("source_type = %q, want %q", stored.SourceType, model.SourceTypeAudio)
	}
	if stored.ContentFormat != model.ContentFormatMarkdown {
		t.Errorf("content_format = %q, want %q", stored.ContentFormat, model.ContentFormatMarkdown)
	}
}

// TestImportArticleDuplicateEnrichedURL imports the same link twice: the second
// call answers 200 with the existing server id and does not duplicate the row.
func TestImportArticleDuplicateEnrichedURL(t *testing.T) {
	s, st := newTestServerWithStore(t)
	ctx := context.Background()

	body := importPayload()
	first := doReq(t, s, http.MethodPost, "/api/articles/import", body, testToken)
	if first.StatusCode != http.StatusCreated {
		t.Fatalf("first status = %d, want 201", first.StatusCode)
	}
	created := decode[model.ArticleMeta](t, first)

	second := body
	second.Title = "Overwritten?"
	second.Summary = "Overwritten summary."
	again := doReq(t, s, http.MethodPost, "/api/articles/import", second, testToken)
	if again.StatusCode != http.StatusOK {
		t.Fatalf("second status = %d, want 200", again.StatusCode)
	}
	deduped := decode[model.ArticleMeta](t, again)
	if deduped.ID != created.ID {
		t.Errorf("second id = %q, want %q", deduped.ID, created.ID)
	}
	if deduped.Title != body.Title || deduped.Summary != body.Summary {
		t.Errorf("existing record was overwritten: %+v", deduped)
	}

	metas, err := st.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 1 {
		t.Errorf("library has %d articles, want 1", len(metas))
	}
}

// TestImportArticlePromotesQueuedArticle covers the migration case where the
// server already queued the link: the import promotes that row instead of
// inserting a second one.
func TestImportArticlePromotesQueuedArticle(t *testing.T) {
	s, st := newTestServerWithStore(t)
	ctx := context.Background()

	normalized, err := ingest.NormalizeURL("https://example.com/story")
	if err != nil {
		t.Fatalf("NormalizeURL: %v", err)
	}
	queued := &model.Article{
		ID:                store.NewID(),
		SourceURL:         normalized,
		URLHash:           ingest.URLHash(normalized),
		Title:             "Queued",
		Status:            model.StatusQueued,
		EnrichmentVersion: 2,
		Pinned:            true,
		CreatedAt:         time.Now().UTC().Add(-time.Hour).Truncate(time.Second),
		UpdatedAt:         time.Now().UTC().Add(-time.Hour).Truncate(time.Second),
	}
	if err := st.CreateArticle(ctx, queued); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	resp := doReq(t, s, http.MethodPost, "/api/articles/import", importPayload(), testToken)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200 for a promoted article", resp.StatusCode)
	}
	meta := decode[model.ArticleMeta](t, resp)
	if meta.ID != queued.ID {
		t.Errorf("id = %q, want the queued %q", meta.ID, queued.ID)
	}
	if meta.Status != model.StatusEnriched {
		t.Errorf("status = %q, want %q", meta.Status, model.StatusEnriched)
	}

	read := doReq(t, s, http.MethodGet, "/api/articles/"+meta.ID, nil, testToken)
	if read.StatusCode != http.StatusOK {
		t.Fatalf("GET payload status = %d, want 200", read.StatusCode)
	}
	payload := decode[model.ArticlePayload](t, read)
	if payload.OriginalText != importBodyText || payload.Enrichment == nil {
		t.Errorf("promoted payload = %q enrichment=%v", payload.OriginalText, payload.Enrichment)
	}
}

// TestImportArticleValidation covers the request-shape rejections: every case
// must answer 400 with a message and store nothing.
func TestImportArticleValidation(t *testing.T) {
	outOfBounds := importPayload()
	outOfBounds.Tokens = append([]model.Token{}, outOfBounds.Tokens...)
	outOfBounds.Tokens[4].End = len(outOfBounds.OriginalText) + 1

	textMismatch := importPayload()
	textMismatch.Tokens = append([]model.Token{}, textMismatch.Tokens...)
	textMismatch.Tokens[0].Text = "Jello"

	overlapping := importPayload()
	overlapping.Tokens = append([]model.Token{}, overlapping.Tokens...)
	overlapping.Tokens[1].Start = 0
	overlapping.Tokens[1].End = 5
	overlapping.Tokens[1].Text = "Hello"

	badWordIndex := importPayload()
	badWordIndex.Enrichment = &model.Enrichment{
		DifficultWords: []model.DifficultWord{{TokenIndex: 99, Translation: "x"}},
	}
	badCEFR := importPayload()
	badCEFR.Enrichment = &model.Enrichment{
		DifficultWords: []model.DifficultWord{{TokenIndex: 0, Translation: "x", CEFRLevel: "Z9"}},
	}
	badPhraseRange := importPayload()
	badPhraseRange.Enrichment = &model.Enrichment{
		Phrases: []model.Phrase{{StartIndex: 2, EndIndex: 99, Type: model.PhraseTypeTerm, Text: "x", Translation: "y"}},
	}
	badPhraseType := importPayload()
	badPhraseType.Enrichment = &model.Enrichment{
		Phrases: []model.Phrase{{StartIndex: 0, EndIndex: 1, Type: "sentence", Text: "Hello world", Translation: "y"}},
	}
	badSentence := importPayload()
	badSentence.Enrichment = &model.Enrichment{
		Sentences: []model.Sentence{{StartIndex: 3, EndIndex: 1, Translation: "x"}},
	}
	badGlossary := importPayload()
	badGlossary.Enrichment = &model.Enrichment{
		Glossary: []model.GlossaryItem{{Term: "", Definition: "x"}},
	}

	cases := []struct {
		name string
		body model.ImportArticleRequest
	}{
		{"missing text", model.ImportArticleRequest{Tokens: importPayload().Tokens}},
		{"blank text", func() model.ImportArticleRequest {
			b := importPayload()
			b.OriginalText = "   "
			return b
		}()},
		{"missing tokens", func() model.ImportArticleRequest {
			b := importPayload()
			b.Tokens = nil
			return b
		}()},
		{"token index gap", func() model.ImportArticleRequest {
			b := importPayload()
			b.Tokens = append([]model.Token{}, b.Tokens...)
			b.Tokens[1].Index = 7
			return b
		}()},
		{"token offset outside text", outOfBounds},
		{"token text mismatch", textMismatch},
		{"tokens overlap", overlapping},
		{"invalid source type", func() model.ImportArticleRequest {
			b := importPayload()
			b.SourceType = "video"
			return b
		}()},
		{"invalid content format", func() model.ImportArticleRequest {
			b := importPayload()
			b.ContentFormat = "html"
			return b
		}()},
		{"invalid source url", func() model.ImportArticleRequest {
			b := importPayload()
			b.SourceURL = "ftp://example.com/story"
			return b
		}()},
		{"negative enrichment version", func() model.ImportArticleRequest {
			b := importPayload()
			b.EnrichmentVersion = -1
			return b
		}()},
		{"coverage above one", func() model.ImportArticleRequest {
			b := importPayload()
			b.EnrichmentCoverage = 1.5
			return b
		}()},
		{"coverage below zero", func() model.ImportArticleRequest {
			b := importPayload()
			b.EnrichmentCoverage = -0.1
			return b
		}()},
		{"word token index outside tokens", badWordIndex},
		{"invalid cefr level", badCEFR},
		{"phrase range outside tokens", badPhraseRange},
		{"invalid phrase type", badPhraseType},
		{"sentence range inverted", badSentence},
		{"glossary term missing", badGlossary},
	}

	s, st := newTestServerWithStore(t)
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			resp := doReq(t, s, http.MethodPost, "/api/articles/import", tc.body, testToken)
			if resp.StatusCode != http.StatusBadRequest {
				t.Fatalf("status = %d, want 400", resp.StatusCode)
			}
			got := decode[apiError](t, resp)
			if got.Error == "" {
				t.Error("expected an error message")
			}
		})
	}

	metas, err := st.ListArticleMeta(context.Background(), time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 0 {
		t.Errorf("rejected imports stored %d articles, want 0", len(metas))
	}
}

// TestValidateImportArticleRequestTextTooLarge checks the text bound directly:
// the request body cap sits below it in the transport, so this rule cannot be
// reached over HTTP.
func TestValidateImportArticleRequestTextTooLarge(t *testing.T) {
	body := importPayload()
	body.OriginalText = strings.Repeat("a", model.MaxImportArticleTextLen+1)
	body.Tokens = []model.Token{{Index: 0, Text: "a", Start: 0, End: 1}}

	msg, ok := validateImportArticleRequest(body)
	if ok {
		t.Fatal("ok = true, want false")
	}
	if !strings.Contains(msg, "original_text") {
		t.Errorf("message = %q, want it to mention original_text", msg)
	}
}

// TestImportArticleInvalidJSON covers a body that is not JSON at all.
func TestImportArticleInvalidJSON(t *testing.T) {
	s, _ := newTestServerWithStore(t)
	req, err := http.NewRequest(http.MethodPost, "/api/articles/import", strings.NewReader("{"))
	if err != nil {
		t.Fatalf("new request: %v", err)
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+testToken)
	resp, err := s.App().Test(req, fiber.TestConfig{Timeout: 5 * time.Second})
	if err != nil {
		t.Fatalf("app.Test: %v", err)
	}
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("status = %d, want 400", resp.StatusCode)
	}
}

// TestImportArticleRequiresAuth verifies the import route is behind the bearer
// auth middleware like every other library write.
func TestImportArticleRequiresAuth(t *testing.T) {
	s, _ := newTestServerWithStore(t)
	resp := doReq(t, s, http.MethodPost, "/api/articles/import", importPayload(), "")
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("status = %d, want 401", resp.StatusCode)
	}
}

func TestGetArticleEnriched(t *testing.T) {
	st := &fakeStore{
		payload: &model.ArticlePayload{
			ID:         "a1",
			Status:     model.StatusEnriched,
			Enrichment: &model.Enrichment{},
		},
	}
	s := newTestServer(t, st, &fakeIngestor{})
	resp := doReq(t, s, http.MethodGet, "/api/articles/a1", nil, testToken)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
}

func TestGetArticleNotEnriched409(t *testing.T) {
	st := &fakeStore{
		payload: &model.ArticlePayload{ID: "a1", Status: model.StatusQueued},
	}
	s := newTestServer(t, st, &fakeIngestor{})
	resp := doReq(t, s, http.MethodGet, "/api/articles/a1", nil, testToken)
	if resp.StatusCode != http.StatusConflict {
		t.Fatalf("status = %d, want 409", resp.StatusCode)
	}
}

func TestGetArticleNotFound(t *testing.T) {
	st := &fakeStore{getPayloadErr: ports.ErrNotFound}
	s := newTestServer(t, st, &fakeIngestor{})
	resp := doReq(t, s, http.MethodGet, "/api/articles/missing", nil, testToken)
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("status = %d, want 404", resp.StatusCode)
	}
}

func TestProgressLWW(t *testing.T) {
	now := time.Date(2026, 5, 31, 12, 0, 0, 0, time.UTC)

	t.Run("applied", func(t *testing.T) {
		st := &fakeStore{upsertApplied: true}
		s := newTestServer(t, st, &fakeIngestor{})
		offset := int32(120)
		body := progressRequest{Position: 42, IsRead: true, UpdatedAt: now, ReadBoundary: &offset}
		resp := doReq(t, s, http.MethodPut, "/api/articles/a1/progress", body, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		got := decode[progressResponse](t, resp)
		if !got.Applied {
			t.Error("applied = false, want true")
		}
		if st.lastUpsert.ArticleID != "a1" || st.lastUpsert.Position != 42 || !st.lastUpsert.IsRead {
			t.Errorf("store got %+v", st.lastUpsert)
		}
		if got := st.lastUpsert.ReadBoundary; got == nil || *got != offset {
			t.Errorf("store did not receive read_boundary %d", offset)
		}
	})

	t.Run("rejected by LWW", func(t *testing.T) {
		st := &fakeStore{upsertApplied: false}
		s := newTestServer(t, st, &fakeIngestor{})
		body := progressRequest{Position: 1, UpdatedAt: now}
		resp := doReq(t, s, http.MethodPut, "/api/articles/a1/progress", body, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		got := decode[progressResponse](t, resp)
		if got.Applied {
			t.Error("applied = true, want false (older record loses)")
		}
	})

	t.Run("missing updated_at", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		body := progressRequest{Position: 1}
		resp := doReq(t, s, http.MethodPut, "/api/articles/a1/progress", body, testToken)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
	})

	t.Run("invalid read boundary", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		for _, offset := range []int64{-2, 1 << 31} {
			body := map[string]any{"updated_at": now, "read_boundary": offset}
			resp := doReq(t, s, http.MethodPut, "/api/articles/a1/progress", body, testToken)
			if resp.StatusCode != http.StatusBadRequest {
				t.Errorf("status for read_boundary %d = %d, want 400", offset, resp.StatusCode)
			}
		}
	})
}

func TestPutProgressAfterArticleDeletion(t *testing.T) {
	s, st := newTestServerWithStore(t)
	ctx := context.Background()
	now := time.Date(2026, 5, 31, 12, 0, 0, 0, time.UTC)
	const sourceURL = "https://example.com/article"
	article := &model.Article{
		ID:        store.NewID(),
		SourceURL: sourceURL,
		URLHash:   ingest.URLHash(sourceURL),
		Status:    model.StatusQueued,
		CreatedAt: now,
		UpdatedAt: now,
	}
	if err := st.CreateArticle(ctx, article); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	path := "/api/articles/" + article.ID + "/progress"
	body := progressRequest{Position: 1, UpdatedAt: now}
	resp := doReq(t, s, http.MethodPut, path, body, testToken)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status before deletion = %d, want 200", resp.StatusCode)
	}
	if err := st.DeleteArticle(ctx, article.ID); err != nil {
		t.Fatalf("DeleteArticle: %v", err)
	}
	body.UpdatedAt = now.Add(time.Second)
	resp = doReq(t, s, http.MethodPut, path, body, testToken)
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("status after deletion = %d, want 404", resp.StatusCode)
	}
}

func TestThreadCollapseLWW(t *testing.T) {
	now := time.Date(2026, 5, 31, 12, 0, 0, 0, time.UTC)

	t.Run("applied", func(t *testing.T) {
		st := &fakeStore{collapseApplied: true}
		s := newTestServer(t, st, &fakeIngestor{})
		body := threadCollapseRequest{Collapsed: []int{4, 19}, UpdatedAt: now}
		resp := doReq(t, s, http.MethodPut, "/api/articles/a1/collapse", body, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		if got := decode[progressResponse](t, resp); !got.Applied {
			t.Error("applied = false, want true")
		}
		if st.lastCollapse.ArticleID != "a1" || len(st.lastCollapse.Collapsed) != 2 {
			t.Errorf("store got %+v", st.lastCollapse)
		}
	})

	t.Run("unfolding everything is a state, not a no-op", func(t *testing.T) {
		st := &fakeStore{collapseApplied: true}
		s := newTestServer(t, st, &fakeIngestor{})
		body := threadCollapseRequest{Collapsed: []int{}, UpdatedAt: now}
		resp := doReq(t, s, http.MethodPut, "/api/articles/a1/collapse", body, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		if len(st.lastCollapse.Collapsed) != 0 {
			t.Errorf("store got %+v, want an empty set", st.lastCollapse)
		}
	})

	t.Run("missing updated_at", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		body := threadCollapseRequest{Collapsed: []int{1}}
		resp := doReq(t, s, http.MethodPut, "/api/articles/a1/collapse", body, testToken)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
	})

	t.Run("unknown article", func(t *testing.T) {
		st := &fakeStore{collapseErr: ports.ErrNotFound}
		s := newTestServer(t, st, &fakeIngestor{})
		body := threadCollapseRequest{Collapsed: []int{1}, UpdatedAt: now}
		resp := doReq(t, s, http.MethodPut, "/api/articles/gone/collapse", body, testToken)
		if resp.StatusCode != http.StatusNotFound {
			t.Fatalf("status = %d, want 404", resp.StatusCode)
		}
	})

	t.Run("an oversized set is refused", func(t *testing.T) {
		st := &fakeStore{collapseApplied: true}
		s := newTestServer(t, st, &fakeIngestor{})
		body := threadCollapseRequest{Collapsed: make([]int, model.MaxCollapsedBranches+1), UpdatedAt: now}
		resp := doReq(t, s, http.MethodPut, "/api/articles/a1/collapse", body, testToken)
		if resp.StatusCode != http.StatusRequestEntityTooLarge {
			t.Fatalf("status = %d, want 413", resp.StatusCode)
		}
	})
}

func TestPatchSettings(t *testing.T) {
	t.Run("valid", func(t *testing.T) {
		var applied model.SettingsPatch
		st := &fakeStore{
			updateSettings: func(p model.SettingsPatch) (model.Settings, error) {
				applied = p
				return model.Settings{CEFRLevel: *p.CEFRLevel}, nil
			},
		}
		s := newTestServer(t, st, &fakeIngestor{})
		level := model.CEFRC1
		resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{CEFRLevel: &level}, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		if applied.CEFRLevel == nil || *applied.CEFRLevel != model.CEFRC1 {
			t.Errorf("patch not forwarded: %+v", applied)
		}
	})

	t.Run("invalid cefr", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		bad := "Z9"
		resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{CEFRLevel: &bad}, testToken)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
	})

	t.Run("warn threshold out of range", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		for _, bad := range []int{-1, model.MaxMarkdownWarnThreshold + 1} {
			resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{MarkdownWarnThreshold: &bad}, testToken)
			if resp.StatusCode != http.StatusBadRequest {
				t.Fatalf("threshold %d: status = %d, want 400", bad, resp.StatusCode)
			}
		}
	})

	t.Run("warn threshold valid", func(t *testing.T) {
		var applied model.SettingsPatch
		st := &fakeStore{
			updateSettings: func(p model.SettingsPatch) (model.Settings, error) {
				applied = p
				return model.Settings{MarkdownWarnThreshold: *p.MarkdownWarnThreshold}, nil
			},
		}
		s := newTestServer(t, st, &fakeIngestor{})
		threshold := 0
		resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{MarkdownWarnThreshold: &threshold}, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		if applied.MarkdownWarnThreshold == nil || *applied.MarkdownWarnThreshold != 0 {
			t.Errorf("patch not forwarded: %+v", applied)
		}
	})

	t.Run("enrichment prompt valid (including empty)", func(t *testing.T) {
		var applied model.SettingsPatch
		st := &fakeStore{
			updateSettings: func(p model.SettingsPatch) (model.Settings, error) {
				applied = p
				return model.Settings{EnrichmentPrompt: *p.EnrichmentPrompt}, nil
			},
		}
		s := newTestServer(t, st, &fakeIngestor{})
		// Empty string is accepted (= reset to the built-in default).
		empty := ""
		resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{EnrichmentPrompt: &empty}, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("empty prompt: status = %d, want 200", resp.StatusCode)
		}
		if applied.EnrichmentPrompt == nil || *applied.EnrichmentPrompt != "" {
			t.Errorf("patch not forwarded: %+v", applied)
		}
	})

	t.Run("enrichment prompt too long", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		long := strings.Repeat("x", model.MaxEnrichmentPromptLen+1)
		resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{EnrichmentPrompt: &long}, testToken)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
	})

	t.Run("bot-wall signatures valid (including empty)", func(t *testing.T) {
		var applied model.SettingsPatch
		st := &fakeStore{
			updateSettings: func(p model.SettingsPatch) (model.Settings, error) {
				applied = p
				return model.Settings{BotWallSignatures: *p.BotWallSignatures}, nil
			},
		}
		s := newTestServer(t, st, &fakeIngestor{})
		empty := ""
		resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{BotWallSignatures: &empty}, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("empty signatures: status = %d, want 200", resp.StatusCode)
		}
		if applied.BotWallSignatures == nil || *applied.BotWallSignatures != "" {
			t.Errorf("patch not forwarded: %+v", applied)
		}
	})

	t.Run("bot-wall signatures too long", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		long := strings.Repeat("x", model.MaxBotWallSignaturesLen+1)
		resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{BotWallSignatures: &long}, testToken)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
	})

	t.Run("appearance valid", func(t *testing.T) {
		var applied model.SettingsPatch
		st := &fakeStore{
			updateSettings: func(p model.SettingsPatch) (model.Settings, error) {
				applied = p
				return model.Settings{FontSize: *p.FontSize, LineHeight: *p.LineHeight}, nil
			},
		}
		s := newTestServer(t, st, &fakeIngestor{})
		fontSize := model.FontSizeL
		lineHeight := model.LineHeightCompact
		resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{FontSize: &fontSize, LineHeight: &lineHeight}, testToken)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d, want 200", resp.StatusCode)
		}
		if applied.FontSize == nil || *applied.FontSize != model.FontSizeL {
			t.Errorf("font_size not forwarded: %+v", applied)
		}
		if applied.LineHeight == nil || *applied.LineHeight != model.LineHeightCompact {
			t.Errorf("line_height not forwarded: %+v", applied)
		}
	})

	t.Run("invalid font_size", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		bad := "huge"
		resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{FontSize: &bad}, testToken)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
	})

	t.Run("invalid line_height", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		bad := "double"
		resp := doReq(t, s, http.MethodPatch, "/api/settings", model.SettingsPatch{LineHeight: &bad}, testToken)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
	})
}

func TestDeleteArticle(t *testing.T) {
	t.Run("ok", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		resp := doReq(t, s, http.MethodDelete, "/api/articles/a1", nil, testToken)
		if resp.StatusCode != http.StatusNoContent {
			t.Fatalf("status = %d, want 204", resp.StatusCode)
		}
	})
	t.Run("not found", func(t *testing.T) {
		st := &fakeStore{deleteErr: ports.ErrNotFound}
		s := newTestServer(t, st, &fakeIngestor{})
		resp := doReq(t, s, http.MethodDelete, "/api/articles/missing", nil, testToken)
		if resp.StatusCode != http.StatusNotFound {
			t.Fatalf("status = %d, want 404", resp.StatusCode)
		}
	})
}

func TestRetry(t *testing.T) {
	t.Run("ok", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		resp := doReq(t, s, http.MethodPost, "/api/articles/a1/retry", nil, testToken)
		if resp.StatusCode != http.StatusAccepted {
			t.Fatalf("status = %d, want 202", resp.StatusCode)
		}
	})
	t.Run("not found", func(t *testing.T) {
		ing := &fakeIngestor{retry: func(string) error { return ports.ErrNotFound }}
		s := newTestServer(t, &fakeStore{}, ing)
		resp := doReq(t, s, http.MethodPost, "/api/articles/missing/retry", nil, testToken)
		if resp.StatusCode != http.StatusNotFound {
			t.Fatalf("status = %d, want 404", resp.StatusCode)
		}
	})
}

func TestReEnrich(t *testing.T) {
	t.Run("full ok", func(t *testing.T) {
		ing := &fakeIngestor{}
		s := newTestServer(t, &fakeStore{}, ing)
		resp := doReq(t, s, http.MethodPost, "/api/articles/a1/reenrich", map[string]string{"mode": "full"}, testToken)
		if resp.StatusCode != http.StatusAccepted {
			t.Fatalf("status = %d, want 202", resp.StatusCode)
		}
		if ing.lastReEnrich != [2]string{"a1", "full"} {
			t.Errorf("ingestor got %v, want [a1 full]", ing.lastReEnrich)
		}
	})
	t.Run("topup ok", func(t *testing.T) {
		ing := &fakeIngestor{}
		s := newTestServer(t, &fakeStore{}, ing)
		resp := doReq(t, s, http.MethodPost, "/api/articles/a1/reenrich", map[string]string{"mode": "topup"}, testToken)
		if resp.StatusCode != http.StatusAccepted {
			t.Fatalf("status = %d, want 202", resp.StatusCode)
		}
		if ing.lastReEnrich != [2]string{"a1", "topup"} {
			t.Errorf("ingestor got %v, want [a1 topup]", ing.lastReEnrich)
		}
	})
	t.Run("invalid mode", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		resp := doReq(t, s, http.MethodPost, "/api/articles/a1/reenrich", map[string]string{"mode": "bogus"}, testToken)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
	})
	t.Run("not found", func(t *testing.T) {
		ing := &fakeIngestor{reEnrich: func(string, string) error { return ports.ErrNotFound }}
		s := newTestServer(t, &fakeStore{}, ing)
		resp := doReq(t, s, http.MethodPost, "/api/articles/missing/reenrich", map[string]string{"mode": "full"}, testToken)
		if resp.StatusCode != http.StatusNotFound {
			t.Fatalf("status = %d, want 404", resp.StatusCode)
		}
	})
}

func TestSetPinned(t *testing.T) {
	t.Run("ok", func(t *testing.T) {
		st := &fakeStore{}
		s := newTestServer(t, st, &fakeIngestor{})
		resp := doReq(t, s, http.MethodPut, "/api/articles/a1/pin", map[string]bool{"pinned": true}, testToken)
		if resp.StatusCode != http.StatusNoContent {
			t.Fatalf("status = %d, want 204", resp.StatusCode)
		}
		if st.lastPinID != "a1" || !st.lastPinned {
			t.Errorf("store got id=%q pinned=%v, want a1/true", st.lastPinID, st.lastPinned)
		}
	})
	t.Run("unpin", func(t *testing.T) {
		st := &fakeStore{}
		s := newTestServer(t, st, &fakeIngestor{})
		resp := doReq(t, s, http.MethodPut, "/api/articles/a1/pin", map[string]bool{"pinned": false}, testToken)
		if resp.StatusCode != http.StatusNoContent {
			t.Fatalf("status = %d, want 204", resp.StatusCode)
		}
		if st.lastPinned {
			t.Errorf("store should have been called with pinned=false")
		}
	})
	t.Run("not found", func(t *testing.T) {
		st := &fakeStore{setPinnedErr: ports.ErrNotFound}
		s := newTestServer(t, st, &fakeIngestor{})
		resp := doReq(t, s, http.MethodPut, "/api/articles/missing/pin", map[string]bool{"pinned": true}, testToken)
		if resp.StatusCode != http.StatusNotFound {
			t.Fatalf("status = %d, want 404", resp.StatusCode)
		}
	})
	t.Run("bad body", func(t *testing.T) {
		st := &fakeStore{}
		s := newTestServer(t, st, &fakeIngestor{})
		req, _ := http.NewRequest(http.MethodPut, "/api/articles/a1/pin", bytes.NewReader([]byte("{not json")))
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("Authorization", "Bearer "+testToken)
		resp, err := s.App().Test(req, fiber.TestConfig{Timeout: 5 * time.Second})
		if err != nil {
			t.Fatalf("app.Test: %v", err)
		}
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
	})
	t.Run("requires auth", func(t *testing.T) {
		st := &fakeStore{}
		s := newTestServer(t, st, &fakeIngestor{})
		resp := doReq(t, s, http.MethodPut, "/api/articles/a1/pin", map[string]bool{"pinned": true}, "")
		if resp.StatusCode != http.StatusUnauthorized {
			t.Fatalf("status = %d, want 401", resp.StatusCode)
		}
	})
}

func TestStats(t *testing.T) {
	st := &fakeStore{
		metas: []model.ArticleMeta{
			{Status: model.StatusQueued},
			{Status: model.StatusEnriched},
			{Status: model.StatusEnriched},
			{Status: model.StatusFetchFailed},
		},
	}
	s := newTestServer(t, st, &fakeIngestor{})
	resp := doReq(t, s, http.MethodGet, "/api/stats", nil, testToken)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
	got := decode[statsResponse](t, resp)
	if got.Total != 4 || got.InProgress != 1 || got.Ready != 2 || got.Failed != 1 {
		t.Errorf("stats = %+v", got)
	}
}

// --- static serving --------------------------------------------------------

func TestStaticServesIndexAtRoot(t *testing.T) {
	s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
	resp := doReq(t, s, http.MethodGet, "/", nil, "")
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
}

func TestStaticSPAFallback(t *testing.T) {
	s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
	// A client-side route with no file extension and no real file should fall
	// back to index.html (so a hard refresh of /article/x boots the PWA).
	resp := doReq(t, s, http.MethodGet, "/article/abc123", nil, "")
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200 (SPA fallback)", resp.StatusCode)
	}
	body, _ := io.ReadAll(resp.Body)
	if !bytes.Contains(body, []byte("<!doctype html")) {
		t.Errorf("fallback body not index.html: %q", body)
	}
}

func TestStaticMissingAssetIs404(t *testing.T) {
	s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
	// A path with a file extension that does not exist must NOT fall back to
	// index.html; it is a genuine 404.
	resp := doReq(t, s, http.MethodGet, "/does-not-exist.png", nil, "")
	if resp.StatusCode != http.StatusNotFound {
		t.Fatalf("status = %d, want 404", resp.StatusCode)
	}
}

func TestStaticServesAsset(t *testing.T) {
	s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
	resp := doReq(t, s, http.MethodGet, "/_app/start.js", nil, "")
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
}

// TestStaticCacheControl guards the per-path cache policy: only fingerprinted
// /_app/immutable/ assets may be cached long-term. A stale index.html or
// service-worker.js is what makes the PWA update banner reappear forever.
func TestStaticCacheControl(t *testing.T) {
	s := newTestServer(t, &fakeStore{}, &fakeIngestor{})

	cases := []struct {
		path string
		want string
	}{
		{"/_app/immutable/chunk.abc.js", "public, max-age=31536000, immutable"},
		{"/service-worker.js", "no-cache"},
		{"/manifest.webmanifest", "no-cache"},
		{"/icons/icon-192.png", "public, max-age=3600"},
		{"/", "no-cache"},               // HTML shell via IndexNames
		{"/article/abc123", "no-cache"}, // SPA fallback
	}
	for _, tc := range cases {
		resp := doReq(t, s, http.MethodGet, tc.path, nil, "")
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("%s: status = %d, want 200", tc.path, resp.StatusCode)
		}
		if got := resp.Header.Get("Cache-Control"); got != tc.want {
			t.Errorf("%s: Cache-Control = %q, want %q", tc.path, got, tc.want)
		}
	}
}

// TestStaticRevalidationServesFresh guards against the embedded FS exposing a
// zero modtime (go:embed has no real timestamps): Fiber's static middleware
// would then answer ANY conditional GET with 304 Not Modified, because every
// If-Modified-Since is >= the year-0001 modtime. For the no-cache shell, the
// service worker and the manifest that means the browser keeps serving a stale
// copy across deploys forever — the PWA update banner reappears after every
// reload and never sticks. These paths must always return a full 200, while
// content-hashed /_app/immutable/ assets are still free to 304.
func TestStaticRevalidationServesFresh(t *testing.T) {
	s := newTestServer(t, &fakeStore{}, &fakeIngestor{})

	doConditional := func(path string) *http.Response {
		req, err := http.NewRequest(http.MethodGet, path, nil)
		if err != nil {
			t.Fatalf("new request: %v", err)
		}
		// A date the browser would send after caching a no-cache response.
		req.Header.Set("If-Modified-Since", "Wed, 01 Jan 2025 00:00:00 GMT")
		resp, err := s.App().Test(req, fiber.TestConfig{Timeout: 5 * time.Second})
		if err != nil {
			t.Fatalf("app.Test: %v", err)
		}
		return resp
	}

	// no-cache files must never be short-circuited to 304 by the zero modtime.
	for _, path := range []string{"/", "/service-worker.js", "/manifest.webmanifest"} {
		if resp := doConditional(path); resp.StatusCode != http.StatusOK {
			t.Errorf("%s: conditional GET status = %d, want 200 (stale-shell 304 bug)", path, resp.StatusCode)
		}
	}

	// Content-hashed assets may revalidate to 304 or be served in full — their
	// URL changes when the content does, so either is correct. Newer fasthttp
	// ignores a zero modtime and answers 200; older versions answered 304.
	resp := doConditional("/_app/immutable/chunk.abc.js")
	if resp.StatusCode != http.StatusOK && resp.StatusCode != http.StatusNotModified {
		t.Errorf("immutable asset: conditional GET status = %d, want 200 or 304", resp.StatusCode)
	}
}

// TestIsStaticPath guards the scoping that keeps the cache-stripping middleware
// from mutating request headers on API/healthz routes (which never reach the
// static handler anyway).
func TestIsStaticPath(t *testing.T) {
	cases := []struct {
		path string
		want bool
	}{
		{"/", true},
		{"/article/abc", true},
		{"/service-worker.js", true},
		{"/_app/immutable/x.js", true},
		{"/healthz", false},
		{"/api", false},
		{"/api/config", false},
		{"/api/articles/a1", false},
	}
	for _, tc := range cases {
		if got := isStaticPath(tc.path); got != tc.want {
			t.Errorf("isStaticPath(%q) = %v, want %v", tc.path, got, tc.want)
		}
	}
}

// --- rate limiter ----------------------------------------------------------

// TestIngestRateLimiter verifies the limiter actually runs (it used to be
// registered AFTER the terminal addArticle handler, which never calls c.Next(),
// so it never executed and POST /api/articles was unthrottled). Driving the
// endpoint past its per-minute Max must yield a 429.
func TestIngestRateLimiter(t *testing.T) {
	// A server whose ingest limiter caps at 2/minute so the 429 trips quickly.
	s := newTestServerCfg(t, &fakeStore{}, &fakeIngestor{}, nil)
	s.ingestMax = 2
	s.app = s.buildApp(testSiteFS())

	body := model.AddArticleRequest{URL: "https://example.com/x"}
	// The first Max requests succeed (201)...
	for i := range 2 {
		resp := doReq(t, s, http.MethodPost, "/api/articles", body, testToken)
		if resp.StatusCode != http.StatusCreated {
			t.Fatalf("request %d: status = %d, want 201", i+1, resp.StatusCode)
		}
	}
	// ...the next one is throttled.
	resp := doReq(t, s, http.MethodPost, "/api/articles", body, testToken)
	if resp.StatusCode != http.StatusTooManyRequests {
		t.Fatalf("over-limit request: status = %d, want 429", resp.StatusCode)
	}
}

// --- request id ------------------------------------------------------------

// TestRequestIDHeader verifies every response carries an X-Request-ID and that a
// caller-supplied id is echoed back (so logs on both ends correlate).
func TestRequestIDHeader(t *testing.T) {
	s := newTestServer(t, &fakeStore{}, &fakeIngestor{})

	t.Run("generated when absent", func(t *testing.T) {
		resp := doReq(t, s, http.MethodGet, "/healthz", nil, "")
		if got := resp.Header.Get("X-Request-Id"); got == "" {
			t.Error("expected a generated X-Request-Id on the response")
		}
	})

	t.Run("echoes caller id", func(t *testing.T) {
		req, _ := http.NewRequest(http.MethodGet, "/healthz", nil)
		req.Header.Set("X-Request-Id", "trace-abc-123")
		resp, err := s.App().Test(req, fiber.TestConfig{Timeout: 5 * time.Second})
		if err != nil {
			t.Fatalf("app.Test: %v", err)
		}
		if got := resp.Header.Get("X-Request-Id"); got != "trace-abc-123" {
			t.Errorf("X-Request-Id = %q, want echoed trace-abc-123", got)
		}
	})

	t.Run("rejects oversized/garbage id", func(t *testing.T) {
		req, _ := http.NewRequest(http.MethodGet, "/healthz", nil)
		req.Header.Set("X-Request-Id", strings.Repeat("z", 200)) // over the 64 cap
		resp, err := s.App().Test(req, fiber.TestConfig{Timeout: 5 * time.Second})
		if err != nil {
			t.Fatalf("app.Test: %v", err)
		}
		got := resp.Header.Get("X-Request-Id")
		if got == "" || len(got) > 64 {
			t.Errorf("X-Request-Id = %q, want a fresh bounded id (oversized rejected)", got)
		}
	})
}

// TestRequestLogIncludesRequestID asserts the structured http_request line
// carries request_id so a per-request log can be correlated with the response.
func TestRequestLogIncludesRequestID(t *testing.T) {
	var buf bytes.Buffer
	s := newTestServerLogged(t, &fakeStore{}, &fakeIngestor{}, &buf)

	resp := doReq(t, s, http.MethodGet, "/api/stats", nil, testToken)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
	logs := buf.String()
	if !strings.Contains(logs, "http_request") {
		t.Fatalf("expected an http_request log line, got: %s", logs)
	}
	if !strings.Contains(logs, "request_id=") {
		t.Errorf("http_request log missing request_id: %s", logs)
	}
}

// --- panic recovery --------------------------------------------------------

// TestPanicRecoveryLogsStack verifies a handler panic is recovered to a 500 AND
// slog.Error'd with the panic value, a stack trace, and the request id (Fiber's
// recover does not log a stack by default).
func TestPanicRecoveryLogsStack(t *testing.T) {
	var buf bytes.Buffer
	st := &fakeStore{panicOnIsInitialized: "boom-in-handler"}
	s := newTestServerLogged(t, st, &fakeIngestor{}, &buf)

	resp := doReq(t, s, http.MethodGet, "/api/config", nil, "")
	if resp.StatusCode != http.StatusInternalServerError {
		t.Fatalf("status = %d, want 500", resp.StatusCode)
	}
	logs := buf.String()
	if !strings.Contains(logs, "http handler panic") {
		t.Fatalf("expected a panic log line, got: %s", logs)
	}
	if !strings.Contains(logs, "boom-in-handler") {
		t.Errorf("panic log missing the panic value: %s", logs)
	}
	if !strings.Contains(logs, "stack=") {
		t.Errorf("panic log missing a stack trace: %s", logs)
	}
	if !strings.Contains(logs, "request_id=") {
		t.Errorf("panic log missing request_id: %s", logs)
	}
}

// --- auth store-error -> 503 -----------------------------------------------

// TestAuthStoreErrorIs503 verifies a session-lookup failure surfaces as 503
// (a DB outage), not 401, so the request line is 5xx and reaches Sentry and is
// not mistaken for a credential problem.
func TestAuthStoreErrorIs503(t *testing.T) {
	t.Run("protected route", func(t *testing.T) {
		st := &fakeStore{sessionErr: errors.New("db is down")}
		s := newTestServer(t, st, &fakeIngestor{})
		resp := doReq(t, s, http.MethodGet, "/api/stats", nil, testToken)
		if resp.StatusCode != http.StatusServiceUnavailable {
			t.Fatalf("status = %d, want 503", resp.StatusCode)
		}
	})

	t.Run("config endpoint", func(t *testing.T) {
		st := &fakeStore{sessionErr: errors.New("db is down")}
		s := newTestServer(t, st, &fakeIngestor{})
		resp := doReq(t, s, http.MethodGet, "/api/config", nil, testToken)
		if resp.StatusCode != http.StatusInternalServerError {
			t.Fatalf("status = %d, want 500", resp.StatusCode)
		}
	})

	t.Run("missing token is still a clean 401", func(t *testing.T) {
		st := &fakeStore{sessionErr: errors.New("db is down")}
		s := newTestServer(t, st, &fakeIngestor{})
		// No token: bearerToken fails before the store is consulted, so the DB
		// error must not be reached and the result is an ordinary 401.
		resp := doReq(t, s, http.MethodGet, "/api/stats", nil, "")
		if resp.StatusCode != http.StatusUnauthorized {
			t.Fatalf("status = %d, want 401", resp.StatusCode)
		}
	})
}

// --- markdown budget -------------------------------------------------------

// TestMarkdownBudget exercises markdownBudget's enabled-branch math: the
// remaining-units clamp, the articles-remaining division, the divide-by-zero
// guard when cost is 0, and store-error propagation to a 500.
func TestMarkdownBudget(t *testing.T) {
	enable := func(limit, cost int) func(*config.Config) {
		return func(cfg *config.Config) {
			cfg.MarkdownEnabled = true
			cfg.MarkdownDailyLimit = limit
			cfg.MarkdownCostPerArticle = cost
		}
	}

	t.Run("disabled returns enabled=false", func(t *testing.T) {
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{}) // markdown off by default
		got := getBudget(t, s, testToken)
		if got.Enabled {
			t.Errorf("budget enabled = true, want false")
		}
	})

	t.Run("normal math", func(t *testing.T) {
		st := &fakeStore{markdownUsed: 30}
		s := newTestServerCfg(t, st, &fakeIngestor{}, enable(100, 25))
		got := getBudget(t, s, testToken)
		if !got.Enabled {
			t.Fatal("budget enabled = false, want true")
		}
		if got.UnitsRemaining != 70 {
			t.Errorf("units_remaining = %d, want 70", got.UnitsRemaining)
		}
		if got.ArticlesRemaining != 2 { // 70 / 25 = 2
			t.Errorf("articles_remaining = %d, want 2", got.ArticlesRemaining)
		}
	})

	t.Run("over-budget clamps remaining to 0", func(t *testing.T) {
		st := &fakeStore{markdownUsed: 250} // used > limit
		s := newTestServerCfg(t, st, &fakeIngestor{}, enable(100, 25))
		got := getBudget(t, s, testToken)
		if got.UnitsRemaining != 0 {
			t.Errorf("units_remaining = %d, want 0 (clamped)", got.UnitsRemaining)
		}
		if got.ArticlesRemaining != 0 {
			t.Errorf("articles_remaining = %d, want 0", got.ArticlesRemaining)
		}
	})

	t.Run("zero cost does not divide by zero", func(t *testing.T) {
		st := &fakeStore{markdownUsed: 10}
		s := newTestServerCfg(t, st, &fakeIngestor{}, enable(100, 0))
		got := getBudget(t, s, testToken)
		if got.ArticlesRemaining != 0 {
			t.Errorf("articles_remaining = %d, want 0 when cost is 0", got.ArticlesRemaining)
		}
	})

	t.Run("store error propagates to 500", func(t *testing.T) {
		st := &fakeStore{markdownErr: errors.New("count failed")}
		s := newTestServerCfg(t, st, &fakeIngestor{}, enable(100, 25))
		resp := doReq(t, s, http.MethodGet, "/api/config", nil, testToken)
		if resp.StatusCode != http.StatusInternalServerError {
			t.Fatalf("status = %d, want 500", resp.StatusCode)
		}
	})
}

func getBudget(t *testing.T, s *Server, token string) model.MarkdownBudget {
	t.Helper()
	resp := doReq(t, s, http.MethodGet, "/api/config", nil, token)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("config status = %d, want 200", resp.StatusCode)
	}
	return decode[model.ConfigResponse](t, resp).MarkdownBudget
}

// --- error handler ---------------------------------------------------------

// TestErrorHandler verifies the global error handler maps a raw 500 to a
// generic body (no internal leak) while a *fiber.Error below 500 echoes its
// message, and that a >=500 is logged so Sentry/triage sees it.
func TestErrorHandler(t *testing.T) {
	t.Run("raw 500 does not leak internals", func(t *testing.T) {
		var buf bytes.Buffer
		st := &fakeStore{getPayloadErr: errors.New("secret internal detail: dsn=postgres://...")}
		s := newTestServerLogged(t, st, &fakeIngestor{}, &buf)

		resp := doReq(t, s, http.MethodGet, "/api/articles/a1", nil, testToken)
		if resp.StatusCode != http.StatusInternalServerError {
			t.Fatalf("status = %d, want 500", resp.StatusCode)
		}
		got := decode[apiError](t, resp)
		if got.Error != "internal server error" {
			t.Errorf("body error = %q, want generic 'internal server error'", got.Error)
		}
		if strings.Contains(got.Error, "secret") || strings.Contains(got.Error, "dsn") {
			t.Errorf("500 body leaked internals: %q", got.Error)
		}
		// The 5xx must be logged (so it reaches Sentry's slog bridge).
		if !strings.Contains(buf.String(), "request failed") {
			t.Errorf("expected a 5xx error log, got: %s", buf.String())
		}
	})

	t.Run("client fiber.Error echoes its message", func(t *testing.T) {
		// A 400 from a handler (invalid since) must surface the handler's message,
		// not the generic 500 text — exercising the status<500 branch.
		s := newTestServer(t, &fakeStore{}, &fakeIngestor{})
		resp := doReq(t, s, http.MethodGet, "/api/config?since=not-a-time", nil, testToken)
		if resp.StatusCode != http.StatusBadRequest {
			t.Fatalf("status = %d, want 400", resp.StatusCode)
		}
		got := decode[apiError](t, resp)
		if !strings.Contains(got.Error, "since") {
			t.Errorf("400 body = %q, want the handler's message", got.Error)
		}
	})
}

// newTestServerLogged builds a test server that writes structured logs to buf,
// so tests can assert on log content (request_id, panic stack, 5xx lines).
func newTestServerLogged(t *testing.T, st ports.Store, ing ports.Ingestor, buf *bytes.Buffer) *Server {
	t.Helper()
	cfg := &config.Config{
		HTTPPort:          8080,
		LogLevel:          "debug",
		LogFormat:         "text",
		SentryDSN:         testSentryBackendDSN,
		SentryFrontendDSN: testSentryDSN,
		SentryEnvironment: testSentryEnv,
	}
	if fs, ok := st.(*fakeStore); ok {
		fs.initialized = true
		if fs.sessions == nil {
			fs.sessions = map[string]bool{}
		}
		fs.sessions[auth.HashToken(testToken)] = true
	}
	log := slog.New(slog.NewTextHandler(buf, &slog.HandlerOptions{Level: slog.LevelDebug}))
	return New(cfg, st, ing, WithStaticFS(testSiteFS()), WithLogger(log))
}

// testSiteFS returns the embedded-PWA stand-in used across the api tests.
func testSiteFS() fs.FS {
	return fs.FS(fstest.MapFS{
		"index.html":                  &fstest.MapFile{Data: []byte("<!doctype html><title>app</title>")},
		"manifest.json":               &fstest.MapFile{Data: []byte(`{"name":"app"}`)},
		"manifest.webmanifest":        &fstest.MapFile{Data: []byte(`{"name":"app"}`)},
		"service-worker.js":           &fstest.MapFile{Data: []byte("self.addEventListener('install',()=>{})")},
		"_app/start.js":               &fstest.MapFile{Data: []byte("console.log('hi')")},
		"_app/immutable/chunk.abc.js": &fstest.MapFile{Data: []byte("export{}")},
		"icons/icon-192.png":          &fstest.MapFile{Data: []byte("png")},
	})
}

// ── Vocabulary (word cache) ───────────────────────────────────────────────────

func (f *fakeStore) SaveLookups(_ context.Context, events []model.LookupEvent) (int, error) {
	if f.saveLookupsErr != nil {
		return 0, f.saveLookupsErr
	}
	f.savedLookups = append(f.savedLookups, events...)
	return len(events), nil
}

func (f *fakeStore) ListVocab(_ context.Context, since time.Time) ([]model.VocabEntry, error) {
	f.vocabSince = since
	return f.vocab, f.vocabErr
}

func (f *fakeStore) ListKnownVocab(context.Context) ([]model.VocabEntry, error) {
	return f.vocab, f.vocabErr
}

func (f *fakeStore) DeleteVocabEntry(_ context.Context, entryKey string) error {
	f.deletedVocabKeys = append(f.deletedVocabKeys, entryKey)
	return f.deleteVocabErr
}

func (f *fakeStore) PruneVocabTombstones(context.Context) (int, error) { return 0, nil }

func (f *fakeStore) ListArticlesForLemmaBackfill(context.Context, int, int) ([]model.Article, error) {
	return nil, nil
}

func (f *fakeStore) SaveTokenLemmas(context.Context, string, []model.Token, int) error {
	return nil
}
