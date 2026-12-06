package api

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"strings"
	"time"

	"github.com/gofiber/fiber/v3"

	"deep-reader/internal/mcp"
	"deep-reader/internal/model"
)

type mcpServiceAdapter struct {
	srv *Server
}

var _ mcp.Service = (*mcpServiceAdapter)(nil)

func (a *mcpServiceAdapter) ListArticles(ctx context.Context, params mcp.ListArticlesParams) (*mcp.ListArticlesResult, error) {
	pinned := false
	hasPinned := false
	if params.Pinned != nil {
		pinned = *params.Pinned
		hasPinned = true
	}

	items, total, _, err := a.srv.listArticlesCore(
		ctx,
		a.srv.publicPageBaseURL(nil),
		params.Status,
		params.SourceType,
		pinned,
		hasPinned,
		params.Query,
		params.Limit,
		params.Offset,
	)
	if err != nil {
		return nil, err
	}

	out := make([]mcp.ArticleSummary, len(items))
	for i := range items {
		out[i] = mcp.ArticleSummary{
			ArticleMeta: items[i].ArticleMeta,
			Progress:    items[i].Progress,
		}
	}

	return &mcp.ListArticlesResult{
		Items:  out,
		Total:  total,
		Limit:  params.Limit,
		Offset: params.Offset,
	}, nil
}

func (a *mcpServiceAdapter) GetArticle(ctx context.Context, id string) (*mcp.ArticleDetail, error) {
	res, _, _, err := a.srv.getArticleCore(ctx, id, a.srv.publicPageBaseURL(nil))
	if err != nil {
		return nil, err
	}

	return &mcp.ArticleDetail{
		ID:                 res.Article.ID,
		SourceURL:          res.Article.SourceURL,
		Title:              res.Payload.Title,
		Author:             res.Payload.Author,
		SourceDomain:       res.Article.SourceDomain,
		SourceType:         res.Payload.SourceType,
		ContentFormat:      res.Payload.ContentFormat,
		Lang:               res.Payload.Lang,
		Status:             res.Payload.Status,
		Error:              res.Article.Error,
		Pinned:             res.Article.Pinned,
		OriginalText:       res.Payload.OriginalText,
		Summary:            res.Payload.Summary,
		Enrichment:         res.Payload.Enrichment,
		EnrichmentVersion:  res.Payload.EnrichmentVersion,
		EnrichmentCoverage: res.Payload.EnrichmentCoverage,
		TokenCount:         len(res.Payload.Tokens),
		LLMModel:           res.Payload.LLMModel,
		ProgressStage:      res.Payload.ProgressStage,
		PublicURL:          res.PublicURL,
		CreatedAt:          res.Article.CreatedAt,
		EnrichedAt:         res.Article.EnrichedAt,
		UpdatedAt:          res.Article.UpdatedAt,
		Progress:           res.Progress,
	}, nil
}

func (a *mcpServiceAdapter) ListVocabulary(ctx context.Context, params mcp.ListVocabularyParams) (*mcp.ListVocabularyResult, error) {
	items, total, err := a.srv.listVocabCore(ctx, params.Query, params.Limit, params.Offset)
	if err != nil {
		return nil, err
	}
	return &mcp.ListVocabularyResult{
		Items:  items,
		Total:  total,
		Limit:  params.Limit,
		Offset: params.Offset,
	}, nil
}

func (a *mcpServiceAdapter) GetStats(ctx context.Context) (*mcp.StatsResult, error) {
	metas, err := a.srv.store.ListArticleMeta(ctx, time.Time{})
	if err != nil {
		return nil, err
	}
	progressList, err := a.srv.store.ListProgress(ctx, time.Time{})
	if err != nil {
		return nil, err
	}
	entries, err := a.srv.store.ListKnownVocab(ctx)
	if err != nil {
		return nil, err
	}

	stats := &mcp.StatsResult{
		ArticlesTotal:    len(metas),
		ArticlesByStatus: make(map[string]int),
		VocabTotal:       len(entries),
	}
	for i := range metas {
		stats.ArticlesByStatus[metas[i].Status]++
		if metas[i].Pinned {
			stats.ArticlesPinned++
		}
		if metas[i].PublicToken != "" {
			stats.ArticlesPublished++
		}
	}
	for i := range progressList {
		if progressList[i].IsRead {
			stats.ArticlesRead++
		}
	}
	for i := range entries {
		switch entries[i].Kind {
		case model.LookupKindWord:
			stats.VocabWords++
		case model.LookupKindPhrase:
			stats.VocabPhrases++
		}
	}
	return stats, nil
}

