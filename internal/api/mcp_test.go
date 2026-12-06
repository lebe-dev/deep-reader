package api

import (
	"context"
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/oklog/ulid/v2"

	"deep-reader/internal/auth"
	"deep-reader/internal/config"
	"deep-reader/internal/mcp"
	"deep-reader/internal/model"
)

func doMCPReq(t *testing.T, srv *Server, method string, id any, params any, token string) (*http.Response, mcp.Response) {
	t.Helper()
	var rawParams json.RawMessage
	if params != nil {
		b, err := json.Marshal(params)
		if err != nil {
			t.Fatalf("marshal params: %v", err)
		}
		rawParams = b
	}
	var rawID json.RawMessage
	if id != nil {
		b, err := json.Marshal(id)
		if err != nil {
			t.Fatalf("marshal id: %v", err)
		}
		rawID = b
	}
	reqBody := mcp.Request{
		JSONRPC: "2.0",
		ID:      rawID,
		Method:  method,
		Params:  rawParams,
	}
	resp := doReq(t, srv, http.MethodPost, "/api/mcp", reqBody, token)
	var rpcResp mcp.Response
	if resp.StatusCode == http.StatusOK || resp.StatusCode == http.StatusBadRequest {
		decodeBody(t, resp, &rpcResp)
	}
	return resp, rpcResp
}

func decodeToolJSON(t *testing.T, rpcResp mcp.Response, dst any) {
	t.Helper()
	if rpcResp.Error != nil {
		t.Fatalf("unexpected RPC error: %+v", rpcResp.Error)
	}
	raw, err := json.Marshal(rpcResp.Result)
	if err != nil {
		t.Fatalf("marshal result: %v", err)
	}
	var callRes mcp.CallToolResult
	if err := json.Unmarshal(raw, &callRes); err != nil {
		t.Fatalf("unmarshal CallToolResult: %v", err)
	}
	if callRes.IsError {
		t.Fatalf("unexpected tool error: %s", callRes.Content[0].Text)
	}
	if len(callRes.Content) == 0 {
		t.Fatal("expected non-empty tool content")
	}
	if err := json.Unmarshal([]byte(callRes.Content[0].Text), dst); err != nil {
		t.Fatalf("unmarshal tool payload %q: %v", callRes.Content[0].Text, err)
	}
}

func TestMCP_DisabledReturns503IndependentOfPublicAPI(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.PublicAPIEnabled = true
		c.MCPEnabled = false
	})

	for _, method := range []string{http.MethodPost, http.MethodGet} {
		resp := doReq(t, srv, method, "/api/mcp", nil, "")
		var errBody apiError
		decodeBody(t, resp, &errBody)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusServiceUnavailable {
			t.Errorf("%s /api/mcp status = %d, want 503", method, resp.StatusCode)
		}
		if errBody.Error != "MCP is disabled" {
			t.Errorf("%s /api/mcp error = %q, want %q", method, errBody.Error, "MCP is disabled")
		}
	}
}

func TestMCP_EnabledIndependentOfPublicAPI(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.PublicAPIEnabled = false
		c.MCPEnabled = true
	})

	tok := issueTestAPIToken(t, srv, "MCP Only", model.APITokenScopeRead)
	resp, rpcResp := doMCPReq(t, srv, "initialize", 1, mcp.InitializeParams{
		ProtocolVersion: mcp.ProtocolVersion20250326,
	}, tok.Token)
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("POST /api/mcp status = %d, want 200", resp.StatusCode)
	}
	if rpcResp.Error != nil {
		t.Fatalf("unexpected RPC error: %+v", rpcResp.Error)
	}
}

func TestMCP_BearerValidation(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.MCPEnabled = true
	})

	created := issueTestAPIToken(t, srv, "Reader", model.APITokenScopeRead)
	otherGen, err := auth.NewAPIToken()
	if err != nil {
		t.Fatalf("NewAPIToken: %v", err)
	}
	wrongSecret := created.Item.Prefix + "_" + strings.SplitN(otherGen.Token, "_", 3)[2]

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
			resp := doReq(t, srv, http.MethodPost, "/api/mcp", mcp.Request{
				JSONRPC: "2.0",
				ID:      json.RawMessage("1"),
				Method:  "ping",
			}, tc.token)
			_ = resp.Body.Close()
			if resp.StatusCode != http.StatusUnauthorized {
				t.Errorf("status = %d, want 401", resp.StatusCode)
			}
		})
	}
}

