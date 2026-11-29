package api

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

type fakeChatStream struct {
	deltas []string
	idx    int
	err    error
	model  string
}

func (s *fakeChatStream) Next() (string, bool) {
	if s.idx >= len(s.deltas) {
		return "", false
	}
	d := s.deltas[s.idx]
	s.idx++
	return d, true
}

func (s *fakeChatStream) Err() error { return s.err }
func (s *fakeChatStream) Usage() ports.Usage {
	return ports.Usage{Model: s.model, TotalTokens: 42}
}
func (s *fakeChatStream) Close() error { return nil }

type fakeChatLLM struct {
	fakeLLMClient
	stream    ports.ChatStream
	streamErr error
	lastInput ports.ChatInput
}

func (f *fakeChatLLM) StartChatStream(_ context.Context, in ports.ChatInput, settings model.Settings) (ports.ChatStream, error) {
	f.lastInput = in
	f.settings = settings
	if f.streamErr != nil {
		return nil, f.streamErr
	}
	return f.stream, nil
}

func TestStreamArticleChat_StreamsSSEAndPersistsTurn(t *testing.T) {
	st := &fakeStore{
		payload: &model.ArticlePayload{
			ID:           "a1",
			Status:       model.StatusEnriched,
			Title:        "Caching Guide",
			OriginalText: "SQLite runs fast in WAL mode.",
		},
		settings: model.Settings{
			TargetLanguage: "ru",
			CEFRLevel:      model.CEFRB2,
		},
	}
	llmFake := &fakeChatLLM{
		stream: &fakeChatStream{
			deltas: []string{"WAL ", "allows concurrent reads."},
			model:  "gpt-4o-mini",
		},
	}
	s := newTranslateServer(t, st, llmFake)

	resp := doReq(t, s, http.MethodPost, "/api/articles/a1/chat", model.ChatAskRequest{
		Question: "Why WAL?",
		Quote:    "SQLite runs fast in WAL mode.",
	}, testToken)
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
	if ct := resp.Header.Get("Content-Type"); !strings.HasPrefix(ct, "text/event-stream") {
		t.Errorf("content-type = %q, want text/event-stream", ct)
	}
	if resp.Header.Get("X-Accel-Buffering") != "no" {
		t.Errorf("missing X-Accel-Buffering: no")
	}

	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatalf("read body: %v", err)
	}
	bodyStr := string(raw)
	if !strings.Contains(bodyStr, "event: delta") || !strings.Contains(bodyStr, "event: done") {
		t.Fatalf("unexpected SSE stream:\n%s", bodyStr)
	}
	if len(st.lastChat.Messages) != 2 {
		t.Fatalf("persisted messages = %d, want 2", len(st.lastChat.Messages))
	}
	if st.lastChat.Messages[0].Quote != "SQLite runs fast in WAL mode." {
		t.Errorf("quote = %q", st.lastChat.Messages[0].Quote)
	}
	if st.lastChat.Messages[1].Content != "WAL allows concurrent reads." || st.lastChat.Messages[1].Model != "gpt-4o-mini" {
		t.Errorf("assistant msg = %+v", st.lastChat.Messages[1])
	}
}

func TestStreamArticleChat_PreStreamFailureReturnsJSONError(t *testing.T) {
	st := &fakeStore{
		payload: &model.ArticlePayload{
			ID:           "a1",
			Status:       model.StatusEnriched,
			OriginalText: "Body",
		},
	}
	llmFake := &fakeChatLLM{streamErr: errors.New("provider down")}
	s := newTranslateServer(t, st, llmFake)

	resp := doReq(t, s, http.MethodPost, "/api/articles/a1/chat", model.ChatAskRequest{
		Question: "Hello?",
	}, testToken)
	if resp.StatusCode != http.StatusBadGateway {
		t.Fatalf("status = %d, want 502", resp.StatusCode)
	}
}

func TestGetAndPutArticleChat(t *testing.T) {
	st := &fakeStore{
		payload:     &model.ArticlePayload{ID: "a1", OriginalText: "Body"},
		chatApplied: true,
	}
	s := newTestServer(t, st, &fakeIngestor{})

	putResp := doReq(t, s, http.MethodPut, "/api/articles/a1/chat", model.ChatPutRequest{
		Messages:  []model.ChatMessage{},
		UpdatedAt: time.Now().UTC(),
	}, testToken)
	if putResp.StatusCode != http.StatusOK {
		t.Fatalf("PUT status = %d, want 200", putResp.StatusCode)
	}

	getResp := doReq(t, s, http.MethodGet, "/api/articles/a1/chat", nil, testToken)
	if getResp.StatusCode != http.StatusOK {
		t.Fatalf("GET status = %d, want 200", getResp.StatusCode)
	}
	var got model.ArticleChat
	if err := json.NewDecoder(getResp.Body).Decode(&got); err != nil {
		t.Fatalf("decode: %v", err)
	}
	if got.ArticleID != "a1" || len(got.Messages) != 0 {
		t.Fatalf("got = %+v", got)
	}
}

func TestProdCORS_AllowsCapacitorOnly(t *testing.T) {
	st := &fakeStore{}
	s := newTestServer(t, st, &fakeIngestor{})

	capReq := httptest.NewRequest(http.MethodOptions, "/api/articles/a1/chat", nil)
	capReq.Header.Set("Origin", "capacitor://localhost")
	capReq.Header.Set("Access-Control-Request-Method", "POST")
	capResp, err := s.App().Test(capReq)
	if err != nil {
		t.Fatalf("capacitor preflight: %v", err)
	}
	if got := capResp.Header.Get("Access-Control-Allow-Origin"); got != "capacitor://localhost" {
		t.Errorf("capacitor ACAO = %q, want capacitor://localhost", got)
	}

	webReq := httptest.NewRequest(http.MethodOptions, "/api/articles/a1/chat", nil)
	webReq.Header.Set("Origin", "https://evil.example")
	webReq.Header.Set("Access-Control-Request-Method", "POST")
	webResp, err := s.App().Test(webReq)
	if err != nil {
		t.Fatalf("web preflight: %v", err)
	}
	if got := webResp.Header.Get("Access-Control-Allow-Origin"); got != "" {
		t.Errorf("untrusted web origin ACAO = %q, want empty", got)
	}
}
