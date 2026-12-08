package llm_test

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

	"deep-reader/internal/config"
	"deep-reader/internal/llm"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

// ---------------------------------------------------------------------------
// Helpers.
// ---------------------------------------------------------------------------

// testConfig returns a minimal Config wired to the given server URL.
func testConfig(serverURL string) *config.Config {
	return &config.Config{
		LLMAPIBaseURL:     serverURL,
		LLMAPIKey:         "test-key",
		LLMModel:          "test-model",
		LLMRequestTimeout: 10 * time.Second,
	}
}

// testArticle returns a minimal article with a couple of tokens.
func testArticle() *model.Article {
	return &model.Article{
		ID:    "01HZZ000000000000000000001",
		Title: "Test Article",
		Tokens: []model.Token{
			{Index: 0, Text: "The", Start: 0, End: 3},
			{Index: 1, Text: "quick", Start: 4, End: 9},
			{Index: 2, Text: "brown", Start: 10, End: 15},
			{Index: 3, Text: "fox", Start: 16, End: 19},
		},
		OriginalText: "The quick brown fox",
	}
}

// testSettings returns minimal settings.
func testSettings() model.Settings {
	return model.Settings{
		CEFRLevel:                model.CEFRB1,
		TargetLanguage:           model.DefaultTargetLanguage,
		LLMModel:                 "",
		MinDifficultyToHighlight: model.CEFRB2,
	}
}

// cannedEnrichment is the JSON the fake server returns as the choice content.
const cannedContent = `{
  "difficult_words": [
    {"token_index": 1, "lemma": "quick", "translation": "быстрый", "cefr_level": "B2"}
  ],
  "phrases": [
    {"start_index": 1, "end_index": 3, "type": "idiom", "translation": "быстрая коричневая лиса"}
  ],
  "sentences": [
    {"start_index": 0, "end_index": 3, "translation": "Быстрая коричневая лиса"}
  ],
  "glossary": [
    {"term": "fox", "definition": "лиса — хитрый зверь"}
  ]
}`

// buildCannedResponse wraps cannedContent in a minimal OpenAI-compatible
// chat completion response with usage.
func buildCannedResponse(t *testing.T) []byte {
	t.Helper()
	type usage struct {
		PromptTokens     int `json:"prompt_tokens"`
		CompletionTokens int `json:"completion_tokens"`
		TotalTokens      int `json:"total_tokens"`
	}
	type message struct {
		Role    string `json:"role"`
		Content string `json:"content"`
	}
	type choice struct {
		Message message `json:"message"`
	}
	type resp struct {
		Choices []choice `json:"choices"`
		Usage   usage    `json:"usage"`
	}
	r := resp{
		Choices: []choice{{Message: message{Role: "assistant", Content: cannedContent}}},
		Usage:   usage{PromptTokens: 100, CompletionTokens: 50, TotalTokens: 150},
	}
	b, err := json.Marshal(r)
	if err != nil {
		t.Fatalf("buildCannedResponse: %v", err)
	}
	return b
}

// ---------------------------------------------------------------------------
// Tests.
// ---------------------------------------------------------------------------

// TestEnrich_RequestShape asserts that Enrich sends a POST to
// /chat/completions with the correct Authorization header, the configured
// model, and a non-empty messages array. The server returns a canned
// enrichment payload.
func TestEnrich_RequestShape(t *testing.T) {
	var capturedReq struct {
		Model    string `json:"model"`
		Messages []struct {
			Role    string `json:"role"`
			Content string `json:"content"`
		} `json:"messages"`
		ResponseFormat struct {
			Type string `json:"type"`
		} `json:"response_format"`
	}

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// Assert path.
		if r.URL.Path != "/chat/completions" {
			t.Errorf("unexpected path: %s", r.URL.Path)
		}
		// Assert method.
		if r.Method != http.MethodPost {
			t.Errorf("unexpected method: %s", r.Method)
		}
		// Assert Authorization header.
		auth := r.Header.Get("Authorization")
		if auth != "Bearer test-key" {
			t.Errorf("unexpected Authorization header: %q", auth)
		}
		// Decode request body.
		body, err := io.ReadAll(r.Body)
		if err != nil {
			t.Fatalf("read body: %v", err)
		}
		if err := json.Unmarshal(body, &capturedReq); err != nil {
			t.Fatalf("unmarshal request body: %v", err)
		}

		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	if err != nil {
		t.Fatalf("Enrich returned error: %v", err)
	}

	// Assert model.
	if capturedReq.Model != "test-model" {
		t.Errorf("model = %q, want %q", capturedReq.Model, "test-model")
	}
	// Assert messages: must have system + user.
	if len(capturedReq.Messages) < 2 {
		t.Errorf("expected at least 2 messages, got %d", len(capturedReq.Messages))
	}
	if capturedReq.Messages[0].Role != "system" {
		t.Errorf("first message role = %q, want system", capturedReq.Messages[0].Role)
	}
	if capturedReq.Messages[1].Role != "user" {
		t.Errorf("second message role = %q, want user", capturedReq.Messages[1].Role)
	}
	// Assert response_format is set (json_schema or json_object).
	if capturedReq.ResponseFormat.Type == "" {
		t.Error("response_format.type must not be empty")
	}
}

// TestEnrich_DecodesEnrichment asserts that the canned JSON response decodes
// correctly into model.Enrichment.
func TestEnrich_DecodesEnrichment(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	enrichment, usage, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	if err != nil {
		t.Fatalf("Enrich: %v", err)
	}

	// difficult_words.
	if len(enrichment.DifficultWords) != 1 {
		t.Fatalf("DifficultWords len = %d, want 1", len(enrichment.DifficultWords))
	}
	dw := enrichment.DifficultWords[0]
	if dw.TokenIndex != 1 {
		t.Errorf("DifficultWords[0].TokenIndex = %d, want 1", dw.TokenIndex)
	}
	if dw.Lemma != "quick" {
		t.Errorf("DifficultWords[0].Lemma = %q, want quick", dw.Lemma)
	}
	if dw.Translation != "быстрый" {
		t.Errorf("DifficultWords[0].Translation = %q, want быстрый", dw.Translation)
	}
	if dw.CEFRLevel != "B2" {
		t.Errorf("DifficultWords[0].CEFRLevel = %q, want B2", dw.CEFRLevel)
	}

	// phrases.
	if len(enrichment.Phrases) != 1 {
		t.Fatalf("Phrases len = %d, want 1", len(enrichment.Phrases))
	}
	ph := enrichment.Phrases[0]
	if ph.StartIndex != 1 || ph.EndIndex != 3 {
		t.Errorf("Phrases[0] range = [%d,%d], want [1,3]", ph.StartIndex, ph.EndIndex)
	}
	if ph.Type != model.PhraseTypeIdiom {
		t.Errorf("Phrases[0].Type = %q, want idiom", ph.Type)
	}

	// sentences.
	if len(enrichment.Sentences) != 1 {
		t.Fatalf("Sentences len = %d, want 1", len(enrichment.Sentences))
	}
	s := enrichment.Sentences[0]
	if s.StartIndex != 0 || s.EndIndex != 3 {
		t.Errorf("Sentences[0] range = [%d,%d], want [0,3]", s.StartIndex, s.EndIndex)
	}

	// glossary.
	if len(enrichment.Glossary) != 1 {
		t.Fatalf("Glossary len = %d, want 1", len(enrichment.Glossary))
	}
	g := enrichment.Glossary[0]
	if g.Term != "fox" {
		t.Errorf("Glossary[0].Term = %q, want fox", g.Term)
	}

	// usage (Model is the request model, echoed back independent of the usage block).
	wantUsage := ports.Usage{PromptTokens: 100, CompletionTokens: 50, TotalTokens: 150, Model: "test-model"}
	if usage != wantUsage {
		t.Errorf("usage = %+v, want %+v", usage, wantUsage)
	}
}

// TestEnrich_AuthHeader asserts that every request carries the Authorization
// header with the correct Bearer token.
func TestEnrich_AuthHeader(t *testing.T) {
	var gotAuth string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotAuth = r.Header.Get("Authorization")
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, _ = client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})

	if gotAuth != "Bearer test-key" {
		t.Errorf("Authorization = %q, want %q", gotAuth, "Bearer test-key")
	}
}

// TestEnrich_Non2xxReturnsAPIError asserts that a non-2xx status results in an
// error, and that 429/5xx are flagged as retryable.
func TestEnrich_Non2xxReturnsAPIError(t *testing.T) {
	cases := []struct {
		statusCode int
		retryable  bool
	}{
		{http.StatusUnauthorized, false},
		{http.StatusTooManyRequests, true},
		{http.StatusInternalServerError, true},
		{http.StatusBadGateway, true},
	}

	for _, tc := range cases {
		t.Run(http.StatusText(tc.statusCode), func(t *testing.T) {
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				http.Error(w, "error body", tc.statusCode)
			}))
			defer srv.Close()

			client := llm.New(testConfig(srv.URL))
			_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
			if err == nil {
				t.Fatal("expected error, got nil")
			}
			apiErr, ok := err.(*llm.APIError)
			if !ok {
				t.Fatalf("expected *llm.APIError, got %T: %v", err, err)
			}
			if apiErr.StatusCode != tc.statusCode {
				t.Errorf("StatusCode = %d, want %d", apiErr.StatusCode, tc.statusCode)
			}
			if apiErr.Retryable() != tc.retryable {
				t.Errorf("Retryable() = %v, want %v", apiErr.Retryable(), tc.retryable)
			}
		})
	}
}

