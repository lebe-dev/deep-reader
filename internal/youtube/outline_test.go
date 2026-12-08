package youtube

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"deep-reader/internal/model"
)

func TestOutlineFallbackAndFailOpen(t *testing.T) {
	calls := 0
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		if calls == 1 {
			w.WriteHeader(400)
			return
		}
		_, _ = fmt.Fprint(w, `{"choices":[{"message":{"content":"{\"chapters\":[{\"start_time\":0,\"end_time\":12,\"title\":\"Intro\"}]}"}}]}`)
	}))
	defer server.Close()
	cfg := model.AudioConfig{BaseURL: server.URL, OutlineModel: "outline", Model: "speech", Language: "en"}
	chapters := (&Outliner{}).Outline(context.Background(), cfg, []Segment{{Start: 0, End: 12, Text: "Hello world"}})
	if calls != 2 || len(chapters) != 1 || chapters[0].Title != "Intro" {
		t.Fatalf("calls=%d chapters=%+v", calls, chapters)
	}
	failure := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(500) }))
	defer failure.Close()
	cfg.BaseURL = failure.URL
	if got := (&Outliner{}).Outline(context.Background(), cfg, []Segment{{Text: "hello"}}); len(got) != 0 {
		t.Fatalf("expected fail open: %+v", got)
	}
	if !strings.Contains(Format(testID, []Segment{{Text: "hello"}}, nil, false), "hello") {
		t.Fatal("format failed without outline")
	}
}
