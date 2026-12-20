package store_test

import (
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"deep-reader/internal/config"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
	"deep-reader/internal/store"
)

// openStore creates a fresh SQLite store in a temp directory.
func openStore(t *testing.T) *store.SQLite {
	t.Helper()
	cfg := &config.Config{
		DatabasePath: filepath.Join(t.TempDir(), "test.db"),
	}
	s, err := store.NewSQLite(context.Background(), cfg)
	if err != nil {
		t.Fatalf("NewSQLite: %v", err)
	}
	t.Cleanup(func() { _ = s.Close() })
	return s
}

// makeArticle builds a minimal valid Article with the given url.
func makeArticle(url string) *model.Article {
	hash := fmt.Sprintf("%x", sha256.Sum256([]byte(url)))
	return &model.Article{
		ID:                store.NewID(),
		SourceURL:         url,
		URLHash:           hash,
		Title:             "Test Article",
		Author:            "Author",
		SourceDomain:      "example.com",
		Lang:              "en",
		OriginalText:      "Hello world",
		Tokens:            []model.Token{{Index: 0, Text: "Hello", Start: 0, End: 5}},
		Status:            model.StatusFetched,
		EnrichmentVersion: 1,
		CreatedAt:         time.Now().UTC().Truncate(time.Second),
		UpdatedAt:         time.Now().UTC().Truncate(time.Second),
	}
}

// ── Settings ──────────────────────────────────────────────────────────────────

func TestGetSettings_Defaults(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	got, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings: %v", err)
	}
	if got.CEFRLevel != model.CEFRA2 {
		t.Errorf("CEFRLevel: got %q, want %q", got.CEFRLevel, model.CEFRA2)
	}
	if got.TargetLanguage != model.DefaultTargetLanguage {
		t.Errorf("TargetLanguage: got %q, want %q", got.TargetLanguage, model.DefaultTargetLanguage)
	}
	if got.MinDifficultyToHighlight != model.CEFRB1 {
		t.Errorf("MinDifficultyToHighlight: got %q, want %q", got.MinDifficultyToHighlight, model.CEFRB1)
	}
	if got.MarkdownWarnThreshold != model.DefaultMarkdownWarnThreshold {
		t.Errorf("MarkdownWarnThreshold: got %d, want %d", got.MarkdownWarnThreshold, model.DefaultMarkdownWarnThreshold)
	}
	if got.FontSize != model.DefaultFontSize {
		t.Errorf("FontSize: got %q, want %q", got.FontSize, model.DefaultFontSize)
	}
	if got.LineHeight != model.DefaultLineHeight {
		t.Errorf("LineHeight: got %q, want %q", got.LineHeight, model.DefaultLineHeight)
	}
}

func TestUpdateSettings_Appearance(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	fontSize := model.FontSizeXL
	lineHeight := model.LineHeightRelaxed
	got, err := s.UpdateSettings(ctx, model.SettingsPatch{FontSize: &fontSize, LineHeight: &lineHeight})
	if err != nil {
		t.Fatalf("UpdateSettings: %v", err)
	}
	if got.FontSize != fontSize {
		t.Errorf("FontSize after update: got %q, want %q", got.FontSize, fontSize)
	}
	if got.LineHeight != lineHeight {
		t.Errorf("LineHeight after update: got %q, want %q", got.LineHeight, lineHeight)
	}

	// Confirm persistence via GetSettings.
	got2, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings after update: %v", err)
	}
	if got2.FontSize != fontSize || got2.LineHeight != lineHeight {
		t.Errorf("appearance after reload: got %q/%q, want %q/%q", got2.FontSize, got2.LineHeight, fontSize, lineHeight)
	}
}

func TestUpdateSettings(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	newLevel := model.CEFRB2
	got, err := s.UpdateSettings(ctx, model.SettingsPatch{CEFRLevel: &newLevel})
	if err != nil {
		t.Fatalf("UpdateSettings: %v", err)
	}
	if got.CEFRLevel != newLevel {
		t.Errorf("CEFRLevel after update: got %q, want %q", got.CEFRLevel, newLevel)
	}
	// Other fields should remain unchanged.
	if got.TargetLanguage != model.DefaultTargetLanguage {
		t.Errorf("TargetLanguage should be unchanged: got %q", got.TargetLanguage)
	}

	// Confirm persistence via GetSettings.
	got2, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings after update: %v", err)
	}
	if got2.CEFRLevel != newLevel {
		t.Errorf("CEFRLevel after reload: got %q, want %q", got2.CEFRLevel, newLevel)
	}
}

func TestUpdateSettings_MarkdownWarnThreshold(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	threshold := 3
	got, err := s.UpdateSettings(ctx, model.SettingsPatch{MarkdownWarnThreshold: &threshold})
	if err != nil {
		t.Fatalf("UpdateSettings: %v", err)
	}
	if got.MarkdownWarnThreshold != threshold {
		t.Errorf("MarkdownWarnThreshold after update: got %d, want %d", got.MarkdownWarnThreshold, threshold)
	}

	// Confirm persistence via GetSettings.
	got2, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings after update: %v", err)
	}
	if got2.MarkdownWarnThreshold != threshold {
		t.Errorf("MarkdownWarnThreshold after reload: got %d, want %d", got2.MarkdownWarnThreshold, threshold)
	}
}

func TestUpdateSettings_ChunkTokens(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// Default is 0 (use the deployment default).
	got, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings: %v", err)
	}
	if got.ChunkTokens != 0 {
		t.Errorf("ChunkTokens default: got %d, want 0", got.ChunkTokens)
	}

	chunk := 300
	got, err = s.UpdateSettings(ctx, model.SettingsPatch{ChunkTokens: &chunk})
	if err != nil {
		t.Fatalf("UpdateSettings: %v", err)
	}
	if got.ChunkTokens != chunk {
		t.Errorf("ChunkTokens after update: got %d, want %d", got.ChunkTokens, chunk)
	}

	// Confirm persistence via GetSettings.
	got2, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings after update: %v", err)
	}
	if got2.ChunkTokens != chunk {
		t.Errorf("ChunkTokens after reload: got %d, want %d", got2.ChunkTokens, chunk)
	}
}

func TestUpdateSettings_EnrichmentPrompt(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// Default is empty (use built-in template).
	got, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings: %v", err)
	}
	if got.EnrichmentPrompt != "" {
		t.Errorf("default EnrichmentPrompt: got %q, want empty", got.EnrichmentPrompt)
	}

	prompt := "Custom prompt with {{cefr_level}} placeholder"
	got, err = s.UpdateSettings(ctx, model.SettingsPatch{EnrichmentPrompt: &prompt})
	if err != nil {
		t.Fatalf("UpdateSettings: %v", err)
	}
	if got.EnrichmentPrompt != prompt {
		t.Errorf("EnrichmentPrompt after update: got %q, want %q", got.EnrichmentPrompt, prompt)
	}

	// Confirm persistence via GetSettings.
	got2, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings after update: %v", err)
	}
	if got2.EnrichmentPrompt != prompt {
		t.Errorf("EnrichmentPrompt after reload: got %q, want %q", got2.EnrichmentPrompt, prompt)
	}

	// Empty string resets to the built-in default.
	empty := ""
	got3, err := s.UpdateSettings(ctx, model.SettingsPatch{EnrichmentPrompt: &empty})
	if err != nil {
		t.Fatalf("UpdateSettings reset: %v", err)
	}
	if got3.EnrichmentPrompt != "" {
		t.Errorf("EnrichmentPrompt after reset: got %q, want empty", got3.EnrichmentPrompt)
	}
}

func TestUpdateSettings_NormalizePrompt(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// Default is empty (use built-in template).
	got, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings: %v", err)
	}
	if got.NormalizePrompt != "" {
		t.Errorf("default NormalizePrompt: got %q, want empty", got.NormalizePrompt)
	}

	prompt := "Strip nav and chrome for {{target_language}} learners"
	got, err = s.UpdateSettings(ctx, model.SettingsPatch{NormalizePrompt: &prompt})
	if err != nil {
		t.Fatalf("UpdateSettings: %v", err)
	}
	if got.NormalizePrompt != prompt {
		t.Errorf("NormalizePrompt after update: got %q, want %q", got.NormalizePrompt, prompt)
	}

	// Confirm persistence via GetSettings.
	got2, err := s.GetSettings(ctx)
	if err != nil {
		t.Fatalf("GetSettings after update: %v", err)
	}
	if got2.NormalizePrompt != prompt {
		t.Errorf("NormalizePrompt after reload: got %q, want %q", got2.NormalizePrompt, prompt)
	}

	// Empty string resets to the built-in default.
	empty := ""
	got3, err := s.UpdateSettings(ctx, model.SettingsPatch{NormalizePrompt: &empty})
	if err != nil {
		t.Fatalf("UpdateSettings reset: %v", err)
	}
	if got3.NormalizePrompt != "" {
		t.Errorf("NormalizePrompt after reset: got %q, want empty", got3.NormalizePrompt)
	}
}

// ── Articles ──────────────────────────────────────────────────────────────────

func TestCreateArticle_And_GetByHash(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/article1")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	got, err := s.GetArticleByHash(ctx, a.URLHash)
	if err != nil {
		t.Fatalf("GetArticleByHash: %v", err)
	}
	if got.ID != a.ID {
		t.Errorf("ID mismatch: got %q, want %q", got.ID, a.ID)
	}
	if got.Title != a.Title {
		t.Errorf("Title mismatch: got %q, want %q", got.Title, a.Title)
	}
	if len(got.Tokens) != 1 {
		t.Errorf("Tokens: got %d, want 1", len(got.Tokens))
	}
}