// TestEnrich_APIErrorBodyPreservesProviderMessage asserts that a non-2xx
// provider body is kept in the APIError up to the 8 KiB cap, so the actionable
// reason (e.g. an OpenRouter guardrail rejection listing every removed endpoint)
// reaches the reader's "Raw LLM response" dialog instead of being sliced off
// after 256 bytes. An over-cap body is still truncated with a trailing marker.
func TestEnrich_APIErrorBodyPreservesProviderMessage(t *testing.T) {
	cases := []struct {
		name          string
		body          string
		wantFullBody  bool
		wantTruncated bool
	}{
		{
			name:         "long body under cap is kept verbatim",
			body:         `{"error":{"message":"` + strings.Repeat("guardrail removed endpoint; ", 60) + `"}}`,
			wantFullBody: true,
		},
		{
			name:          "body over cap is truncated with marker",
			body:          strings.Repeat("x", 9*1024),
			wantTruncated: true,
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				w.WriteHeader(http.StatusNotFound)
				_, _ = w.Write([]byte(tc.body))
			}))
			defer srv.Close()

			client := llm.New(testConfig(srv.URL))
			_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
			var apiErr *llm.APIError
			if !errors.As(err, &apiErr) {
				t.Fatalf("expected *llm.APIError, got %T: %v", err, err)
			}
			if tc.wantFullBody && apiErr.Body != tc.body {
				t.Errorf("Body was altered:\n got %q\nwant %q", apiErr.Body, tc.body)
			}
			if tc.wantTruncated {
				if !strings.HasSuffix(apiErr.Body, "...") {
					t.Errorf("over-cap Body should end with a truncation marker, got %q", apiErr.Body)
				}
				if len(apiErr.Body) > 8*1024+len("...") {
					t.Errorf("over-cap Body should be bounded near 8 KiB, got %d bytes", len(apiErr.Body))
				}
			}
		})
	}
}

// TestEnrich_DecodeErrorCarriesRaw asserts that when a 2xx response carries
// malformed enrichment content, Enrich returns a *llm.DecodeError whose
// RawResponse() is the verbatim (undecodable) model output and that is not
// flagged retryable.
func TestEnrich_DecodeErrorCarriesRaw(t *testing.T) {
	const badContent = `{"sentences": [ {"start_index": 0, "end_` // truncated JSON
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		type message struct {
			Role    string `json:"role"`
			Content string `json:"content"`
		}
		type choice struct {
			Message message `json:"message"`
		}
		type resp struct {
			Choices []choice `json:"choices"`
		}
		b, _ := json.Marshal(resp{Choices: []choice{{Message: message{Role: "assistant", Content: badContent}}}})
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(b)
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	if err == nil {
		t.Fatal("expected error, got nil")
	}

	var decErr *llm.DecodeError
	if !errors.As(err, &decErr) {
		t.Fatalf("expected *llm.DecodeError, got %T: %v", err, err)
	}
	if decErr.RawResponse() != badContent {
		t.Errorf("RawResponse() = %q, want %q", decErr.RawResponse(), badContent)
	}

	// A present-but-malformed answer is permanent: retrying yields the same bad
	// answer, so Retryable() must be false (the content was non-empty garbage).
	if decErr.Retryable() {
		t.Error("present-but-malformed DecodeError should not be retryable")
	}
}

// TestEnrich_DecodeErrorCarriesBodyOnEnvelope asserts that when the chat
// envelope itself is unparseable, the raw HTTP body is captured.
func TestEnrich_DecodeErrorCarriesBodyOnEnvelope(t *testing.T) {
	const badBody = `not json at all`
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(badBody))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	var decErr *llm.DecodeError
	if !errors.As(err, &decErr) {
		t.Fatalf("expected *llm.DecodeError, got %T: %v", err, err)
	}
	if decErr.RawResponse() != badBody {
		t.Errorf("RawResponse() = %q, want %q", decErr.RawResponse(), badBody)
	}
}

// TestEnrich_ContextCancellation asserts that a cancelled context results in
// an error (not a panic or silent ignore).
func TestEnrich_ContextCancellation(t *testing.T) {
	// Server that blocks until the test ends — the client should cancel first.
	unblock := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		<-unblock
	}))
	defer func() {
		close(unblock)
		srv.Close()
	}()

	ctx, cancel := context.WithTimeout(context.Background(), 50*time.Millisecond)
	defer cancel()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Enrich(ctx, testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	if err == nil {
		t.Fatal("expected error from cancelled context, got nil")
	}
}

// TestEnrich_SettingsModelOverride asserts that when Settings.LLMModel is set
// it is used in the request instead of the config-level default.
func TestEnrich_SettingsModelOverride(t *testing.T) {
	var capturedModel string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Model string `json:"model"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		capturedModel = body.Model
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	settings := testSettings()
	settings.LLMModel = "gpt-4o"

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Enrich(context.Background(), testArticle(), settings, ports.EnrichOptions{EnrichmentVersion: 1})
	if err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	if capturedModel != "gpt-4o" {
		t.Errorf("model = %q, want gpt-4o", capturedModel)
	}
}

// fakeResolver is a ports.LLMProviderResolver returning a fixed active profile,
// used to exercise the provider-profile model-precedence path.
type fakeResolver struct {
	provider model.LLMProvider
}

func (f fakeResolver) GetActiveLLMProvider(context.Context) (model.LLMProvider, error) {
	return f.provider, nil
}

// noProviderResolver is a ports.LLMProviderResolver with no active profile,
// modelling a deployment where every UI profile has been deleted.
type noProviderResolver struct{}

func (noProviderResolver) GetActiveLLMProvider(context.Context) (model.LLMProvider, error) {
	return model.LLMProvider{}, ports.ErrNotFound
}

// TestEnrich_NoEnvFallbackWhenResolverPresent asserts that once a resolver is
// wired (the production path), the env-derived cfg connection is never used at
// request time: with no active profile the call must fail without ever sending
// the configured env model/key to the cfg base URL. This guards the rule that
// the backend reads the model and token only from the UI, never from env.
func TestEnrich_NoEnvFallbackWhenResolverPresent(t *testing.T) {
	var hits int
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits++
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	// testConfig wires the env-derived base URL/key/model to the fake server.
	// With a resolver present but no active profile, none of it must be used.
	client := llm.New(testConfig(srv.URL), llm.WithProviderResolver(noProviderResolver{}))
	if _, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1}); err == nil {
		t.Fatal("expected an error when no active profile is configured, got nil")
	}
	if hits != 0 {
		t.Errorf("env-configured server was hit %d time(s); the cfg/env connection must not be used when a resolver is wired", hits)
	}
}

// captureModelWithProvider runs Enrich against a fake server while an active
// provider profile (with the given model) is resolved, returning the model name
// the client put in the request body. The resolved profile's base URL is wired
// to the fake server so the request still lands there.
func captureModelWithProvider(t *testing.T, settings model.Settings, providerModel string) string {
	t.Helper()
	var capturedModel string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Model string `json:"model"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		capturedModel = body.Model
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	resolver := fakeResolver{provider: model.LLMProvider{BaseURL: srv.URL, Model: providerModel}}
	client := llm.New(testConfig(srv.URL), llm.WithProviderResolver(resolver))
	if _, _, err := client.Enrich(context.Background(), testArticle(), settings, ports.EnrichOptions{EnrichmentVersion: 1}); err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	return capturedModel
}

// TestEnrich_ActiveProviderModelWinsOverSettings asserts that when an active
// provider profile supplies a model, it is used for the request even if the
// legacy settings.llm_model carries a different (stale) value. This is the
// regression guard for the bug where a stale settings.llm_model overrode the
// active profile's model.
func TestEnrich_ActiveProviderModelWinsOverSettings(t *testing.T) {
	settings := testSettings()
	settings.LLMModel = "deepseek/deepseek-v4-flash" // stale per-user value

	got := captureModelWithProvider(t, settings, "deepseek/deepseek-v4-pro")
	if got != "deepseek/deepseek-v4-pro" {
		t.Errorf("model = %q, want active profile's deepseek/deepseek-v4-pro", got)
	}
}

// TestEnrich_SettingsModelFillsBlankProfileModel asserts that when the active
// profile leaves its model blank (e.g. an env-seeded "Default" profile), the
// legacy settings.llm_model fills in.
func TestEnrich_SettingsModelFillsBlankProfileModel(t *testing.T) {
	settings := testSettings()
	settings.LLMModel = "gpt-4o"

	got := captureModelWithProvider(t, settings, "") // blank — profile defers to settings
	if got != "gpt-4o" {
		t.Errorf("model = %q, want settings fallback gpt-4o", got)
	}
}

