package youtube

import (
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"deep-reader/internal/config"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

const testID = "dQw4w9WgXcQ"

func TestParseURL(t *testing.T) {
	for _, raw := range []string{"https://www.youtube.com/watch?v=" + testID, "https://youtube.com/watch?v=" + testID, "https://m.youtube.com/shorts/" + testID, "https://music.youtube.com/live/" + testID, "https://youtube.com/embed/" + testID, "https://youtube.com/v/" + testID, "https://youtube.com/e/" + testID, "https://youtu.be/" + testID} {
		v, ok := ParseURL(raw)
		if !ok || v.Canonical != "https://www.youtube.com/watch?v="+testID {
			t.Errorf("bad URL %s: %+v %v", raw, v, ok)
		}
	}
	for _, raw := range []string{"https://youtube.com/playlist?list=123", "https://youtube.com/@creator", "https://youtube.com/watch?v=short", "https://youtube.com/watch?v=" + testID + "xxx", "https://notyoutube.com/watch?v=" + testID} {
		if _, ok := ParseURL(raw); ok {
			t.Errorf("accepted %s", raw)
		}
	}
}

func TestProbeAndFormat(t *testing.T) {
	if _, err := ParseProbe([]byte(`{"id":"`+testID+`","is_live":true}`), 14400); !errors.Is(err, ErrLiveStreamNotSupported) {
		t.Fatal(err)
	}
	if _, err := ParseProbe([]byte(`{"id":"`+testID+`","duration":14401}`), 14400); !errors.Is(err, ErrAudioTooLong) {
		t.Fatal(err)
	}
	v, err := ParseProbe([]byte(`{"id":"`+testID+`","title":"Talk","chapters":[{"start_time":60,"title":"Second"},{"start_time":0,"title":"First"}]}`), 14400)
	if err != nil || v.Chapters[0].Title != "First" {
		t.Fatalf("probe: %+v %v", v, err)
	}
	text := Format(testID, []Segment{{Start: 0, End: 2, Text: "hello beautiful world"}, {Start: 2, End: 4, Text: "beautiful world again"}, {Start: 62, End: 63, Text: "next chapter"}}, v.Chapters, true)
	if strings.Count(text, "beautiful world") != 1 || !strings.Contains(text, "## [01:02](https://youtu.be/"+testID+"?t=62) Second") {
		t.Fatal(text)
	}
	plain := Format(testID, []Segment{{Text: "# heading"}}, nil, false)
	if plain != "\\# heading" {
		t.Fatalf("marker not escaped: %q", plain)
	}
}

func TestSilentWAV(t *testing.T) {
	data := SilentWAV()
	if string(data[:4]) != "RIFF" || string(data[8:12]) != "WAVE" || binary.LittleEndian.Uint32(data[24:]) != 16000 || len(data) != 32044 {
		t.Fatal("bad WAV header")
	}
}

type fakeRunner struct {
	dir   string
	calls []string
	fail  error
}
type canceledRunner struct{ fakeRunner }

func (r *canceledRunner) Download(ctx context.Context, _ string, dir string) (string, error) {
	r.dir = dir
	return "", context.Canceled
}

func (r *fakeRunner) Available() bool { return true }
func (r *fakeRunner) Probe(_ context.Context, _ string) ([]byte, error) {
	r.calls = append(r.calls, "probe")
	return []byte(`{"id":"` + testID + `","title":"Talk","duration":60,"chapters":[{"start_time":0,"title":"Intro"},{"start_time":30,"title":"Part two"}]}`), nil
}
func (r *fakeRunner) Download(_ context.Context, _, dir string) (string, error) {
	r.dir = dir
	r.calls = append(r.calls, "download")
	if r.fail != nil {
		return "", r.fail
	}
	path := filepath.Join(dir, "source.mp3")
	return path, os.WriteFile(path, []byte("audio"), 0600)
}
func (r *fakeRunner) Prepare(_ context.Context, _, dir string) ([]Chunk, error) {
	r.calls = append(r.calls, "prepare")
	path := filepath.Join(dir, "chunk.mp3")
	if err := os.WriteFile(path, []byte("audio"), 0600); err != nil {
		return nil, err
	}
	return []Chunk{{Path: path, Duration: 60}}, nil
}

type fakeResolver struct{ cfg model.AudioConfig }

func (r fakeResolver) GetAudioConfig(context.Context) (model.AudioConfig, error) { return r.cfg, nil }

type fallback struct{ calls int }

func (f *fallback) Extract(context.Context, string) (*ports.ExtractResult, error) {
	f.calls++
	return &ports.ExtractResult{Text: "web"}, nil
}

func TestRouterRealPipelineWithControlledDependencies(t *testing.T) {
	provider := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/audio/transcriptions" {
			t.Errorf("path: %s", r.URL.Path)
		}
		if r.FormValue("model") != "speech" {
			t.Error("missing model")
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = fmt.Fprint(w, `{"text":"hello world","segments":[{"start":0,"end":2,"text":"hello world"}]}`)
	}))
	defer provider.Close()
	runner := &fakeRunner{}
	web := &fallback{}
	cfg := model.AudioConfig{BaseURL: provider.URL, Model: "speech", Language: "en", IncludeTimestamps: true}
	ex := NewExtractor(&config.Config{YtDlpMaxDurationSec: 14400}, fakeResolver{cfg}, runner, &TranscriptionClient{}, nil)
	router := NewRouter(web, ex)
	var stages []string
	ctx := ports.WithProgressReporter(context.Background(), func(stage string) { stages = append(stages, stage) })
	result, err := router.Extract(ctx, "https://youtu.be/"+testID)
	if err != nil {
		t.Fatal(err)
	}
	if result.SourceType != model.SourceTypeAudio || result.ContentFormat != model.ContentFormatMarkdown || !strings.Contains(result.Text, "hello world") || web.calls != 0 || len(stages) != 5 {
		t.Fatalf("result=%+v web=%d stages=%v", result, web.calls, stages)
	}
	if _, err := os.Stat(runner.dir); !os.IsNotExist(err) {
		t.Fatalf("temp dir remains: %v", err)
	}
	result, err = router.Extract(ctx, "https://example.com/article")
	if err != nil || result.Text != "web" || web.calls != 1 {
		t.Fatalf("fallback=%+v %v calls=%d", result, err, web.calls)
	}
}