func TestCreateArticle_Dedup(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/dup")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle first: %v", err)
	}

	// Second insert with same url_hash must return ErrDuplicate.
	a2 := makeArticle("https://example.com/dup")
	a2.ID = store.NewID() // different ID
	err := s.CreateArticle(ctx, a2)
	if err == nil {
		t.Fatal("expected ErrDuplicate, got nil")
	}
	if !isErr(err, ports.ErrDuplicate) {
		t.Errorf("expected ErrDuplicate, got %v", err)
	}
}

func TestGetArticleByHash_NotFound(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	_, err := s.GetArticleByHash(ctx, "nonexistent-hash")
	if !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound, got %v", err)
	}
}

func TestGetArticle_NotFound(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	_, err := s.GetArticle(ctx, "nonexistent-id")
	if !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound, got %v", err)
	}
}

func TestListArticleMeta_AllAndSince(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	base := time.Now().UTC().Truncate(time.Second)

	a1 := makeArticle("https://example.com/a1")
	a1.UpdatedAt = base.Add(-2 * time.Second)
	a2 := makeArticle("https://example.com/a2")
	a2.UpdatedAt = base.Add(2 * time.Second)

	for _, a := range []*model.Article{a1, a2} {
		if err := s.CreateArticle(ctx, a); err != nil {
			t.Fatalf("CreateArticle %s: %v", a.ID, err)
		}
	}

	// Full list.
	all, err := s.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta all: %v", err)
	}
	if len(all) != 2 {
		t.Errorf("expected 2 articles, got %d", len(all))
	}

	// Since cursor — should only return a2 (updated_at > base).
	since, err := s.ListArticleMeta(ctx, base)
	if err != nil {
		t.Fatalf("ListArticleMeta since: %v", err)
	}
	if len(since) != 1 {
		t.Errorf("expected 1 article since cursor, got %d", len(since))
	}
	if since[0].ID != a2.ID {
		t.Errorf("expected a2, got %q", since[0].ID)
	}
}

// ── Enrichment roundtrip ──────────────────────────────────────────────────────

func TestEnrichmentRoundtrip(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/enrich")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	enrichment := model.Enrichment{
		DifficultWords: []model.DifficultWord{
			{TokenIndex: 0, Lemma: "hello", Translation: "привет", CEFRLevel: model.CEFRA2},
		},
		Phrases: []model.Phrase{
			{StartIndex: 0, EndIndex: 0, Type: model.PhraseTypeIdiom, Translation: "test"},
		},
		Sentences: []model.Sentence{
			{StartIndex: 0, EndIndex: 0, Translation: "Привет мир"},
		},
		Glossary: []model.GlossaryItem{
			{Term: "Hello", Definition: "A greeting"},
		},
	}
	enrichedAt := time.Now().UTC().Truncate(time.Second)
	if err := s.SaveEnrichment(ctx, a.ID, enrichment, enrichedAt, ""); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}

	// Verify via GetArticlePayload.
	payload, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.Status != model.StatusEnriched {
		t.Errorf("status: got %q, want %q", payload.Status, model.StatusEnriched)
	}
	if payload.Enrichment == nil {
		t.Fatal("enrichment is nil")
	}
	if len(payload.Enrichment.DifficultWords) != 1 {
		t.Errorf("difficult_words: got %d, want 1", len(payload.Enrichment.DifficultWords))
	}
	if payload.Enrichment.DifficultWords[0].Translation != "привет" {
		t.Errorf("translation: got %q, want %q", payload.Enrichment.DifficultWords[0].Translation, "привет")
	}
	if len(payload.Enrichment.Phrases) != 1 {
		t.Errorf("phrases: got %d, want 1", len(payload.Enrichment.Phrases))
	}
	if len(payload.Enrichment.Sentences) != 1 {
		t.Errorf("sentences: got %d, want 1", len(payload.Enrichment.Sentences))
	}
	if len(payload.Enrichment.Glossary) != 1 {
		t.Errorf("glossary: got %d, want 1", len(payload.Enrichment.Glossary))
	}

	// The single token [0,0] is covered by the sentence [0,0], so coverage is
	// full both on the payload and on the library metadata projection.
	if payload.EnrichmentCoverage != 1.0 {
		t.Errorf("payload coverage: got %v, want 1.0", payload.EnrichmentCoverage)
	}
	metas, err := s.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 1 || metas[0].EnrichmentCoverage != 1.0 {
		t.Errorf("meta coverage: got %+v, want one row at 1.0", metas)
	}

	// Verify enriched_at via GetArticle.
	got, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle after enrichment: %v", err)
	}
	if !got.EnrichedAt.Equal(enrichedAt) {
		t.Errorf("enriched_at: got %v, want %v", got.EnrichedAt, enrichedAt)
	}
}

// TestSaveEnrichment_RecordsLLMModel verifies that the model name passed to
// SaveEnrichment is persisted and surfaced on both the payload and the library
// metadata projection — and that a later no-op save with an empty model keeps
// the recorded value rather than erasing it (the resume case).
func TestSaveEnrichment_RecordsLLMModel(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/model")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	if err := s.SaveEnrichment(ctx, a.ID, model.Enrichment{}, time.Now().UTC(), "gpt-4o-mini"); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}

	payload, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.LLMModel != "gpt-4o-mini" {
		t.Errorf("payload llm_model: got %q, want %q", payload.LLMModel, "gpt-4o-mini")
	}

	metas, err := s.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 1 || metas[0].LLMModel != "gpt-4o-mini" {
		t.Errorf("meta llm_model: got %+v, want one row with gpt-4o-mini", metas)
	}

	// A subsequent save with an empty model (e.g. a resume that re-flips the
	// already-covered article) must not erase the recorded model.
	if err := s.SaveEnrichment(ctx, a.ID, model.Enrichment{}, time.Now().UTC(), ""); err != nil {
		t.Fatalf("SaveEnrichment (resume): %v", err)
	}
	payload, err = s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload after resume: %v", err)
	}
	if payload.LLMModel != "gpt-4o-mini" {
		t.Errorf("llm_model after empty save: got %q, want %q", payload.LLMModel, "gpt-4o-mini")
	}
}

// TestSaveEnrichment_PartialCoverage verifies that the sentence-coverage signal
// reflects a lazy/truncated LLM response: when the sentences only span the first
// half of the tokens, coverage is the covered fraction, not 1.0.
func TestSaveEnrichment_PartialCoverage(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/partial")
	// Four tokens; only the first two are covered by a sentence.
	a.Tokens = []model.Token{
		{Index: 0, Text: "a", Start: 0, End: 1},
		{Index: 1, Text: "b", Start: 1, End: 2},
		{Index: 2, Text: "c", Start: 2, End: 3},
		{Index: 3, Text: "d", Start: 3, End: 4},
	}
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	enrichment := model.Enrichment{
		Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 1, Translation: "ab"}},
	}
	if err := s.SaveEnrichment(ctx, a.ID, enrichment, time.Now().UTC(), ""); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}

	payload, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.EnrichmentCoverage != 0.5 {
		t.Errorf("coverage: got %v, want 0.5", payload.EnrichmentCoverage)
	}
}

// TestSaveEnrichment_CoverageEdgeCases exercises the clamping and de-duplication
// logic of the coverage computation through the public SaveEnrichment path: the
// LLM emits out-of-range, overlapping, or inverted token ranges, and the signal
// must stay in [0,1] and count each token at most once. All articles have four
// tokens.
func TestSaveEnrichment_CoverageEdgeCases(t *testing.T) {
	cases := []struct {
		name      string
		sentences []model.Sentence
		want      float64
	}{
		{"no sentences", nil, 0},
		{"out-of-range clamps to full", []model.Sentence{{StartIndex: -5, EndIndex: 100}}, 1.0},
		{"negative start clamps", []model.Sentence{{StartIndex: -2, EndIndex: 1}}, 0.5},
		{"end overflow clamps", []model.Sentence{{StartIndex: 2, EndIndex: 99}}, 0.5},
		{"overlap counted once", []model.Sentence{{StartIndex: 0, EndIndex: 1}, {StartIndex: 1, EndIndex: 2}}, 0.75},
		{"inverted range ignored", []model.Sentence{{StartIndex: 3, EndIndex: 1}}, 0},
	}

	for i, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			s := openStore(t)
			ctx := context.Background()

			a := makeArticle(fmt.Sprintf("https://example.com/edge-%d", i))
			a.Tokens = []model.Token{
				{Index: 0, Text: "a", Start: 0, End: 1},
				{Index: 1, Text: "b", Start: 1, End: 2},
				{Index: 2, Text: "c", Start: 2, End: 3},
				{Index: 3, Text: "d", Start: 3, End: 4},
			}
			if err := s.CreateArticle(ctx, a); err != nil {
				t.Fatalf("CreateArticle: %v", err)
			}

			if err := s.SaveEnrichment(ctx, a.ID, model.Enrichment{Sentences: tc.sentences}, time.Now().UTC(), ""); err != nil {
				t.Fatalf("SaveEnrichment: %v", err)
			}

			payload, err := s.GetArticlePayload(ctx, a.ID)
			if err != nil {
				t.Fatalf("GetArticlePayload: %v", err)
			}
			if payload.EnrichmentCoverage != tc.want {
				t.Errorf("coverage: got %v, want %v", payload.EnrichmentCoverage, tc.want)
			}
		})
	}
}

// ── LWW Progress ─────────────────────────────────────────────────────────────

