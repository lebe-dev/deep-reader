package api

import (
	"context"
	"io"
	"log/slog"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/oklog/ulid/v2"

	"deep-reader/internal/auth"
	"deep-reader/internal/config"
	"deep-reader/internal/model"
)

type stubPublicLemmatizer struct {
	mapping map[string]string
}

func (s stubPublicLemmatizer) Lemma(word string) string {
	lower := strings.ToLower(word)
	if got, ok := s.mapping[lower]; ok {
		return got
	}
	return lower
}

func (s stubPublicLemmatizer) Annotate(tokens []model.Token) []model.Token {
	return tokens
}

func issueTestAPIToken(t *testing.T, srv *Server, name string, scope model.APITokenScope) model.CreateAPITokenResponse {
	t.Helper()
	resp := doReq(t, srv, http.MethodPost, "/api/tokens", model.CreateAPITokenRequest{
		Name:  name,
		Scope: scope,
	}, testToken)
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("create token %q status = %d, want 201", name, resp.StatusCode)
	}
	var out model.CreateAPITokenResponse
	decodeBody(t, resp, &out)
	return out
}

func TestPublicAPIAuth_DisabledReturns503IndependentOfMCP(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.PublicAPIEnabled = false
		c.MCPEnabled = true
	})

	for _, tc := range []struct {
		method string
		path   string
	}{
		{http.MethodGet, "/api/v1/stats"},
		{http.MethodGet, "/api/v1/articles"},
		{http.MethodPost, "/api/v1/articles"},
	} {
		resp := doReq(t, srv, tc.method, tc.path, nil, "")
		var errBody apiError
		decodeBody(t, resp, &errBody)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusServiceUnavailable {
			t.Errorf("%s %s status = %d, want 503", tc.method, tc.path, resp.StatusCode)
		}
		if errBody.Error != "public API is disabled" {
			t.Errorf("%s %s error = %q, want %q", tc.method, tc.path, errBody.Error, "public API is disabled")
		}
	}
}

func TestPublicAPIAuth_BearerValidation(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.PublicAPIEnabled = true
	})

	created := issueTestAPIToken(t, srv, "Reader", model.APITokenScopeRead)
	otherGen, err := auth.NewAPIToken()
	if err != nil {
		t.Fatalf("NewAPIToken: %v", err)
	}
	// Valid prefix with wrong secret.
	wrongSecret := created.Item.Prefix + "_" + strings.SplitN(otherGen.Token, "_", 3)[2]

	// Revoke a token to verify revoked tokens are rejected.
	revoked := issueTestAPIToken(t, srv, "Revoked", model.APITokenScopeRead)
	delResp := doReq(t, srv, http.MethodDelete, "/api/tokens/"+revoked.Item.ID, nil, testToken)
	_ = delResp.Body.Close()
	if delResp.StatusCode != http.StatusNoContent {
		t.Fatalf("delete revoked token status = %d, want 204", delResp.StatusCode)
	}

	cases := []struct {
		name  string
		token string
	}{
		{"missing", ""},
		{"malformed", "not-a-dr-token"},
		{"session token rejected", testToken},
		{"unknown public_id", otherGen.Token},
		{"wrong secret", wrongSecret},
		{"revoked token", revoked.Token},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			resp := doReq(t, srv, http.MethodGet, "/api/v1/stats", nil, tc.token)
			_ = resp.Body.Close()
			if resp.StatusCode != http.StatusUnauthorized {
				t.Errorf("status = %d, want 401", resp.StatusCode)
			}
		})
	}
}

