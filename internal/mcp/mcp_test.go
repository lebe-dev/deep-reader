package mcp_test

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/gofiber/fiber/v3"

	"deep-reader/internal/mcp"
	"deep-reader/internal/model"
	"deep-reader/internal/version"
)

type mockService struct {
	calls []string

	listArticlesFn     func(ctx context.Context, params mcp.ListArticlesParams) (*mcp.ListArticlesResult, error)
	getArticleFn       func(ctx context.Context, id string) (*mcp.ArticleDetail, error)
	listVocabularyFn   func(ctx context.Context, params mcp.ListVocabularyParams) (*mcp.ListVocabularyResult, error)
	getStatsFn         func(ctx context.Context) (*mcp.StatsResult, error)
	addArticleFn       func(ctx context.Context, req model.AddArticleRequest) (*model.AddArticleResponse, error)
	retryArticleFn     func(ctx context.Context, id string) (*model.AddArticleResponse, error)
	reEnrichArticleFn  func(ctx context.Context, id string, mode string) (*model.AddArticleResponse, error)
	pinArticleFn       func(ctx context.Context, id string, pinned bool) error
	publishArticleFn   func(ctx context.Context, id string, req model.PublishRequest) (*model.Publication, error)
	unpublishArticleFn func(ctx context.Context, id string) error
	addVocabFn         func(ctx context.Context, req mcp.AddVocabParams) (*mcp.AddVocabResult, error)
	deleteVocabFn      func(ctx context.Context, entryKey string) error
}

func (m *mockService) record(name string) {
	m.calls = append(m.calls, name)
}

func (m *mockService) ListArticles(ctx context.Context, params mcp.ListArticlesParams) (*mcp.ListArticlesResult, error) {
	m.record("ListArticles")
	if m.listArticlesFn != nil {
		return m.listArticlesFn(ctx, params)
	}
	return &mcp.ListArticlesResult{Items: []mcp.ArticleSummary{}, Limit: params.Limit, Offset: params.Offset}, nil
}

func (m *mockService) GetArticle(ctx context.Context, id string) (*mcp.ArticleDetail, error) {
	m.record("GetArticle")
	if m.getArticleFn != nil {
		return m.getArticleFn(ctx, id)
	}
	return &mcp.ArticleDetail{ID: id, Title: "Test Article", Status: model.StatusEnriched}, nil
}

func (m *mockService) ListVocabulary(ctx context.Context, params mcp.ListVocabularyParams) (*mcp.ListVocabularyResult, error) {
	m.record("ListVocabulary")
	if m.listVocabularyFn != nil {
		return m.listVocabularyFn(ctx, params)
	}
	return &mcp.ListVocabularyResult{Items: []model.VocabEntry{}, Limit: params.Limit, Offset: params.Offset}, nil
}

func (m *mockService) GetStats(ctx context.Context) (*mcp.StatsResult, error) {
	m.record("GetStats")
	if m.getStatsFn != nil {
		return m.getStatsFn(ctx)
	}
	return &mcp.StatsResult{ArticlesTotal: 3, ArticlesByStatus: map[string]int{"enriched": 2, "queued": 1}, VocabTotal: 5}, nil
}

func (m *mockService) AddArticle(ctx context.Context, req model.AddArticleRequest) (*model.AddArticleResponse, error) {
	m.record("AddArticle")
	if m.addArticleFn != nil {
		return m.addArticleFn(ctx, req)
	}
	return &model.AddArticleResponse{ID: "01ART", Status: model.StatusQueued}, nil
}

func (m *mockService) RetryArticle(ctx context.Context, id string) (*model.AddArticleResponse, error) {
	m.record("RetryArticle")
	if m.retryArticleFn != nil {
		return m.retryArticleFn(ctx, id)
	}
	return &model.AddArticleResponse{ID: id, Status: model.StatusQueued}, nil
}

func (m *mockService) ReEnrichArticle(ctx context.Context, id string, mode string) (*model.AddArticleResponse, error) {
	m.record("ReEnrichArticle")
	if m.reEnrichArticleFn != nil {
		return m.reEnrichArticleFn(ctx, id, mode)
	}
	return &model.AddArticleResponse{ID: id, Status: model.StatusFetched}, nil
}

func (m *mockService) PinArticle(ctx context.Context, id string, pinned bool) error {
	m.record("PinArticle")
	if m.pinArticleFn != nil {
		return m.pinArticleFn(ctx, id, pinned)
	}
	return nil
}