// TestEnrich_PromptContainsTokens asserts that the user message references the
// article tokens and that the system prompt contains the CEFR level and target
// language.
func TestEnrich_PromptContainsTokens(t *testing.T) {
	var systemPrompt, userPrompt string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Messages []struct {
				Role    string `json:"role"`
				Content string `json:"content"`
			} `json:"messages"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		for _, m := range body.Messages {
			switch m.Role {
			case "system":
				systemPrompt = m.Content
			case "user":
				userPrompt = m.Content
			}
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	settings := testSettings()
	_, _, err := client.Enrich(context.Background(), testArticle(), settings, ports.EnrichOptions{EnrichmentVersion: 1})
	if err != nil {
		t.Fatalf("Enrich: %v", err)
	}

	// System prompt must mention the CEFR level and target language.
	if !strings.Contains(systemPrompt, settings.CEFRLevel) {
		t.Errorf("system prompt does not contain CEFR level %q", settings.CEFRLevel)
	}
	if !strings.Contains(systemPrompt, settings.TargetLanguage) {
		t.Errorf("system prompt does not contain target language %q", settings.TargetLanguage)
	}
	if !strings.Contains(systemPrompt, settings.MinDifficultyToHighlight) {
		t.Errorf("system prompt does not contain min difficulty %q", settings.MinDifficultyToHighlight)
	}

	// User prompt must contain at least one token text from the article.
	if !strings.Contains(userPrompt, "quick") {
		t.Error("user prompt does not contain article token text 'quick'")
	}
}

// summaryServer returns a fake summary completion and captures the system
// prompt the client sent.
func summaryServer(t *testing.T, capture *string) *httptest.Server {
	t.Helper()
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Messages []struct {
				Role    string `json:"role"`
				Content string `json:"content"`
			} `json:"messages"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		for _, m := range body.Messages {
			if m.Role == "system" {
				*capture = m.Content
			}
		}
		resp := `{"choices":[{"message":{"content":"{\"summary\":\"краткое содержание\"}"}}],` +
			`"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}`
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(resp))
	}))
}

// TestSummarize_DefaultPrompt asserts the summary step uses the built-in default
// template (with {{target_language}} substituted) and decodes the summary.
func TestSummarize_DefaultPrompt(t *testing.T) {
	var systemPrompt string
	srv := summaryServer(t, &systemPrompt)
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	settings := testSettings()
	summary, _, err := client.Summarize(context.Background(), testArticle(), settings)
	if err != nil {
		t.Fatalf("Summarize: %v", err)
	}
	if summary != "краткое содержание" {
		t.Errorf("unexpected summary %q", summary)
	}
	// The {{target_language}} placeholder must have been substituted.
	if !strings.Contains(systemPrompt, settings.TargetLanguage) {
		t.Errorf("system prompt does not contain target language %q: %q", settings.TargetLanguage, systemPrompt)
	}
	if strings.Contains(systemPrompt, "{{target_language}}") {
		t.Error("system prompt still contains the unsubstituted {{target_language}} placeholder")
	}
}

// TestSummarize_CustomPrompt asserts a user-configured summary template overrides
// the built-in default.
func TestSummarize_CustomPrompt(t *testing.T) {
	var systemPrompt string
	srv := summaryServer(t, &systemPrompt)
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	settings := testSettings()
	settings.SummaryPrompt = "CUSTOM SUMMARY in {{target_language}} please."
	if _, _, err := client.Summarize(context.Background(), testArticle(), settings); err != nil {
		t.Fatalf("Summarize: %v", err)
	}
	if !strings.Contains(systemPrompt, "CUSTOM SUMMARY") {
		t.Errorf("custom summary prompt was not used: %q", systemPrompt)
	}
	if !strings.Contains(systemPrompt, settings.TargetLanguage) {
		t.Errorf("custom prompt placeholder not substituted: %q", systemPrompt)
	}
}

// TestEnrich_FallbackToJSONObject asserts that when the provider returns a 400
// that looks like "json_schema not supported", the client retries with
// json_object and succeeds.
func TestEnrich_FallbackToJSONObject(t *testing.T) {
	callCount := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		callCount++
		var body struct {
			ResponseFormat struct {
				Type string `json:"type"`
			} `json:"response_format"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)

		if body.ResponseFormat.Type == "json_schema" {
			// Simulate a provider that does not support json_schema.
			http.Error(w, `{"error":"json_schema is unsupported by this provider"}`, http.StatusBadRequest)
			return
		}
		// Second call with json_object succeeds.
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	enrichment, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	if err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	if callCount != 2 {
		t.Errorf("expected 2 calls (json_schema then json_object), got %d", callCount)
	}
	if len(enrichment.DifficultWords) == 0 {
		t.Error("expected enrichment.DifficultWords to be populated on fallback")
	}
}

// TestEnrich_FallbackOn404NoEndpoints asserts that when the provider returns a
// 404 "No endpoints available" (OpenRouter's response when json_schema forces a
// structured-outputs filter that no allowed provider satisfies), the client
// retries with json_object and succeeds.
func TestEnrich_FallbackOn404NoEndpoints(t *testing.T) {
	callCount := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		callCount++
		var body struct {
			ResponseFormat struct {
				Type string `json:"type"`
			} `json:"response_format"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)

		if body.ResponseFormat.Type == "json_schema" {
			// Mirror OpenRouter's 404 when no endpoint matches the
			// structured-outputs requirement under the active guardrail.
			http.Error(w, `{"error":{"message":"No endpoints available matching your guardrail restrictions and data policy. Configure: https://openrouter.ai/settings/privacy","code":404}}`, http.StatusNotFound)
			return
		}
		// Second call with json_object succeeds.
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	enrichment, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	if err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	if callCount != 2 {
		t.Errorf("expected 2 calls (json_schema then json_object), got %d", callCount)
	}
	if len(enrichment.DifficultWords) == 0 {
		t.Error("expected enrichment.DifficultWords to be populated on fallback")
	}
}

// TestEnrich_ForceJSONObjectSkipsSchema asserts that when the active profile has
// ForceJSONObject set, the client requests json_object directly on the first (and
// only) call — never attempting json_schema. This is the sticky equivalent of the
// automatic fallback, configured per profile so a provider that always rejects
// json_schema is not probed and failed once on every call.
func TestEnrich_ForceJSONObjectSkipsSchema(t *testing.T) {
	callCount := 0
	var seenType string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		callCount++
		var body struct {
			ResponseFormat struct {
				Type string `json:"type"`
			} `json:"response_format"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		seenType = body.ResponseFormat.Type
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	resolver := fakeResolver{provider: model.LLMProvider{BaseURL: srv.URL, Model: "m", ForceJSONObject: true}}
	client := llm.New(testConfig(srv.URL), llm.WithProviderResolver(resolver))
	if _, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1}); err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	if callCount != 1 {
		t.Errorf("expected exactly 1 call (no json_schema probe), got %d", callCount)
	}
	if seenType != "json_object" {
		t.Errorf("response_format.type = %q, want json_object", seenType)
	}
}

// TestEnrich_UsageZeroWhenAbsent asserts that a response without a usage field
// results in a zero-value ports.Usage (not an error).
func TestEnrich_UsageZeroWhenAbsent(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// Response without usage field — content must be a JSON-encoded string.
		type message struct {
			Role    string `json:"role"`
			Content string `json:"content"`
		}
		type choice struct {
			Message message `json:"message"`
		}
		type resp struct {
			Choices []choice `json:"choices"`
		}
		r2 := resp{Choices: []choice{{Message: message{Role: "assistant", Content: cannedContent}}}}
		b, _ := json.Marshal(r2)
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(b)
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, usage, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	if err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	// Token counts are zero when the provider omits the usage block, but Model is
	// still the request model the client echoes back regardless.
	want := ports.Usage{Model: "test-model"}
	if usage != want {
		t.Errorf("usage = %+v, want %+v", usage, want)
	}
}

// TestEnrich_EnrichmentVersionInPrompt asserts that different enrichment
// version values produce different system prompts (i.e. the version is
// captured in the prompt).
func TestEnrich_EnrichmentVersionInPrompt(t *testing.T) {
	var capturedPrompts [2]string
	call := 0

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Messages []struct {
				Role    string `json:"role"`
				Content string `json:"content"`
			} `json:"messages"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		for _, m := range body.Messages {
			if m.Role == "system" {
				capturedPrompts[call] = m.Content
			}
		}
		call++
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, _ = client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	_, _, _ = client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 2})

	if capturedPrompts[0] == capturedPrompts[1] {
		t.Error("system prompts for version 1 and version 2 are identical; expected them to differ")
	}
}

