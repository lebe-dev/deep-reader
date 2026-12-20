package api

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/url"
	"strings"
	"time"

	"github.com/gofiber/fiber/v3"

	"deep-reader/internal/config"
	"deep-reader/internal/extract"
	"deep-reader/internal/ingest"
	"deep-reader/internal/lemma"
	"deep-reader/internal/llm"
	"deep-reader/internal/model"
	"deep-reader/internal/normalize"
	"deep-reader/internal/ports"
	"deep-reader/internal/version"
	"deep-reader/internal/youtube"
)

// getConfig handles GET /api/config — the single bootstrap / delta-sync
// endpoint. It returns settings, article metadata, and progress. An optional
// ?since=<RFC3339> narrows the article and progress lists to records updated at
// or after that instant (delta sync). ServerTime is the authoritative cursor
// the client persists for its next sync.
func (s *Server) getConfig(c fiber.Ctx) error {
	ctx := c.Context()

	initialized, err := s.store.IsInitialized(ctx)
	if err != nil {
		return s.serverError(c, "is initialized", err)
	}

	authed := false
	if initialized {
		ok, authErr := s.authenticate(c)
		if authErr != nil {
			return s.serverError(c, "authenticate", authErr)
		}
		authed = ok
	}

	// Unauthenticated (or uninitialized) callers receive only the auth flag so
	// the client can route to /setup or /login; no library data leaks.
	if !authed {
		return c.JSON(model.ConfigResponse{
			Auth: model.AuthStatus{
				Initialized:    initialized,
				Authenticated:  false,
				PasskeyEnabled: s.passkey != nil,
			},
			Sentry:     sentryConfigFromConfig(s.cfg),
			ServerTime: time.Now().UTC(),
		})
	}

	since, err := parseSince(c.Query("since"))
	if err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid since: expected RFC3339 timestamp")
	}

	settings, err := s.store.GetSettings(ctx)
	if err != nil {
		return s.serverError(c, "get settings", err)
	}
	metas, err := s.store.ListArticleMeta(ctx, since)
	if err != nil {
		return s.serverError(c, "list article meta", err)
	}
	// The store knows which articles are published; only the HTTP layer knows
	// the origin they are published under, so the link is assembled here.
	for i := range metas {
		if metas[i].PublicToken != "" {
			metas[i].PublicURL = s.publicPageURL(c, metas[i].PublicToken)
		}
	}
	progress, err := s.store.ListProgress(ctx, since)
	if err != nil {
		return s.serverError(c, "list progress", err)
	}

	budget, err := s.markdownBudget(ctx)
	if err != nil {
		return s.serverError(c, "markdown budget", err)
	}
	collapsed, err := s.store.ListThreadCollapse(ctx, since)
	if err != nil {
		return s.serverError(c, "list thread collapse", err)
	}
	chats, err := s.store.ListArticleChats(ctx, since)
	if err != nil {
		return s.serverError(c, "list article chats", err)
	}

	// The vocabulary rides this delta rather than owning a second sync loop.
	// Tombstones are included: a removal must never be inferred from absence
	// (WORD-CACHE-ARCH.md §7.2).
	vocabulary, err := s.store.ListVocab(ctx, since)
	if err != nil {
		return s.serverError(c, "list vocab", err)
	}

	serverInfo := serverInfoFromConfig(s.cfg)
	audioConfig, audioErr := s.store.GetAudioConfig(ctx)
	if audioErr != nil {
		return s.serverError(c, "get audio config", audioErr)
	}
	serverInfo.AudioConfigured = audioConfig.IsConfigured()
	serverInfo.YtDlpAvailable = youtube.YtDlpAvailable(s.cfg)
	serverInfo.FFmpegAvailable = youtube.FFmpegAvailable(s.cfg)
	return c.JSON(model.ConfigResponse{
		Auth:           model.AuthStatus{Initialized: true, Authenticated: true, PasskeyEnabled: s.passkey != nil},
		Settings:       settings,
		Articles:       metas,
		Progress:       progress,
		Collapsed:      collapsed,
		Chats:          chats,
		MarkdownBudget: budget,
		Vocab:          vocabulary,
		ServerInfo:     serverInfo,
		Sentry:         sentryConfigFromConfig(s.cfg),
		ServerTime:     time.Now().UTC(),
	})
}