func (m *mockService) PublishArticle(ctx context.Context, id string, req model.PublishRequest) (*model.Publication, error) {
	m.record("PublishArticle")
	if m.publishArticleFn != nil {
		return m.publishArticleFn(ctx, id, req)
	}
	return &model.Publication{Token: "pub-tok", URL: "https://example.com/p/pub-tok", ArticleID: id, Title: req.Title}, nil
}

func (m *mockService) UnpublishArticle(ctx context.Context, id string) error {
	m.record("UnpublishArticle")
	if m.unpublishArticleFn != nil {
		return m.unpublishArticleFn(ctx, id)
	}
	return nil
}

func (m *mockService) AddVocab(ctx context.Context, req mcp.AddVocabParams) (*mcp.AddVocabResult, error) {
	m.record("AddVocab")
	if m.addVocabFn != nil {
		return m.addVocabFn(ctx, req)
	}
	return &mcp.AddVocabResult{EntryKey: "word:" + req.Surface, Kind: "word", Lemma: req.Surface, Surface: req.Surface, Translation: req.Translation, Accepted: 1}, nil
}

func (m *mockService) DeleteVocab(ctx context.Context, entryKey string) error {
	m.record("DeleteVocab")
	if m.deleteVocabFn != nil {
		return m.deleteVocabFn(ctx, entryKey)
	}
	return nil
}

func newTestApp(svc mcp.Service, scope model.APITokenScope) *fiber.App {
	app := fiber.New()
	h := mcp.NewHandler(svc)
	app.All("/api/mcp", func(c fiber.Ctx) error {
		if scope != "" {
			c.Locals(mcp.ScopeLocalsKey, scope)
		}
		return h.Handle(c)
	})
	return app
}

func doMCPRequest(t *testing.T, app *fiber.App, method, accept string, body []byte) (*http.Response, []byte) {
	t.Helper()
	req := httptest.NewRequest(method, "/api/mcp", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	if accept != "" {
		req.Header.Set("Accept", accept)
	}
	resp, err := app.Test(req)
	if err != nil {
		t.Fatalf("app.Test failed: %v", err)
	}
	defer func() { _ = resp.Body.Close() }()
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatalf("read response body: %v", err)
	}
	return resp, raw
}

func postRPC(t *testing.T, app *fiber.App, accept string, payload any) (*http.Response, mcp.Response) {
	t.Helper()
	b, err := json.Marshal(payload)
	if err != nil {
		t.Fatalf("marshal request: %v", err)
	}
	resp, raw := doMCPRequest(t, app, http.MethodPost, accept, b)
	var rpcResp mcp.Response
	if len(bytes.TrimSpace(raw)) > 0 {
		if err := json.Unmarshal(raw, &rpcResp); err != nil {
			t.Fatalf("unmarshal response (%s): %v", string(raw), err)
		}
	}
	return resp, rpcResp
}