func TestPublicAPIAuth_ScopeEnforcementAndLastUsed(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.PublicAPIEnabled = true
		c.MCPEnabled = false
	})

	readTok := issueTestAPIToken(t, srv, "Read", model.APITokenScopeRead)
	writeTok := issueTestAPIToken(t, srv, "Write", model.APITokenScopeWrite)

	// Read token succeeds on read routes.
	readResp := doReq(t, srv, http.MethodGet, "/api/v1/stats", nil, readTok.Token)
	_ = readResp.Body.Close()
	if readResp.StatusCode != http.StatusOK {
		t.Fatalf("read token GET /api/v1/stats = %d, want 200", readResp.StatusCode)
	}

	// Verify last_used_at was stamped.
	listResp := doReq(t, srv, http.MethodGet, "/api/tokens", nil, testToken)
	defer func() { _ = listResp.Body.Close() }()
	var views []model.APITokenView
	decodeBody(t, listResp, &views)
	var foundRead *model.APITokenView
	for i := range views {
		if views[i].ID == readTok.Item.ID {
			foundRead = &views[i]
			break
		}
	}
	if foundRead == nil || foundRead.LastUsedAt == nil {
		t.Fatalf("expected last_used_at to be populated after auth; got %+v", foundRead)
	}

	// Read token gets 403 on write routes.
	writeRoutes := []struct {
		method string
		path   string
		body   any
	}{
		{http.MethodPost, "/api/v1/articles", map[string]any{"url": "https://example.com"}},
		{http.MethodPost, "/api/v1/articles/art-1/retry", nil},
		{http.MethodPost, "/api/v1/articles/art-1/reenrich", map[string]any{"mode": "full"}},
		{http.MethodPut, "/api/v1/articles/art-1/pin", map[string]any{"pinned": true}},
		{http.MethodPost, "/api/v1/articles/art-1/publish", map[string]any{}},
		{http.MethodDelete, "/api/v1/articles/art-1/publish", nil},
		{http.MethodPost, "/api/v1/vocab", map[string]any{"text": "run"}},
		{http.MethodPost, "/api/v1/vocab/delete", map[string]any{"entry_key": "word:ru:run"}},
	}
	for _, tc := range writeRoutes {
		resp := doReq(t, srv, tc.method, tc.path, tc.body, readTok.Token)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusForbidden {
			t.Errorf("read token %s %s = %d, want 403", tc.method, tc.path, resp.StatusCode)
		}
	}

	// Write token succeeds on read routes too.
	writeReadResp := doReq(t, srv, http.MethodGet, "/api/v1/stats", nil, writeTok.Token)
	_ = writeReadResp.Body.Close()
	if writeReadResp.StatusCode != http.StatusOK {
		t.Fatalf("write token GET /api/v1/stats = %d, want 200", writeReadResp.StatusCode)
	}
}