// markdownBudget assembles the markdown.new daily budget from deployment config
// and today's consumption. When markdown.new is disabled it returns a
// zero-value budget with Enabled=false.
func (s *Server) markdownBudget(ctx context.Context) (model.MarkdownBudget, error) {
	if !s.cfg.MarkdownEnabled {
		return model.MarkdownBudget{Enabled: false}, nil
	}

	used, err := s.store.MarkdownUnitsUsedToday(ctx)
	if err != nil {
		return model.MarkdownBudget{}, err
	}

	limit := s.cfg.MarkdownDailyLimit
	cost := s.cfg.MarkdownCostPerArticle
	remaining := max(limit-used, 0)

	articlesRemaining := 0
	if cost > 0 {
		articlesRemaining = remaining / cost
	}

	return model.MarkdownBudget{
		Enabled:           true,
		DailyLimit:        limit,
		CostPerArticle:    cost,
		UnitsUsed:         used,
		UnitsRemaining:    remaining,
		ArticlesRemaining: articlesRemaining,
	}, nil
}

// getArticle handles GET /api/articles/:id — the full enriched payload. If the
// article is not yet enriched it returns 409 Conflict (the payload's Status
// still communicates the state). Unknown ids return 404.
func (s *Server) getArticle(c fiber.Ctx) error {
	id := c.Params("id")

	payload, err := s.store.GetArticlePayload(c.Context(), id)
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "get article payload", err)
	}

	if payload.Status != model.StatusEnriched || payload.Enrichment == nil {
		return c.Status(fiber.StatusConflict).JSON(payload)
	}

	// Enriched articles are immutable, but this is a per-user authenticated
	// endpoint — use private so only the requesting client (never a shared
	// proxy) caches the response.
	c.Set(fiber.HeaderCacheControl, "private, max-age=31536000, immutable")
	return c.JSON(payload)
}

// getArticleRaw handles GET /api/articles/:id/raw — the raw LLM response
// captured when the enrichment stage failed to decode the provider's answer.
// It is a debugging aid for enrich_failed articles; Raw is empty when nothing
// was captured. Unknown ids return 404.
func (s *Server) getArticleRaw(c fiber.Ctx) error {
	id := c.Params("id")

	raw, err := s.store.GetArticleRaw(c.Context(), id)
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "get article raw", err)
	}
	return c.JSON(raw)
}

// addArticle handles POST /api/articles. Body: {url} or {text,title,author,
// source_type}. It ingests via the Ingestor (dedup-transparent) and returns
// {id,status}. Blocked-host, unparseable, too-large, malformed-URL, and
// unsupported-source-type conditions map to 4xx.
func (s *Server) addArticle(c fiber.Ctx) error {
	var req model.AddArticleRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}

	res, status, msg, err := s.ingestArticleCore(c.Context(), req)
	if err != nil {
		if status >= 500 {
			s.log.Error("ingest add failed",
				slog.String("url", req.URL),
				slog.String("method", c.Method()),
				slog.String("path", c.Path()),
				slog.String("request_id", requestIDOf(c)),
				slog.Any("error", err),
			)
		}
		return sendError(c, status, msg)
	}

	return c.Status(fiber.StatusCreated).JSON(res)
}

func (s *Server) ingestArticleCore(ctx context.Context, req model.AddArticleRequest) (*model.AddArticleResponse, int, string, error) {
	var (
		article *model.Article
		err     error
	)
	switch {
	case strings.TrimSpace(req.Text) != "":
		article, err = s.ingest.AddText(ctx, req.Title, req.URL, req.Text, ports.AddTextOptions{
			Author:     req.Author,
			SourceType: req.SourceType,
		})
	case req.URL != "":
		article, err = s.ingest.Add(ctx, req.URL)
	default:
		return nil, fiber.StatusBadRequest, "url or text is required", errors.New("url or text is required")
	}
	if err != nil {
		status, msg := mapAddError(err)
		return nil, status, msg, err
	}

	return &model.AddArticleResponse{
		ID:     article.ID,
		Status: article.Status,
	}, fiber.StatusCreated, "", nil
}

