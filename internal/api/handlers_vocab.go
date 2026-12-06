// handlers_vocab.go serves the write side of the word cache. The read side is
// the /api/config delta (see getConfig), which is a GET, so the writes need
// their own routes. See WORD-CACHE-ARCH.md §7.1 and §8.4.
package api

import (
	"context"
	"errors"
	"log/slog"
	"strings"

	"github.com/gofiber/fiber/v3"

	"deep-reader/internal/model"
)

// Length caps for a lookup event. They exist to bound what a buggy or hostile
// client can push into the log, not to enforce meaning — the fields are free
// text taken from the article and the model's answer.
const (
	maxSurfaceLen     = 200
	maxLemmaLen       = 200
	maxTranslationLen = 500
	maxContextLen     = 500
	maxEntryKeyLen    = 300
	maxArticleIDLen   = 100
	maxTitleLen       = 500
)

// saveLookups records a batch of translation lookups.
//
// POST /api/lookups  {events: [...]}  ->  {accepted: n}
//
// It is fully idempotent: a repeated event id, or a repeat of the same
// (article_id, kind, span_start) position, is ignored, so the client can retry a
// batch freely. `accepted` reports how many rows actually landed.
func (s *Server) saveLookups(c fiber.Ctx) error {
	var req model.SaveLookupsRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	if len(req.Events) == 0 {
		return c.JSON(model.SaveLookupsResponse{Accepted: 0})
	}
	if len(req.Events) > model.MaxLookupBatch {
		return sendError(c, fiber.StatusRequestEntityTooLarge, "too many events in one request")
	}
	// An invalid event fails the whole batch: silently dropping one would leave
	// the client believing a lookup was recorded when it was not.
	for i := range req.Events {
		if msg, ok := validateLookupEvent(req.Events[i]); !ok {
			return sendError(c, fiber.StatusBadRequest, msg)
		}
	}

	accepted, err := s.store.SaveLookups(c.Context(), req.Events)
	if err != nil {
		return s.serverError(c, "save lookups", err)
	}
	return c.JSON(model.SaveLookupsResponse{Accepted: accepted})
}

// deleteVocabEntry soft-deletes one vocabulary aggregate.
//
// POST /api/vocab/delete  {entry_key}  ->  204
//
// The key travels in the body, not the path: it contains spaces and arbitrary
// punctuation (phrases), and percent-encoding that into a path segment is a
// needless escaping-bug surface. Deleting an unknown key is a no-op, so the
// client can retry.
func (s *Server) deleteVocabEntry(c fiber.Ctx) error {
	var req model.DeleteVocabRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}

	if status, err := s.deleteVocabEntryCore(c.Context(), req.EntryKey); err != nil {
		if status < 500 {
			return sendError(c, status, err.Error())
		}
		return s.serverError(c, "delete vocab entry", err)
	}
	return c.SendStatus(fiber.StatusNoContent)
}

func (s *Server) deleteVocabEntryCore(ctx context.Context, entryKey string) (int, error) {
	if entryKey == "" {
		return fiber.StatusBadRequest, errors.New("entry_key must not be empty")
	}
	if len(entryKey) > maxEntryKeyLen {
		return fiber.StatusBadRequest, errors.New("entry_key is too long")
	}
	if err := s.store.DeleteVocabEntry(ctx, entryKey); err != nil {
		return fiber.StatusInternalServerError, err
	}
	return fiber.StatusNoContent, nil
}

// translateTerm translates one word or phrase the user saved from the reader.
//
// POST /api/translate  {kind, text, lemma, context}  ->  {translation, ...}
//
// It exists because a manually saved term has no translation anywhere: the LLM
// never annotated it, so there is nothing to copy off the article (see
// WORD-CACHE-ARCH.md §18). The target language, the CEFR level and the prompt
// come from the stored settings — the client sends only what the server cannot
// know.
//
// Status codes matter more here than elsewhere, because the client's outbox
// reads them: a 4xx makes it DROP the queued save (the word is stored without a
// translation), while a 5xx makes it keep the entry and retry. So a provider
// failure is 502, never 400.
func (s *Server) translateTerm(c fiber.Ctx) error {
	if s.llm == nil {
		return sendError(c, fiber.StatusServiceUnavailable, "translation is not available on this server")
	}

	var req model.TranslateRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	req.Text = strings.TrimSpace(req.Text)
	req.Lemma = strings.TrimSpace(req.Lemma)
	req.Context = strings.TrimSpace(req.Context)
	if msg, ok := validateTranslateRequest(req); !ok {
		return sendError(c, fiber.StatusBadRequest, msg)
	}

	settings, err := s.store.GetSettings(c.Context())
	if err != nil {
		return s.serverError(c, "translate: read settings", err)
	}

	out, usage, err := s.llm.Translate(c.Context(), req, settings)
	if err != nil {
		s.log.Error("translate term failed",
			slog.String("kind", req.Kind),
			slog.Int("text_bytes", len(req.Text)),
			slog.Any("error", err),
		)
		return sendError(c, fiber.StatusBadGateway, "the translation provider failed; try again")
	}
	s.log.Debug("term translated",
		slog.String("kind", req.Kind),
		slog.String("model", usage.Model),
		slog.Int("total_tokens", usage.TotalTokens),
	)
	return c.JSON(out)
}

// validateTranslateRequest checks the translate body against the wire contract.
func validateTranslateRequest(req model.TranslateRequest) (msg string, ok bool) {
	if req.Kind != model.LookupKindWord && req.Kind != model.LookupKindPhrase {
		return "kind must be one of word, phrase", false
	}
	if req.Text == "" {
		return "text must not be empty", false
	}
	if len(req.Text) > model.MaxTranslateTextLen {
		return "text is too long", false
	}
	if len(req.Lemma) > model.MaxTranslateTextLen {
		return "lemma is too long", false
	}
	if len(req.Context) > model.MaxTranslateContextLen {
		return "context is too long", false
	}
	return "", true
}

// validateLookupEvent checks one event against the wire contract, returning a
// human-readable message and false on the first problem.
func validateLookupEvent(e model.LookupEvent) (msg string, ok bool) {
	if e.ID == "" {
		return "event id must not be empty", false
	}
	if e.EntryKey == "" {
		return "entry_key must not be empty", false
	}
	if len(e.EntryKey) > maxEntryKeyLen {
		return "entry_key is too long", false
	}
	if e.Kind != model.LookupKindWord && e.Kind != model.LookupKindPhrase {
		return "kind must be one of word, phrase", false
	}
	if e.SpanStart < 0 {
		return "span_start must not be negative", false
	}
	if e.SpanEnd < e.SpanStart {
		return "span_end must not be before span_start", false
	}
	if len(e.Surface) > maxSurfaceLen {
		return "surface is too long", false
	}
	if len(e.Lemma) > maxLemmaLen {
		return "lemma is too long", false
	}
	if len(e.Translation) > maxTranslationLen {
		return "translation is too long", false
	}
	if len(e.Context) > maxContextLen {
		return "context is too long", false
	}
	if len(e.ArticleID) > maxArticleIDLen {
		return "article_id is too long", false
	}
	if len(e.ArticleTitle) > maxTitleLen {
		return "article_title is too long", false
	}
	if e.OccurredAt.IsZero() {
		return "occurred_at must be set", false
	}
	return "", true
}