func TestInitialize_Ping_NotificationsInitialized(t *testing.T) {
	svc := &mockService{}
	app := newTestApp(svc, model.APITokenScopeRead)

	// 1. initialize with 2024-11-05 and dual Accept header
	resp, rpcResp := postRPC(t, app, "application/json, text/event-stream", map[string]any{
		"jsonrpc": "2.0",
		"id":      1,
		"method":  "initialize",
		"params": map[string]any{
			"protocolVersion": "2024-11-05",
		},
	})
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200, got %d", resp.StatusCode)
	}
	if ct := resp.Header.Get("Content-Type"); !strings.HasPrefix(ct, "application/json") {
		t.Fatalf("expected application/json Content-Type, got %q", ct)
	}
	if rpcResp.Error != nil {
		t.Fatalf("unexpected RPC error: %+v", rpcResp.Error)
	}
	resBytes, _ := json.Marshal(rpcResp.Result)
	var initRes mcp.InitializeResult
	if err := json.Unmarshal(resBytes, &initRes); err != nil {
		t.Fatalf("unmarshal init result: %v", err)
	}
	if initRes.ProtocolVersion != "2024-11-05" {
		t.Fatalf("expected protocolVersion 2024-11-05, got %q", initRes.ProtocolVersion)
	}
	if initRes.ServerInfo.Name != "deep-reader" || initRes.ServerInfo.Version != version.Version {
		t.Fatalf("unexpected serverInfo: %+v", initRes.ServerInfo)
	}
	if initRes.Capabilities.Tools == nil {
		t.Fatalf("expected capabilities.tools to be non-nil empty object")
	}

	// 2. initialize with unsupported version falls back to 2025-03-26
	_, rpcResp2 := postRPC(t, app, "application/json", map[string]any{
		"jsonrpc": "2.0",
		"id":      "init-2",
		"method":  "initialize",
		"params": map[string]any{
			"protocolVersion": "1999-01-01",
		},
	})
	resBytes2, _ := json.Marshal(rpcResp2.Result)
	var initRes2 mcp.InitializeResult
	_ = json.Unmarshal(resBytes2, &initRes2)
	if initRes2.ProtocolVersion != "2025-03-26" {
		t.Fatalf("expected default protocolVersion 2025-03-26, got %q", initRes2.ProtocolVersion)
	}
	if string(rpcResp2.ID) != `"init-2"` {
		t.Fatalf("expected string ID echoed, got %s", string(rpcResp2.ID))
	}

	// 3. notifications/initialized -> 202 Accepted with empty body
	notifBody, _ := json.Marshal(map[string]any{
		"jsonrpc": "2.0",
		"method":  "notifications/initialized",
	})
	resp3, raw3 := doMCPRequest(t, app, http.MethodPost, "application/json", notifBody)
	if resp3.StatusCode != http.StatusAccepted {
		t.Fatalf("expected 202 Accepted, got %d", resp3.StatusCode)
	}
	if len(raw3) != 0 {
		t.Fatalf("expected empty body for notification, got %q", string(raw3))
	}

	// 4. ping -> {}
	resp4, rpcResp4 := postRPC(t, app, "application/json", map[string]any{
		"jsonrpc": "2.0",
		"id":      42,
		"method":  "ping",
	})
	if resp4.StatusCode != http.StatusOK || rpcResp4.Error != nil {
		t.Fatalf("ping failed: status=%d err=%+v", resp4.StatusCode, rpcResp4.Error)
	}
	pingBytes, _ := json.Marshal(rpcResp4.Result)
	if string(pingBytes) != "{}" {
		t.Fatalf("expected {} ping result, got %s", string(pingBytes))
	}
}

func TestHTTPFraming_Method_Accept_Auth(t *testing.T) {
	svc := &mockService{}
	app := newTestApp(svc, model.APITokenScopeRead)

	// GET -> 405 with Allow: POST
	resp, _ := doMCPRequest(t, app, http.MethodGet, "application/json", nil)
	if resp.StatusCode != http.StatusMethodNotAllowed {
		t.Fatalf("expected 405 for GET, got %d", resp.StatusCode)
	}
	if allow := resp.Header.Get("Allow"); allow != http.MethodPost {
		t.Fatalf("expected Allow: POST, got %q", allow)
	}

	// Unacceptable Accept header -> 406
	resp, _ = doMCPRequest(t, app, http.MethodPost, "text/html", []byte(`{"jsonrpc":"2.0","id":1,"method":"ping"}`))
	if resp.StatusCode != http.StatusNotAcceptable {
		t.Fatalf("expected 406 for text/html Accept, got %d", resp.StatusCode)
	}

	// Missing scope in Locals -> 401
	unauthApp := newTestApp(svc, "")
	resp, _ = doMCPRequest(t, unauthApp, http.MethodPost, "application/json", []byte(`{"jsonrpc":"2.0","id":1,"method":"ping"}`))
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 when scope missing, got %d", resp.StatusCode)
	}

	// WithScopeFunc option
	customApp := fiber.New()
	h := mcp.NewHandler(svc, mcp.WithScopeFunc(func(fiber.Ctx) (model.APITokenScope, bool) {
		return model.APITokenScopeRead, true
	}))
	customApp.Post("/api/mcp", h.Handle)
	resp, rpcResp := postRPC(t, customApp, "application/json", map[string]any{
		"jsonrpc": "2.0",
		"id":      1,
		"method":  "ping",
	})
	if resp.StatusCode != http.StatusOK || rpcResp.Error != nil {
		t.Fatalf("expected WithScopeFunc to authenticate request, got status=%d err=%+v", resp.StatusCode, rpcResp.Error)
	}
}