func TestMCP_MethodNotAllowed(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.MCPEnabled = true
	})

	tok := issueTestAPIToken(t, srv, "Reader", model.APITokenScopeRead)
	for _, method := range []string{http.MethodGet, http.MethodDelete} {
		resp := doReq(t, srv, method, "/api/mcp", nil, tok.Token)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusMethodNotAllowed {
			t.Errorf("%s /api/mcp status = %d, want 405", method, resp.StatusCode)
		}
		if allow := resp.Header.Get("Allow"); allow != http.MethodPost {
			t.Errorf("%s /api/mcp Allow = %q, want POST", method, allow)
		}
	}
}

func TestMCP_InitializeAndToolsListScopeFiltering(t *testing.T) {
	_, st := newTestStore(t)
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.MCPEnabled = true
	})

	readTok := issueTestAPIToken(t, srv, "Read", model.APITokenScopeRead)
	writeTok := issueTestAPIToken(t, srv, "Write", model.APITokenScopeWrite)

	// initialize
	resp, rpcResp := doMCPReq(t, srv, "initialize", 1, mcp.InitializeParams{
		ProtocolVersion: mcp.ProtocolVersion20250326,
	}, readTok.Token)
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusOK || rpcResp.Error != nil {
		t.Fatalf("initialize failed: status=%d err=%+v", resp.StatusCode, rpcResp.Error)
	}
	var initRes mcp.InitializeResult
	rawInit, _ := json.Marshal(rpcResp.Result)
	if err := json.Unmarshal(rawInit, &initRes); err != nil {
		t.Fatalf("unmarshal initialize result: %v", err)
	}
	if initRes.ProtocolVersion != mcp.ProtocolVersion20250326 {
		t.Errorf("protocolVersion = %q, want %q", initRes.ProtocolVersion, mcp.ProtocolVersion20250326)
	}
	if initRes.ServerInfo.Name != mcp.ServerName {
		t.Errorf("serverInfo.name = %q, want %q", initRes.ServerInfo.Name, mcp.ServerName)
	}

	// tools/list with read token -> 4 read-only tools
	resp, rpcResp = doMCPReq(t, srv, "tools/list", 2, nil, readTok.Token)
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusOK || rpcResp.Error != nil {
		t.Fatalf("tools/list (read) failed: status=%d err=%+v", resp.StatusCode, rpcResp.Error)
	}
	var readList mcp.ListToolsResult
	rawRead, _ := json.Marshal(rpcResp.Result)
	if err := json.Unmarshal(rawRead, &readList); err != nil {
		t.Fatalf("unmarshal read tools: %v", err)
	}
	if len(readList.Tools) != 4 {
		t.Fatalf("read token tools count = %d, want 4", len(readList.Tools))
	}

	// tools/list with write token -> all 12 tools
	resp, rpcResp = doMCPReq(t, srv, "tools/list", 3, nil, writeTok.Token)
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusOK || rpcResp.Error != nil {
		t.Fatalf("tools/list (write) failed: status=%d err=%+v", resp.StatusCode, rpcResp.Error)
	}
	var writeList mcp.ListToolsResult
	rawWrite, _ := json.Marshal(rpcResp.Result)
	if err := json.Unmarshal(rawWrite, &writeList); err != nil {
		t.Fatalf("unmarshal write tools: %v", err)
	}
	if len(writeList.Tools) != 12 {
		t.Fatalf("write token tools count = %d, want 12", len(writeList.Tools))
	}
}