// captureSystemPrompt runs Enrich against a fake server and returns the system
// message the client sent.
func captureSystemPrompt(t *testing.T, settings model.Settings, version int) string {
	t.Helper()
	var systemPrompt string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Messages []struct {
				Role    string `json:"role"`
				Content string `json:"content"`
			} `json:"messages"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		for _, m := range body.Messages {
			if m.Role == "system" {
				systemPrompt = m.Content
			}
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	if _, _, err := client.Enrich(context.Background(), testArticle(), settings, ports.EnrichOptions{EnrichmentVersion: version}); err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	return systemPrompt
}

// TestEnrich_UsesDefaultPromptWhenUnset asserts that an empty
// settings.EnrichmentPrompt falls back to the built-in default template (and
// that its placeholders are substituted, not sent literally).
func TestEnrich_UsesDefaultPromptWhenUnset(t *testing.T) {
	settings := testSettings()
	settings.EnrichmentPrompt = ""

	got := captureSystemPrompt(t, settings, 2)

	if !strings.Contains(got, "language-learning assistant") {
		t.Errorf("default prompt not used; got %q", got)
	}
	if strings.Contains(got, "{{target_language}}") || strings.Contains(got, "{{cefr_level}}") {
		t.Errorf("placeholders were not substituted in default prompt: %q", got)
	}
	if !strings.Contains(got, settings.CEFRLevel) {
		t.Errorf("default prompt missing CEFR level %q", settings.CEFRLevel)
	}
}

// TestEnrich_UsesCustomPromptWithPlaceholders asserts that a configured
// enrichment prompt replaces the default and that its placeholders are
// substituted from settings and the enrichment version.
func TestEnrich_UsesCustomPromptWithPlaceholders(t *testing.T) {
	settings := testSettings()
	settings.EnrichmentPrompt = "CUSTOM v{{enrichment_version}} lang={{target_language}} level={{cefr_level}} min={{min_difficulty}}"

	got := captureSystemPrompt(t, settings, 7)

	want := "CUSTOM v7 lang=" + settings.TargetLanguage +
		" level=" + settings.CEFRLevel + " min=" + settings.MinDifficultyToHighlight
	if got != want {
		t.Errorf("custom prompt mismatch:\n got %q\nwant %q", got, want)
	}
	if strings.Contains(got, "language-learning assistant") {
		t.Error("default prompt leaked into custom prompt output")
	}
}

// TestEnrichSpans_RestrictsToRanges verifies the incremental prompt carries the
// requested span ranges and that the response is decoded like a normal enrich.
func TestEnrichSpans_RestrictsToRanges(t *testing.T) {
	var systemPrompt, userPrompt string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Messages []struct {
				Role    string `json:"role"`
				Content string `json:"content"`
			} `json:"messages"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		for _, m := range body.Messages {
			switch m.Role {
			case "system":
				systemPrompt = m.Content
			case "user":
				userPrompt = m.Content
			}
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	spans := []model.Span{{Start: 1, End: 3}}
	enr, _, err := client.EnrichSpans(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1}, spans)
	if err != nil {
		t.Fatalf("EnrichSpans: %v", err)
	}
	if enr == nil || len(enr.Sentences) != 1 {
		t.Fatalf("expected decoded enrichment with 1 sentence, got %+v", enr)
	}

	// Both prompts must reference the requested range so the model restricts itself.
	if !strings.Contains(systemPrompt, "SPAN MODE") {
		t.Error("system prompt missing span-mode directive")
	}
	if !strings.Contains(systemPrompt, "[1-3]") {
		t.Errorf("system prompt missing span range [1-3]: %q", systemPrompt)
	}
	if !strings.Contains(userPrompt, "[1-3]") {
		t.Errorf("user prompt missing span range [1-3]: %q", userPrompt)
	}

	// The user prompt must carry ONLY the spanned tokens (indices 1–3), not the
	// whole article — this is the change that keeps per-chunk prompts small.
	if !strings.Contains(userPrompt, `"index":1`) ||
		!strings.Contains(userPrompt, `"index":2`) ||
		!strings.Contains(userPrompt, `"index":3`) {
		t.Errorf("user prompt missing spanned tokens 1-3: %q", userPrompt)
	}
	if strings.Contains(userPrompt, `"index":0`) {
		t.Errorf("user prompt leaked out-of-span token 0 (full article sent?): %q", userPrompt)
	}
}

// TestEnrich_EmptyBodyIsRetryable asserts that a 2xx response with an empty
// body (a truncated / dropped stream — the "unexpected end of JSON input" case)
// yields a retryable DecodeError so the enrichment pool re-sends instead of
// failing the chunk permanently.
func TestEnrich_EmptyBodyIsRetryable(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		// Write nothing: an empty body.
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	var decErr *llm.DecodeError
	if !errors.As(err, &decErr) {
		t.Fatalf("expected *llm.DecodeError, got %T: %v", err, err)
	}
	if !decErr.Retryable() {
		t.Error("empty/truncated envelope DecodeError should be retryable")
	}
}

// TestEnrich_EmptyCompletionIsRetryable asserts that a valid envelope carrying
// an empty completion content is retryable (the model returned nothing).
func TestEnrich_EmptyCompletionIsRetryable(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		type message struct {
			Role    string `json:"role"`
			Content string `json:"content"`
		}
		type choice struct {
			Message message `json:"message"`
		}
		type resp struct {
			Choices []choice `json:"choices"`
		}
		b, _ := json.Marshal(resp{Choices: []choice{{Message: message{Role: "assistant", Content: "  "}}}})
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(b)
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	var decErr *llm.DecodeError
	if !errors.As(err, &decErr) {
		t.Fatalf("expected *llm.DecodeError, got %T: %v", err, err)
	}
	if !decErr.Retryable() {
		t.Error("empty-completion DecodeError should be retryable")
	}
}

// TestEnrich_OversizedBodyIsTransient asserts that a 2xx response whose body
// exceeds the in-memory cap is rejected as a transient DecodeError (so the pool
// re-sends) rather than read unbounded into memory. A misbehaving/hostile
// user-configurable endpoint must not be able to OOM the process.
func TestEnrich_OversizedBodyIsTransient(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		// Stream well past the 16 MiB cap. The bytes are valid JSON-ish filler;
		// the point is the size, not the content — the cap fires before decode.
		chunk := bytes.Repeat([]byte("a"), 1<<20) // 1 MiB
		for i := 0; i < 20; i++ {                 // 20 MiB total
			if _, err := w.Write(chunk); err != nil {
				return
			}
		}
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	var decErr *llm.DecodeError
	if !errors.As(err, &decErr) {
		t.Fatalf("expected *llm.DecodeError for an oversized body, got %T: %v", err, err)
	}
	if !decErr.Retryable() {
		t.Error("oversized-body DecodeError should be transient/retryable")
	}
	if !strings.Contains(decErr.Error(), "exceeds") {
		t.Errorf("error should mention the size limit, got %q", decErr.Error())
	}
}

// TestEnrich_FallbackBothLegsFailJoinsErrors asserts that when the json_schema
// attempt is rejected AND the json_object retry also fails, the returned error
// carries BOTH legs (so the persisted reason and the Sentry exception reflect
// the original schema rejection and the retry failure), and that the duck-typed
// accessors still resolve through the joined error.
func TestEnrich_FallbackBothLegsFailJoinsErrors(t *testing.T) {
	callCount := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		callCount++
		var body struct {
			ResponseFormat struct {
				Type string `json:"type"`
			} `json:"response_format"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)

		if body.ResponseFormat.Type == "json_schema" {
			// First leg: provider rejects json_schema.
			http.Error(w, `{"error":"json_schema is unsupported by this provider"}`, http.StatusBadRequest)
			return
		}
		// Second leg (json_object): a different, terminal server error.
		http.Error(w, `the json_object retry blew up`, http.StatusServiceUnavailable)
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	if err == nil {
		t.Fatal("expected an error when both legs fail, got nil")
	}
	if callCount != 2 {
		t.Fatalf("expected 2 calls (json_schema then json_object), got %d", callCount)
	}

	// The combined message must reflect BOTH legs.
	msg := err.Error()
	if !strings.Contains(msg, "503") {
		t.Errorf("error message missing the json_object (503) leg: %q", msg)
	}
	if !strings.Contains(msg, "400") {
		t.Errorf("error message missing the original json_schema (400) leg: %q", msg)
	}

	// errors.As must still resolve an APIError through the join, and it must be
	// the json_object leg (the one that decided the outcome) — a 503, retryable.
	var apiErr *llm.APIError
	if !errors.As(err, &apiErr) {
		t.Fatalf("expected an *llm.APIError reachable via errors.As, got %T", err)
	}
	if apiErr.StatusCode != http.StatusServiceUnavailable {
		t.Errorf("errors.As resolved the wrong leg: StatusCode = %d, want 503 (json_object leg)", apiErr.StatusCode)
	}
	if !apiErr.Retryable() {
		t.Error("the resolved 503 leg should be retryable")
	}
}

// ---------------------------------------------------------------------------
// Normalize (fetch-stage content normalization) — HTTP boundary tests.
// ---------------------------------------------------------------------------

// normalizeServer returns a fake completion server for the Normalize pass. It
// captures the decoded request body and replies with cannedCleaned as the choice
// content (Normalize uses the raw completion directly, no JSON wrapper).
func normalizeServer(t *testing.T, captured *struct {
	Model       string
	Auth        string
	Path        string
	Method      string
	System      string
	User        string
	Temperature float64
	HasSchema   bool
}, cannedCleaned string) *httptest.Server {
	t.Helper()
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		captured.Auth = r.Header.Get("Authorization")
		captured.Path = r.URL.Path
		captured.Method = r.Method
		var body struct {
			Model          string  `json:"model"`
			Temperature    float64 `json:"temperature"`
			ResponseFormat *struct {
				Type string `json:"type"`
			} `json:"response_format"`
			Messages []struct {
				Role    string `json:"role"`
				Content string `json:"content"`
			} `json:"messages"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		captured.Model = body.Model
		captured.Temperature = body.Temperature
		captured.HasSchema = body.ResponseFormat != nil
		for _, m := range body.Messages {
			switch m.Role {
			case "system":
				captured.System = m.Content
			case "user":
				captured.User = m.Content
			}
		}
		resp := chatResponseJSON(cannedCleaned)
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(resp))
	}))
}