func TestToolsList_ScopeFiltering(t *testing.T) {
	svc := &mockService{}

	// Read scope sees only the 4 read tools
	readApp := newTestApp(svc, model.APITokenScopeRead)
	_, readResp := postRPC(t, readApp, "application/json", map[string]any{
		"jsonrpc": "2.0",
		"id":      1,
		"method":  "tools/list",
	})
	if readResp.Error != nil {
		t.Fatalf("tools/list read error: %+v", readResp.Error)
	}
	var readList mcp.ListToolsResult
	b, _ := json.Marshal(readResp.Result)
	_ = json.Unmarshal(b, &readList)
	if len(readList.Tools) != 4 {
		t.Fatalf("expected 4 read tools, got %d", len(readList.Tools))
	}
	readNames := make(map[string]bool)
	for _, tl := range readList.Tools {
		readNames[tl.Name] = true
		if tl.InputSchema == nil {
			t.Fatalf("tool %s missing inputSchema", tl.Name)
		}
	}
	for _, expected := range []string{"list_articles", "get_article", "list_vocabulary", "get_stats"} {
		if !readNames[expected] {
			t.Fatalf("expected read tool %q in tools/list", expected)
		}
	}

	// Write scope sees all 12 tools
	writeApp := newTestApp(svc, model.APITokenScopeWrite)
	_, writeResp := postRPC(t, writeApp, "application/json", map[string]any{
		"jsonrpc": "2.0",
		"id":      2,
		"method":  "tools/list",
	})
	if writeResp.Error != nil {
		t.Fatalf("tools/list write error: %+v", writeResp.Error)
	}
	var writeList mcp.ListToolsResult
	b2, _ := json.Marshal(writeResp.Result)
	_ = json.Unmarshal(b2, &writeList)
	if len(writeList.Tools) != 12 {
		t.Fatalf("expected 12 tools for write scope, got %d", len(writeList.Tools))
	}
}

func TestToolsCall_ReadTools(t *testing.T) {
	now := time.Date(2026, 12, 1, 10, 0, 0, 0, time.UTC)
	var capturedListParams mcp.ListArticlesParams
	var capturedVocabParams mcp.ListVocabularyParams

	svc := &mockService{
		listArticlesFn: func(_ context.Context, params mcp.ListArticlesParams) (*mcp.ListArticlesResult, error) {
			capturedListParams = params
			return &mcp.ListArticlesResult{
				Items: []mcp.ArticleSummary{
					{
						ArticleMeta: model.ArticleMeta{ID: "01A", Title: "Hello", Status: model.StatusEnriched},
						Progress:    &model.Progress{ArticleID: "01A", Position: 42, IsRead: false, UpdatedAt: now},
					},
				},
				Total:  1,
				Limit:  params.Limit,
				Offset: params.Offset,
			}, nil
		},
		getArticleFn: func(_ context.Context, id string) (*mcp.ArticleDetail, error) {
			return &mcp.ArticleDetail{
				ID:           id,
				Title:        "Detail Title",
				Status:       model.StatusEnriched,
				OriginalText: "Readable text here.",
				Summary:      "Short summary.",
				Enrichment: &model.Enrichment{
					Glossary: []model.GlossaryItem{{Term: "foo", Definition: "bar"}},
				},
				Progress: &model.Progress{ArticleID: id, Position: 10, IsRead: true, UpdatedAt: now},
			}, nil
		},
		listVocabularyFn: func(_ context.Context, params mcp.ListVocabularyParams) (*mcp.ListVocabularyResult, error) {
			capturedVocabParams = params
			return &mcp.ListVocabularyResult{
				Items: []model.VocabEntry{{EntryKey: "word:run", Kind: "word", Lemma: "run", LatestTranslation: "бежать"}},
				Total: 1,
			}, nil
		},
	}

	app := newTestApp(svc, model.APITokenScopeRead)

	// 1. list_articles (clamps limit > 200 to 200 and offset < 0 to 0)
	pinned := true
	callAndDecode := func(name string, args any) mcp.CallToolResult {
		_, rpcResp := postRPC(t, app, "application/json", map[string]any{
			"jsonrpc": "2.0",
			"id":      1,
			"method":  "tools/call",
			"params": map[string]any{
				"name":      name,
				"arguments": args,
			},
		})
		if rpcResp.Error != nil {
			t.Fatalf("%s returned unexpected RPC error: %+v", name, rpcResp.Error)
		}
		var res mcp.CallToolResult
		b, _ := json.Marshal(rpcResp.Result)
		_ = json.Unmarshal(b, &res)
		return res
	}

	res := callAndDecode("list_articles", map[string]any{
		"status": "enriched",
		"pinned": pinned,
		"limit":  999,
		"offset": -5,
	})
	if res.IsError || len(res.Content) != 1 {
		t.Fatalf("unexpected list_articles result: %+v", res)
	}
	if capturedListParams.Limit != 200 || capturedListParams.Offset != 0 || capturedListParams.Status != "enriched" || capturedListParams.Pinned == nil || !*capturedListParams.Pinned {
		t.Fatalf("unexpected captured list params: %+v", capturedListParams)
	}

	// 2. get_article omits raw tokens array
	res = callAndDecode("get_article", map[string]any{"id": "01A"})
	if res.IsError {
		t.Fatalf("get_article failed: %+v", res)
	}
	var rawMap map[string]any
	if err := json.Unmarshal([]byte(res.Content[0].Text), &rawMap); err != nil {
		t.Fatalf("unmarshal get_article text: %v", err)
	}
	if _, hasTokens := rawMap["tokens"]; hasTokens {
		t.Fatalf("get_article must omit raw tokens array, got: %s", res.Content[0].Text)
	}
	if rawMap["original_text"] != "Readable text here." || rawMap["summary"] != "Short summary." {
		t.Fatalf("unexpected get_article payload: %v", rawMap)
	}

	// 3. list_vocabulary defaults limit to 50
	res = callAndDecode("list_vocabulary", map[string]any{"q": "run"})
	if res.IsError || capturedVocabParams.Limit != 50 || capturedVocabParams.Query != "run" {
		t.Fatalf("unexpected list_vocabulary result=%+v params=%+v", res, capturedVocabParams)
	}

	// 4. get_stats
	res = callAndDecode("get_stats", map[string]any{})
	if res.IsError || !strings.Contains(res.Content[0].Text, `"articles_total":3`) {
		t.Fatalf("unexpected get_stats result: %+v", res)
	}
}