func TestPublicAPI_ListAndGetArticles(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.PublicAPIEnabled = true
	})
	readTok := issueTestAPIToken(t, srv, "Read", model.APITokenScopeRead)

	ctx := context.Background()
	now := time.Now().UTC().Truncate(time.Second)

	art1 := &model.Article{
		ID:           ulid.Make().String(),
		SourceURL:    "https://example.com/one",
		URLHash:      "hash-1",
		Title:        "Rust Concurrency",
		Author:       "Alice",
		SourceDomain: "example.com",
		SourceType:   model.SourceTypeArticle,
		Lang:         "en",
		OriginalText: "Async Rust in practice.",
		Tokens: []model.Token{
			{Index: 0, Text: "Async", Start: 0, End: 5},
			{Index: 1, Text: " ", Start: 5, End: 6},
			{Index: 2, Text: "Rust", Start: 6, End: 10},
		},
		Status:    model.StatusFetched,
		Pinned:    true,
		CreatedAt: now.Add(-2 * time.Minute),
		UpdatedAt: now.Add(-2 * time.Minute),
	}
	art2 := &model.Article{
		ID:           ulid.Make().String(),
		SourceURL:    "https://news.ycombinator.com/item?id=1",
		URLHash:      "hash-2",
		Title:        "HN Discussion",
		Author:       "Bob",
		SourceDomain: "news.ycombinator.com",
		SourceType:   model.SourceTypeComments,
		Lang:         "en",
		OriginalText: "Great thread.",
		Tokens: []model.Token{
			{Index: 0, Text: "Great", Start: 0, End: 5},
		},
		Status:    model.StatusFetched,
		Pinned:    false,
		CreatedAt: now.Add(-1 * time.Minute),
		UpdatedAt: now.Add(-1 * time.Minute),
	}
	for _, a := range []*model.Article{art1, art2} {
		if err := st.CreateArticle(ctx, a); err != nil {
			t.Fatalf("CreateArticle: %v", err)
		}
	}
	if err := st.SaveSummary(ctx, art1.ID, "Summary of Rust concurrency."); err != nil {
		t.Fatalf("SaveSummary: %v", err)
	}
	enr := model.Enrichment{
		DifficultWords: []model.DifficultWord{{TokenIndex: 0, Translation: "асинхронный", CEFRLevel: "B2"}},
	}
	if err := st.SaveEnrichment(ctx, art1.ID, enr, now, "gpt-test"); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}
	if _, err := st.UpsertProgress(ctx, model.Progress{
		ArticleID: art1.ID,
		Position:  2,
		IsRead:    false,
		UpdatedAt: now,
	}); err != nil {
		t.Fatalf("UpsertProgress: %v", err)
	}

	// List all articles, verify progress is joined.
	resp := doReq(t, srv, http.MethodGet, "/api/v1/articles?limit=10&offset=0", nil, readTok.Token)
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("GET /api/v1/articles = %d, want 200", resp.StatusCode)
	}
	var list publicArticlesResponse
	decodeBody(t, resp, &list)
	if list.Total != 2 || len(list.Items) != 2 || list.Limit != 10 || list.Offset != 0 {
		t.Fatalf("unexpected list response: %+v", list)
	}
	var foundArt1 *publicArticleListItem
	for i := range list.Items {
		if list.Items[i].ID == art1.ID {
			foundArt1 = &list.Items[i]
			break
		}
	}
	if foundArt1 == nil || foundArt1.Progress == nil || foundArt1.Progress.Position != 2 {
		t.Fatalf("expected progress 2 on art1, got %+v", foundArt1)
	}

	// Filter by status, source_type, pinned, q.
	filtResp := doReq(t, srv, http.MethodGet, "/api/v1/articles?status=enriched&source_type=article&pinned=true&q=rust", nil, readTok.Token)
	defer func() { _ = filtResp.Body.Close() }()
	var filt publicArticlesResponse
	decodeBody(t, filtResp, &filt)
	if filt.Total != 1 || len(filt.Items) != 1 || filt.Items[0].ID != art1.ID {
		t.Fatalf("filtered articles = %+v, want only art1", filt)
	}

	// Limit clamping to 200 and invalid query param -> 400.
	clampResp := doReq(t, srv, http.MethodGet, "/api/v1/articles?limit=999", nil, readTok.Token)
	defer func() { _ = clampResp.Body.Close() }()
	var clamped publicArticlesResponse
	decodeBody(t, clampResp, &clamped)
	if clamped.Limit != maxPublicListLimit {
		t.Errorf("clamped limit = %d, want %d", clamped.Limit, maxPublicListLimit)
	}

	badQuery := doReq(t, srv, http.MethodGet, "/api/v1/articles?pinned=maybe", nil, readTok.Token)
	_ = badQuery.Body.Close()
	if badQuery.StatusCode != http.StatusBadRequest {
		t.Errorf("invalid pinned status = %d, want 400", badQuery.StatusCode)
	}

	// GET /api/v1/articles/:id without include_tokens omits tokens.
	detResp := doReq(t, srv, http.MethodGet, "/api/v1/articles/"+art1.ID, nil, readTok.Token)
	defer func() { _ = detResp.Body.Close() }()
	if detResp.StatusCode != http.StatusOK {
		t.Fatalf("GET /api/v1/articles/:id = %d, want 200", detResp.StatusCode)
	}
	var det publicArticleDetail
	decodeBody(t, detResp, &det)
	if det.Tokens != nil {
		t.Errorf("expected tokens omitted by default, got %+v", det.Tokens)
	}
	if det.OriginalText != art1.OriginalText || det.Summary != "Summary of Rust concurrency." {
		t.Errorf("unexpected text/summary: %+v", det)
	}
	if det.Enrichment == nil || len(det.Enrichment.DifficultWords) != 1 {
		t.Errorf("expected enrichment on art1, got %+v", det.Enrichment)
	}
	if det.Progress == nil || det.Progress.Position != 2 {
		t.Errorf("expected progress 2 on detail, got %+v", det.Progress)
	}

	// GET /api/v1/articles/:id?include_tokens=true includes tokens.
	tokResp := doReq(t, srv, http.MethodGet, "/api/v1/articles/"+art1.ID+"?include_tokens=true", nil, readTok.Token)
	defer func() { _ = tokResp.Body.Close() }()
	var detTok publicArticleDetail
	decodeBody(t, tokResp, &detTok)
	if detTok.Tokens == nil || len(*detTok.Tokens) != 3 {
		t.Fatalf("expected 3 tokens with include_tokens=true, got %+v", detTok.Tokens)
	}

	// Non-enriched article also returns 200 (unlike internal /api/articles/:id 409).
	fetchedResp := doReq(t, srv, http.MethodGet, "/api/v1/articles/"+art2.ID, nil, readTok.Token)
	_ = fetchedResp.Body.Close()
	if fetchedResp.StatusCode != http.StatusOK {
		t.Errorf("GET /api/v1/articles/:id for fetched article = %d, want 200", fetchedResp.StatusCode)
	}

	// Unknown id -> 404.
	missingResp := doReq(t, srv, http.MethodGet, "/api/v1/articles/does-not-exist", nil, readTok.Token)
	_ = missingResp.Body.Close()
	if missingResp.StatusCode != http.StatusNotFound {
		t.Errorf("missing article status = %d, want 404", missingResp.StatusCode)
	}
}