// importArticle handles POST /api/articles/import: an article a client already
// extracted (and optionally enriched) locally. It is the migration fast path
// that keeps a library moving onto a server from re-spending provider tokens.
//
// The article is deduplicated on the same url_hash the ingestion pipeline uses,
// so importing an article the server already holds is idempotent. A new row is
// answered 201; a dedup hit (existing article, whether enriched already or
// promoted with the imported enrichment) is answered 200. Both carry the stored
// ArticleMeta.
func (s *Server) importArticle(c fiber.Ctx) error {
	var req model.ImportArticleRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	if msg, ok := validateImportArticleRequest(req); !ok {
		return sendError(c, fiber.StatusBadRequest, msg)
	}

	imp, err := buildArticleImport(s.cfg.EnrichmentVersion, req)
	if err != nil {
		return sendError(c, fiber.StatusBadRequest, err.Error())
	}

	meta, created, err := s.store.ImportArticle(c.Context(), imp)
	if err != nil {
		if errors.Is(err, ports.ErrDuplicate) {
			return sendError(c, fiber.StatusConflict, "an article with this id or URL already exists")
		}
		return s.serverError(c, "import article", err)
	}

	status := fiber.StatusOK
	if created {
		status = fiber.StatusCreated
	}
	// Server mode can import a fetched article that a device downloaded but
	// chose not to process. Wake the pool so that article continues through
	// enrichment instead of waiting for the next restart.
	if meta.Status == model.StatusFetched && s.enrich != nil {
		s.enrich.Notify()
	}
	s.log.Info("imported article stored",
		slog.String("article_id", meta.ID),
		slog.String("status", meta.Status),
		slog.Bool("created", created),
		slog.Int("token_count", meta.TokenCount),
	)
	return c.Status(status).JSON(meta)
}

// extractArticle handles POST /api/articles/extract: it runs only the fetch
// stage and returns the extracted content without creating an article. Clients
// that process content on the device use it to borrow the server's extractor
// while keeping all model calls local.
func (s *Server) extractArticle(c fiber.Ctx) error {
	if s.extractor == nil {
		return sendError(c, fiber.StatusServiceUnavailable, "extraction is not available")
	}
	var req model.ExtractArticleRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	rawURL := strings.TrimSpace(req.URL)
	if rawURL == "" {
		return sendError(c, fiber.StatusBadRequest, "url is required")
	}

	result, err := s.extractor.Extract(c.Context(), rawURL)
	if err != nil {
		status, msg := mapExtractError(err)
		if status >= fiber.StatusInternalServerError {
			s.log.Error("extract article failed",
				slog.String("request_id", requestIDOf(c)),
				slog.Any("error", err),
			)
		}
		return sendError(c, status, msg)
	}
	if result == nil {
		return sendError(c, fiber.StatusBadGateway, "the extractor returned no content")
	}
	sourceType := result.SourceType
	if sourceType == "" {
		sourceType = model.SourceTypeArticle
	}
	contentFormat := result.ContentFormat
	if contentFormat == "" {
		contentFormat = model.ContentFormatPlain
	}

	return c.JSON(model.ExtractArticleResponse{
		CanonicalURL:  result.CanonicalURL,
		Title:         result.Title,
		Author:        result.Author,
		SourceDomain:  result.Domain,
		Lang:          result.Lang,
		Text:          result.Text,
		SourceType:    sourceType,
		ContentFormat: contentFormat,
	})
}