func TestRouterTerminalErrorNoFallback(t *testing.T) {
	runner := &fakeRunner{}
	web := &fallback{}
	ex := NewExtractor(&config.Config{}, fakeResolver{model.AudioConfig{BaseURL: model.DefaultAudioBaseURL, Model: model.DefaultAudioModel, Language: "en"}}, runner, &TranscriptionClient{}, nil)
	router := NewRouter(web, ex)
	_, err := router.Extract(context.Background(), "https://youtu.be/"+testID)
	if !errors.Is(err, ErrAudioNotConfigured) || web.calls != 0 {
		t.Fatalf("err=%v calls=%d", err, web.calls)
	}
}

func TestExtractorCancellationCleansTemp(t *testing.T) {
	runner := &canceledRunner{}
	cfg := model.AudioConfig{BaseURL: "http://localhost:9999/v1", Model: "speech", Language: "en"}
	ex := NewExtractor(&config.Config{}, fakeResolver{cfg}, runner, &TranscriptionClient{}, nil)
	_, err := ex.Extract(context.Background(), VideoURL{ID: testID, Canonical: "https://www.youtube.com/watch?v=" + testID})
	if !errors.Is(err, context.Canceled) {
		t.Fatalf("expected cancellation, got %v", err)
	}
	if _, err := os.Stat(runner.dir); !os.IsNotExist(err) {
		t.Fatalf("temp dir remains: %v", err)
	}
}
