package api

import (
	"context"
	"errors"
	"net/http"
	"testing"

	"github.com/oklog/ulid/v2"

	"deep-reader/internal/extract"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

type fakeExtractor struct {
	result *ports.ExtractResult
	err    error
	calls  int
}

func (f *fakeExtractor) Extract(context.Context, string) (*ports.ExtractResult, error) {
	f.calls++
	return f.result, f.err
}

type recordingWorker struct {
	notified int
}

func (w *recordingWorker) Start(context.Context) {}
func (w *recordingWorker) Notify()               { w.notified++ }

func TestExtractArticleReturnsFetchedContent(t *testing.T) {
	t.Parallel()
	st := &fakeStore{}
	ex := &fakeExtractor{result: &ports.ExtractResult{
		CanonicalURL:  "https://example.com/a",
		Title:         "A title",
		Author:        "An author",
		Domain:        "example.com",
		Lang:          "en",
		Text:          "Body text",
		SourceType:    model.SourceTypeComments,
		ContentFormat: model.ContentFormatMarkdown,
	}}
	s := newTestServerCfg(t, st, &fakeIngestor{}, nil, WithExtractor(ex))

	resp := doReq(t, s, http.MethodPost, "/api/articles/extract", model.ExtractArticleRequest{
		URL: "https://example.com/a",
	}, testToken)
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
	body := decode[model.ExtractArticleResponse](t, resp)
	if body.Title != "A title" || body.Text != "Body text" || body.SourceType != model.SourceTypeComments {
		t.Fatalf("unexpected response: %+v", body)
	}
	if body.ContentFormat != model.ContentFormatMarkdown {
		t.Fatalf("content_format = %q, want markdown", body.ContentFormat)
	}
	if ex.calls != 1 {
		t.Fatalf("extractor calls = %d, want 1", ex.calls)
	}
}

func TestExtractArticleRequiresAuth(t *testing.T) {
	t.Parallel()
	s := newTestServerCfg(t, &fakeStore{}, &fakeIngestor{}, nil, WithExtractor(&fakeExtractor{}))
	resp := doReq(t, s, http.MethodPost, "/api/articles/extract", model.ExtractArticleRequest{URL: "https://example.com"}, "")
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("status = %d, want 401", resp.StatusCode)
	}
}

func TestExtractArticleUnavailableWithoutExtractor(t *testing.T) {
	t.Parallel()
	s := newTestServerCfg(t, &fakeStore{}, &fakeIngestor{}, nil)
	resp := doReq(t, s, http.MethodPost, "/api/articles/extract", model.ExtractArticleRequest{URL: "https://example.com"}, testToken)
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("status = %d, want 503", resp.StatusCode)
	}
}

func TestExtractArticleMapsExtractorErrors(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name string
		err  error
		want int
	}{
		{"blocked", extract.ErrBlockedHost, http.StatusBadRequest},
		{"too large", extract.ErrTooLarge, http.StatusRequestEntityTooLarge},
		{"other", errors.New("boom"), http.StatusBadGateway},
	}
	for _, tc := range cases {
		tc := tc
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			s := newTestServerCfg(t, &fakeStore{}, &fakeIngestor{}, nil, WithExtractor(&fakeExtractor{err: tc.err}))
			resp := doReq(t, s, http.MethodPost, "/api/articles/extract", model.ExtractArticleRequest{URL: "https://example.com"}, testToken)
			defer func() { _ = resp.Body.Close() }()
			if resp.StatusCode != tc.want {
				t.Fatalf("status = %d, want %d", resp.StatusCode, tc.want)
			}
		})
	}
}

func TestImportArticleKeepsClientIDAndWakesWorker(t *testing.T) {
	t.Parallel()
	st := &fakeStore{importStatus: model.StatusFetched}
	worker := &recordingWorker{}
	s := newTestServerCfg(t, st, &fakeIngestor{}, nil, WithEnrichmentWorker(worker))
	id := ulid.Make().String()
	body := importPayload()
	body.ID = id

	resp := doReq(t, s, http.MethodPost, "/api/articles/import", body, testToken)
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("status = %d, want 201", resp.StatusCode)
	}
	meta := decode[model.ArticleMeta](t, resp)
	if meta.ID != id {
		t.Fatalf("id = %q, want %q", meta.ID, id)
	}
	if worker.notified != 1 {
		t.Fatalf("worker notified %d times, want 1", worker.notified)
	}
}

func TestImportArticleRejectsInvalidID(t *testing.T) {
	t.Parallel()
	s := newTestServerCfg(t, &fakeStore{}, &fakeIngestor{}, nil)
	body := importPayload()
	body.ID = "not-a-ulid"
	resp := doReq(t, s, http.MethodPost, "/api/articles/import", body, testToken)
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("status = %d, want 400", resp.StatusCode)
	}
}

func TestImportArticleCarriesNormalizeFlag(t *testing.T) {
	t.Parallel()
	st := &fakeStore{}
	s := newTestServerCfg(t, st, &fakeIngestor{}, nil)
	body := importPayload()
	body.Enrichment = nil
	body.Normalize = true

	resp := doReq(t, s, http.MethodPost, "/api/articles/import", body, testToken)
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("status = %d, want 201", resp.StatusCode)
	}
	if !st.lastImport.Article.NeedsNormalization {
		t.Fatal("needs_normalization = false, want true")
	}
}