// mapExtractError classifies extractor failures for the fetch-only endpoint.
func mapExtractError(err error) (status int, msg string) {
	switch {
	case errors.Is(err, youtube.ErrAudioNotConfigured), errors.Is(err, youtube.ErrExtractorUnavailable):
		return fiber.StatusServiceUnavailable, err.Error()
	case errors.Is(err, youtube.ErrLiveStreamNotSupported), errors.Is(err, youtube.ErrAudioTooLong):
		return fiber.StatusBadRequest, err.Error()
	case errors.Is(err, youtube.ErrVideoUnavailable), errors.Is(err, youtube.ErrDownloadFailed), errors.Is(err, youtube.ErrTranscodeFailed), errors.Is(err, youtube.ErrUnauthorized), errors.Is(err, youtube.ErrModelNotFound), errors.Is(err, youtube.ErrPayloadTooLarge):
		return fiber.StatusBadGateway, err.Error()
	case errors.Is(err, extract.ErrBlockedHost):
		return fiber.StatusBadRequest, "the URL points to a blocked host"
	case errors.Is(err, extract.ErrTooLarge):
		return fiber.StatusRequestEntityTooLarge, "the page is too large"
	case isBadURL(err):
		return fiber.StatusBadRequest, "invalid URL"
	default:
		return fiber.StatusBadGateway, "failed to extract the page"
	}
}

// buildArticleImport turns a validated request into the store input: it
// normalizes and hashes the optional source URL (or hashes the pasted text like
// the ingest pipeline does), fills the defaults, and resolves the timestamps.
func buildArticleImport(currentEnrichmentVersion int, req model.ImportArticleRequest) (ports.ArticleImport, error) {
	var (
		sourceURL string
		urlHash   string
		domain    = strings.TrimSpace(req.SourceDomain)
	)
	if strings.TrimSpace(req.SourceURL) != "" {
		normalized, err := ingest.NormalizeURL(req.SourceURL)
		if err != nil {
			return ports.ArticleImport{}, fmt.Errorf("invalid source_url: %w", err)
		}
		sourceURL = normalized
		urlHash = ingest.URLHash(normalized)
		if domain == "" {
			domain = hostOfURL(normalized)
		}
	} else {
		// Text-only imports hash the trimmed text, matching how pasted text is
		// deduplicated by POST /api/articles; the text itself is stored verbatim
		// because the token offsets point into it.
		urlHash = ingest.URLHash("text:" + strings.TrimSpace(req.OriginalText))
	}

	title := strings.TrimSpace(req.Title)
	if title == "" {
		title = ingest.DeriveTitle(req.OriginalText)
	}

	enrichmentVersion := req.EnrichmentVersion
	if enrichmentVersion < 1 {
		enrichmentVersion = currentEnrichmentVersion
	}

	nowUTC := time.Now().UTC().Truncate(time.Second)
	createdAt := req.CreatedAt.UTC()
	if createdAt.IsZero() {
		createdAt = nowUTC
	}
	enrichedAt := req.EnrichedAt.UTC()
	if req.Enrichment != nil && enrichedAt.IsZero() {
		enrichedAt = nowUTC
	}

	status := model.StatusFetched
	if req.Enrichment != nil {
		status = model.StatusEnriched
	}

	// Imported tokens are marked at the current lemmatizer generation only when
	// the payload carries lemmas; otherwise the startup backfill annotates them.
	lemmaVersion := 0
	for _, tok := range req.Tokens {
		if tok.Lemma != "" {
			lemmaVersion = lemma.CurrentVersion
			break
		}
	}

	return ports.ArticleImport{
		Article: model.Article{
			ID:                 strings.TrimSpace(req.ID),
			SourceURL:          sourceURL,
			URLHash:            urlHash,
			Title:              title,
			Author:             strings.TrimSpace(req.Author),
			SourceDomain:       domain,
			Lang:               strings.TrimSpace(req.Lang),
			OriginalText:       req.OriginalText,
			Tokens:             req.Tokens,
			ContentFormat:      req.ContentFormat,
			SourceType:         req.SourceType,
			Summary:            req.Summary,
			Status:             status,
			EnrichmentVersion:  enrichmentVersion,
			LLMModel:           req.LLMModel,
			Pinned:             req.Pinned,
			NeedsNormalization: req.Normalize && req.Enrichment == nil,
			CreatedAt:          createdAt,
			EnrichedAt:         enrichedAt,
			UpdatedAt:          nowUTC,
		},
		Enrichment:         req.Enrichment,
		EnrichmentCoverage: req.EnrichmentCoverage,
		LemmaVersion:       lemmaVersion,
	}, nil
}

