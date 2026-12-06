package api

import (
	"encoding/json"
	"errors"
	"hash/fnv"
	"log/slog"
	"strconv"
	"strings"
	"time"

	"github.com/gofiber/fiber/v3"
	"github.com/oklog/ulid/v2"

	"deep-reader/internal/model"
	"deep-reader/internal/ports"
	"deep-reader/internal/vocab"
)

const (
	defaultPublicListLimit = 50
	maxPublicListLimit     = 200
)

type publicArticleListItem struct {
	model.ArticleMeta
	Progress *model.Progress `json:"progress,omitempty"`
}

type publicArticlesResponse struct {
	Items  []publicArticleListItem `json:"items"`
	Total  int                     `json:"total"`
	Limit  int                     `json:"limit"`
	Offset int                     `json:"offset"`
}

type publicArticleDetail struct {
	ID                 string            `json:"id"`
	Status             string            `json:"status"`
	SourceURL          string            `json:"source_url"`
	SourceDomain       string            `json:"source_domain"`
	SourceType         string            `json:"source_type,omitempty"`
	ContentFormat      string            `json:"content_format,omitempty"`
	Title              string            `json:"title"`
	Author             string            `json:"author"`
	Lang               string            `json:"lang"`
	Pinned             bool              `json:"pinned"`
	OriginalText       string            `json:"original_text"`
	Summary            string            `json:"summary,omitempty"`
	Tokens             *[]model.Token    `json:"tokens,omitempty"`
	Enrichment         *model.Enrichment `json:"enrichment,omitempty"`
	EnrichmentVersion  int               `json:"enrichment_version"`
	EnrichmentCoverage float64           `json:"enrichment_coverage"`
	LLMModel           string            `json:"llm_model,omitempty"`
	Error              string            `json:"error,omitempty"`
	PublicURL          string            `json:"public_url,omitempty"`
	Progress           *model.Progress   `json:"progress,omitempty"`
	CreatedAt          time.Time         `json:"created_at"`
	EnrichedAt         time.Time         `json:"enriched_at,omitzero"`
	UpdatedAt          time.Time         `json:"updated_at"`
}

type publicVocabResponse struct {
	Items  []model.VocabEntry `json:"items"`
	Total  int                `json:"total"`
	Limit  int                `json:"limit"`
	Offset int                `json:"offset"`
}

type publicAddVocabRequest struct {
	Kind         string `json:"kind"`
	Text         string `json:"text"`
	Lemma        string `json:"lemma"`
	Translation  string `json:"translation"`
	Translate    bool   `json:"translate"`
	Context      string `json:"context"`
	CEFRLevel    string `json:"cefr_level"`
	PhraseType   string `json:"phrase_type"`
	ArticleID    string `json:"article_id"`
	ArticleTitle string `json:"article_title"`
}

// v1ListArticles handles GET /api/v1/articles with filtering, pagination, and
// read-only reading progress attached to each item.
func (s *Server) v1ListArticles(c fiber.Ctx) error {
	limit, offset, err := parseListPagination(c)
	if err != nil {
		return sendError(c, fiber.StatusBadRequest, err.Error())
	}
	pinnedFilter, hasPinned, err := parseOptionalBool(c.Query("pinned"), "pinned")
	if err != nil {
		return sendError(c, fiber.StatusBadRequest, err.Error())
	}

	statusFilter := strings.TrimSpace(c.Query("status"))
	sourceTypeFilter := strings.TrimSpace(c.Query("source_type"))
	queryFilter := strings.ToLower(strings.TrimSpace(c.Query("q")))

	ctx := c.Context()
	metas, err := s.store.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		return s.serverError(c, "list article meta", err)
	}
	progressList, err := s.store.ListProgress(ctx, time.Time{})
	if err != nil {
		return s.serverError(c, "list progress", err)
	}
	progressByID := make(map[string]model.Progress, len(progressList))
	for i := range progressList {
		progressByID[progressList[i].ArticleID] = progressList[i]
	}

	filtered := make([]publicArticleListItem, 0, len(metas))
	for i := range metas {
		m := metas[i]
		if !matchesArticleFilters(m, statusFilter, sourceTypeFilter, pinnedFilter, hasPinned, queryFilter) {
			continue
		}
		if m.PublicToken != "" {
			m.PublicURL = s.publicPageURL(c, m.PublicToken)
		}
		item := publicArticleListItem{ArticleMeta: m}
		if p, ok := progressByID[m.ID]; ok {
			pCopy := p
			item.Progress = &pCopy
		}
		filtered = append(filtered, item)
	}

	total := len(filtered)
	paged := paginateSlice(filtered, offset, limit)
	if paged == nil {
		paged = []publicArticleListItem{}
	}

	return c.JSON(publicArticlesResponse{
		Items:  paged,
		Total:  total,
		Limit:  limit,
		Offset: offset,
	})
}