// chatResponseJSON wraps content in a minimal OpenAI-compatible completion body.
func chatResponseJSON(content string) string {
	b, _ := json.Marshal(struct {
		Choices []struct {
			Message struct {
				Content string `json:"content"`
			} `json:"message"`
		} `json:"choices"`
	}{
		Choices: []struct {
			Message struct {
				Content string `json:"content"`
			} `json:"message"`
		}{{Message: struct {
			Content string `json:"content"`
		}{Content: content}}},
	})
	return string(b)
}

// TestNormalize_RequestShape asserts Normalize POSTs to /chat/completions with
// the Bearer auth header, the configured model, a system+user message pair,
// Temperature 0 (deterministic), and NO json_schema response_format (the
// normalization completion is plain text, not structured JSON).
func TestNormalize_RequestShape(t *testing.T) {
	var cap struct {
		Model       string
		Auth        string
		Path        string
		Method      string
		System      string
		User        string
		Temperature float64
		HasSchema   bool
	}
	// Echo back text long enough to pass the fail-open keep-ratio guard.
	srv := normalizeServer(t, &cap, "The quick brown fox jumps over the lazy dog repeatedly today")
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	const text = "The quick brown fox jumps over the lazy dog repeatedly today"
	_, _, err := client.Normalize(context.Background(), "My Title", text, testSettings())
	if err != nil {
		t.Fatalf("Normalize: %v", err)
	}

	if cap.Path != "/chat/completions" {
		t.Errorf("path = %q, want /chat/completions", cap.Path)
	}
	if cap.Method != http.MethodPost {
		t.Errorf("method = %q, want POST", cap.Method)
	}
	if cap.Auth != "Bearer test-key" {
		t.Errorf("Authorization = %q, want %q", cap.Auth, "Bearer test-key")
	}
	if cap.Model != "test-model" {
		t.Errorf("model = %q, want test-model", cap.Model)
	}
	if cap.Temperature != 0 {
		t.Errorf("temperature = %v, want 0 (deterministic normalization)", cap.Temperature)
	}
	if cap.HasSchema {
		t.Error("Normalize must not send a response_format (plain-text completion, no JSON schema)")
	}
	// The user prompt must carry the title and the article body.
	if !strings.Contains(cap.User, "My Title") || !strings.Contains(cap.User, text) {
		t.Errorf("user prompt missing title/text: %q", cap.User)
	}
	// The system prompt must be the rendered normalization prompt.
	if !strings.Contains(cap.System, "content-cleaning assistant") {
		t.Errorf("system prompt is not the normalization prompt: %q", cap.System)
	}
}

// TestNormalize_HappyPathReturnsCleaned asserts that a cleaned body that retains
// enough of the original is accepted and returned (trimmed).
func TestNormalize_HappyPathReturnsCleaned(t *testing.T) {
	var cap struct {
		Model       string
		Auth        string
		Path        string
		Method      string
		System      string
		User        string
		Temperature float64
		HasSchema   bool
	}
	const cleaned = "The quick brown fox jumps over the lazy dog"
	srv := normalizeServer(t, &cap, "  "+cleaned+"  ") // padded to verify trimming
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	got, _, err := client.Normalize(context.Background(), "T", "The quick brown fox jumps over the lazy dog and more", testSettings())
	if err != nil {
		t.Fatalf("Normalize: %v", err)
	}
	if got != cleaned {
		t.Errorf("cleaned = %q, want %q (trimmed accepted body)", got, cleaned)
	}
}

// TestNormalize_FailOpenOnEmpty asserts the fail-open guard: when the model
// returns an empty body, Normalize keeps the ORIGINAL text rather than
// destroying the article. No error is returned (the pass degrades gracefully).
func TestNormalize_FailOpenOnEmpty(t *testing.T) {
	var cap struct {
		Model       string
		Auth        string
		Path        string
		Method      string
		System      string
		User        string
		Temperature float64
		HasSchema   bool
	}
	srv := normalizeServer(t, &cap, "   ") // whitespace-only "cleaned" output
	defer srv.Close()

	const original = "The quick brown fox jumps over the lazy dog"
	client := llm.New(testConfig(srv.URL))
	got, _, err := client.Normalize(context.Background(), "T", original, testSettings())
	if err != nil {
		t.Fatalf("Normalize: %v", err)
	}
	if got != original {
		t.Errorf("empty model output should fail open to the original; got %q", got)
	}
}

// TestNormalize_FailOpenOnOverDelete asserts that when the model over-deletes
// (returns far less than the original word count), the original is kept.
func TestNormalize_FailOpenOnOverDelete(t *testing.T) {
	var cap struct {
		Model       string
		Auth        string
		Path        string
		Method      string
		System      string
		User        string
		Temperature float64
		HasSchema   bool
	}
	// Original has 10 words; cleaned has 2 — below the MinKeepRatio guard.
	srv := normalizeServer(t, &cap, "fox dog")
	defer srv.Close()

	const original = "alpha beta gamma delta epsilon zeta eta theta iota kappa"
	client := llm.New(testConfig(srv.URL))
	got, _, err := client.Normalize(context.Background(), "T", original, testSettings())
	if err != nil {
		t.Fatalf("Normalize: %v", err)
	}
	if got != original {
		t.Errorf("over-deletion should fail open to the original; got %q", got)
	}
}

// TestNormalize_Non2xxReturnsAPIError asserts that a non-2xx provider response
// surfaces as a retryable *llm.APIError on the fetch-stage normalization pass.
func TestNormalize_Non2xxReturnsAPIError(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "boom", http.StatusInternalServerError)
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Normalize(context.Background(), "T", "some article body text here", testSettings())
	var apiErr *llm.APIError
	if !errors.As(err, &apiErr) {
		t.Fatalf("expected *llm.APIError, got %T: %v", err, err)
	}
	if apiErr.StatusCode != http.StatusInternalServerError {
		t.Errorf("StatusCode = %d, want 500", apiErr.StatusCode)
	}
	if !apiErr.Retryable() {
		t.Error("500 APIError should be retryable")
	}
}

// TestNormalize_NoFallbackForPlainText asserts that Normalize does NOT attempt a
// json_schema->json_object fallback: it is a plain-text pass with no
// response_format, so a 400 surfaces directly as an APIError on a single call
// (the schema-fallback machinery in complete() must not leak into Normalize).
func TestNormalize_NoFallbackForPlainText(t *testing.T) {
	callCount := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		callCount++
		http.Error(w, `{"error":"json_schema is unsupported"}`, http.StatusBadRequest)
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Normalize(context.Background(), "T", "some article body text here", testSettings())
	var apiErr *llm.APIError
	if !errors.As(err, &apiErr) {
		t.Fatalf("expected *llm.APIError, got %T: %v", err, err)
	}
	if callCount != 1 {
		t.Errorf("Normalize must issue exactly 1 request (no schema fallback), got %d", callCount)
	}
}

// TestNormalize_UsesActiveProviderConnection asserts the fetch-stage pass honours
// the active provider profile (base URL, key, model) when a resolver is wired —
// the same connection-resolution path Enrich uses.
func TestNormalize_UsesActiveProviderConnection(t *testing.T) {
	var cap struct {
		Model       string
		Auth        string
		Path        string
		Method      string
		System      string
		User        string
		Temperature float64
		HasSchema   bool
	}
	srv := normalizeServer(t, &cap, "The quick brown fox jumps over the lazy dog plainly")
	defer srv.Close()

	resolver := fakeResolver{provider: model.LLMProvider{BaseURL: srv.URL, APIKey: "profile-key", Model: "profile-model"}}
	client := llm.New(testConfig("http://unused.invalid"), llm.WithProviderResolver(resolver))
	if _, _, err := client.Normalize(context.Background(), "T", "The quick brown fox jumps over the lazy dog plainly", testSettings()); err != nil {
		t.Fatalf("Normalize: %v", err)
	}
	if cap.Auth != "Bearer profile-key" {
		t.Errorf("Authorization = %q, want Bearer profile-key (from active profile)", cap.Auth)
	}
	if cap.Model != "profile-model" {
		t.Errorf("model = %q, want profile-model (from active profile)", cap.Model)
	}
}