// hostOfURL returns the host of a normalized URL, or "" when it cannot be
// parsed.
func hostOfURL(normalized string) string {
	u, err := url.Parse(normalized)
	if err != nil {
		return ""
	}
	return u.Host
}

// deleteArticle handles DELETE /api/articles/:id, removing it from the library.
func (s *Server) deleteArticle(c fiber.Ctx) error {
	id := c.Params("id")

	// Read the share token before the delete: the publication row goes with the
	// article (ON DELETE CASCADE), and without the token its page file would be
	// left for the sweeper to find.
	pub, pubErr := s.store.GetPublicationByArticle(c.Context(), id)

	if err := s.store.DeleteArticle(c.Context(), id); err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "delete article", err)
	}

	if pubErr == nil && s.pub != nil {
		if err := s.pub.Remove(pub.Token); err != nil {
			s.log.Warn("could not remove the page file of a deleted article", slog.Any("error", err))
		}
	}
	return c.SendStatus(fiber.StatusNoContent)
}

// retryArticle handles POST /api/articles/:id/retry, resuming a failed article
// from the stage that failed (re-fetch or re-enrich). It returns the article's
// resulting status. Unknown ids return 404.
func (s *Server) retryArticle(c fiber.Ctx) error {
	id := c.Params("id")

	res, status, err := s.retryArticleCore(c.Context(), id)
	if err != nil {
		if status == fiber.StatusNotFound {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "retry article", err)
	}
	return c.Status(fiber.StatusAccepted).JSON(res)
}

func (s *Server) retryArticleCore(ctx context.Context, id string) (*model.AddArticleResponse, int, error) {
	if err := s.ingest.Retry(ctx, id); err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return nil, fiber.StatusNotFound, errors.New("article not found")
		}
		return nil, fiber.StatusInternalServerError, err
	}

	// Reflect the post-retry status (queued for a re-fetch, fetched for a
	// re-enrich) so the client can update its optimistic state.
	status := model.StatusQueued
	if a, err := s.store.GetArticle(ctx, id); err == nil {
		status = a.Status
	}
	return &model.AddArticleResponse{
		ID:     id,
		Status: status,
	}, fiber.StatusAccepted, nil
}

// reEnrichArticle handles POST /api/articles/:id/reenrich, re-running enrichment
// for an already-enriched article. Body: {mode: "full"|"topup"}. "full"
// re-translates the whole article from scratch (keeping the fetched content);
// "topup" only fills the spans no sentence covers yet. It returns the article's
// resulting status. Unknown ids return 404; an invalid mode returns 400.
func (s *Server) reEnrichArticle(c fiber.Ctx) error {
	id := c.Params("id")

	var req model.ReEnrichRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}

	res, status, err := s.reEnrichArticleCore(c.Context(), id, req.Mode)
	if err != nil {
		if status < 500 {
			return sendError(c, status, err.Error())
		}
		return s.serverError(c, "re-enrich article", err)
	}
	return c.Status(fiber.StatusAccepted).JSON(res)
}

func (s *Server) reEnrichArticleCore(ctx context.Context, id, mode string) (*model.AddArticleResponse, int, error) {
	if mode != model.ReEnrichModeFull && mode != model.ReEnrichModeTopup {
		return nil, fiber.StatusBadRequest, errors.New("mode must be \"full\" or \"topup\"")
	}

	if err := s.ingest.ReEnrich(ctx, id, mode); err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return nil, fiber.StatusNotFound, errors.New("article not found")
		}
		return nil, fiber.StatusInternalServerError, err
	}

	// Reflect the post-trigger status (fetched for a full re-translate,
	// topup_queued for an incremental fill) so the client can update its
	// optimistic state.
	status := model.StatusFetched
	if a, err := s.store.GetArticle(ctx, id); err == nil {
		status = a.Status
	}
	return &model.AddArticleResponse{
		ID:     id,
		Status: status,
	}, fiber.StatusAccepted, nil
}