// v1GetArticle handles GET /api/v1/articles/:id, returning metadata, read-only
// progress, original text, summary, enrichment, and tokens when requested via
// ?include_tokens=true.
func (s *Server) v1GetArticle(c fiber.Ctx) error {
	includeTokens, _, err := parseOptionalBool(c.Query("include_tokens"), "include_tokens")
	if err != nil {
		return sendError(c, fiber.StatusBadRequest, err.Error())
	}

	id := c.Params("id")
	ctx := c.Context()

	payload, err := s.store.GetArticlePayload(ctx, id)
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "get article payload", err)
	}
	article, err := s.store.GetArticle(ctx, id)
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "get article", err)
	}

	var progressPtr *model.Progress
	progressList, err := s.store.ListProgress(ctx, time.Time{})
	if err != nil {
		return s.serverError(c, "list progress", err)
	}
	for i := range progressList {
		if progressList[i].ArticleID == id {
			pCopy := progressList[i]
			progressPtr = &pCopy
			break
		}
	}

	var publicURL string
	if pub, err := s.store.GetPublicationByArticle(ctx, id); err == nil {
		if pub.ExpiresAt.IsZero() || pub.ExpiresAt.After(time.Now().UTC()) {
			publicURL = s.publicPageURL(c, pub.Token)
		}
	} else if !errors.Is(err, ports.ErrNotFound) {
		return s.serverError(c, "get publication", err)
	}

	detail := publicArticleDetail{
		ID:                 article.ID,
		Status:             payload.Status,
		SourceURL:          article.SourceURL,
		SourceDomain:       article.SourceDomain,
		SourceType:         payload.SourceType,
		ContentFormat:      payload.ContentFormat,
		Title:              payload.Title,
		Author:             payload.Author,
		Lang:               payload.Lang,
		Pinned:             article.Pinned,
		OriginalText:       payload.OriginalText,
		Summary:            payload.Summary,
		Enrichment:         payload.Enrichment,
		EnrichmentVersion:  payload.EnrichmentVersion,
		EnrichmentCoverage: payload.EnrichmentCoverage,
		LLMModel:           payload.LLMModel,
		Error:              article.Error,
		PublicURL:          publicURL,
		Progress:           progressPtr,
		CreatedAt:          article.CreatedAt,
		EnrichedAt:         article.EnrichedAt,
		UpdatedAt:          article.UpdatedAt,
	}
	if includeTokens {
		toks := payload.Tokens
		if toks == nil {
			toks = []model.Token{}
		}
		detail.Tokens = &toks
	}

	return c.JSON(detail)
}

// v1ListVocab handles GET /api/v1/vocab, listing live vocabulary entries
// (excluding deleted tombstones) with optional search and pagination.
func (s *Server) v1ListVocab(c fiber.Ctx) error {
	limit, offset, err := parseListPagination(c)
	if err != nil {
		return sendError(c, fiber.StatusBadRequest, err.Error())
	}
	queryFilter := strings.ToLower(strings.TrimSpace(c.Query("q")))

	entries, err := s.store.ListKnownVocab(c.Context())
	if err != nil {
		return s.serverError(c, "list vocab", err)
	}

	filtered := make([]model.VocabEntry, 0, len(entries))
	for i := range entries {
		if matchesVocabQuery(entries[i], queryFilter) {
			filtered = append(filtered, entries[i])
		}
	}

	total := len(filtered)
	paged := paginateSlice(filtered, offset, limit)
	if paged == nil {
		paged = []model.VocabEntry{}
	}

	return c.JSON(publicVocabResponse{
		Items:  paged,
		Total:  total,
		Limit:  limit,
		Offset: offset,
	})
}

// vocabTranslateRateLimiter applies rl only when a POST /api/v1/vocab request
// requests on-demand LLM translation (translate=true with empty translation).
func (s *Server) vocabTranslateRateLimiter(rl fiber.Handler) fiber.Handler {
	return func(c fiber.Ctx) error {
		var probe struct {
			Translate   bool   `json:"translate"`
			Translation string `json:"translation"`
		}
		if err := json.Unmarshal(c.Body(), &probe); err == nil {
			if probe.Translate && strings.TrimSpace(probe.Translation) == "" {
				return rl(c)
			}
		}
		return c.Next()
	}
}