// ---------------------------------------------------------------------------
// Summarize — fallback and decode-error paths (mirroring the Enrich tests).
// ---------------------------------------------------------------------------

// TestSummarize_FallbackToJSONObject asserts that when the provider rejects the
// json_schema response_format with a 400, Summarize retries once with
// json_object and succeeds — mirroring the Enrich fallback.
func TestSummarize_FallbackToJSONObject(t *testing.T) {
	callCount := 0
	var seenTypes []string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		callCount++
		var body struct {
			ResponseFormat struct {
				Type string `json:"type"`
			} `json:"response_format"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		seenTypes = append(seenTypes, body.ResponseFormat.Type)

		if body.ResponseFormat.Type == "json_schema" {
			http.Error(w, `{"error":"json_schema is unsupported by this provider"}`, http.StatusBadRequest)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(chatResponseJSON(`{"summary":"краткое содержание"}`)))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	summary, _, err := client.Summarize(context.Background(), testArticle(), testSettings())
	if err != nil {
		t.Fatalf("Summarize: %v", err)
	}
	if callCount != 2 {
		t.Fatalf("expected 2 calls (json_schema then json_object), got %d", callCount)
	}
	if seenTypes[0] != "json_schema" || seenTypes[1] != "json_object" {
		t.Errorf("response_format sequence = %v, want [json_schema json_object]", seenTypes)
	}
	if summary != "краткое содержание" {
		t.Errorf("summary = %q, want краткое содержание", summary)
	}
}

// TestSummarize_FallbackOnlyOnSchemaError asserts that a non-schema error (e.g.
// a 401) is NOT retried: Summarize surfaces it directly on a single call.
func TestSummarize_FallbackOnlyOnSchemaError(t *testing.T) {
	callCount := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		callCount++
		http.Error(w, "unauthorized", http.StatusUnauthorized)
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Summarize(context.Background(), testArticle(), testSettings())
	var apiErr *llm.APIError
	if !errors.As(err, &apiErr) {
		t.Fatalf("expected *llm.APIError, got %T: %v", err, err)
	}
	if apiErr.StatusCode != http.StatusUnauthorized {
		t.Errorf("StatusCode = %d, want 401", apiErr.StatusCode)
	}
	if callCount != 1 {
		t.Errorf("a 401 is not a schema error and must not be retried; got %d calls", callCount)
	}
}

// TestSummarize_ForceJSONObjectSkipsSchema asserts that when the active profile
// sets ForceJSONObject, Summarize requests json_object directly on the single
// call — never probing json_schema first.
func TestSummarize_ForceJSONObjectSkipsSchema(t *testing.T) {
	callCount := 0
	var seenType string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		callCount++
		var body struct {
			ResponseFormat struct {
				Type string `json:"type"`
			} `json:"response_format"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		seenType = body.ResponseFormat.Type
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(chatResponseJSON(`{"summary":"ok"}`)))
	}))
	defer srv.Close()

	resolver := fakeResolver{provider: model.LLMProvider{BaseURL: srv.URL, Model: "m", ForceJSONObject: true}}
	client := llm.New(testConfig(srv.URL), llm.WithProviderResolver(resolver))
	if _, _, err := client.Summarize(context.Background(), testArticle(), testSettings()); err != nil {
		t.Fatalf("Summarize: %v", err)
	}
	if callCount != 1 {
		t.Errorf("expected exactly 1 call (no json_schema probe), got %d", callCount)
	}
	if seenType != "json_object" {
		t.Errorf("response_format.type = %q, want json_object", seenType)
	}
}

// TestSummarize_EmptyContentIsTransientDecodeError asserts that an empty
// completion content yields a retryable *llm.DecodeError (the provider returned
// nothing parseable — a re-send may succeed).
func TestSummarize_EmptyContentIsTransientDecodeError(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(chatResponseJSON("   "))) // whitespace-only content
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Summarize(context.Background(), testArticle(), testSettings())
	var decErr *llm.DecodeError
	if !errors.As(err, &decErr) {
		t.Fatalf("expected *llm.DecodeError, got %T: %v", err, err)
	}
	if !decErr.Retryable() {
		t.Error("empty summary content should be a transient (retryable) DecodeError")
	}
}

// TestSummarize_MalformedContentIsNonTransient asserts that a present-but-
// malformed summary JSON is a non-retryable DecodeError whose RawResponse() is
// the verbatim undecodable content.
func TestSummarize_MalformedContentIsNonTransient(t *testing.T) {
	const bad = `{"summary": ` // truncated JSON, non-empty
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(chatResponseJSON(bad)))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Summarize(context.Background(), testArticle(), testSettings())
	var decErr *llm.DecodeError
	if !errors.As(err, &decErr) {
		t.Fatalf("expected *llm.DecodeError, got %T: %v", err, err)
	}
	if decErr.Retryable() {
		t.Error("present-but-malformed summary content should not be retryable")
	}
	if decErr.RawResponse() != bad {
		t.Errorf("RawResponse() = %q, want %q", decErr.RawResponse(), bad)
	}
}

// ── Known-word injection (WORD-CACHE-ARCH.md §9.2) ────────────────────────────

func TestSystemPromptCarriesKnownWordsInTheDefaultTemplate(t *testing.T) {
	prompt := captureSystemPromptOpts(t, testSettings(), ports.EnrichOptions{
		EnrichmentVersion: 1,
		KnownTerms:        []string{"resilient", "ubiquitous"},
	})

	if !strings.Contains(prompt, "resilient, ubiquitous") {
		t.Errorf("known terms missing from the prompt:\n%s", prompt)
	}
	if !strings.Contains(prompt, "Do NOT include them in difficult_words") {
		t.Errorf("skip instruction missing:\n%s", prompt)
	}
	// The instruction must be substituted in place, not appended twice.
	if strings.Count(prompt, "The reader already knows the following words") != 1 {
		t.Errorf("instruction appears more than once:\n%s", prompt)
	}
}

func TestSystemPromptDropsTheKnownWordsLineWhenThereAreNone(t *testing.T) {
	prompt := captureSystemPromptOpts(t, testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})

	if strings.Contains(prompt, "The reader already knows") {
		t.Errorf("an empty known-word list left a dangling instruction:\n%s", prompt)
	}
	if strings.Contains(prompt, "{{known_words}}") {
		t.Errorf("placeholder left unsubstituted:\n%s", prompt)
	}
}

func TestCustomPromptWithoutPlaceholderStillGetsTheInstruction(t *testing.T) {
	// Prompts customised before this feature existed have no {{known_words}}.
	// Requiring the placeholder would have silently broken them.
	settings := testSettings()
	settings.EnrichmentPrompt = "Annotate the article. Return JSON."

	prompt := captureSystemPromptOpts(t, settings, ports.EnrichOptions{
		EnrichmentVersion: 1,
		KnownTerms:        []string{"resilient"},
	})

	if !strings.HasPrefix(prompt, "Annotate the article. Return JSON.") {
		t.Errorf("custom template was not preserved:\n%s", prompt)
	}
	if !strings.Contains(prompt, "resilient") {
		t.Errorf("known terms missing from a custom prompt:\n%s", prompt)
	}
}

func TestCustomPromptWithPlaceholderSubstitutesInPlace(t *testing.T) {
	settings := testSettings()
	settings.EnrichmentPrompt = "Skip these: {{known_words}}. Return JSON."

	prompt := captureSystemPromptOpts(t, settings, ports.EnrichOptions{
		EnrichmentVersion: 1,
		KnownTerms:        []string{"resilient", "mitigate"},
	})

	if prompt != "Skip these: resilient, mitigate. Return JSON." {
		t.Errorf("placeholder substitution wrong:\n%q", prompt)
	}
}

func TestCustomPromptWithNoKnownTermsGetsNothingAppended(t *testing.T) {
	settings := testSettings()
	settings.EnrichmentPrompt = "Annotate the article. Return JSON."

	prompt := captureSystemPromptOpts(t, settings, ports.EnrichOptions{EnrichmentVersion: 1})

	if prompt != "Annotate the article. Return JSON." {
		t.Errorf("something was appended to a custom prompt with no known terms:\n%q", prompt)
	}
}