// putProgress handles PUT /api/articles/:id/progress. Body:
// {position,is_read,updated_at,read_boundary?}. The store applies LWW on UpdatedAt; the
// response reports whether the incoming record won via {applied: bool}.
func (s *Server) putProgress(c fiber.Ctx) error {
	id := c.Params("id")

	var body progressRequest
	if err := c.Bind().Body(&body); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	if body.UpdatedAt.IsZero() {
		return sendError(c, fiber.StatusBadRequest, "updated_at is required")
	}
	if body.ReadBoundary != nil && *body.ReadBoundary < -1 {
		return sendError(c, fiber.StatusBadRequest, "read_boundary must be -1 or a nonnegative byte offset")
	}

	applied, err := s.store.UpsertProgress(c.Context(), model.Progress{
		ArticleID:    id,
		Position:     body.Position,
		IsRead:       body.IsRead,
		UpdatedAt:    body.UpdatedAt.UTC(),
		ReadBoundary: body.ReadBoundary,
	})
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "upsert progress", err)
	}

	return c.JSON(progressResponse{Applied: applied})
}

// putThreadCollapse handles PUT /api/articles/:id/collapse. Body:
// {collapsed,updated_at}, where collapsed is the whole set of folded comment
// branches (token indices of the author lines). The store applies LWW on
// UpdatedAt and the response reports whether the incoming record won.
//
// The set is sent whole rather than as add/remove operations: a thread carries
// a handful of folds, so shipping the state makes the merge one timestamp
// comparison and leaves nothing to reconcile per branch.
func (s *Server) putThreadCollapse(c fiber.Ctx) error {
	id := c.Params("id")

	var body threadCollapseRequest
	if err := c.Bind().Body(&body); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	if body.UpdatedAt.IsZero() {
		return sendError(c, fiber.StatusBadRequest, "updated_at is required")
	}
	if len(body.Collapsed) > model.MaxCollapsedBranches {
		return sendError(c, fiber.StatusRequestEntityTooLarge,
			fmt.Sprintf("at most %d collapsed branches are accepted", model.MaxCollapsedBranches))
	}

	applied, err := s.store.UpsertThreadCollapse(c.Context(), model.ThreadCollapse{
		ArticleID: id,
		Collapsed: body.Collapsed,
		UpdatedAt: body.UpdatedAt.UTC(),
	})
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "upsert thread collapse", err)
	}

	return c.JSON(progressResponse{Applied: applied})
}

// setPinned handles PUT /api/articles/:id/pin. Body: {pinned}. It flips the
// article's library pin flag (bumping updated_at so the change syncs) and
// returns 204. Unknown ids return 404.
func (s *Server) setPinned(c fiber.Ctx) error {
	id := c.Params("id")

	var body pinRequest
	if err := c.Bind().Body(&body); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}

	if status, err := s.setPinnedCore(c.Context(), id, body.Pinned); err != nil {
		if status == fiber.StatusNotFound {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "set pinned", err)
	}
	return c.SendStatus(fiber.StatusNoContent)
}

func (s *Server) setPinnedCore(ctx context.Context, id string, pinned bool) (int, error) {
	if err := s.store.SetPinned(ctx, id, pinned); err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return fiber.StatusNotFound, errors.New("article not found")
		}
		return fiber.StatusInternalServerError, err
	}
	return fiber.StatusNoContent, nil
}

// patchSettings handles PATCH /api/settings with a partial settings body. Nil
// fields are left unchanged. It returns the resulting settings.
func (s *Server) patchSettings(c fiber.Ctx) error {
	var patch model.SettingsPatch
	if err := c.Bind().Body(&patch); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	if msg, ok := validateSettingsPatch(patch); !ok {
		return sendError(c, fiber.StatusBadRequest, msg)
	}

	settings, err := s.store.UpdateSettings(c.Context(), patch)
	if err != nil {
		return s.serverError(c, "update settings", err)
	}
	return c.JSON(settings)
}