func (a *mcpServiceAdapter) AddArticle(ctx context.Context, req model.AddArticleRequest) (*model.AddArticleResponse, error) {
	res, status, msg, err := a.srv.ingestArticleCore(ctx, req)
	if err != nil {
		if status >= 500 {
			a.srv.log.Error("mcp ingest add failed",
				slog.String("url", req.URL),
				slog.Any("error", err),
			)
		}
		return nil, errors.New(msg)
	}
	return res, nil
}

func (a *mcpServiceAdapter) RetryArticle(ctx context.Context, id string) (*model.AddArticleResponse, error) {
	res, _, err := a.srv.retryArticleCore(ctx, id)
	return res, err
}

func (a *mcpServiceAdapter) ReEnrichArticle(ctx context.Context, id string, mode string) (*model.AddArticleResponse, error) {
	res, _, err := a.srv.reEnrichArticleCore(ctx, id, mode)
	return res, err
}

func (a *mcpServiceAdapter) PinArticle(ctx context.Context, id string, pinned bool) error {
	_, err := a.srv.setPinnedCore(ctx, id, pinned)
	return err
}

func (a *mcpServiceAdapter) PublishArticle(ctx context.Context, id string, req model.PublishRequest) (*model.Publication, error) {
	pub, _, _, err := a.srv.publishArticleCore(ctx, id, req, a.srv.publicPageBaseURL(nil))
	return pub, err
}

func (a *mcpServiceAdapter) UnpublishArticle(ctx context.Context, id string) error {
	_, err := a.srv.unpublishArticleCore(ctx, id)
	return err
}

func (a *mcpServiceAdapter) AddVocab(ctx context.Context, req mcp.AddVocabParams) (*mcp.AddVocabResult, error) {
	out, _, _, err := a.srv.addVocabCore(ctx, publicAddVocabRequest{
		Kind:        req.Kind,
		Text:        req.Surface,
		Lemma:       req.Lemma,
		Translation: req.Translation,
		Translate:   req.Translate,
		Context:     req.ContextSentence,
		CEFRLevel:   req.CEFRLevel,
		PhraseType:  req.PhraseType,
		ArticleID:   req.ArticleID,
	})
	if err != nil {
		return nil, err
	}
	return &mcp.AddVocabResult{
		EntryKey:    out.EntryKey,
		Kind:        out.Kind,
		Lemma:       out.Lemma,
		Surface:     out.Surface,
		Translation: out.Translation,
		CEFRLevel:   out.CEFRLevel,
		PhraseType:  out.PhraseType,
		Accepted:    out.Accepted,
	}, nil
}

func (a *mcpServiceAdapter) DeleteVocab(ctx context.Context, entryKey string) error {
	_, err := a.srv.deleteVocabEntryCore(ctx, strings.TrimSpace(entryKey))
	return err
}

// mcpToolRateLimiter applies ingestRL to add_article calls and translateRL to
// add_vocab calls that request on-demand translation.
func (s *Server) mcpToolRateLimiter(ingestRL, translateRL fiber.Handler) fiber.Handler {
	return func(c fiber.Ctx) error {
		if c.Method() != fiber.MethodPost {
			return c.Next()
		}
		tok, ok := apiTokenOf(c)
		if !ok || tok.Scope != model.APITokenScopeWrite {
			return c.Next()
		}

		var rpc struct {
			Method string `json:"method"`
			Params struct {
				Name      string          `json:"name"`
				Arguments json.RawMessage `json:"arguments"`
			} `json:"params"`
		}
		if err := json.Unmarshal(c.Body(), &rpc); err != nil || rpc.Method != "tools/call" {
			return c.Next()
		}

		switch strings.TrimSpace(rpc.Params.Name) {
		case "add_article":
			return ingestRL(c)
		case "add_vocab":
			var probe struct {
				Translate   bool   `json:"translate"`
				Translation string `json:"translation"`
			}
			if err := json.Unmarshal(rpc.Params.Arguments, &probe); err == nil {
				if probe.Translate && strings.TrimSpace(probe.Translation) == "" {
					return translateRL(c)
				}
			}
		}
		return c.Next()
	}
}