// v1AddVocab handles POST /api/v1/vocab, recording a word or phrase into the
// vocabulary cache with optional auto-lemmatization and LLM translation.
func (s *Server) v1AddVocab(c fiber.Ctx) error {
	var req publicAddVocabRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}

	req.Kind = strings.TrimSpace(req.Kind)
	if req.Kind == "" {
		req.Kind = model.LookupKindWord
	}
	req.Text = strings.TrimSpace(req.Text)
	req.Lemma = strings.TrimSpace(req.Lemma)
	req.Translation = strings.TrimSpace(req.Translation)
	req.Context = strings.TrimSpace(req.Context)
	req.CEFRLevel = strings.TrimSpace(req.CEFRLevel)
	req.PhraseType = strings.TrimSpace(req.PhraseType)
	req.ArticleID = strings.TrimSpace(req.ArticleID)
	req.ArticleTitle = strings.TrimSpace(req.ArticleTitle)

	if msg, ok := validatePublicAddVocab(req); !ok {
		return sendError(c, fiber.StatusBadRequest, msg)
	}

	ctx := c.Context()
	settings, err := s.store.GetSettings(ctx)
	if err != nil {
		return s.serverError(c, "add vocab: read settings", err)
	}

	lemma := req.Lemma
	if lemma == "" {
		lemma = s.lemmatizeVocabTerm(req.Kind, req.Text)
	}
	normLemma := vocab.Normalize(lemma)
	if normLemma == "" {
		return sendError(c, fiber.StatusBadRequest, "text must contain letters or digits")
	}

	translation := req.Translation
	cefrLevel := req.CEFRLevel
	phraseType := req.PhraseType

	if req.Translate && translation == "" {
		if s.llm == nil {
			return sendError(c, fiber.StatusServiceUnavailable, "translation is not available on this server")
		}
		out, usage, err := s.llm.Translate(ctx, model.TranslateRequest{
			Kind:    req.Kind,
			Text:    req.Text,
			Lemma:   normLemma,
			Context: req.Context,
		}, settings)
		if err != nil {
			s.log.Error("public vocab translate failed",
				slog.String("kind", req.Kind),
				slog.Int("text_bytes", len(req.Text)),
				slog.Any("error", err),
			)
			return sendError(c, fiber.StatusBadGateway, "the translation provider failed; try again")
		}
		s.log.Debug("public vocab term translated",
			slog.String("kind", req.Kind),
			slog.String("model", usage.Model),
			slog.Int("total_tokens", usage.TotalTokens),
		)
		translation = out.Translation
		if cefrLevel == "" {
			cefrLevel = out.CEFRLevel
		}
		if phraseType == "" {
			phraseType = out.PhraseType
		}
	}

	entryKey := vocab.Key(req.Kind, settings.TargetLanguage, normLemma)
	eventID := ulid.Make().String()
	spanStart := vocabSpanStart(eventID)
	now := time.Now().UTC()

	event := model.LookupEvent{
		ID:           eventID,
		EntryKey:     entryKey,
		Kind:         req.Kind,
		ArticleID:    req.ArticleID,
		ArticleTitle: req.ArticleTitle,
		SpanStart:    spanStart,
		SpanEnd:      spanStart,
		Surface:      vocab.Normalize(req.Text),
		Lemma:        normLemma,
		Translation:  translation,
		CEFRLevel:    cefrLevel,
		PhraseType:   phraseType,
		Context:      req.Context,
		Source:       model.LookupSourceManual,
		OccurredAt:   now,
	}
	if _, err := s.store.SaveLookups(ctx, []model.LookupEvent{event}); err != nil {
		return s.serverError(c, "add vocab: save lookup", err)
	}

	entries, err := s.store.ListKnownVocab(ctx)
	if err != nil {
		return s.serverError(c, "add vocab: read entry", err)
	}
	for i := range entries {
		if entries[i].EntryKey == entryKey {
			return c.Status(fiber.StatusCreated).JSON(entries[i])
		}
	}

	return c.Status(fiber.StatusCreated).JSON(model.VocabEntry{
		EntryKey:           entryKey,
		Kind:               req.Kind,
		Lemma:              normLemma,
		TargetLang:         settings.TargetLanguage,
		SurfaceForms:       []string{vocab.Normalize(req.Text)},
		Count:              1,
		FirstSeen:          now,
		LastSeen:           now,
		LatestTranslation:  translation,
		LatestCEFRLevel:    cefrLevel,
		LatestPhraseType:   phraseType,
		LatestContext:      req.Context,
		LatestArticleID:    req.ArticleID,
		LatestArticleTitle: req.ArticleTitle,
		LatestSource:       model.LookupSourceManual,
		UpdatedAt:          now,
	})
}