func TestUpsertProgress_LWW(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/progress")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	base := time.Now().UTC().Truncate(time.Second)

	// Initial insert.
	p1 := model.Progress{ArticleID: a.ID, Position: 100, IsRead: false, UpdatedAt: base}
	applied, err := s.UpsertProgress(ctx, p1)
	if err != nil {
		t.Fatalf("UpsertProgress initial: %v", err)
	}
	if !applied {
		t.Error("initial insert should be applied")
	}

	// Newer record — should win.
	p2 := model.Progress{ArticleID: a.ID, Position: 200, IsRead: true, UpdatedAt: base.Add(time.Second)}
	applied, err = s.UpsertProgress(ctx, p2)
	if err != nil {
		t.Fatalf("UpsertProgress newer: %v", err)
	}
	if !applied {
		t.Error("newer record should be applied")
	}

	// Older record — must be rejected.
	p3 := model.Progress{ArticleID: a.ID, Position: 50, IsRead: false, UpdatedAt: base.Add(-time.Second)}
	applied, err = s.UpsertProgress(ctx, p3)
	if err != nil {
		t.Fatalf("UpsertProgress older: %v", err)
	}
	if applied {
		t.Error("older record should NOT be applied")
	}

	// Equal timestamp — must be rejected (not strictly after).
	p4 := model.Progress{ArticleID: a.ID, Position: 300, IsRead: false, UpdatedAt: base.Add(time.Second)}
	applied, err = s.UpsertProgress(ctx, p4)
	if err != nil {
		t.Fatalf("UpsertProgress equal: %v", err)
	}
	if applied {
		t.Error("equal-timestamp record should NOT be applied")
	}

	// Confirm that the stored value is p2.
	progs, err := s.ListProgress(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListProgress: %v", err)
	}
	if len(progs) != 1 {
		t.Fatalf("expected 1 progress, got %d", len(progs))
	}
	if progs[0].Position != 200 {
		t.Errorf("position: got %d, want 200", progs[0].Position)
	}
	if !progs[0].IsRead {
		t.Error("is_read should be true")
	}
}

func TestUpsertProgressReadBoundary(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()
	article := makeArticle("https://example.com/read-boundary")
	if err := s.CreateArticle(ctx, article); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	base := time.Now().UTC().Truncate(time.Second)
	cleared, start, measured := int32(-1), int32(0), int32(42)
	for _, tc := range []struct {
		name     string
		offset   *int32
		position int
		second   int
		applied  bool
		want     *int32
	}{
		{"absent", nil, 10, 0, true, nil},
		{"measured at byte zero", &start, 15, 1, true, &start},
		{"measured at another byte", &measured, 20, 2, true, &measured},
		{"position-only write", nil, 30, 3, true, &measured},
		{"stale reset", &cleared, 0, 2, false, &measured},
		{"reset by position", nil, 0, 4, true, &cleared},
		{"explicit measurement after reset", &measured, 5, 5, true, &measured},
		{"explicit reset", &cleared, 0, 6, true, &cleared},
		{"stale measurement", &measured, 20, 5, false, &cleared},
	} {
		t.Run(tc.name, func(t *testing.T) {
			applied, err := s.UpsertProgress(ctx, model.Progress{
				ArticleID:    article.ID,
				Position:     tc.position,
				UpdatedAt:    base.Add(time.Duration(tc.second) * time.Second),
				ReadBoundary: tc.offset,
			})
			if err != nil || applied != tc.applied {
				t.Fatalf("UpsertProgress = %t, %v, want %t, nil", applied, err, tc.applied)
			}
			progress, err := s.ListProgress(ctx, base)
			if err != nil || len(progress) != 1 {
				t.Fatalf("ListProgress = %+v, %v, want one record", progress, err)
			}
			got := progress[0].ReadBoundary
			if tc.want == nil {
				if got != nil {
					t.Fatalf("read_boundary = %d, want absent", *got)
				}
				return
			}
			if got == nil {
				t.Fatalf("read_boundary is absent, want %d", *tc.want)
			}
			if *got != *tc.want {
				t.Fatalf("read_boundary = %d, want %d", *got, *tc.want)
			}
		})
	}
}

func TestUpsertProgressRejectsDelayedReadBoundaryAfterSameSecondReset(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()
	article := makeArticle("https://example.com/read-boundary-same-second")
	if err := s.CreateArticle(ctx, article); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	second := time.Now().UTC().Truncate(time.Second)
	cleared, measured := int32(-1), int32(42)
	resetAt := second.Add(200 * time.Millisecond)
	reset := model.Progress{ArticleID: article.ID, UpdatedAt: resetAt, ReadBoundary: &cleared}
	if applied, err := s.UpsertProgress(ctx, reset); err != nil || !applied {
		t.Fatalf("reset: applied=%t, err=%v", applied, err)
	}
	delayed := model.Progress{
		ArticleID:    article.ID,
		Position:     12,
		UpdatedAt:    second.Add(100 * time.Millisecond),
		ReadBoundary: &measured,
	}
	if applied, err := s.UpsertProgress(ctx, delayed); err != nil || applied {
		t.Fatalf("delayed progress: applied=%t, err=%v", applied, err)
	}

	// Config deltas overlap the full cursor second, including earlier fractions.
	progress, err := s.ListProgress(ctx, second.Add(900*time.Millisecond))
	if err != nil || len(progress) != 1 {
		t.Fatalf("ListProgress = %+v, %v, want one record", progress, err)
	}
	got := progress[0]
	if got.Position != 0 || got.ReadBoundary == nil || *got.ReadBoundary != cleared || !got.UpdatedAt.Equal(resetAt) {
		t.Fatalf("ListProgress = %+v, want reset at %s", got, resetAt)
	}
}

// ── Since cursor for ListProgress ─────────────────────────────────────────────

func TestListProgress_Since(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	base := time.Now().UTC().Truncate(time.Second)

	a1 := makeArticle("https://example.com/p1")
	a1.UpdatedAt = base
	a2 := makeArticle("https://example.com/p2")
	a2.UpdatedAt = base
	for _, a := range []*model.Article{a1, a2} {
		if err := s.CreateArticle(ctx, a); err != nil {
			t.Fatalf("CreateArticle: %v", err)
		}
	}

	old := model.Progress{ArticleID: a1.ID, Position: 10, UpdatedAt: base.Add(-time.Second)}
	new := model.Progress{ArticleID: a2.ID, Position: 20, UpdatedAt: base.Add(time.Second)}
	for _, p := range []model.Progress{old, new} {
		if _, err := s.UpsertProgress(ctx, p); err != nil {
			t.Fatalf("UpsertProgress: %v", err)
		}
	}

	// Since base: only the newer record (base+1s > base).
	result, err := s.ListProgress(ctx, base)
	if err != nil {
		t.Fatalf("ListProgress since: %v", err)
	}
	if len(result) != 1 {
		t.Errorf("expected 1 progress since cursor, got %d", len(result))
	}
	if len(result) == 1 && result[0].ArticleID != a2.ID {
		t.Errorf("expected a2 progress, got %q", result[0].ArticleID)
	}
}

// ── Delete cascade ────────────────────────────────────────────────────────────

func TestDeleteArticle_Cascade(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/cascade")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	// Insert enrichment.
	if err := s.SaveEnrichment(ctx, a.ID, model.Enrichment{}, time.Now().UTC(), ""); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}

	// Insert progress.
	p := model.Progress{ArticleID: a.ID, Position: 1, UpdatedAt: time.Now().UTC().Truncate(time.Second)}
	if _, err := s.UpsertProgress(ctx, p); err != nil {
		t.Fatalf("UpsertProgress: %v", err)
	}

	// Insert folded comment branches.
	fold := model.ThreadCollapse{ArticleID: a.ID, Collapsed: []int{3, 17}, UpdatedAt: time.Now().UTC().Truncate(time.Second)}
	if _, err := s.UpsertThreadCollapse(ctx, fold); err != nil {
		t.Fatalf("UpsertThreadCollapse: %v", err)
	}

	// Delete article.
	if err := s.DeleteArticle(ctx, a.ID); err != nil {
		t.Fatalf("DeleteArticle: %v", err)
	}

	// Article should be gone.
	if _, err := s.GetArticle(ctx, a.ID); !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound after delete, got %v", err)
	}

	// Progress should be gone due to FK cascade.
	progs, err := s.ListProgress(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListProgress after delete: %v", err)
	}
	if len(progs) != 0 {
		t.Errorf("expected 0 progress after delete, got %d", len(progs))
	}

	// So should the folded comment branches: deleting an article must not leave
	// reading state behind for an id nothing can reach any more.
	folds, err := s.ListThreadCollapse(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListThreadCollapse after delete: %v", err)
	}
	if len(folds) != 0 {
		t.Errorf("expected 0 collapsed-branch rows after delete, got %d", len(folds))
	}

	// Payload should be gone.
	if _, err := s.GetArticlePayload(ctx, a.ID); !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound for payload after delete, got %v", err)
	}
}

func TestDeleteArticle_NotFound(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	err := s.DeleteArticle(ctx, "no-such-id")
	if !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound, got %v", err)
	}
}

// TestSaveEnrichment_ArticleMissing verifies that saving an enrichment for an
// article that does not exist surfaces ErrNotFound (the FOREIGN KEY violation
// is mapped), rather than a raw constraint error. This is the TOCTOU race where
// an article is deleted while its enrichment is in flight.
func TestSaveEnrichment_ArticleMissing(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// Never-existed article.
	err := s.SaveEnrichment(ctx, "no-such-id", model.Enrichment{}, time.Now().UTC(), "")
	if !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound for missing article, got %v", err)
	}

	// Article that existed, then was deleted before the enrichment save.
	a := makeArticle("https://example.com/deleted-mid-enrich")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	if err := s.DeleteArticle(ctx, a.ID); err != nil {
		t.Fatalf("DeleteArticle: %v", err)
	}
	if err := s.SaveEnrichment(ctx, a.ID, model.Enrichment{}, time.Now().UTC(), ""); !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound after delete, got %v", err)
	}
}

// ── RetryArticle ────────────────────────────────────────────────────────────