// getStats handles GET /api/stats — light counters over the library. It lists
// all article metadata once and tallies by pipeline stage: in-progress (queued
// through enriching), ready (enriched), and failed (either stage).
func (s *Server) getStats(c fiber.Ctx) error {
	metas, err := s.store.ListArticleMeta(c.Context(), time.Time{})
	if err != nil {
		return s.serverError(c, "list article meta", err)
	}

	stats := statsResponse{Total: len(metas)}
	for i := range metas {
		switch metas[i].Status {
		case model.StatusEnriched:
			stats.Ready++
		case model.StatusFetchFailed, model.StatusEnrichFailed, model.StatusBlocked:
			stats.Failed++
		default:
			// queued, fetching, fetched, enriching
			stats.InProgress++
		}
	}
	return c.JSON(stats)
}

// healthz handles GET /healthz with an unauthenticated 200. It does not touch
// the store so it stays a cheap liveness probe for docker-compose healthcheck.
func (s *Server) healthz(c fiber.Ctx) error {
	return c.JSON(fiber.Map{"status": "ok", "version": version.Version})
}

// sentryConfigFromConfig maps the browser Sentry settings into the wire type.
// The release is the server version so frontend events line up with backend
// releases. An empty DSN tells the client to skip Sentry initialisation.
func sentryConfigFromConfig(cfg *config.Config) model.SentryConfig {
	return model.SentryConfig{
		DSN:         cfg.SentryFrontendDSN,
		Environment: cfg.SentryEnvironment,
		Release:     version.Version,
	}
}

// serverInfoFromConfig maps non-secret config fields into the wire type.
func serverInfoFromConfig(cfg *config.Config) model.ServerInfo {
	return model.ServerInfo{
		YtDlpMaxDurationSec:    cfg.YtDlpMaxDurationSec,
		YtDlpCookiesConfigured: cfg.YtDlpCookiesFile != "",
		YtDlpProxyConfigured:   cfg.YtDlpProxy != "",
		HTTPPort:               cfg.HTTPPort,
		DatabasePath:           cfg.DatabasePath,

		TrustProxy:     cfg.TrustProxy,
		TrustedProxies: cfg.TrustedProxies,

		LoginMaxAttempts:     cfg.LoginMaxAttempts,
		LoginAttemptWindow:   cfg.LoginAttemptWindow.String(),
		LoginLockoutDuration: cfg.LoginLockoutDuration.String(),

		LLMAPIBaseURL:            cfg.LLMAPIBaseURL,
		LLMModel:                 cfg.LLMModel,
		LLMMaxConcurrent:         cfg.LLMMaxConcurrent,
		LLMRequestTimeout:        cfg.LLMRequestTimeout.String(),
		LLMMaxRetries:            cfg.LLMMaxRetries,
		LLMChunkTokens:           cfg.LLMChunkTokens,
		ReadabilityTimeout:       cfg.ReadabilityTimeout.String(),
		EnrichmentVersion:        cfg.EnrichmentVersion,
		EnrichmentPromptDefault:  llm.DefaultEnrichmentPromptTemplate,
		SummaryPromptDefault:     llm.DefaultSummaryPromptTemplate,
		NormalizePromptDefault:   normalize.DefaultPromptTemplate,
		TranslatePromptDefault:   llm.DefaultTranslatePromptTemplate,
		ChatPromptDefault:        llm.DefaultChatPromptTemplate,
		BotWallSignaturesDefault: strings.Join(model.DefaultBotWallSignatures, "\n"),
		MarkdownEnabled:          cfg.MarkdownEnabled,
		MarkdownBaseURL:          cfg.MarkdownBaseURL,
		MarkdownTimeout:          cfg.MarkdownTimeout.String(),
		MarkdownDailyLimit:       cfg.MarkdownDailyLimit,
		MarkdownCostPerArticle:   cfg.MarkdownCostPerArticle,
		LogLevel:                 cfg.LogLevel,
		LogFormat:                cfg.LogFormat,
		SentryDSN:                maskSecret(cfg.SentryDSN),
		SentryFrontendDSN:        maskSecret(cfg.SentryFrontendDSN),
		SentryEnvironment:        cfg.SentryEnvironment,
		PublicAPIEnabled:         cfg.PublicAPIEnabled,
		MCPEnabled:               cfg.MCPEnabled,
		Version:                  version.Version,
	}
}

