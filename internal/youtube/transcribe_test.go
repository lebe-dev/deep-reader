package youtube

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"deep-reader/internal/model"
)

func audioChunk(t *testing.T) Chunk {
	t.Helper()
	p := filepath.Join(t.TempDir(), "chunk.mp3")
	if err := os.WriteFile(p, []byte("audio"), 0600); err != nil {
		t.Fatal(err)
	}
	return Chunk{Path: p, Duration: 10}
}

func TestTranscriptionFallbackAndOffsets(t *testing.T) {
	var calls []string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		format := r.FormValue("response_format")
		calls = append(calls, format)
		if format == "verbose_json" {
			w.WriteHeader(422)
			return
		}
		_, _ = fmt.Fprint(w, `{"text":"First sentence. Second sentence."}`)
	}))
	defer server.Close()
	c := &TranscriptionClient{}
	config := model.AudioConfig{BaseURL: server.URL, Model: "speech", Language: "auto"}
	chunk := audioChunk(t)
	chunk.Offset = 20
	segments, err := c.Transcribe(context.Background(), config, []Chunk{chunk})
	if err != nil {
		t.Fatal(err)
	}
	if len(calls) != 2 || calls[0] != "verbose_json" || calls[1] != "json" {
		t.Fatalf("calls: %v", calls)
	}
	if len(segments) != 2 || segments[0].Start != 20 || segments[1].End != 30 {
		t.Fatalf("untimed offsets: %+v", segments)
	}
}

type rewriteTransport struct {
	target *url.URL
	base   http.RoundTripper
}

func (t rewriteTransport) RoundTrip(r *http.Request) (*http.Response, error) {
	clone := r.Clone(r.Context())
	clone.URL.Scheme = t.target.Scheme
	clone.URL.Host = t.target.Host
	return t.base.RoundTrip(clone)
}

func TestOpenRouterInputAudioFallback(t *testing.T) {
	var formats []string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.Header.Get("Content-Type"), "multipart/") {
			formats = append(formats, r.FormValue("response_format"))
			w.WriteHeader(415)
			return
		}
		formats = append(formats, "input_audio")
		_, _ = fmt.Fprint(w, `{"text":"hello world"}`)
	}))
	defer server.Close()
	target, _ := url.Parse(server.URL)
	client := &TranscriptionClient{HTTP: &http.Client{Transport: rewriteTransport{target: target, base: http.DefaultTransport}, Timeout: time.Second}}
	config := model.AudioConfig{BaseURL: "https://openrouter.ai/api/v1", Model: "speech", Language: "en", APIKey: "secret"}
	segments, err := client.Transcribe(context.Background(), config, []Chunk{audioChunk(t)})
	if err != nil || len(segments) == 0 {
		t.Fatalf("transcribe: %+v %v", segments, err)
	}
	if strings.Join(formats, ",") != "verbose_json,json,input_audio" {
		t.Fatalf("fallbacks: %v", formats)
	}
}

func TestTranscriptionStatusClassification(t *testing.T) {
	for _, tc := range []struct {
		status int
		want   error
	}{{401, ErrUnauthorized}, {404, ErrModelNotFound}, {413, ErrPayloadTooLarge}} {
		t.Run(fmt.Sprint(tc.status), func(t *testing.T) {
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(tc.status) }))
			defer server.Close()
			cfg := model.AudioConfig{BaseURL: server.URL, Model: "speech", Language: "en"}
			_, err := (&TranscriptionClient{}).Transcribe(context.Background(), cfg, []Chunk{audioChunk(t)})
			if !errors.Is(err, tc.want) {
				t.Fatalf("status %d: %v", tc.status, err)
			}
		})
	}
	count := 0
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		count++
		if count == 1 {
			w.Header().Set("Retry-After", "0")
			w.WriteHeader(429)
			return
		}
		_, _ = fmt.Fprint(w, `{"text":"success"}`)
	}))
	defer server.Close()
	_, err := (&TranscriptionClient{}).Transcribe(context.Background(), model.AudioConfig{BaseURL: server.URL, Model: "speech", Language: "en"}, []Chunk{audioChunk(t)})
	if err != nil || count != 2 {
		t.Fatalf("retry: %v calls=%d", err, count)
	}
}

func TestConnectionStatuses(t *testing.T) {
	for _, tc := range []struct {
		code   int
		status string
	}{{200, "ok"}, {401, "unauthorized"}, {404, "model_not_found"}, {422, "error"}} {
		t.Run(tc.status, func(t *testing.T) {
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(tc.code) }))
			defer server.Close()
			cfg := model.AudioConfig{BaseURL: server.URL, Model: "speech", Language: "en"}
			got := (&TranscriptionClient{}).TestConnection(context.Background(), cfg)
			if got.Status != tc.status {
				t.Fatalf("got %+v", got)
			}
		})
	}
}