// captureSystemPromptOpts runs one Enrich against a recording stub server and
// returns the system message it received.
func captureSystemPromptOpts(t *testing.T, settings model.Settings, opts ports.EnrichOptions) string {
	t.Helper()
	var system string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Messages []struct {
				Role    string `json:"role"`
				Content string `json:"content"`
			} `json:"messages"`
		}
		_ = json.NewDecoder(r.Body).Decode(&req)
		for _, m := range req.Messages {
			if m.Role == "system" {
				system = m.Content
			}
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"choices":[{"message":{"content":"{\"difficult_words\":[],\"phrases\":[],\"sentences\":[],\"glossary\":[]}"}}]}`))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	if _, _, err := client.Enrich(context.Background(), testArticle(), settings, opts); err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	return system
}

// ── Translate (on-demand translation of a manually saved term) ────────────────

// translateServer answers a translate call with `content` and records the two
// prompts it was sent.
func translateServer(t *testing.T, content string, system, user *string) *httptest.Server {
	t.Helper()
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Messages []struct {
				Role    string `json:"role"`
				Content string `json:"content"`
			} `json:"messages"`
		}
		_ = json.NewDecoder(r.Body).Decode(&req)
		for _, m := range req.Messages {
			if m.Role == "system" && system != nil {
				*system = m.Content
			}
			if m.Role == "user" && user != nil {
				*user = m.Content
			}
		}
		payload, err := json.Marshal(map[string]any{
			"choices": []any{map[string]any{"message": map[string]any{"content": content}}},
			"usage":   map[string]int{"prompt_tokens": 8, "completion_tokens": 4, "total_tokens": 12},
		})
		if err != nil {
			t.Errorf("marshal translate response: %v", err)
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write(payload)
	}))
}

func TestTranslate_WordCarriesContextAndLevel(t *testing.T) {
	var system, user string
	srv := translateServer(t, `{"translation":"устойчивый","cefr_level":"B2"}`, &system, &user)
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	got, usage, err := client.Translate(context.Background(), model.TranslateRequest{
		Kind:    model.LookupKindWord,
		Text:    "resilient",
		Lemma:   "resilient",
		Context: "The system proved remarkably resilient to shocks.",
	}, testSettings())
	if err != nil {
		t.Fatalf("Translate: %v", err)
	}
	if got.Translation != "устойчивый" {
		t.Errorf("Translation = %q, want устойчивый", got.Translation)
	}
	if got.CEFRLevel != model.CEFRB2 {
		t.Errorf("CEFRLevel = %q, want B2", got.CEFRLevel)
	}
	if got.PhraseType != "" {
		t.Errorf("PhraseType = %q, want empty for a word", got.PhraseType)
	}
	if usage.TotalTokens != 12 {
		t.Errorf("usage.TotalTokens = %d, want 12", usage.TotalTokens)
	}
	// The sentence is what makes the translation contextual — without it the
	// model returns the most common sense, which is the bug this guards.
	if !strings.Contains(user, "resilient to shocks") {
		t.Errorf("user prompt lost the context sentence: %q", user)
	}
	if !strings.Contains(system, model.DefaultTargetLanguage) {
		t.Errorf("system prompt lost the target language: %q", system)
	}
	if strings.Contains(system, "{{") {
		t.Errorf("system prompt has unsubstituted placeholders: %q", system)
	}
}

func TestTranslate_PhraseKeepsTypeAndDropsLevel(t *testing.T) {
	var user string
	srv := translateServer(t, `{"translation":"взлетать","phrase_type":"phrasal_verb","cefr_level":"C1"}`, nil, &user)
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	got, _, err := client.Translate(context.Background(), model.TranslateRequest{
		Kind:  model.LookupKindPhrase,
		Text:  "take off",
		Lemma: "take off",
	}, testSettings())
	if err != nil {
		t.Fatalf("Translate: %v", err)
	}
	if got.PhraseType != model.PhraseTypePhrasalVerb {
		t.Errorf("PhraseType = %q, want phrasal_verb", got.PhraseType)
	}
	// A CEFR level is meaningless for a phrase; the model volunteering one must
	// not end up on the vocabulary entry.
	if got.CEFRLevel != "" {
		t.Errorf("CEFRLevel = %q, want empty for a phrase", got.CEFRLevel)
	}
}

// The model is a hint, not an authority (CLAUDE.md): a level or type outside the
// known sets is dropped rather than stored and rendered as a badge.
func TestTranslate_RejectsInvalidLevelAndType(t *testing.T) {
	cases := []struct {
		name    string
		kind    string
		content string
	}{
		{"invented cefr level", model.LookupKindWord, `{"translation":"перевод","cefr_level":"Z9"}`},
		{"invented phrase type", model.LookupKindPhrase, `{"translation":"перевод","phrase_type":"proverb"}`},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			srv := translateServer(t, tc.content, nil, nil)
			defer srv.Close()

			client := llm.New(testConfig(srv.URL))
			got, _, err := client.Translate(context.Background(),
				model.TranslateRequest{Kind: tc.kind, Text: "x"}, testSettings())
			if err != nil {
				t.Fatalf("Translate: %v", err)
			}
			if got.Translation != "перевод" {
				t.Errorf("Translation = %q, want перевод", got.Translation)
			}
			if got.CEFRLevel != "" || got.PhraseType != "" {
				t.Errorf("invalid facets survived: %+v", got)
			}
		})
	}
}

// An answer that echoes the source word is no translation at all; the caller
// must be able to tell that apart from a real one.
func TestTranslate_EmptyTranslationIsAnError(t *testing.T) {
	srv := translateServer(t, `{"translation":"   "}`, nil, nil)
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Translate(context.Background(),
		model.TranslateRequest{Kind: model.LookupKindWord, Text: "resilient"}, testSettings())
	if err == nil {
		t.Fatal("Translate: want an error for an empty translation, got nil")
	}
}

func TestTranslate_CustomPromptTemplate(t *testing.T) {
	var system string
	srv := translateServer(t, `{"translation":"устойчивый"}`, &system, nil)
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	settings := testSettings()
	settings.TranslatePrompt = "CUSTOM TRANSLATE into {{target_language}}."
	if _, _, err := client.Translate(context.Background(),
		model.TranslateRequest{Kind: model.LookupKindWord, Text: "resilient"}, settings); err != nil {
		t.Fatalf("Translate: %v", err)
	}
	if !strings.Contains(system, "CUSTOM TRANSLATE") {
		t.Errorf("custom translate prompt was not used: %q", system)
	}
	if !strings.Contains(system, model.DefaultTargetLanguage) {
		t.Errorf("custom prompt placeholder not substituted: %q", system)
	}
}

// ---------------------------------------------------------------------------
// Transport-error classification.
// ---------------------------------------------------------------------------

// A connection-level failure (refused, reset, DNS) means the provider never
// answered — the transient condition retries exist for. The enrichment pool
// classifies via the duck-typed Retryable(); a plain wrapped error would be
// treated as permanent and fail the article on the first network hiccup.
func TestEnrich_ConnectionErrorIsRetryable(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {}))
	url := srv.URL
	srv.Close() // guarantees connection refused on a just-freed port

	client := llm.New(testConfig(url))
	_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{})
	if err == nil {
		t.Fatal("Enrich: want a transport error, got nil")
	}

	var te *llm.TransportError
	if !errors.As(err, &te) {
		t.Fatalf("Enrich: want *llm.TransportError, got %T (%v)", err, err)
	}
	if !te.Retryable() {
		t.Error("a connection failure must be retryable")
	}
}

// http.Client.Timeout on a slow provider produces an error wrapping
// context.DeadlineExceeded even though no caller context carried a deadline.
// It must still classify as a retryable transport error — historically it was
// either treated as permanent or mistaken for a graceful shutdown, leaving the
// article stuck in its in-flight status.
func TestEnrich_ClientTimeoutIsRetryable(t *testing.T) {
	release := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		<-release // hold the response until the client has timed out
	}))
	defer func() {
		close(release)
		srv.Close()
	}()

	cfg := testConfig(srv.URL)
	cfg.LLMRequestTimeout = 50 * time.Millisecond
	client := llm.New(cfg)

	_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{})
	if err == nil {
		t.Fatal("Enrich: want a timeout error, got nil")
	}
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("precondition: client timeout should wrap context.DeadlineExceeded, got %v", err)
	}

	var te *llm.TransportError
	if !errors.As(err, &te) {
		t.Fatalf("Enrich: want *llm.TransportError, got %T (%v)", err, err)
	}
	if !te.Retryable() {
		t.Error("a client timeout must be retryable")
	}
}

// ---------------------------------------------------------------------------
// Temperature rejection — models that only accept their default temperature.
// ---------------------------------------------------------------------------

// temperatureRejectingServer returns a fake completion server that behaves like
// OpenAI's reasoning models: any request carrying a temperature value is
// rejected with a 400, and requests without the field succeed. It records how
// many requests carried a temperature and how many were rejected, and the last
// request's response_format type.
func temperatureRejectingServer(t *testing.T, withTemperature *int, rejected *int, seenTypes *[]string) *httptest.Server {
	t.Helper()
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Temperature    *float64 `json:"temperature"`
			ResponseFormat struct {
				Type string `json:"type"`
			} `json:"response_format"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		*seenTypes = append(*seenTypes, body.ResponseFormat.Type)

		if body.Temperature != nil {
			*withTemperature++
			*rejected++
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusBadRequest)
			_, _ = w.Write([]byte(`{"error":{"message":"Unsupported value: 'temperature' does not support 0.2 with this model. Only the default (1) value is supported.","type":"invalid_request_error","param":"temperature","code":"unsupported_value"}}`))
			return
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
}