func TestPublicAPI_VocabAndStats(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.PublicAPIEnabled = true
	})
	readTok := issueTestAPIToken(t, srv, "Read", model.APITokenScopeRead)

	ctx := context.Background()
	now := time.Now().UTC().Truncate(time.Second)

	if _, err := st.SaveLookups(ctx, []model.LookupEvent{
		{
			ID:          ulid.Make().String(),
			EntryKey:    "word:ru:abduct",
			Kind:        model.LookupKindWord,
			SpanStart:   1,
			SpanEnd:     1,
			Surface:     "abducted",
			Lemma:       "abduct",
			Translation: "похищать",
			OccurredAt:  now,
		},
		{
			ID:          ulid.Make().String(),
			EntryKey:    "word:ru:deleted",
			Kind:        model.LookupKindWord,
			SpanStart:   2,
			SpanEnd:     2,
			Surface:     "deleted",
			Lemma:       "deleted",
			Translation: "удаленный",
			OccurredAt:  now,
		},
	}); err != nil {
		t.Fatalf("SaveLookups: %v", err)
	}
	if err := st.DeleteVocabEntry(ctx, "word:ru:deleted"); err != nil {
		t.Fatalf("DeleteVocabEntry: %v", err)
	}

	vocabResp := doReq(t, srv, http.MethodGet, "/api/v1/vocab?q=abduct", nil, readTok.Token)
	defer func() { _ = vocabResp.Body.Close() }()
	if vocabResp.StatusCode != http.StatusOK {
		t.Fatalf("GET /api/v1/vocab = %d, want 200", vocabResp.StatusCode)
	}
	var vr publicVocabResponse
	decodeBody(t, vocabResp, &vr)
	if vr.Total != 1 || len(vr.Items) != 1 || vr.Items[0].EntryKey != "word:ru:abduct" {
		t.Fatalf("vocab = %+v, want only word:ru:abduct", vr)
	}

	// Ensure tombstoned entry is never returned even without q.
	allVocabResp := doReq(t, srv, http.MethodGet, "/api/v1/vocab", nil, readTok.Token)
	defer func() { _ = allVocabResp.Body.Close() }()
	var allVR publicVocabResponse
	decodeBody(t, allVocabResp, &allVR)
	if allVR.Total != 1 {
		t.Fatalf("all vocab total = %d, want 1 (tombstones excluded)", allVR.Total)
	}

	statsResp := doReq(t, srv, http.MethodGet, "/api/v1/stats", nil, readTok.Token)
	defer func() { _ = statsResp.Body.Close() }()
	if statsResp.StatusCode != http.StatusOK {
		t.Fatalf("GET /api/v1/stats = %d, want 200", statsResp.StatusCode)
	}
	var stats statsResponse
	decodeBody(t, statsResp, &stats)
	if stats.Total != 0 {
		t.Errorf("stats.Total = %d, want 0", stats.Total)
	}
}