func TestMCP_ToolExecutionAndScopeDenial(t *testing.T) {
	_, st := newTestStore(t)
	ing := &fakeIngestor{}
	llm := &fakeLLMClient{
		resp: model.TranslateResponse{
			Translation: "устойчивый",
			CEFRLevel:   "B2",
		},
	}
	lem := stubPublicLemmatizer{mapping: map[string]string{"running": "run"}}

	srv := newTestServerCfg(t, st, ing, func(c *config.Config) {
		c.MCPEnabled = true
		c.PublicBaseURL = "https://reader.example.com"
		c.PublicPagesDir = t.TempDir()
	}, WithLLMClient(llm), WithLemmatizer(lem))

	// Seed an enriched article with tokens and reading progress.
	ctx := context.Background()
	now := time.Now().UTC().Truncate(time.Second)
	artID := ulid.Make().String()
	art := &model.Article{
		ID:           artID,
		SourceURL:    "https://example.com/post",
		URLHash:      "hash-mcp-1",
		SourceDomain: "example.com",
		SourceType:   model.SourceTypeArticle,
		Title:        "MCP Test Article",
		Author:       "Author",
		Lang:         "en",
		OriginalText: "Hello world.",
		Tokens: []model.Token{
			{Index: 0, Text: "Hello", Start: 0, End: 5},
			{Index: 1, Text: "world", Start: 6, End: 11},
		},
		Status:            model.StatusEnriched,
		EnrichmentVersion: 1,
		CreatedAt:         now,
		UpdatedAt:         now,
		EnrichedAt:        now,
	}
	if err := st.CreateArticle(ctx, art); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	if err := st.SaveSummary(ctx, artID, "Summary text"); err != nil {
		t.Fatalf("SaveSummary: %v", err)
	}
	if err := st.SaveEnrichment(ctx, artID, model.Enrichment{
		Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 1, Translation: "Привет мир."}},
	}, now, "gpt-test"); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}
	if _, err := st.UpsertProgress(ctx, model.Progress{
		ArticleID: artID,
		Position:  1,
		IsRead:    true,
		UpdatedAt: now,
	}); err != nil {
		t.Fatalf("UpsertProgress: %v", err)
	}

	readTok := issueTestAPIToken(t, srv, "Read", model.APITokenScopeRead)
	writeTok := issueTestAPIToken(t, srv, "Write", model.APITokenScopeWrite)

	// 1. Read tools with read token.
	resp, rpcResp := doMCPReq(t, srv, "tools/call", 10, mcp.CallToolParams{
		Name:      "list_articles",
		Arguments: json.RawMessage(`{"status":"enriched"}`),
	}, readTok.Token)
	_ = resp.Body.Close()
	var listArtRes mcp.ListArticlesResult
	decodeToolJSON(t, rpcResp, &listArtRes)
	if listArtRes.Total != 1 || len(listArtRes.Items) != 1 || listArtRes.Items[0].ID != artID {
		t.Fatalf("list_articles unexpected result: %+v", listArtRes)
	}

	resp, rpcResp = doMCPReq(t, srv, "tools/call", 11, mcp.CallToolParams{
		Name:      "get_article",
		Arguments: json.RawMessage(`{"id":"` + artID + `"}`),
	}, readTok.Token)
	_ = resp.Body.Close()
	var detail mcp.ArticleDetail
	decodeToolJSON(t, rpcResp, &detail)
	if detail.ID != artID || detail.TokenCount != 2 || detail.Progress == nil || !detail.Progress.IsRead {
		t.Fatalf("get_article unexpected result: %+v", detail)
	}

	// 2. Read token denied on write tools.
	for _, tc := range []struct {
		name string
		args string
	}{
		{"add_article", `{"url":"https://example.com/new"}`},
		{"pin_article", `{"id":"` + artID + `","pinned":true}`},
		{"add_vocab", `{"surface":"running","translation":"бег"}`},
		{"delete_vocab", `{"entry_key":"word:ru:run"}`},
		{"publish_article", `{"id":"` + artID + `"}`},
		{"unpublish_article", `{"id":"` + artID + `"}`},
		{"retry_article", `{"id":"` + artID + `"}`},
		{"reenrich_article", `{"id":"` + artID + `","mode":"topup"}`},
	} {
		resp, rpcResp := doMCPReq(t, srv, "tools/call", 20, mcp.CallToolParams{
			Name:      tc.name,
			Arguments: json.RawMessage(tc.args),
		}, readTok.Token)
		_ = resp.Body.Close()
		if rpcResp.Error != nil {
			t.Fatalf("%s unexpected RPC error: %+v", tc.name, rpcResp.Error)
		}
		raw, _ := json.Marshal(rpcResp.Result)
		var callRes mcp.CallToolResult
		_ = json.Unmarshal(raw, &callRes)
		if !callRes.IsError || !strings.Contains(callRes.Content[0].Text, "write scope required") {
			t.Errorf("%s with read token = %+v, want isError with write scope required", tc.name, callRes)
		}
	}

	// 3. Write tools with write token.
	resp, rpcResp = doMCPReq(t, srv, "tools/call", 30, mcp.CallToolParams{
		Name:      "pin_article",
		Arguments: json.RawMessage(`{"id":"` + artID + `","pinned":true}`),
	}, writeTok.Token)
	_ = resp.Body.Close()
	var pinRes map[string]any
	decodeToolJSON(t, rpcResp, &pinRes)
	if pinRes["pinned"] != true {
		t.Errorf("pin_article result = %+v, want pinned=true", pinRes)
	}

	resp, rpcResp = doMCPReq(t, srv, "tools/call", 31, mcp.CallToolParams{
		Name:      "add_article",
		Arguments: json.RawMessage(`{"url":"https://example.com/added"}`),
	}, writeTok.Token)
	_ = resp.Body.Close()
	var addArtRes model.AddArticleResponse
	decodeToolJSON(t, rpcResp, &addArtRes)
	if addArtRes.ID == "" {
		t.Errorf("add_article returned empty ID")
	}

	resp, rpcResp = doMCPReq(t, srv, "tools/call", 32, mcp.CallToolParams{
		Name:      "add_vocab",
		Arguments: json.RawMessage(`{"surface":"running","translate":true}`),
	}, writeTok.Token)
	_ = resp.Body.Close()
	var addVocabRes mcp.AddVocabResult
	decodeToolJSON(t, rpcResp, &addVocabRes)
	if addVocabRes.Lemma != "run" || addVocabRes.Translation != "устойчивый" || addVocabRes.Accepted != 1 {
		t.Errorf("add_vocab unexpected result: %+v", addVocabRes)
	}

	// list_vocabulary
	resp, rpcResp = doMCPReq(t, srv, "tools/call", 33, mcp.CallToolParams{
		Name:      "list_vocabulary",
		Arguments: json.RawMessage(`{"q":"run"}`),
	}, readTok.Token)
	_ = resp.Body.Close()
	var listVocabRes mcp.ListVocabularyResult
	decodeToolJSON(t, rpcResp, &listVocabRes)
	if listVocabRes.Total != 1 || listVocabRes.Items[0].EntryKey != addVocabRes.EntryKey {
		t.Errorf("list_vocabulary unexpected result: %+v", listVocabRes)
	}

	// publish_article & unpublish_article
	resp, rpcResp = doMCPReq(t, srv, "tools/call", 34, mcp.CallToolParams{
		Name:      "publish_article",
		Arguments: json.RawMessage(`{"id":"` + artID + `"}`),
	}, writeTok.Token)
	_ = resp.Body.Close()
	var pubRes model.Publication
	decodeToolJSON(t, rpcResp, &pubRes)
	if pubRes.Token == "" || !strings.HasPrefix(pubRes.URL, "https://reader.example.com/p/") {
		t.Errorf("publish_article unexpected result: %+v", pubRes)
	}

	// get_stats
	resp, rpcResp = doMCPReq(t, srv, "tools/call", 35, mcp.CallToolParams{
		Name: "get_stats",
	}, readTok.Token)
	_ = resp.Body.Close()
	var statsRes mcp.StatsResult
	decodeToolJSON(t, rpcResp, &statsRes)
	if statsRes.ArticlesTotal < 1 || statsRes.ArticlesPinned != 1 || statsRes.ArticlesPublished != 1 || statsRes.ArticlesRead != 1 || statsRes.VocabTotal != 1 || statsRes.VocabWords != 1 {
		t.Errorf("get_stats unexpected result: %+v", statsRes)
	}

	resp, rpcResp = doMCPReq(t, srv, "tools/call", 36, mcp.CallToolParams{
		Name:      "unpublish_article",
		Arguments: json.RawMessage(`{"id":"` + artID + `"}`),
	}, writeTok.Token)
	_ = resp.Body.Close()
	var unpubRes map[string]any
	decodeToolJSON(t, rpcResp, &unpubRes)
	if unpubRes["unpublished"] != true {
		t.Errorf("unpublish_article unexpected result: %+v", unpubRes)
	}

	// delete_vocab
	resp, rpcResp = doMCPReq(t, srv, "tools/call", 37, mcp.CallToolParams{
		Name:      "delete_vocab",
		Arguments: json.RawMessage(`{"entry_key":"` + addVocabRes.EntryKey + `"}`),
	}, writeTok.Token)
	_ = resp.Body.Close()
	var delVocabRes map[string]any
	decodeToolJSON(t, rpcResp, &delVocabRes)
	if delVocabRes["deleted"] != true {
		t.Errorf("delete_vocab unexpected result: %+v", delVocabRes)
	}

	// retry_article & reenrich_article
	resp, rpcResp = doMCPReq(t, srv, "tools/call", 38, mcp.CallToolParams{
		Name:      "retry_article",
		Arguments: json.RawMessage(`{"id":"` + artID + `"}`),
	}, writeTok.Token)
	_ = resp.Body.Close()
	var retryRes model.AddArticleResponse
	decodeToolJSON(t, rpcResp, &retryRes)
	if retryRes.ID != artID {
		t.Errorf("retry_article unexpected result: %+v", retryRes)
	}

	resp, rpcResp = doMCPReq(t, srv, "tools/call", 39, mcp.CallToolParams{
		Name:      "reenrich_article",
		Arguments: json.RawMessage(`{"id":"` + artID + `","mode":"topup"}`),
	}, writeTok.Token)
	_ = resp.Body.Close()
	var reenrichRes model.AddArticleResponse
	decodeToolJSON(t, rpcResp, &reenrichRes)
	if reenrichRes.ID != artID {
		t.Errorf("reenrich_article unexpected result: %+v", reenrichRes)
	}
}