func validatePublicAddVocab(req publicAddVocabRequest) (string, bool) {
	if req.Kind != model.LookupKindWord && req.Kind != model.LookupKindPhrase {
		return "kind must be one of word, phrase", false
	}
	if req.Text == "" {
		return "text must not be empty", false
	}
	if len(req.Text) > maxSurfaceLen {
		return "text is too long", false
	}
	if len(req.Lemma) > maxLemmaLen {
		return "lemma is too long", false
	}
	if len(req.Translation) > maxTranslationLen {
		return "translation is too long", false
	}
	if len(req.Context) > maxContextLen {
		return "context is too long", false
	}
	if len(req.ArticleID) > maxArticleIDLen {
		return "article_id is too long", false
	}
	if len(req.ArticleTitle) > maxTitleLen {
		return "article_title is too long", false
	}
	return "", true
}

func (s *Server) lemmatizeVocabTerm(kind, text string) string {
	norm := vocab.Normalize(text)
	if s.lemmatizer == nil || norm == "" {
		return norm
	}
	if kind == model.LookupKindWord {
		return s.lemmatizer.Lemma(norm)
	}
	parts := strings.Fields(norm)
	for i, p := range parts {
		parts[i] = s.lemmatizer.Lemma(p)
	}
	return strings.Join(parts, " ")
}

func vocabSpanStart(eventID string) int {
	h := fnv.New64a()
	_, _ = h.Write([]byte(eventID))
	// Mask to positive 63-bit signed integer so it fits SQLite INTEGER and
	// satisfies SpanStart >= 0.
	return int(h.Sum64() & 0x7fffffffffffffff)
}

func parseListPagination(c fiber.Ctx) (limit, offset int, err error) {
	limit = defaultPublicListLimit
	if raw := strings.TrimSpace(c.Query("limit")); raw != "" {
		v, convErr := strconv.Atoi(raw)
		if convErr != nil || v < 0 {
			return 0, 0, errors.New("limit must be a non-negative integer")
		}
		if v > 0 {
			limit = v
		}
		if limit > maxPublicListLimit {
			limit = maxPublicListLimit
		}
	}
	if raw := strings.TrimSpace(c.Query("offset")); raw != "" {
		v, convErr := strconv.Atoi(raw)
		if convErr != nil || v < 0 {
			return 0, 0, errors.New("offset must be a non-negative integer")
		}
		offset = v
	}
	return limit, offset, nil
}

func parseOptionalBool(raw, name string) (val, present bool, err error) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return false, false, nil
	}
	b, convErr := strconv.ParseBool(trimmed)
	if convErr != nil {
		return false, false, errors.New(name + " must be a boolean")
	}
	return b, true, nil
}

func matchesArticleFilters(m model.ArticleMeta, status, sourceType string, pinned, hasPinned bool, q string) bool {
	if status != "" && m.Status != status {
		return false
	}
	if sourceType != "" {
		st := m.SourceType
		if st == "" {
			st = model.SourceTypeArticle
		}
		if st != sourceType {
			return false
		}
	}
	if hasPinned && m.Pinned != pinned {
		return false
	}
	if q != "" {
		if !strings.Contains(strings.ToLower(m.Title), q) &&
			!strings.Contains(strings.ToLower(m.Author), q) &&
			!strings.Contains(strings.ToLower(m.SourceDomain), q) &&
			!strings.Contains(strings.ToLower(m.SourceURL), q) &&
			!strings.Contains(strings.ToLower(m.Summary), q) {
			return false
		}
	}
	return true
}

func matchesVocabQuery(e model.VocabEntry, q string) bool {
	if q == "" {
		return true
	}
	if strings.Contains(strings.ToLower(e.EntryKey), q) ||
		strings.Contains(strings.ToLower(e.Lemma), q) ||
		strings.Contains(strings.ToLower(e.LatestTranslation), q) ||
		strings.Contains(strings.ToLower(e.LatestContext), q) ||
		strings.Contains(strings.ToLower(e.LatestArticleTitle), q) {
		return true
	}
	for _, sf := range e.SurfaceForms {
		if strings.Contains(strings.ToLower(sf), q) {
			return true
		}
	}
	return false
}

func paginateSlice[T any](items []T, offset, limit int) []T {
	if offset >= len(items) {
		return nil
	}
	end := offset + limit
	if end > len(items) {
		end = len(items)
	}
	return items[offset:end]
}