// TestEnrich_TemperatureRejectedRetriesWithoutIt asserts the recovery path: a
// provider that rejects the temperature value still enriches successfully, and
// the retry is NOT mistaken for a json_schema rejection (which would cost a
// third request).
func TestEnrich_TemperatureRejectedRetriesWithoutIt(t *testing.T) {
	var withTemperature, rejected int
	var seenTypes []string
	srv := temperatureRejectingServer(t, &withTemperature, &rejected, &seenTypes)
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	enrichment, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1})
	if err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	if len(enrichment.DifficultWords) == 0 {
		t.Error("expected difficult words from the recovered completion")
	}
	if rejected != 1 {
		t.Errorf("temperature rejections = %d, want 1", rejected)
	}
	if len(seenTypes) != 2 {
		t.Fatalf("requests = %d, want 2 (rejected + retry without temperature); types = %v", len(seenTypes), seenTypes)
	}
	if seenTypes[1] != "json_schema" {
		t.Errorf("retry response_format.type = %q, want json_schema (temperature is not a schema rejection)", seenTypes[1])
	}
}

// TestEnrich_TemperatureRejectionIsRemembered asserts the decision sticks: after
// the first recovered call, later calls on the same client omit temperature up
// front, so a chunked enrichment does not pay a doomed round-trip per chunk.
func TestEnrich_TemperatureRejectionIsRemembered(t *testing.T) {
	var withTemperature, rejected int
	var seenTypes []string
	srv := temperatureRejectingServer(t, &withTemperature, &rejected, &seenTypes)
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	for i := 0; i < 3; i++ {
		if _, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{EnrichmentVersion: 1}); err != nil {
			t.Fatalf("Enrich %d: %v", i, err)
		}
	}
	if rejected != 1 {
		t.Errorf("temperature rejections = %d, want 1 (remembered after the first)", rejected)
	}
	if withTemperature != 1 {
		t.Errorf("requests carrying temperature = %d, want 1", withTemperature)
	}
}

// TestEnrich_TemperatureSentByDefault guards the other side: without a
// rejection the client still sends the configured low temperature, so the
// structured-extraction determinism is unchanged for providers that accept it.
func TestEnrich_TemperatureSentByDefault(t *testing.T) {
	var got *float64
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Temperature *float64 `json:"temperature"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		got = body.Temperature
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	if _, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{}); err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	if got == nil {
		t.Fatal("request must carry a temperature for providers that support it")
	}
	if *got != 0.2 {
		t.Errorf("temperature = %v, want 0.2", *got)
	}
}

func TestFixedTemperatureModelsOmitFieldOnFirstRequest(t *testing.T) {
	models := []string{"gpt-6-luna", "openai/gpt-6-luna", "gpt-5", "o3-mini"}
	operations := []string{"Normalize", "Summarize", "Translate", "Enrich", "StartChatStream"}
	for _, modelID := range models {
		for _, operation := range operations {
			t.Run(modelID+"/"+operation, func(t *testing.T) {
				calls := 0
				var first map[string]json.RawMessage
				srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
					calls++
					var body map[string]json.RawMessage
					if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
						t.Errorf("decode: %v", err)
					}
					if calls == 1 {
						first = body
					}
					w.Header().Set("Content-Type", "application/json")
					content := cannedContent
					switch operation {
					case "Normalize":
						content = "The quick brown fox jumps over the lazy dog repeatedly today"
					case "Summarize":
						content = `{"summary":"краткое содержание"}`
					case "Translate":
						content = `{"translation":"перевод","cefr_level":"B2"}`
					case "StartChatStream":
						content = "reply"
					}
					_, _ = w.Write([]byte(chatResponseJSON(content)))
				}))
				defer srv.Close()
				cfg := testConfig(srv.URL)
				cfg.LLMModel = modelID
				client := llm.New(cfg)
				ctx := context.Background()
				switch operation {
				case "Normalize":
					_, _, _ = client.Normalize(ctx, "T", "The quick brown fox jumps over the lazy dog repeatedly today", testSettings())
				case "Summarize":
					_, _, _ = client.Summarize(ctx, testArticle(), testSettings())
				case "Translate":
					_, _, _ = client.Translate(ctx, model.TranslateRequest{Kind: model.LookupKindWord, Text: "quick"}, testSettings())
				case "Enrich":
					_, _, _ = client.Enrich(ctx, testArticle(), testSettings(), ports.EnrichOptions{})
				case "StartChatStream":
					stream, err := client.StartChatStream(ctx, ports.ChatInput{Question: "Why?", ArticleText: "Text"}, testSettings())
					if err == nil {
						_ = stream.Close()
					}
				}
				if calls == 0 {
					t.Fatal("no request sent")
				}
				if _, ok := first["temperature"]; ok {
					t.Fatalf("first request included temperature: %s", first["temperature"])
				}
			})
		}
	}
}

// TestEnrich_ReasoningEffortSentFromProfile asserts the active profile's
// reasoning level is attached to the request, including a custom name.
func TestEnrich_ReasoningEffortSentFromProfile(t *testing.T) {
	var got string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			ReasoningEffort string `json:"reasoning_effort"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		got = body.ReasoningEffort
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL), llm.WithProviderResolver(fakeResolver{
		provider: model.LLMProvider{BaseURL: srv.URL, Model: "m", ReasoningEffort: "xhigh"},
	}))
	if _, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{}); err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	if got != "xhigh" {
		t.Errorf("reasoning_effort = %q, want xhigh", got)
	}
}

// TestEnrich_ReasoningEffortDefaultsToMedium asserts a profile without an
// explicit level still requests the default.
func TestEnrich_ReasoningEffortDefaultsToMedium(t *testing.T) {
	var got string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			ReasoningEffort string `json:"reasoning_effort"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		got = body.ReasoningEffort
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL), llm.WithProviderResolver(fakeResolver{
		provider: model.LLMProvider{BaseURL: srv.URL, Model: "m"},
	}))
	if _, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{}); err != nil {
		t.Fatalf("Enrich: %v", err)
	}
	if got != "medium" {
		t.Errorf("reasoning_effort = %q, want medium", got)
	}
}

// TestEnrich_ReasoningRejectedRetriesWithoutIt asserts that a provider which
// does not recognise reasoning_effort still enriches, and that the rejection is
// remembered so later chunks omit the field up front.
func TestEnrich_ReasoningRejectedRetriesWithoutIt(t *testing.T) {
	var withReasoning, rejected int
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			ReasoningEffort string `json:"reasoning_effort"`
		}
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &body)
		if body.ReasoningEffort != "" {
			withReasoning++
			rejected++
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusBadRequest)
			_, _ = w.Write([]byte(`{"error":{"message":"Unsupported parameter: 'reasoning_effort' is not supported with this model."}}`))
			return
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(buildCannedResponse(t))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL), llm.WithProviderResolver(fakeResolver{
		provider: model.LLMProvider{BaseURL: srv.URL, Model: "m", ReasoningEffort: "medium"},
	}))
	for i := 0; i < 3; i++ {
		if _, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{}); err != nil {
			t.Fatalf("Enrich %d: %v", i, err)
		}
	}
	if rejected != 1 {
		t.Errorf("reasoning rejections = %d, want 1 (remembered after the first)", rejected)
	}
	if withReasoning != 1 {
		t.Errorf("requests carrying reasoning_effort = %d, want 1", withReasoning)
	}
}

// TestEnrich_UnrelatedBadRequestIsNotRetried asserts the recovery is narrow: a
// 400 that is not about temperature (or response_format) fails immediately
// instead of being re-sent without the field.
func TestEnrich_UnrelatedBadRequestIsNotRetried(t *testing.T) {
	calls := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		http.Error(w, `{"error":{"message":"messages: field required"}}`, http.StatusBadRequest)
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	_, _, err := client.Enrich(context.Background(), testArticle(), testSettings(), ports.EnrichOptions{})
	if err == nil {
		t.Fatal("Enrich: want an error, got nil")
	}
	if calls != 1 {
		t.Errorf("requests = %d, want 1 (no blind retry)", calls)
	}
}

// TestNormalize_TemperatureRejectedRetriesWithoutIt covers the other call site
// whose temperature is 0 (deterministic content normalization): the recovery
// must work there too, without a schema fallback (Normalize sends no
// response_format at all).
func TestNormalize_TemperatureRejectedRetriesWithoutIt(t *testing.T) {
	calls := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		var raw map[string]json.RawMessage
		data, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(data, &raw)
		if _, ok := raw["temperature"]; ok {
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusBadRequest)
			_, _ = w.Write([]byte(`{"error":{"message":"Unsupported value: 'temperature' does not support 0 with this model. Only the default (1) value is supported.","param":"temperature"}}`))
			return
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(chatResponseJSON("The quick brown fox jumps over the lazy dog repeatedly today")))
	}))
	defer srv.Close()

	client := llm.New(testConfig(srv.URL))
	const text = "The quick brown fox jumps over the lazy dog repeatedly today"
	if _, _, err := client.Normalize(context.Background(), "T", text, testSettings()); err != nil {
		t.Fatalf("Normalize: %v", err)
	}
	if calls != 2 {
		t.Errorf("requests = %d, want 2 (rejected + retry without temperature)", calls)
	}
}