func TestPublicAPI_WriteArticlesAndPublish(t *testing.T) {
	_, st := newTestStore(t)
	ing := &fakeIngestor{}
	srv := newTestServerCfg(t, st, ing, func(c *config.Config) {
		c.PublicAPIEnabled = true
		c.PublicPagesDir = t.TempDir()
	})
	writeTok := issueTestAPIToken(t, srv, "Write", model.APITokenScopeWrite)

	// POST /api/v1/articles (URL)
	addURLResp := doReq(t, srv, http.MethodPost, "/api/v1/articles", map[string]any{
		"url": "https://example.com/post",
	}, writeTok.Token)
	defer func() { _ = addURLResp.Body.Close() }()
	if addURLResp.StatusCode != http.StatusCreated {
		t.Fatalf("POST /api/v1/articles (url) = %d, want 201", addURLResp.StatusCode)
	}

	// POST /api/v1/articles (text)
	addTextResp := doReq(t, srv, http.MethodPost, "/api/v1/articles", map[string]any{
		"title": "Pasted",
		"text":  "Hello world.",
	}, writeTok.Token)
	_ = addTextResp.Body.Close()
	if addTextResp.StatusCode != http.StatusCreated {
		t.Fatalf("POST /api/v1/articles (text) = %d, want 201", addTextResp.StatusCode)
	}

	// Seed a real enriched article in SQLite for retry/reenrich/pin/publish.
	ctx := context.Background()
	now := time.Now().UTC().Truncate(time.Second)
	art := &model.Article{
		ID:           ulid.Make().String(),
		SourceURL:    "https://example.com/enriched",
		URLHash:      "hash-enr",
		Title:        "Enriched Post",
		Author:       "Author",
		SourceDomain: "example.com",
		Lang:         "en",
		OriginalText: "Hello world.",
		Tokens:       []model.Token{{Index: 0, Text: "Hello", Start: 0, End: 5}},
		Status:       model.StatusFetched,
		CreatedAt:    now,
		UpdatedAt:    now,
	}
	if err := st.CreateArticle(ctx, art); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	if err := st.SaveEnrichment(ctx, art.ID, model.Enrichment{
		Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 0, Translation: "Привет"}},
	}, now, "gpt-test"); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}

	// Retry
	retryResp := doReq(t, srv, http.MethodPost, "/api/v1/articles/"+art.ID+"/retry", nil, writeTok.Token)
	_ = retryResp.Body.Close()
	if retryResp.StatusCode != http.StatusAccepted {
		t.Errorf("retry = %d, want 202", retryResp.StatusCode)
	}

	// Re-enrich
	reResp := doReq(t, srv, http.MethodPost, "/api/v1/articles/"+art.ID+"/reenrich", map[string]any{
		"mode": "topup",
	}, writeTok.Token)
	_ = reResp.Body.Close()
	if reResp.StatusCode != http.StatusAccepted {
		t.Errorf("reenrich = %d, want 202", reResp.StatusCode)
	}

	// Pin
	pinResp := doReq(t, srv, http.MethodPut, "/api/v1/articles/"+art.ID+"/pin", map[string]any{
		"pinned": true,
	}, writeTok.Token)
	_ = pinResp.Body.Close()
	if pinResp.StatusCode != http.StatusNoContent {
		t.Errorf("pin = %d, want 204", pinResp.StatusCode)
	}

	// Publish & Unpublish
	pubResp := doReq(t, srv, http.MethodPost, "/api/v1/articles/"+art.ID+"/publish", map[string]any{
		"title": "Public Title",
	}, writeTok.Token)
	defer func() { _ = pubResp.Body.Close() }()
	if pubResp.StatusCode != http.StatusCreated {
		t.Fatalf("publish = %d, want 201", pubResp.StatusCode)
	}
	var pub model.Publication
	decodeBody(t, pubResp, &pub)
	if pub.Token == "" || pub.URL == "" {
		t.Errorf("expected token and url on publication, got %+v", pub)
	}

	unpubResp := doReq(t, srv, http.MethodDelete, "/api/v1/articles/"+art.ID+"/publish", nil, writeTok.Token)
	_ = unpubResp.Body.Close()
	if unpubResp.StatusCode != http.StatusNoContent {
		t.Errorf("unpublish = %d, want 204", unpubResp.StatusCode)
	}
}