func TestMCP_RateLimits(t *testing.T) {
	_, st := newTestStore(t)
	ing := &fakeIngestor{}
	llm := &fakeLLMClient{resp: model.TranslateResponse{Translation: "тест"}}

	srv := newTestServerCfg(t, st, ing, func(c *config.Config) {
		c.MCPEnabled = true
	}, WithLLMClient(llm))
	srv.ingestMax = 1
	srv.translateMax = 1
	srv.app = srv.buildApp(testSiteFS())

	writeTok := issueTestAPIToken(t, srv, "Write", model.APITokenScopeWrite)

	// 1st add_article succeeds, 2nd hits ingestRateLimiter (429).
	resp1, _ := doMCPReq(t, srv, "tools/call", 1, mcp.CallToolParams{
		Name:      "add_article",
		Arguments: json.RawMessage(`{"url":"https://example.com/1"}`),
	}, writeTok.Token)
	_ = resp1.Body.Close()
	if resp1.StatusCode != http.StatusOK {
		t.Fatalf("1st add_article status = %d, want 200", resp1.StatusCode)
	}

	resp2, _ := doMCPReq(t, srv, "tools/call", 2, mcp.CallToolParams{
		Name:      "add_article",
		Arguments: json.RawMessage(`{"url":"https://example.com/2"}`),
	}, writeTok.Token)
	_ = resp2.Body.Close()
	if resp2.StatusCode != http.StatusTooManyRequests {
		t.Fatalf("2nd add_article status = %d, want 429", resp2.StatusCode)
	}

	// Non-translating add_vocab does not consume translateRateLimiter.
	resp3, _ := doMCPReq(t, srv, "tools/call", 3, mcp.CallToolParams{
		Name:      "add_vocab",
		Arguments: json.RawMessage(`{"surface":"alpha","translation":"альфа"}`),
	}, writeTok.Token)
	_ = resp3.Body.Close()
	if resp3.StatusCode != http.StatusOK {
		t.Fatalf("non-translating add_vocab status = %d, want 200", resp3.StatusCode)
	}

	// 1st translating add_vocab succeeds, 2nd hits translateRateLimiter (429).
	resp4, _ := doMCPReq(t, srv, "tools/call", 4, mcp.CallToolParams{
		Name:      "add_vocab",
		Arguments: json.RawMessage(`{"surface":"beta","translate":true}`),
	}, writeTok.Token)
	_ = resp4.Body.Close()
	if resp4.StatusCode != http.StatusOK {
		t.Fatalf("1st translating add_vocab status = %d, want 200", resp4.StatusCode)
	}

	resp5, _ := doMCPReq(t, srv, "tools/call", 5, mcp.CallToolParams{
		Name:      "add_vocab",
		Arguments: json.RawMessage(`{"surface":"gamma","translate":true}`),
	}, writeTok.Token)
	_ = resp5.Body.Close()
	if resp5.StatusCode != http.StatusTooManyRequests {
		t.Fatalf("2nd translating add_vocab status = %d, want 429", resp5.StatusCode)
	}
}
