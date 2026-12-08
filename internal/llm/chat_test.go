package llm

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"deep-reader/internal/config"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

func TestStartChatStream_SSEAndTemperatureFallback(t *testing.T) {
	var attempts atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var req chatRequest
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			t.Errorf("decode request: %v", err)
			http.Error(w, "bad json", http.StatusBadRequest)
			return
		}
		n := attempts.Add(1)
		if n == 1 {
			if req.Temperature == nil {
				t.Errorf("attempt 1 expected non-nil temperature")
			}
			w.WriteHeader(http.StatusBadRequest)
			_, _ = w.Write([]byte(`{"error":{"message":"Unsupported value: 'temperature' does not support 0.3 with this model."}}`))
			return
		}
		if req.Temperature != nil {
			t.Errorf("attempt 2 expected nil temperature, got %v", *req.Temperature)
		}
		if !req.Stream {
			t.Errorf("expected stream=true")
		}
		if len(req.Messages) != 4 {
			t.Errorf("messages len = %d, want 4", len(req.Messages))
		}
		if !strings.Contains(req.Messages[0].Content, "Russian") || !strings.Contains(req.Messages[0].Content, "Deep body text") {
			t.Errorf("unexpected system prompt: %s", req.Messages[0].Content)
		}
		if !strings.Contains(req.Messages[3].Content, "> Selected sentence") {
			t.Errorf("expected quote in user turn: %s", req.Messages[3].Content)
		}

		w.Header().Set("Content-Type", "text/event-stream")
		flusher, _ := w.(http.Flusher)
		_, _ = fmt.Fprint(w, ": keep-alive\n\n")
		_, _ = fmt.Fprint(w, `data: {"choices":[{"delta":{"content":"Hello "}}]}`+"\n\n")
		flusher.Flush()
		_, _ = fmt.Fprint(w, `data: {"choices":[{"delta":{"content":"world!"}  }],"usage":{"prompt_tokens":20,"completion_tokens":5,"total_tokens":25}}`+"\n\n")
		_, _ = fmt.Fprint(w, "data: [DONE]\n\n")
		flusher.Flush()
	}))
	defer srv.Close()

	client := New(&config.Config{
		LLMAPIBaseURL:     srv.URL,
		LLMAPIKey:         "sk-test",
		LLMModel:          "test-model",
		LLMRequestTimeout: 5 * time.Second,
	})

	stream, err := client.StartChatStream(context.Background(), ports.ChatInput{
		ArticleID:    "a1",
		ArticleTitle: "Test Title",
		Author:       "Jane Doe",
		Summary:      "Brief summary",
		ArticleText:  "Deep body text",
		History: []model.ChatMessage{
			{Role: model.ChatRoleUser, Content: "Prev Q"},
			{Role: model.ChatRoleAssistant, Content: "Prev A"},
		},
		Question: "What does this mean?",
		Quote:    "Selected sentence",
	}, model.Settings{
		TargetLanguage: "Russian",
		CEFRLevel:      model.CEFRB2,
	})
	if err != nil {
		t.Fatalf("StartChatStream: %v", err)
	}
	defer func() { _ = stream.Close() }()

	var sb strings.Builder
	for {
		delta, ok := stream.Next()
		if !ok {
			break
		}
		sb.WriteString(delta)
	}
	if err := stream.Err(); err != nil {
		t.Fatalf("stream.Err: %v", err)
	}
	if sb.String() != "Hello world!" {
		t.Fatalf("got %q, want %q", sb.String(), "Hello world!")
	}
	if u := stream.Usage(); u.Model != "test-model" || u.TotalTokens != 25 {
		t.Fatalf("usage = %+v", u)
	}
}