func TestPublicAPI_AddAndDeleteVocab(t *testing.T) {
	_, st := newTestStore(t)
	llm := &fakeLLMClient{
		resp: model.TranslateResponse{
			Translation: "бежать",
			CEFRLevel:   "A1",
		},
	}
	lem := stubPublicLemmatizer{
		mapping: map[string]string{
			"running": "run",
			"spilled": "spill",
			"beans":   "bean",
		},
	}
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.PublicAPIEnabled = true
	}, WithLLMClient(llm), WithLemmatizer(lem))
	writeTok := issueTestAPIToken(t, srv, "Write", model.APITokenScopeWrite)

	// 1. Add word with omitted lemma -> auto-lemmatized + translated via LLM.
	resp1 := doReq(t, srv, http.MethodPost, "/api/v1/vocab", map[string]any{
		"kind":      "word",
		"text":      "Running",
		"translate": true,
		"context":   "He was running fast.",
	}, writeTok.Token)
	defer func() { _ = resp1.Body.Close() }()
	if resp1.StatusCode != http.StatusCreated {
		t.Fatalf("POST /api/v1/vocab (1) = %d, want 201", resp1.StatusCode)
	}
	var entry1 model.VocabEntry
	decodeBody(t, resp1, &entry1)
	if entry1.EntryKey != "word:ru:run" || entry1.Lemma != "run" {
		t.Errorf("entry1 = %+v, want entry_key=word:ru:run lemma=run", entry1)
	}
	if entry1.LatestTranslation != "бежать" || entry1.LatestCEFRLevel != "A1" {
		t.Errorf("entry1 translation = %q/%q, want бежать/A1", entry1.LatestTranslation, entry1.LatestCEFRLevel)
	}
	if llm.calls != 1 {
		t.Errorf("llm.calls = %d, want 1", llm.calls)
	}

	// 2. Add a second term without translation and without article_id -> must not
	// collide on idx_lookup_events_span and must not call LLM.
	resp2 := doReq(t, srv, http.MethodPost, "/api/v1/vocab", map[string]any{
		"kind":        "phrase",
		"text":        "Spilled the beans",
		"translation": "выдать секрет",
		"translate":   true, // ignored because translation is already provided
	}, writeTok.Token)
	defer func() { _ = resp2.Body.Close() }()
	if resp2.StatusCode != http.StatusCreated {
		t.Fatalf("POST /api/v1/vocab (2) = %d, want 201", resp2.StatusCode)
	}
	var entry2 model.VocabEntry
	decodeBody(t, resp2, &entry2)
	if entry2.EntryKey != "phrase:ru:spill the bean" {
		t.Errorf("entry2.EntryKey = %q, want phrase:ru:spill the bean", entry2.EntryKey)
	}
	if llm.calls != 1 {
		t.Errorf("llm.calls = %d, want 1 (translation was already provided)", llm.calls)
	}

	// 3. Delete entry1 and verify it disappears from GET /api/v1/vocab.
	delResp := doReq(t, srv, http.MethodPost, "/api/v1/vocab/delete", map[string]any{
		"entry_key": entry1.EntryKey,
	}, writeTok.Token)
	_ = delResp.Body.Close()
	if delResp.StatusCode != http.StatusNoContent {
		t.Fatalf("POST /api/v1/vocab/delete = %d, want 204", delResp.StatusCode)
	}

	listResp := doReq(t, srv, http.MethodGet, "/api/v1/vocab", nil, writeTok.Token)
	defer func() { _ = listResp.Body.Close() }()
	var vr publicVocabResponse
	decodeBody(t, listResp, &vr)
	if vr.Total != 1 || vr.Items[0].EntryKey != entry2.EntryKey {
		t.Fatalf("vocab after delete = %+v, want only %q", vr, entry2.EntryKey)
	}
}