func TestRetryArticle(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/retry")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	// Enrich it first, then mark the enrichment stage failed.
	if err := s.SaveEnrichment(ctx, a.ID, model.Enrichment{}, time.Now().UTC(), ""); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}
	if err := s.SetStatus(ctx, a.ID, model.StatusEnrichFailed, "timeout"); err != nil {
		t.Fatalf("SetStatus: %v", err)
	}

	// Retry: an enrich_failed article goes back to fetched (re-enrich only).
	if err := s.RetryArticle(ctx, a.ID); err != nil {
		t.Fatalf("RetryArticle: %v", err)
	}

	got, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle after retry: %v", err)
	}
	if got.Status != model.StatusFetched {
		t.Errorf("status: got %q, want %q", got.Status, model.StatusFetched)
	}
	if got.Error != "" {
		t.Errorf("error should be cleared, got %q", got.Error)
	}
	if !got.EnrichedAt.IsZero() {
		t.Errorf("enriched_at should be zero after retry, got %v", got.EnrichedAt)
	}
}

func TestSetFailedAndGetArticleRaw(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/raw")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	const raw = `{"sentences": [ {"start_index": 0, "end_` // truncated JSON
	if err := s.SetFailed(ctx, a.ID, model.StatusEnrichFailed, "llm: unmarshal enrichment content: unexpected end of JSON input", raw); err != nil {
		t.Fatalf("SetFailed: %v", err)
	}

	got, err := s.GetArticleRaw(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticleRaw: %v", err)
	}
	if got.Status != model.StatusEnrichFailed {
		t.Errorf("status: got %q, want %q", got.Status, model.StatusEnrichFailed)
	}
	if got.Raw != raw {
		t.Errorf("raw: got %q, want %q", got.Raw, raw)
	}
	if got.Error == "" {
		t.Error("expected error message to be stored")
	}

	// A plain status flip (fresh attempt) clears the captured raw response.
	if err := s.SetStatus(ctx, a.ID, model.StatusEnriching, ""); err != nil {
		t.Fatalf("SetStatus: %v", err)
	}
	cleared, err := s.GetArticleRaw(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticleRaw after SetStatus: %v", err)
	}
	if cleared.Raw != "" {
		t.Errorf("raw should be cleared by SetStatus, got %q", cleared.Raw)
	}
}

func TestGetArticleRaw_NotFound(t *testing.T) {
	s := openStore(t)
	if _, err := s.GetArticleRaw(context.Background(), "no-such-id"); !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound, got %v", err)
	}
}

func TestRetryArticle_ClearsRawResponse(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/raw-retry")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	if err := s.SetFailed(ctx, a.ID, model.StatusEnrichFailed, "boom", "RAW"); err != nil {
		t.Fatalf("SetFailed: %v", err)
	}
	if err := s.RetryArticle(ctx, a.ID); err != nil {
		t.Fatalf("RetryArticle: %v", err)
	}
	got, err := s.GetArticleRaw(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticleRaw: %v", err)
	}
	if got.Raw != "" {
		t.Errorf("raw should be cleared after retry, got %q", got.Raw)
	}
}

// A fetch_failed article that never got its content restarts from the fetch
// stage.
func TestRetryArticle_FetchFailedWithoutContentGoesToQueued(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/retry-fetch")
	a.OriginalText = ""
	a.Tokens = nil
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	if err := s.SetStatus(ctx, a.ID, model.StatusFetchFailed, "blocked"); err != nil {
		t.Fatalf("SetStatus: %v", err)
	}

	if err := s.RetryArticle(ctx, a.ID); err != nil {
		t.Fatalf("RetryArticle: %v", err)
	}

	got, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	if got.Status != model.StatusQueued {
		t.Errorf("status: got %q, want %q", got.Status, model.StatusQueued)
	}
}

// An article whose content is already stored must never be re-downloaded: the
// retry resumes at the enrich stage even when the fetch stage is the one that
// failed.
func TestRetryArticle_WithContentSkipsFetch(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/retry-keeps-content")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	if err := s.SetStatus(ctx, a.ID, model.StatusFetchFailed, "boom"); err != nil {
		t.Fatalf("SetStatus: %v", err)
	}

	if err := s.RetryArticle(ctx, a.ID); err != nil {
		t.Fatalf("RetryArticle: %v", err)
	}

	got, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	if got.Status != model.StatusFetched {
		t.Errorf("status: got %q, want %q", got.Status, model.StatusFetched)
	}
	if got.OriginalText != a.OriginalText {
		t.Errorf("content: got %q, want %q", got.OriginalText, a.OriginalText)
	}
}

// ── RequeueForVersion ─────────────────────────────────────────────────────

func TestRequeueForVersion_KeepsContentAndClearsEnrichment(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/requeue")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	enr := model.Enrichment{Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 0, Translation: "Привет"}}}
	if err := s.SaveEnrichment(ctx, a.ID, enr, time.Now().UTC(), "gpt-test"); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}

	status, err := s.RequeueForVersion(ctx, a.ID, 7)
	if err != nil {
		t.Fatalf("RequeueForVersion: %v", err)
	}
	if status != model.StatusFetched {
		t.Errorf("status: got %q, want %q", status, model.StatusFetched)
	}

	got, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	if got.Status != model.StatusFetched {
		t.Errorf("stored status: got %q, want %q", got.Status, model.StatusFetched)
	}
	if got.EnrichmentVersion != 7 {
		t.Errorf("enrichment_version: got %d, want 7", got.EnrichmentVersion)
	}
	if got.OriginalText != a.OriginalText {
		t.Errorf("content: got %q, want %q", got.OriginalText, a.OriginalText)
	}

	payload, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.Enrichment != nil {
		t.Errorf("enrichment: got %+v, want nil", payload.Enrichment)
	}
}

func TestRequeueForVersion_WithoutContentGoesToQueued(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/requeue-empty")
	a.OriginalText = ""
	a.Tokens = nil
	a.Status = model.StatusFetchFailed
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	status, err := s.RequeueForVersion(ctx, a.ID, 3)
	if err != nil {
		t.Fatalf("RequeueForVersion: %v", err)
	}
	if status != model.StatusQueued {
		t.Errorf("status: got %q, want %q", status, model.StatusQueued)
	}
}

func TestRequeueForVersion_NotFound(t *testing.T) {
	s := openStore(t)

	if _, err := s.RequeueForVersion(context.Background(), "no-such-id", 2); !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound, got %v", err)
	}
}

func TestRetryArticle_NotFound(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	err := s.RetryArticle(ctx, "no-such-id")
	if !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound, got %v", err)
	}
}

// ── ReEnrich ──────────────────────────────────────────────────────────────

func TestReEnrich_FullClearsEnrichmentAndCoverage(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/reenrich-full")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	enrichment := model.Enrichment{
		Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 0, Translation: "Hi"}},
	}
	if err := s.SaveEnrichment(ctx, a.ID, enrichment, time.Now().UTC(), ""); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}

	// Verify coverage is non-zero before re-enrich.
	before, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload before ReEnrich: %v", err)
	}
	if before.EnrichmentCoverage == 0 {
		t.Fatal("expected non-zero coverage before re-enrich")
	}

	if err := s.ReEnrich(ctx, a.ID, model.ReEnrichModeFull); err != nil {
		t.Fatalf("ReEnrich: %v", err)
	}

	gotArticle, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle after ReEnrich: %v", err)
	}
	if gotArticle.Status != model.StatusFetched {
		t.Errorf("status: got %q, want %q", gotArticle.Status, model.StatusFetched)
	}

	payload, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload after ReEnrich: %v", err)
	}
	if payload.EnrichmentCoverage != 0 {
		t.Errorf("enrichment_coverage: got %v, want 0", payload.EnrichmentCoverage)
	}
	if payload.Enrichment != nil {
		t.Errorf("enrichment blob should be nil after full re-enrich, got %+v", payload.Enrichment)
	}
}

func TestReEnrich_TopupPreservesEnrichment(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/reenrich-topup")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	enrichment := model.Enrichment{
		Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 0, Translation: "Hi"}},
	}
	if err := s.SaveEnrichment(ctx, a.ID, enrichment, time.Now().UTC(), ""); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}

	if err := s.ReEnrich(ctx, a.ID, model.ReEnrichModeTopup); err != nil {
		t.Fatalf("ReEnrich: %v", err)
	}

	got, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle after topup: %v", err)
	}
	if got.Status != model.StatusTopupQueued {
		t.Errorf("status: got %q, want %q", got.Status, model.StatusTopupQueued)
	}

	payload, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload after topup: %v", err)
	}
	if payload.Enrichment == nil {
		t.Error("enrichment blob should be preserved for topup")
	}
}

func TestReEnrich_NotFound(t *testing.T) {
	s := openStore(t)
	err := s.ReEnrich(context.Background(), "no-such-id", model.ReEnrichModeFull)
	if !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound, got %v", err)
	}
}

// ── SetPinned ──────────────────────────────────────────────────────────────

func TestSetPinned(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/pin")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	// Fresh articles default to unpinned.
	got, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	if got.Pinned {
		t.Fatalf("new article should be unpinned")
	}

	// Pin it.
	if err := s.SetPinned(ctx, a.ID, true); err != nil {
		t.Fatalf("SetPinned(true): %v", err)
	}
	got, err = s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle after pin: %v", err)
	}
	if !got.Pinned {
		t.Errorf("article should be pinned after SetPinned(true)")
	}

	// The pinned flag also surfaces in the library projection.
	metas, err := s.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 1 || !metas[0].Pinned {
		t.Errorf("ListArticleMeta should report pinned=true, got %+v", metas)
	}

	// Unpin it.
	if err := s.SetPinned(ctx, a.ID, false); err != nil {
		t.Fatalf("SetPinned(false): %v", err)
	}
	got, err = s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle after unpin: %v", err)
	}
	if got.Pinned {
		t.Errorf("article should be unpinned after SetPinned(false)")
	}
}

func TestSetPinned_BumpsUpdatedAtForDeltaSync(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/pin-delta")
	// Backdate updated_at so the pin write produces a strictly newer timestamp,
	// proving the change rides a delta sync keyed on updated_at.
	a.UpdatedAt = time.Now().UTC().Add(-time.Hour).Truncate(time.Second)
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	since := a.UpdatedAt
	if err := s.SetPinned(ctx, a.ID, true); err != nil {
		t.Fatalf("SetPinned: %v", err)
	}

	// A delta list from the pre-pin cursor must include the just-pinned article.
	metas, err := s.ListArticleMeta(ctx, since)
	if err != nil {
		t.Fatalf("ListArticleMeta(since): %v", err)
	}
	if len(metas) != 1 || metas[0].ID != a.ID || !metas[0].Pinned {
		t.Errorf("delta sync should carry the pin change, got %+v", metas)
	}
}

func TestSetPinned_NotFound(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	if err := s.SetPinned(ctx, "no-such-id", true); !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound, got %v", err)
	}
}

// ── ListWork ───────────────────────────────────────────────────────────────

func TestListWork(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	for i := 0; i < 5; i++ {
		a := makeArticle(fmt.Sprintf("https://example.com/p%d", i))
		if err := s.CreateArticle(ctx, a); err != nil {
			t.Fatalf("CreateArticle %d: %v", i, err)
		}
	}

	// Enrich one of them — it leaves the work set.
	all, _ := s.ListArticleMeta(ctx, time.Time{})
	if err := s.SaveEnrichment(ctx, all[0].ID, model.Enrichment{}, time.Now().UTC(), ""); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}

	work, err := s.ListWork(ctx, 10)
	if err != nil {
		t.Fatalf("ListWork: %v", err)
	}
	if len(work) != 4 {
		t.Errorf("expected 4 awaiting work, got %d", len(work))
	}

	// Limit works.
	limited, err := s.ListWork(ctx, 2)
	if err != nil {
		t.Fatalf("ListWork limited: %v", err)
	}
	if len(limited) != 2 {
		t.Errorf("expected 2 with limit 2, got %d", len(limited))
	}
}

// ── SaveContent ──────────────────────────────────────────────────────────────

func TestSaveContent(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// A queued article with no content yet.
	a := makeArticle("https://example.com/savecontent")
	a.Status = model.StatusQueued
	a.OriginalText = ""
	a.Tokens = nil
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	upd := ports.ContentUpdate{
		SourceURL:    "https://example.com/canonical",
		Title:        "Fetched Title",
		Author:       "Fetched Author",
		SourceDomain: "example.com",
		Lang:         "en",
		Text:         "Hello world",
		Tokens:       []model.Token{{Index: 0, Text: "Hello", Start: 0, End: 5}},
	}
	if err := s.SaveContent(ctx, a.ID, upd); err != nil {
		t.Fatalf("SaveContent: %v", err)
	}

	got, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	if got.Status != model.StatusFetched {
		t.Errorf("status: got %q, want %q", got.Status, model.StatusFetched)
	}
	if got.Title != upd.Title || got.OriginalText != upd.Text || len(got.Tokens) != 1 {
		t.Errorf("content not saved: %+v", got)
	}
}

// TestSaveContentStampsSourceTypeAndFormat covers the comment-thread path: the
// fetch stage classifies what it stored, and both the library (icon + filter)
// and the reader (Markdown rendering) read that classification back.
func TestSaveContentStampsSourceTypeAndFormat(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	cases := []struct {
		name           string
		update         ports.ContentUpdate
		wantSourceType string
		wantFormat     string
	}{
		{
			name: "a comment thread is stored as markdown",
			update: ports.ContentUpdate{
				Text:          "## alice\n\nA comment.",
				SourceType:    model.SourceTypeComments,
				ContentFormat: model.ContentFormatMarkdown,
			},
			wantSourceType: model.SourceTypeComments,
			wantFormat:     model.ContentFormatMarkdown,
		},
		{
			name:           "an unclassified update keeps the plain article defaults",
			update:         ports.ContentUpdate{Text: "Ordinary prose."},
			wantSourceType: model.SourceTypeArticle,
			wantFormat:     model.ContentFormatPlain,
		},
	}

	for i, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			a := makeArticle(fmt.Sprintf("https://example.com/kind-%d", i))
			a.Status = model.StatusQueued
			if err := s.CreateArticle(ctx, a); err != nil {
				t.Fatalf("CreateArticle: %v", err)
			}
			if err := s.SaveContent(ctx, a.ID, tc.update); err != nil {
				t.Fatalf("SaveContent: %v", err)
			}

			got, err := s.GetArticle(ctx, a.ID)
			if err != nil {
				t.Fatalf("GetArticle: %v", err)
			}
			if got.SourceType != tc.wantSourceType {
				t.Errorf("source type: got %q, want %q", got.SourceType, tc.wantSourceType)
			}
			if got.ContentFormat != tc.wantFormat {
				t.Errorf("content format: got %q, want %q", got.ContentFormat, tc.wantFormat)
			}

			metas, err := s.ListArticleMeta(ctx, time.Time{})
			if err != nil {
				t.Fatalf("ListArticleMeta: %v", err)
			}
			var found bool
			for _, m := range metas {
				if m.ID != a.ID {
					continue
				}
				found = true
				if m.SourceType != tc.wantSourceType {
					t.Errorf("meta source type: got %q, want %q", m.SourceType, tc.wantSourceType)
				}
			}
			if !found {
				t.Fatalf("article %s missing from the library listing", a.ID)
			}
		})
	}
}

func TestSaveContent_NotFound(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	err := s.SaveContent(ctx, "no-such-id", ports.ContentUpdate{})
	if !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound, got %v", err)
	}
}

// ── Article import ────────────────────────────────────────────────────────────

// makeImport builds a pre-enriched import for a small two-token article. The
// token offsets index importText.
const importText = "Hello world"

func makeImport(hash string) ports.ArticleImport {
	enrichedAt := time.Date(2026, 2, 3, 4, 5, 6, 0, time.UTC)
	return ports.ArticleImport{
		Article: model.Article{
			URLHash:           hash,
			SourceURL:         "https://example.com/imported",
			Title:             "Imported",
			Author:            "Ann",
			SourceDomain:      "example.com",
			Lang:              "en",
			OriginalText:      importText,
			Tokens:            []model.Token{{Index: 0, Text: "Hello", Start: 0, End: 5}, {Index: 1, Text: "world", Start: 6, End: 11}},
			Summary:           "An imported summary.",
			ContentFormat:     model.ContentFormatPlain,
			SourceType:        model.SourceTypeArticle,
			EnrichmentVersion: 3,
			LLMModel:          "local-model",
			Pinned:            true,
			CreatedAt:         time.Date(2026, 2, 1, 0, 0, 0, 0, time.UTC),
			EnrichedAt:        enrichedAt,
			Status:            model.StatusEnriched,
		},
		Enrichment: &model.Enrichment{
			DifficultWords: []model.DifficultWord{{
				TokenIndex:  0,
				Lemma:       "hello",
				Translation: "privet",
				CEFRLevel:   model.CEFRA2,
			}},
			Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 1, Translation: "Privet mir"}},
		},
		EnrichmentCoverage: 1,
		LemmaVersion:       1,
	}
}

func TestImportArticle_CreatesEnrichedRow(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	imp := makeImport("hash-enriched")
	meta, created, err := s.ImportArticle(ctx, imp)
	if err != nil {
		t.Fatalf("ImportArticle: %v", err)
	}
	if !created {
		t.Fatal("created = false, want true")
	}
	if meta.ID == "" {
		t.Fatal("meta.ID is empty")
	}
	if meta.Status != model.StatusEnriched {
		t.Errorf("status = %q, want %q", meta.Status, model.StatusEnriched)
	}
	if meta.TokenCount != 2 {
		t.Errorf("token count = %d, want 2", meta.TokenCount)
	}
	if meta.Summary != imp.Article.Summary || meta.LLMModel != "local-model" {
		t.Errorf("summary/model = %q/%q", meta.Summary, meta.LLMModel)
	}
	if meta.EnrichmentVersion != imp.Article.EnrichmentVersion {
		t.Errorf("enrichment version = %d, want %d", meta.EnrichmentVersion, imp.Article.EnrichmentVersion)
	}
	if meta.EnrichmentCoverage != 1 {
		t.Errorf("coverage = %v, want 1", meta.EnrichmentCoverage)
	}
	if !meta.Pinned {
		t.Error("pinned = false, want true")
	}
	if !meta.CreatedAt.Equal(imp.Article.CreatedAt) {
		t.Errorf("created_at = %v, want %v", meta.CreatedAt, imp.Article.CreatedAt)
	}
	if !meta.EnrichedAt.Equal(imp.Article.EnrichedAt) {
		t.Errorf("enriched_at = %v, want %v", meta.EnrichedAt, imp.Article.EnrichedAt)
	}

	payload, err := s.GetArticlePayload(ctx, meta.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.OriginalText != importText || len(payload.Tokens) != 2 {
		t.Errorf("payload content = %q/%d tokens", payload.OriginalText, len(payload.Tokens))
	}
	if payload.Enrichment == nil || len(payload.Enrichment.Sentences) != 1 {
		t.Fatalf("payload enrichment = %+v, want one sentence", payload.Enrichment)
	}
	if payload.Summary != imp.Article.Summary {
		t.Errorf("payload summary = %q", payload.Summary)
	}

	// The imported tokens carry lemmas, so the row is stamped at the current
	// lemmatizer generation and the backfill leaves it alone.
	backfill, err := s.ListArticlesForLemmaBackfill(ctx, imp.LemmaVersion, 10)
	if err != nil {
		t.Fatalf("ListArticlesForLemmaBackfill: %v", err)
	}
	if len(backfill) != 0 {
		t.Errorf("backfill selected %d imported articles, want 0", len(backfill))
	}

	metas, err := s.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 1 {
		t.Errorf("library has %d articles, want 1", len(metas))
	}
}

func TestImportArticle_CreatesFetchedRowWithoutEnrichment(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	imp := makeImport("hash-fetched")
	imp.Enrichment = nil
	imp.Article.EnrichedAt = time.Time{}
	imp.Article.NeedsNormalization = true
	imp.LemmaVersion = 0

	meta, created, err := s.ImportArticle(ctx, imp)
	if err != nil {
		t.Fatalf("ImportArticle: %v", err)
	}
	if !created {
		t.Fatal("created = false, want true")
	}
	if meta.Status != model.StatusFetched {
		t.Errorf("status = %q, want %q", meta.Status, model.StatusFetched)
	}
	if !meta.EnrichedAt.IsZero() {
		t.Errorf("enriched_at = %v, want zero", meta.EnrichedAt)
	}
	if meta.EnrichmentCoverage != 0 {
		t.Errorf("coverage = %v, want 0", meta.EnrichmentCoverage)
	}
	stored, err := s.GetArticle(ctx, meta.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	if !stored.NeedsNormalization {
		t.Error("needs_normalization = false, want true")
	}

	payload, err := s.GetArticlePayload(ctx, meta.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.Enrichment != nil {
		t.Error("enrichment should be nil for a fetched import")
	}

	// Without lemmas the article stays eligible for the startup backfill.
	backfill, err := s.ListArticlesForLemmaBackfill(ctx, 1, 10)
	if err != nil {
		t.Fatalf("ListArticlesForLemmaBackfill: %v", err)
	}
	if len(backfill) != 1 {
		t.Errorf("backfill selected %d articles, want 1", len(backfill))
	}
}

func TestImportArticle_PromotesExistingUnenrichedRow(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	existing := makeArticle("https://example.com/queued")
	existing.Status = model.StatusQueued
	existing.OriginalText = ""
	existing.Tokens = nil
	existing.Pinned = true
	createdAt := time.Date(2026, 1, 5, 6, 7, 8, 0, time.UTC)
	existing.CreatedAt = createdAt
	existing.UpdatedAt = createdAt
	if err := s.CreateArticle(ctx, existing); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	imp := makeImport(existing.URLHash)
	imp.Article.Pinned = false

	meta, created, err := s.ImportArticle(ctx, imp)
	if err != nil {
		t.Fatalf("ImportArticle: %v", err)
	}
	if created {
		t.Error("created = true, want false for a promoted article")
	}
	if meta.ID != existing.ID {
		t.Errorf("id = %q, want the existing %q", meta.ID, existing.ID)
	}
	if meta.Status != model.StatusEnriched {
		t.Errorf("status = %q, want %q", meta.Status, model.StatusEnriched)
	}
	if !meta.CreatedAt.Equal(createdAt) {
		t.Errorf("created_at = %v, want the original %v", meta.CreatedAt, createdAt)
	}
	if !meta.Pinned {
		t.Error("pinned = false, want the existing user state preserved")
	}

	payload, err := s.GetArticlePayload(ctx, existing.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.OriginalText != importText || len(payload.Tokens) != 2 {
		t.Errorf("promoted content = %q/%d tokens", payload.OriginalText, len(payload.Tokens))
	}
	if payload.Enrichment == nil || len(payload.Enrichment.DifficultWords) != 1 {
		t.Fatalf("promoted enrichment = %+v", payload.Enrichment)
	}
	if payload.Summary != imp.Article.Summary {
		t.Errorf("promoted summary = %q", payload.Summary)
	}

	// Promotion updates the existing row instead of inserting a second one.
	metas, err := s.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 1 {
		t.Errorf("library has %d articles, want 1", len(metas))
	}
}

func TestImportArticle_IsIdempotentForEnrichedRows(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	first := makeImport("hash-idempotent")
	meta, created, err := s.ImportArticle(ctx, first)
	if err != nil {
		t.Fatalf("first ImportArticle: %v", err)
	}
	if !created {
		t.Fatal("first import created = false, want true")
	}

	second := makeImport("hash-idempotent")
	second.Article.Title = "Overwritten?"
	second.Article.Summary = "Overwritten summary."
	second.Enrichment.Sentences = nil
	second.EnrichmentCoverage = 0

	again, created, err := s.ImportArticle(ctx, second)
	if err != nil {
		t.Fatalf("second ImportArticle: %v", err)
	}
	if created {
		t.Error("second import created = true, want false")
	}
	if again.ID != meta.ID {
		t.Errorf("second id = %q, want %q", again.ID, meta.ID)
	}

	payload, err := s.GetArticlePayload(ctx, meta.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.Title != "Imported" {
		t.Errorf("title = %q, want the first import preserved", payload.Title)
	}
	if payload.Summary != first.Article.Summary {
		t.Errorf("summary = %q, want the first import preserved", payload.Summary)
	}
	if payload.Enrichment == nil || len(payload.Enrichment.Sentences) != 1 {
		t.Error("the first enrichment was overwritten")
	}

	// An import without enrichment must not demote an enriched article.
	third := makeImport("hash-idempotent")
	third.Enrichment = nil
	if _, created, err := s.ImportArticle(ctx, third); err != nil || created {
		t.Fatalf("third ImportArticle created=%v err=%v, want created=false", created, err)
	}
	payload, err = s.GetArticlePayload(ctx, meta.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload after third: %v", err)
	}
	if payload.Status != model.StatusEnriched || payload.Enrichment == nil {
		t.Errorf("article was demoted: status=%q enrichment=%v", payload.Status, payload.Enrichment)
	}
}

// ── GetArticlePayload — no enrichment ─────────────────────────────────────────

func TestGetArticlePayload_NoEnrichment(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/noenrich")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	payload, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.Enrichment != nil {
		t.Error("enrichment should be nil for not-yet-enriched article")
	}
	if payload.Status != model.StatusFetched {
		t.Errorf("status: got %q, want %q", payload.Status, model.StatusFetched)
	}
}

// ── helpers ───────────────────────────────────────────────────────────────────

// isErr reports whether err matches target via errors.Is.
func isErr(err, target error) bool {
	if err == nil {
		return false
	}
	// Direct check.
	if err == target {
		return true
	}
	// errors.Is unwrapping.
	type unwrapper interface{ Unwrap() error }
	type multiUnwrapper interface{ Unwrap() []error }
	if u, ok := err.(multiUnwrapper); ok {
		for _, e := range u.Unwrap() {
			if isErr(e, target) {
				return true
			}
		}
	}
	if u, ok := err.(unwrapper); ok {
		return isErr(u.Unwrap(), target)
	}
	return err.Error() == target.Error()
}

// --- Markdown budget --------------------------------------------------------

func TestMarkdownBudget(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// Fresh day starts at zero.
	used, err := s.MarkdownUnitsUsedToday(ctx)
	if err != nil {
		t.Fatalf("MarkdownUnitsUsedToday: %v", err)
	}
	if used != 0 {
		t.Fatalf("initial used = %d, want 0", used)
	}

	// Consume within budget.
	allowed, after, err := s.TryConsumeMarkdownUnits(ctx, 50, 120)
	if err != nil {
		t.Fatalf("TryConsumeMarkdownUnits: %v", err)
	}
	if !allowed || after != 50 {
		t.Fatalf("first consume: allowed=%v after=%d, want true/50", allowed, after)
	}

	allowed, after, err = s.TryConsumeMarkdownUnits(ctx, 50, 120)
	if err != nil {
		t.Fatalf("TryConsumeMarkdownUnits: %v", err)
	}
	if !allowed || after != 100 {
		t.Fatalf("second consume: allowed=%v after=%d, want true/100", allowed, after)
	}

	// Third would exceed 120 — rejected, counter unchanged.
	allowed, after, err = s.TryConsumeMarkdownUnits(ctx, 50, 120)
	if err != nil {
		t.Fatalf("TryConsumeMarkdownUnits: %v", err)
	}
	if allowed {
		t.Fatalf("third consume should be rejected, got allowed with after=%d", after)
	}
	if after != 100 {
		t.Fatalf("rejected consume reported after=%d, want 100", after)
	}

	// Refund returns units.
	if err := s.RefundMarkdownUnits(ctx, 50); err != nil {
		t.Fatalf("RefundMarkdownUnits: %v", err)
	}
	used, err = s.MarkdownUnitsUsedToday(ctx)
	if err != nil {
		t.Fatalf("MarkdownUnitsUsedToday: %v", err)
	}
	if used != 50 {
		t.Fatalf("used after refund = %d, want 50", used)
	}

	// Refund never goes below zero.
	if err := s.RefundMarkdownUnits(ctx, 1000); err != nil {
		t.Fatalf("RefundMarkdownUnits clamp: %v", err)
	}
	used, _ = s.MarkdownUnitsUsedToday(ctx)
	if used != 0 {
		t.Fatalf("used after over-refund = %d, want 0", used)
	}
}

func TestMarkdownBudgetUnlimited(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// dailyLimit <= 0 means unlimited.
	for i := 0; i < 5; i++ {
		allowed, _, err := s.TryConsumeMarkdownUnits(ctx, 1000, 0)
		if err != nil {
			t.Fatalf("TryConsumeMarkdownUnits: %v", err)
		}
		if !allowed {
			t.Fatalf("unlimited consume %d rejected", i)
		}
	}
}

// ── Auth: user + sessions ───────────────────────────────────────────────────

func TestUserLifecycle(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// Fresh DB is not initialized and has no user.
	if ok, err := s.IsInitialized(ctx); err != nil || ok {
		t.Fatalf("IsInitialized on fresh db = (%v, %v), want (false, nil)", ok, err)
	}
	if _, err := s.GetUser(ctx); err != ports.ErrNotFound {
		t.Fatalf("GetUser on fresh db err = %v, want ErrNotFound", err)
	}

	if err := s.CreateUser(ctx, "alice", "bcrypt-hash"); err != nil {
		t.Fatalf("CreateUser: %v", err)
	}

	if ok, err := s.IsInitialized(ctx); err != nil || !ok {
		t.Fatalf("IsInitialized after create = (%v, %v), want (true, nil)", ok, err)
	}
	u, err := s.GetUser(ctx)
	if err != nil {
		t.Fatalf("GetUser: %v", err)
	}
	if u.Username != "alice" || u.PasswordHash != "bcrypt-hash" {
		t.Errorf("user = %+v, want alice/bcrypt-hash", u)
	}
	if u.CreatedAt.IsZero() || u.UpdatedAt.IsZero() {
		t.Error("timestamps should be set")
	}

	// Setup is one-time: a second CreateUser is rejected.
	if err := s.CreateUser(ctx, "bob", "other"); err != ports.ErrAlreadyInitialized {
		t.Fatalf("second CreateUser err = %v, want ErrAlreadyInitialized", err)
	}
}

func TestSessionLifecycle(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	const hash = "deadbeef"
	if ok, err := s.SessionExists(ctx, hash); err != nil || ok {
		t.Fatalf("SessionExists before create = (%v, %v), want (false, nil)", ok, err)
	}

	if err := s.CreateSession(ctx, hash, time.Now().UTC()); err != nil {
		t.Fatalf("CreateSession: %v", err)
	}
	// Idempotent — creating the same session twice is fine.
	if err := s.CreateSession(ctx, hash, time.Now().UTC()); err != nil {
		t.Fatalf("CreateSession (repeat): %v", err)
	}

	if ok, err := s.SessionExists(ctx, hash); err != nil || !ok {
		t.Fatalf("SessionExists after create = (%v, %v), want (true, nil)", ok, err)
	}

	if err := s.DeleteSession(ctx, hash); err != nil {
		t.Fatalf("DeleteSession: %v", err)
	}
	if ok, _ := s.SessionExists(ctx, hash); ok {
		t.Error("session should be gone after delete")
	}
	// Deleting a missing session is a no-op, not an error.
	if err := s.DeleteSession(ctx, "missing"); err != nil {
		t.Errorf("DeleteSession(missing) = %v, want nil", err)
	}
}

// TestSetProgressStage verifies the progress label round-trips through both the
// library metadata and the reader payload, that an unknown id is ErrNotFound,
// and that the terminal transitions (SaveEnrichment, SetFailed) clear it so a
// finished or failed article carries no stale stage.
func TestSetProgressStage(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/stage")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	if err := s.SetProgressStage(ctx, a.ID, "Translating (2/5)"); err != nil {
		t.Fatalf("SetProgressStage: %v", err)
	}

	// Surfaced on the library metadata projection.
	metas, err := s.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 1 || metas[0].ProgressStage != "Translating (2/5)" {
		t.Fatalf("meta progress_stage: got %+v, want one row at %q", metas, "Translating (2/5)")
	}

	// Surfaced on the reader payload.
	payload, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.ProgressStage != "Translating (2/5)" {
		t.Errorf("payload progress_stage: got %q, want %q", payload.ProgressStage, "Translating (2/5)")
	}

	// Unknown id is ErrNotFound.
	if err := s.SetProgressStage(ctx, "missing", "x"); !errors.Is(err, ports.ErrNotFound) {
		t.Errorf("SetProgressStage(missing) = %v, want ErrNotFound", err)
	}

	// SaveEnrichment (terminal success) clears the stage.
	if err := s.SaveEnrichment(ctx, a.ID, model.Enrichment{}, time.Now().UTC(), ""); err != nil {
		t.Fatalf("SaveEnrichment: %v", err)
	}
	if p, _ := s.GetArticlePayload(ctx, a.ID); p.ProgressStage != "" {
		t.Errorf("progress_stage after SaveEnrichment: got %q, want empty", p.ProgressStage)
	}

	// A fresh stage followed by SetFailed (terminal failure) clears it too.
	if err := s.SetProgressStage(ctx, a.ID, "Summarizing"); err != nil {
		t.Fatalf("SetProgressStage (2): %v", err)
	}
	if err := s.SetFailed(ctx, a.ID, model.StatusEnrichFailed, "boom", ""); err != nil {
		t.Fatalf("SetFailed: %v", err)
	}
	if p, _ := s.GetArticlePayload(ctx, a.ID); p.ProgressStage != "" {
		t.Errorf("progress_stage after SetFailed: got %q, want empty", p.ProgressStage)
	}
}

// ── since cursor: same-second window ─────────────────────────────────────────

// TestListArticleMeta_SinceInclusiveSameSecond is the regression test for the
// same-second lost-update window: timestamps are stored at second resolution,
// so a write that lands in the exact second a cursor was issued must still ride
// the next delta. The ListArticleMeta `since` bound is inclusive (>=), so a
// cursor equal to the row's updated_at re-includes that row (the client de-dups
// it idempotently). A strict > bound would silently drop it.
func TestListArticleMeta_SinceInclusiveSameSecond(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// A single article whose updated_at is an exact, second-truncated instant.
	ts := time.Now().UTC().Truncate(time.Second)
	a := makeArticle("https://example.com/same-second")
	a.UpdatedAt = ts
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	// A cursor equal to the row's own updated_at (the same-second case) must
	// still return the row — proving the boundary is inclusive, not strict.
	metas, err := s.ListArticleMeta(ctx, ts)
	if err != nil {
		t.Fatalf("ListArticleMeta(since==updated_at): %v", err)
	}
	if len(metas) != 1 || metas[0].ID != a.ID {
		t.Fatalf("same-second cursor should re-include the boundary row, got %+v", metas)
	}

	// A cursor one second in the future excludes it (nothing newer exists).
	metas, err = s.ListArticleMeta(ctx, ts.Add(time.Second))
	if err != nil {
		t.Fatalf("ListArticleMeta(since>updated_at): %v", err)
	}
	if len(metas) != 0 {
		t.Errorf("a strictly-future cursor should exclude the row, got %+v", metas)
	}
}

// TestListProgress_SinceInclusiveSameSecond is the progress-side companion of
// the same-second regression: a progress write stamped in the same second the
// cursor was handed out must still be returned (inclusive >= bound). The client
// de-dups the boundary row via progress LWW (equal updated_at is not strictly
// newer, so it is rejected).
func TestListProgress_SinceInclusiveSameSecond(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/progress-same-second")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	ts := time.Now().UTC().Truncate(time.Second)
	if _, err := s.UpsertProgress(ctx, model.Progress{ArticleID: a.ID, Position: 42, UpdatedAt: ts}); err != nil {
		t.Fatalf("UpsertProgress: %v", err)
	}

	got, err := s.ListProgress(ctx, ts)
	if err != nil {
		t.Fatalf("ListProgress(since==updated_at): %v", err)
	}
	if len(got) != 1 || got[0].ArticleID != a.ID {
		t.Fatalf("same-second cursor should re-include the progress row, got %+v", got)
	}

	got, err = s.ListProgress(ctx, ts.Add(time.Second))
	if err != nil {
		t.Fatalf("ListProgress(since>updated_at): %v", err)
	}
	if len(got) != 0 {
		t.Errorf("a strictly-future cursor should exclude the progress row, got %+v", got)
	}
}

// ── SaveSummary ──────────────────────────────────────────────────────────────

// TestSaveSummary persists the article summary (the first step of step-wise
// enrichment) and asserts it round-trips through the reader payload and the
// library metadata projection WITHOUT touching status — an interrupted article
// must still be re-selected and resumed, so SaveSummary deliberately leaves the
// pipeline state alone.
func TestSaveSummary(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/summary")
	a.Status = model.StatusEnriching // a mid-pipeline state we expect preserved
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	const summary = "A short abstract of the article."
	if err := s.SaveSummary(ctx, a.ID, summary); err != nil {
		t.Fatalf("SaveSummary: %v", err)
	}

	// Round-trips through the reader payload.
	payload, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.Summary != summary {
		t.Errorf("payload summary: got %q, want %q", payload.Summary, summary)
	}

	// Round-trips through the library metadata projection.
	metas, err := s.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListArticleMeta: %v", err)
	}
	if len(metas) != 1 || metas[0].Summary != summary {
		t.Fatalf("meta summary: got %+v, want one row with the summary", metas)
	}

	// Status is preserved (resume-friendly): SaveSummary must not advance it.
	got, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	if got.Status != model.StatusEnriching {
		t.Errorf("status after SaveSummary: got %q, want %q (unchanged)", got.Status, model.StatusEnriching)
	}
}

// TestSaveSummary_NotFound asserts the ErrNotFound branch: saving a summary for
// a never-existed article (and for one deleted mid-flight) returns the sentinel
// rather than a silent no-op.
func TestSaveSummary_NotFound(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	if err := s.SaveSummary(ctx, "no-such-id", "x"); !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound for missing article, got %v", err)
	}

	a := makeArticle("https://example.com/summary-deleted")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	if err := s.DeleteArticle(ctx, a.ID); err != nil {
		t.Fatalf("DeleteArticle: %v", err)
	}
	if err := s.SaveSummary(ctx, a.ID, "x"); !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound after delete, got %v", err)
	}
}

// ── SaveEnrichmentProgress ───────────────────────────────────────────────────

// TestSaveEnrichmentProgress_PartialPreservesStatus verifies the intermediate
// step-wise save: it persists a partial enrichment blob, recomputes the
// sentence-coverage signal, and — crucially — leaves status UNCHANGED and does
// not stamp enriched_at, so an interrupted article is still re-selected by
// ListWork and resumed. It does NOT flip the article to enriched.
func TestSaveEnrichmentProgress_PartialPreservesStatus(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://example.com/progress-partial")
	a.Status = model.StatusEnriching
	// Four tokens; the partial step covers only the first two.
	a.Tokens = []model.Token{
		{Index: 0, Text: "a", Start: 0, End: 1},
		{Index: 1, Text: "b", Start: 1, End: 2},
		{Index: 2, Text: "c", Start: 2, End: 3},
		{Index: 3, Text: "d", Start: 3, End: 4},
	}
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}

	partial := model.Enrichment{
		Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 1, Translation: "ab"}},
	}
	if err := s.SaveEnrichmentProgress(ctx, a.ID, partial); err != nil {
		t.Fatalf("SaveEnrichmentProgress: %v", err)
	}

	// The partial enrichment is persisted and readable.
	payload, err := s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload: %v", err)
	}
	if payload.Enrichment == nil || len(payload.Enrichment.Sentences) != 1 {
		t.Fatalf("partial enrichment not persisted: %+v", payload.Enrichment)
	}

	// Coverage reflects the half-covered article (2 of 4 tokens).
	if payload.EnrichmentCoverage != 0.5 {
		t.Errorf("coverage: got %v, want 0.5", payload.EnrichmentCoverage)
	}

	// Status is still the in-flight state and enriched_at is unset — the worker
	// will re-select and resume this article.
	got, err := s.GetArticle(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticle: %v", err)
	}
	if got.Status != model.StatusEnriching {
		t.Errorf("status: got %q, want %q (unchanged)", got.Status, model.StatusEnriching)
	}
	if !got.EnrichedAt.IsZero() {
		t.Errorf("enriched_at should remain zero for a partial save, got %v", got.EnrichedAt)
	}

	// A subsequent full-coverage save lifts coverage to 1.0 while still leaving
	// status untouched (the terminal flip is SaveEnrichment's job, not this one).
	full := model.Enrichment{
		Sentences: []model.Sentence{{StartIndex: 0, EndIndex: 3, Translation: "abcd"}},
	}
	if err := s.SaveEnrichmentProgress(ctx, a.ID, full); err != nil {
		t.Fatalf("SaveEnrichmentProgress (full): %v", err)
	}
	payload, err = s.GetArticlePayload(ctx, a.ID)
	if err != nil {
		t.Fatalf("GetArticlePayload after full: %v", err)
	}
	if payload.EnrichmentCoverage != 1.0 {
		t.Errorf("coverage after full save: got %v, want 1.0", payload.EnrichmentCoverage)
	}
	if payload.Status != model.StatusEnriching {
		t.Errorf("status after full progress save: got %q, want %q (still unchanged)", payload.Status, model.StatusEnriching)
	}
}

// TestSaveEnrichmentProgress_NotFound asserts both ErrNotFound branches of the
// step-wise save: the article never existed, and the article was deleted while
// the enrichment was in flight (the FOREIGN KEY violation on the enrichments
// upsert is mapped via isSQLiteForeignKey to the ErrNotFound sentinel rather
// than surfacing a raw constraint error). This is also the behavioral guard on
// the fragile string-match in isSQLiteForeignKey: a driver text change that
// stopped matching "FOREIGN KEY" would break this 404 mapping and fail here.
func TestSaveEnrichmentProgress_NotFound(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// Never-existed article — the in-tx token-count read misses (sql.ErrNoRows).
	if err := s.SaveEnrichmentProgress(ctx, "no-such-id", model.Enrichment{}); !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound for missing article, got %v", err)
	}

	// Article that existed, then was deleted before the progress save.
	a := makeArticle("https://example.com/progress-deleted")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	if err := s.DeleteArticle(ctx, a.ID); err != nil {
		t.Fatalf("DeleteArticle: %v", err)
	}
	if err := s.SaveEnrichmentProgress(ctx, a.ID, model.Enrichment{}); !isErr(err, ports.ErrNotFound) {
		t.Errorf("expected ErrNotFound after delete, got %v", err)
	}
}

// TestForeignKeyErrorTextContract pins the fragile substring that
// isSQLiteForeignKey relies on to gate the ErrNotFound (404) mapping. The
// matcher classifies a constraint error as a FOREIGN KEY violation purely by
// string-matching "FOREIGN KEY" in the driver's error text, so a modernc.org/
// sqlite upgrade that reworded the message would silently break the mapping
// (SaveEnrichment/SaveEnrichmentProgress would surface a raw 500 instead of a
// benign 404 race). This drives a REAL foreign-key violation through the live
// driver (inserting progress for a non-existent article) and asserts the text
// still contains the substring. If this fails after a dependency bump, update
// isSQLiteForeignKey to match the new wording.
func TestForeignKeyErrorTextContract(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	// No article with this id exists, so the progress INSERT violates the
	// progress.article_id -> articles.id foreign key.
	_, err := s.UpsertProgress(ctx, model.Progress{
		ArticleID: "ghost-article-id",
		Position:  1,
		UpdatedAt: time.Now().UTC().Truncate(time.Second),
	})
	if err == nil {
		t.Fatal("expected a foreign-key constraint error inserting progress for a missing article, got nil")
	}
	if !strings.Contains(err.Error(), "FOREIGN KEY") {
		t.Errorf("driver FK error text changed — isSQLiteForeignKey would stop mapping 404s.\n got: %v", err)
	}
}

// ── Thread collapse ──────────────────────────────────────────────────────────

func TestUpsertThreadCollapse_LWW(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	a := makeArticle("https://news.ycombinator.com/item?id=1")
	if err := s.CreateArticle(ctx, a); err != nil {
		t.Fatalf("CreateArticle: %v", err)
	}
	base := time.Now().UTC().Truncate(time.Second)

	cases := []struct {
		name      string
		record    model.ThreadCollapse
		wantApply bool
	}{
		{
			name:      "the first record is stored",
			record:    model.ThreadCollapse{ArticleID: a.ID, Collapsed: []int{4}, UpdatedAt: base},
			wantApply: true,
		},
		{
			name:      "a newer record wins",
			record:    model.ThreadCollapse{ArticleID: a.ID, Collapsed: []int{4, 19}, UpdatedAt: base.Add(time.Second)},
			wantApply: true,
		},
		{
			name:      "an older record is rejected",
			record:    model.ThreadCollapse{ArticleID: a.ID, Collapsed: []int{}, UpdatedAt: base.Add(-time.Second)},
			wantApply: false,
		},
		{
			name:      "an equal timestamp is rejected",
			record:    model.ThreadCollapse{ArticleID: a.ID, Collapsed: []int{99}, UpdatedAt: base.Add(time.Second)},
			wantApply: false,
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			applied, err := s.UpsertThreadCollapse(ctx, tc.record)
			if err != nil {
				t.Fatalf("UpsertThreadCollapse: %v", err)
			}
			if applied != tc.wantApply {
				t.Fatalf("applied = %v, want %v", applied, tc.wantApply)
			}
		})
	}

	folds, err := s.ListThreadCollapse(ctx, time.Time{})
	if err != nil {
		t.Fatalf("ListThreadCollapse: %v", err)
	}
	if len(folds) != 1 {
		t.Fatalf("collapsed rows = %d, want 1", len(folds))
	}
	if got := folds[0].Collapsed; len(got) != 2 || got[0] != 4 || got[1] != 19 {
		t.Errorf("stored branches = %v, want the winning record [4 19]", got)
	}
}

func TestUpsertThreadCollapse_UnknownArticle(t *testing.T) {
	s := openStore(t)

	// A fold arriving for an article deleted on another device must be rejected,
	// not stored as an orphan the article delete already cleaned up.
	_, err := s.UpsertThreadCollapse(context.Background(), model.ThreadCollapse{
		ArticleID: "no-such-id",
		Collapsed: []int{1},
		UpdatedAt: time.Now().UTC().Truncate(time.Second),
	})
	if !isErr(err, ports.ErrNotFound) {
		t.Fatalf("expected ErrNotFound, got %v", err)
	}
}

func TestListThreadCollapseSince(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	older := makeArticle("https://news.ycombinator.com/item?id=2")
	newer := makeArticle("https://news.ycombinator.com/item?id=3")
	for _, a := range []*model.Article{older, newer} {
		if err := s.CreateArticle(ctx, a); err != nil {
			t.Fatalf("CreateArticle: %v", err)
		}
	}

	base := time.Now().UTC().Truncate(time.Second)
	if _, err := s.UpsertThreadCollapse(ctx, model.ThreadCollapse{ArticleID: older.ID, Collapsed: []int{1}, UpdatedAt: base.Add(-time.Hour)}); err != nil {
		t.Fatalf("UpsertThreadCollapse older: %v", err)
	}
	if _, err := s.UpsertThreadCollapse(ctx, model.ThreadCollapse{ArticleID: newer.ID, Collapsed: []int{2}, UpdatedAt: base}); err != nil {
		t.Fatalf("UpsertThreadCollapse newer: %v", err)
	}

	folds, err := s.ListThreadCollapse(ctx, base)
	if err != nil {
		t.Fatalf("ListThreadCollapse: %v", err)
	}
	if len(folds) != 1 || folds[0].ArticleID != newer.ID {
		t.Fatalf("delta = %v, want only the record at or after the cursor", folds)
	}

	// An empty set is a real state ("nothing is folded"), not a missing row.
	if _, err := s.UpsertThreadCollapse(ctx, model.ThreadCollapse{ArticleID: newer.ID, Collapsed: nil, UpdatedAt: base.Add(time.Second)}); err != nil {
		t.Fatalf("UpsertThreadCollapse unfold: %v", err)
	}
	folds, err = s.ListThreadCollapse(ctx, base)
	if err != nil {
		t.Fatalf("ListThreadCollapse after unfold: %v", err)
	}
	if len(folds) != 1 || folds[0].Collapsed == nil || len(folds[0].Collapsed) != 0 {
		t.Fatalf("unfolded record = %v, want an empty (non-nil) set", folds)
	}
}