func TestToolsCall_WriteTools_And_ReadScopeDenial(t *testing.T) {
	svc := &mockService{}
	readApp := newTestApp(svc, model.APITokenScopeRead)

	writeCases := []struct {
		name string
		args map[string]any
	}{
		{"add_article", map[string]any{"url": "https://example.com/post"}},
		{"retry_article", map[string]any{"id": "01A"}},
		{"reenrich_article", map[string]any{"id": "01A", "mode": "topup"}},
		{"pin_article", map[string]any{"id": "01A", "pinned": true}},
		{"publish_article", map[string]any{"id": "01A", "title": "Share"}},
		{"unpublish_article", map[string]any{"id": "01A"}},
		{"add_vocab", map[string]any{"surface": "ephemeral", "translation": "мимолетный"}},
		{"delete_vocab", map[string]any{"entry_key": "word:ephemeral"}},
	}

	// Read token MUST be denied for every write tool without touching svc.
	for _, tc := range writeCases {
		resp, rpcResp := postRPC(t, readApp, "application/json", map[string]any{
			"jsonrpc": "2.0",
			"id":      1,
			"method":  "tools/call",
			"params": map[string]any{
				"name":      tc.name,
				"arguments": tc.args,
			},
		})
		if resp.StatusCode != http.StatusOK || rpcResp.Error != nil {
			t.Fatalf("%s read denial unexpected RPC error: status=%d err=%+v", tc.name, resp.StatusCode, rpcResp.Error)
		}
		var callRes mcp.CallToolResult
		b, _ := json.Marshal(rpcResp.Result)
		_ = json.Unmarshal(b, &callRes)
		if !callRes.IsError || len(callRes.Content) == 0 || !strings.Contains(callRes.Content[0].Text, "write scope required") {
			t.Fatalf("%s expected permission error for read token, got: %+v", tc.name, callRes)
		}
	}
	if len(svc.calls) != 0 {
		t.Fatalf("expected zero service calls when read token denied, got %v", svc.calls)
	}

	// Write token executes all 8 write tools successfully.
	writeApp := newTestApp(svc, model.APITokenScopeWrite)
	for _, tc := range writeCases {
		resp, rpcResp := postRPC(t, writeApp, "application/json", map[string]any{
			"jsonrpc": "2.0",
			"id":      2,
			"method":  "tools/call",
			"params": map[string]any{
				"name":      tc.name,
				"arguments": tc.args,
			},
		})
		if resp.StatusCode != http.StatusOK || rpcResp.Error != nil {
			t.Fatalf("%s write execution failed: status=%d err=%+v", tc.name, resp.StatusCode, rpcResp.Error)
		}
		var callRes mcp.CallToolResult
		b, _ := json.Marshal(rpcResp.Result)
		_ = json.Unmarshal(b, &callRes)
		if callRes.IsError {
			t.Fatalf("%s write execution returned tool error: %+v", tc.name, callRes)
		}
	}
	if len(svc.calls) != len(writeCases) {
		t.Fatalf("expected %d service calls, got %d (%v)", len(writeCases), len(svc.calls), svc.calls)
	}
}