func TestPublicAPI_VocabTranslateRateLimited(t *testing.T) {
	cfg, st := newTestStore(t)
	cfg.PublicAPIEnabled = true
	llm := &fakeLLMClient{resp: model.TranslateResponse{Translation: "тест"}}
	srv := &Server{
		cfg:          cfg,
		store:        st,
		ingest:       &fakeIngestor{},
		llm:          llm,
		log:          slog.New(slog.NewTextHandler(io.Discard, nil)),
		loginGuard:   newLoginGuard(cfg.LoginMaxAttempts, cfg.LoginAttemptWindow, cfg.LoginLockoutDuration),
		translateMax: 1,
	}
	srv.app = srv.buildApp(testSiteFS())
	writeTok := issueTestAPIToken(t, srv, "Write", model.APITokenScopeWrite)

	// Plain save without translate does not consume the translate rate limit.
	plain := doReq(t, srv, http.MethodPost, "/api/v1/vocab", map[string]any{
		"text":        "alpha",
		"translation": "альфа",
	}, writeTok.Token)
	_ = plain.Body.Close()
	if plain.StatusCode != http.StatusCreated {
		t.Fatalf("plain save = %d, want 201", plain.StatusCode)
	}

	// First translated save succeeds.
	first := doReq(t, srv, http.MethodPost, "/api/v1/vocab", map[string]any{
		"text":      "beta",
		"translate": true,
	}, writeTok.Token)
	_ = first.Body.Close()
	if first.StatusCode != http.StatusCreated {
		t.Fatalf("first translated save = %d, want 201", first.StatusCode)
	}

	// Second translated save hits the per-minute translate limit (429).
	second := doReq(t, srv, http.MethodPost, "/api/v1/vocab", map[string]any{
		"text":      "gamma",
		"translate": true,
	}, writeTok.Token)
	_ = second.Body.Close()
	if second.StatusCode != http.StatusTooManyRequests {
		t.Fatalf("second translated save = %d, want 429", second.StatusCode)
	}
}

func TestPublicAPI_ExcludedRoutesNotRegistered(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.PublicAPIEnabled = true
	})
	writeTok := issueTestAPIToken(t, srv, "Write", model.APITokenScopeWrite)

	excluded := []struct {
		method string
		path   string
		body   any
	}{
		{http.MethodDelete, "/api/v1/articles/art-1", nil},
		{http.MethodPut, "/api/v1/articles/art-1/progress", map[string]any{"position": 0.5, "updated_at": time.Now().UTC()}},
		{http.MethodGet, "/api/v1/articles/art-1/chat", nil},
		{http.MethodPost, "/api/v1/articles/art-1/chat", map[string]any{"message": "hi"}},
		{http.MethodPut, "/api/v1/articles/art-1/chat", map[string]any{"messages": []any{}, "updated_at": time.Now().UTC()}},
	}
	for _, tc := range excluded {
		resp := doReq(t, srv, tc.method, tc.path, tc.body, writeTok.Token)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusNotFound && resp.StatusCode != http.StatusMethodNotAllowed {
			t.Errorf("excluded %s %s = %d, want 404 or 405", tc.method, tc.path, resp.StatusCode)
		}
	}
}