// maskSecret returns a display-safe rendering of a secret-ish value: an empty
// input stays empty (the UI shows it as unset), otherwise only the last few
// characters survive and the rest become asterisks, so the operator can
// recognise the value without it being readable or leaving the server in full.
// The asterisk run is capped so very long values don't render unwieldy.
//
// This is intentionally distinct from model.MaskSecret. The two masks render
// different field families with different conventions and must not be merged:
//   - model.MaskSecret previews LLM API keys for the providers UI as bullets
//     plus the last four chars (e.g. "••••1234") with no length cap, because a
//     key is short and the bullet style matches the settings list.
//   - this maskSecret renders long server-config secrets (Sentry DSNs) shown in
//     ServerInfo as asterisks with a *capped* run so a long DSN does not become
//     an unwieldy wall of stars.
//
// Consolidating would force one of those wire formats onto the other and change
// what operators/tests already expect, so the two are kept separate by design.
func maskSecret(s string) string {
	if s == "" {
		return ""
	}
	const visible = 4
	if len(s) <= visible {
		return strings.Repeat("*", len(s))
	}
	stars := len(s) - visible
	if stars > 12 {
		stars = 12
	}
	return strings.Repeat("*", stars) + s[len(s)-visible:]
}

// progressRequest is the PUT /api/articles/:id/progress body. ArticleID comes
// from the path, not the body, so it is intentionally omitted here.
type progressRequest struct {
	Position     int       `json:"position"`
	IsRead       bool      `json:"is_read"`
	UpdatedAt    time.Time `json:"updated_at"`
	ReadBoundary *int32    `json:"read_boundary"`
}

// progressResponse reports the LWW outcome of a progress upsert.
type progressResponse struct {
	Applied bool `json:"applied"`
}

// threadCollapseRequest is the PUT /api/articles/:id/collapse body. The id comes
// from the path. Collapsed is the complete folded-branch set, so an empty array
// means "nothing is folded" — not "no change".
type threadCollapseRequest struct {
	Collapsed []int     `json:"collapsed"`
	UpdatedAt time.Time `json:"updated_at"`
}

// pinRequest is the PUT /api/articles/:id/pin body. The id comes from the path.
type pinRequest struct {
	Pinned bool `json:"pinned"`
}

// statsResponse is the GET /api/stats body. InProgress counts articles in any
// non-terminal pipeline stage (queued/fetching/fetched/enriching), Ready counts
// enriched articles, and Failed counts either-stage failures.
type statsResponse struct {
	Total      int `json:"total"`
	InProgress int `json:"in_progress"`
	Ready      int `json:"ready"`
	Failed     int `json:"failed"`
}

// parseSince parses the optional ?since query value as RFC3339. An empty value
// yields the zero time (full sync) with no error.
func parseSince(raw string) (time.Time, error) {
	if raw == "" {
		return time.Time{}, nil
	}
	return time.Parse(time.RFC3339, raw)
}

// serverError logs an unexpected store/dependency failure and returns a 500
// without leaking internals to the client. It attaches the request path,
// method, correlation id, and (when the route carries one) the :id path
// parameter — the article or provider id — so a single 500 line is
// self-contained and can be tied back to the request and the affected record.
func (s *Server) serverError(c fiber.Ctx, op string, err error) error {
	attrs := []any{
		slog.String("op", op),
		slog.String("method", c.Method()),
		slog.String("path", c.Path()),
		slog.String("request_id", requestIDOf(c)),
	}
	if id := c.Params("id"); id != "" {
		attrs = append(attrs, slog.String("id", id))
	}
	attrs = append(attrs, slog.Any("error", err))
	s.log.Error("request failed", attrs...)
	return sendError(c, fiber.StatusInternalServerError, "internal server error")
}