func TestProtocolErrors_And_DomainErrors(t *testing.T) {
	svc := &mockService{
		getArticleFn: func(_ context.Context, id string) (*mcp.ArticleDetail, error) {
			return nil, errors.New("article not found")
		},
	}
	app := newTestApp(svc, model.APITokenScopeWrite)

	// 1. Malformed JSON -> -32700 Parse error
	resp, raw := doMCPRequest(t, app, http.MethodPost, "application/json", []byte("{bad json"))
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 on malformed JSON, got %d", resp.StatusCode)
	}
	var parseErr mcp.Response
	_ = json.Unmarshal(raw, &parseErr)
	if parseErr.Error == nil || parseErr.Error.Code != mcp.CodeParseError {
		t.Fatalf("expected -32700 parse error, got %+v", parseErr.Error)
	}

	// 2. Invalid jsonrpc version -> -32600 Invalid Request
	resp, rpcResp := postRPC(t, app, "application/json", map[string]any{
		"jsonrpc": "1.0",
		"id":      1,
		"method":  "ping",
	})
	if resp.StatusCode != http.StatusBadRequest || rpcResp.Error == nil || rpcResp.Error.Code != mcp.CodeInvalidRequest {
		t.Fatalf("expected -32600 invalid request, got status=%d err=%+v", resp.StatusCode, rpcResp.Error)
	}

	// 3. Unknown method -> -32601 Method not found
	_, rpcResp = postRPC(t, app, "application/json", map[string]any{
		"jsonrpc": "2.0",
		"id":      2,
		"method":  "resources/list",
	})
	if rpcResp.Error == nil || rpcResp.Error.Code != mcp.CodeMethodNotFound {
		t.Fatalf("expected -32601 method not found, got %+v", rpcResp.Error)
	}

	// 4. Unknown tool -> -32602 Invalid params
	_, rpcResp = postRPC(t, app, "application/json", map[string]any{
		"jsonrpc": "2.0",
		"id":      3,
		"method":  "tools/call",
		"params": map[string]any{
			"name": "delete_article",
		},
	})
	if rpcResp.Error == nil || rpcResp.Error.Code != mcp.CodeInvalidParams {
		t.Fatalf("expected -32602 for unknown tool, got %+v", rpcResp.Error)
	}

	// 5. Non-object arguments -> -32602 Invalid params
	_, rpcResp = postRPC(t, app, "application/json", map[string]any{
		"jsonrpc": "2.0",
		"id":      4,
		"method":  "tools/call",
		"params": map[string]any{
			"name":      "get_article",
			"arguments": []string{"01A"},
		},
	})
	if rpcResp.Error == nil || rpcResp.Error.Code != mcp.CodeInvalidParams {
		t.Fatalf("expected -32602 for array arguments, got %+v", rpcResp.Error)
	}

	// 6. Wrong field type in arguments -> -32602 Invalid params
	_, rpcResp = postRPC(t, app, "application/json", map[string]any{
		"jsonrpc": "2.0",
		"id":      5,
		"method":  "tools/call",
		"params": map[string]any{
			"name":      "list_articles",
			"arguments": map[string]any{"limit": "not-an-int"},
		},
	})
	if rpcResp.Error == nil || rpcResp.Error.Code != mcp.CodeInvalidParams {
		t.Fatalf("expected -32602 for bad argument type, got %+v", rpcResp.Error)
	}

	// 7. Domain error from service -> CallToolResult with isError: true
	_, rpcResp = postRPC(t, app, "application/json", map[string]any{
		"jsonrpc": "2.0",
		"id":      6,
		"method":  "tools/call",
		"params": map[string]any{
			"name":      "get_article",
			"arguments": map[string]any{"id": "missing"},
		},
	})
	if rpcResp.Error != nil {
		t.Fatalf("expected tool error result, not RPC error: %+v", rpcResp.Error)
	}
	var callRes mcp.CallToolResult
	b, _ := json.Marshal(rpcResp.Result)
	_ = json.Unmarshal(b, &callRes)
	if !callRes.IsError || !strings.Contains(callRes.Content[0].Text, "article not found") {
		t.Fatalf("expected isError:true with domain message, got %+v", callRes)
	}
}
