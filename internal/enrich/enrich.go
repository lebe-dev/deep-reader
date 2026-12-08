// Package enrich implements the worker pool that drives the two-stage article
// pipeline: it drains articles awaiting work from the store, runs the fetch
// stage (extract + tokenize → SaveContent) and the enrich stage (LLM call →
// validate → SaveEnrichment), and records per-stage failures so the UI can show
// which stage failed and offer a stage-aware retry.
//
// Constructor: NewPool(cfg, store, ex, llm, lem) *Pool — satisfies
// ports.EnrichmentWorker.
package enrich

import (
	"context"
	"errors"
	"fmt"
	"html"
	"log/slog"
	"math"
	"runtime/debug"
	"strings"
	"sync"
	"time"

	"github.com/getsentry/sentry-go"

	"deep-reader/internal/config"
	"deep-reader/internal/lemma"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
	"deep-reader/internal/tokenize"
	"deep-reader/internal/vocab"
)

const (
	// pollInterval is the safety-net periodic wakeup interval so that articles
	// that were queued before Start was called (or whose Notify was lost) are
	// eventually processed.
	pollInterval = 30 * time.Second

	// batchSize is the number of pending articles fetched per drain iteration.
	// Each worker fetches its own batch independently.
	batchSize = 10

	// baseBackoff is the initial retry wait before exponential growth.
	baseBackoff = 2 * time.Second

	// maxBackoff caps the per-attempt wait regardless of cfg.LLMMaxRetries.
	maxBackoff = 60 * time.Second
)

// Progress-stage labels persisted via store.SetProgressStage so the UI can show
// which pipeline step an article is in during processing. The translation stage
// label is built per chunk (see stageTranslating). These are user-facing copy,
// kept in step with the English status labels the frontend already uses.
const (
	stageFetching    = "Fetching content"
	stageNormalizing = "Cleaning up content"
	stageSummarizing = "Summarizing"
	stageFillingGaps = "Filling in missing translation"
)

// stageTranslating builds the per-chunk translation progress label, e.g.
// "Translating (3/5)".
func stageTranslating(done, total int) string {
	return fmt.Sprintf("Translating (%d/%d)", done, total)
}

// Pool is a fixed-size worker pool that drives the fetch→enrich pipeline for
// articles awaiting work. Construct it with NewPool; run Start in its own
// goroutine.
type Pool struct {
	cfg   *config.Config
	store ports.Store
	ex    ports.Extractor
	llm   ports.LLMClient
	// lem annotates freshly tokenized text with dictionary lemmas so the
	// vocabulary cache can key on lemmas (WORD-CACHE-ARCH.md §4.3). A nil
	// lemmatizer disables annotation; tokens then carry no Lemma and consumers
	// fall back to the lowercased text, as the field's contract requires.
	lem    ports.Lemmatizer
	notify chan struct{}

	// claimMu guards inflight: the set of article IDs some worker is currently
	// processing. ListWork deliberately returns in-flight statuses
	// (fetching/enriching) so a crash-stranded article is re-selected — the
	// price is that with more than one worker the same article appears in every
	// worker's batch. Claiming is what stops two workers from processing (and
	// double-spending LLM tokens on, and racing status writes over) the same
	// article at the same time.
	claimMu  sync.Mutex
	inflight map[string]struct{}
}

// NewPool creates a new Pool. It satisfies ports.EnrichmentWorker via *Pool.
// Start(ctx) must be called to launch the workers.
func NewPool(cfg *config.Config, st ports.Store, ex ports.Extractor, client ports.LLMClient, lem ports.Lemmatizer) *Pool {
	return &Pool{
		cfg:      cfg,
		store:    st,
		ex:       ex,
		llm:      client,
		lem:      lem,
		notify:   make(chan struct{}, 1),
		inflight: make(map[string]struct{}),
	}
}

// tryClaim marks the article as being processed by this worker. It returns
// false when another worker already holds the claim.
func (p *Pool) tryClaim(id string) bool {
	p.claimMu.Lock()
	defer p.claimMu.Unlock()
	if _, held := p.inflight[id]; held {
		return false
	}
	p.inflight[id] = struct{}{}
	return true
}

// release frees the claim taken by tryClaim.
func (p *Pool) release(id string) {
	p.claimMu.Lock()
	defer p.claimMu.Unlock()
	delete(p.inflight, id)
}

// Notify signals that new pending articles may be available. Non-blocking; a
// second call before the first is consumed is a no-op (coalesced).
func (p *Pool) Notify() {
	select {
	case p.notify <- struct{}{}:
	default:
	}
}

// Start launches cfg.LLMMaxConcurrent workers and blocks until ctx is
// cancelled. Run this in its own goroutine.
func (p *Pool) Start(ctx context.Context) {
	n := p.cfg.LLMMaxConcurrent
	if n < 1 {
		n = 1
	}

	slog.Info("enrich: pool starting", "workers", n)

	// Send an initial notification so leftover pending articles from before
	// Start are processed immediately.
	p.Notify()

	// Each worker has its own goroutine; they share the same notify channel.
	done := make(chan struct{})
	for i := 0; i < n; i++ {
		go func(workerID int) {
			defer func() { done <- struct{}{} }()
			// Report a worker panic before letting it propagate, so the crash is
			// still loud (process dies) but observable. We slog.Error with the
			// worker id, panic value, and stack BEFORE re-panicking so the crash is
			// attributable in the structured logs even when Sentry is off — and so
			// the trace isn't only emitted as Go's unstructured default dump that
			// would break JSON log parsing. Sentry capture is best-effort and a
			// no-op when Sentry is not configured.
			defer func() {
				if r := recover(); r != nil {
					slog.Error("enrich: worker panicked",
						"worker", workerID,
						"panic", r,
						"stack", string(debug.Stack()),
					)
					sentry.CurrentHub().Recover(r)
					sentry.Flush(2 * time.Second)
					panic(r)
				}
			}()
			p.runWorker(ctx, workerID)
		}(i)
	}

	// Wait for all workers to finish.
	for i := 0; i < n; i++ {
		<-done
	}
	slog.Info("enrich: pool stopped")
}

// runWorker is the per-goroutine loop. It wakes on p.notify or on the periodic
// poll ticker, drains all available pending articles, then sleeps again.
func (p *Pool) runWorker(ctx context.Context, workerID int) {
	ticker := time.NewTicker(pollInterval)
	defer ticker.Stop()

	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			p.drain(ctx, workerID)
		case <-p.notify:
			p.drain(ctx, workerID)
		}
	}
}

// drain fetches and processes pending articles until none remain (or ctx is
// cancelled).
func (p *Pool) drain(ctx context.Context, workerID int) {
	for {
		if ctx.Err() != nil {
			return
		}

		articles, err := p.store.ListWork(ctx, batchSize)
		if err != nil {
			slog.Error("enrich: list work failed", "worker", workerID, "err", err)
			return
		}
		if len(articles) == 0 {
			return
		}

		for i := range articles {
			if ctx.Err() != nil {
				return
			}
			if !p.tryClaim(articles[i].ID) {
				continue // another worker is already on it
			}
			p.processArticle(ctx, workerID, &articles[i])
			p.release(articles[i].ID)
		}

		// If we got a full batch there may be more; loop back to check.
		if len(articles) < batchSize {
			return
		}
	}
}

// processArticle drives one article through whichever pipeline stages it still
// needs. Articles in queued/fetching run the fetch stage first; once fetched
// (either just now or on a prior run) they run the enrich stage. Each stage
// retries with exponential back-off and, on terminal failure, records the
// stage-specific failed status so the UI can show where it broke.
func (p *Pool) processArticle(ctx context.Context, workerID int, a *model.Article) {
	log := slog.With("worker", workerID, "article_id", a.ID)

	// Bracket the whole pipeline with start/finish logs so the lifecycle of an
	// article is visible in the stream: when work began, and on completion how
	// long it took and what state it ended in (the stage functions keep a.Status
	// truthful, including on terminal failure). a is processed by a single worker
	// at a time, so reading a.Status in the deferred log is race-free.
	start := time.Now()
	entryStatus := a.Status
	log.Info("enrich: processing started", "status", entryStatus, "url", a.SourceURL, "token_count", len(a.Tokens))
	defer func() {
		log.Info("enrich: processing finished",
			"entry_status", entryStatus,
			"final_status", a.Status,
			"duration_ms", time.Since(start).Milliseconds(),
		)
	}()

	if a.Status == model.StatusQueued || a.Status == model.StatusFetching {
		if !p.runFetch(ctx, log, a) {
			return // fetch failed, article deleted, or ctx cancelled
		}
	}

	if a.Status == model.StatusTopupQueued {
		p.runTopUp(ctx, log, a)
		return
	}

	p.runEnrich(ctx, log, a)
}

// runTopUp performs the incremental ("top up") enrichment stage: it loads the
// existing enrichment, computes the token spans no sentence covers yet, asks the
// LLM to annotate only those gaps, merges the result into the existing
// enrichment, and persists it (status=enriched). When there are no gaps it just
// restores the enriched state. On terminal failure it records
// status=enrich_failed. Retries with back-off mirror runEnrich.
func (p *Pool) runTopUp(ctx context.Context, log *slog.Logger, a *model.Article) {
	settings, err := p.store.GetSettings(ctx)
	if err != nil {
		log.Error("enrich: topup get settings failed", "err", err)
		return
	}

	payload, err := p.store.GetArticlePayload(ctx, a.ID)
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			log.Info("enrich: article deleted before topup, skipping")
			return
		}
		log.Error("enrich: topup get payload failed", "err", err)
		return
	}
	var existing model.Enrichment
	if payload.Enrichment != nil {
		existing = *payload.Enrichment
	}

	// Resolve a single token/text slice up front and write it back onto a, so the
	// LLM call (EnrichSpans reads a.Tokens to build the span prompt) and the
	// sanitize validation (which uses the local tokens) operate on the identical
	// slice. Falling back to the payload's copy when the in-memory article was
	// loaded without content (e.g. a bare top-up-queued row from ListWork) avoids
	// a latent mismatch where the LLM annotates one token stream while we validate
	// against another.
	tokens := a.Tokens
	if len(tokens) == 0 {
		tokens = payload.Tokens
	}
	text := a.OriginalText
	if text == "" {
		text = payload.OriginalText
	}
	a.Tokens = tokens
	a.OriginalText = text

	spans := uncoveredSpans(existing, len(tokens))
	if len(spans) == 0 {
		// Already fully covered — nothing to add. Restore the enriched state so
		// the article leaves the work queue (SaveEnrichment recomputes coverage).
		// No LLM call ran, so pass "" to keep the previously recorded model.
		if err := p.store.SaveEnrichment(ctx, a.ID, existing, time.Now().UTC(), ""); err != nil && !errors.Is(err, ports.ErrNotFound) {
			log.Error("enrich: topup save (no gaps) failed", "err", err)
		}
		log.Info("enrich: topup found no uncovered spans, nothing to do")
		return
	}
	// Widen the uncovered gaps to whole sentences so each span the LLM receives
	// contains complete sentences (it now sees only the spanned tokens, not the
	// whole article — see llm.buildSpanPrompt).
	spans = expandSpansToSentences(text, tokens, spans)

	p.setStatus(ctx, log, a.ID, model.StatusEnriching, "")
	p.setStage(ctx, log, a.ID, stageFillingGaps)

	// Identical vocabulary filtering to the full path: a top-up must not
	// re-introduce words the full pass deliberately skipped.
	known := p.loadKnownVocabulary(ctx, settings, log)
	opts := ports.EnrichOptions{
		EnrichmentVersion: p.cfg.EnrichmentVersion,
		KnownTerms:        known.narrowForTokens(settings.TargetLanguage, tokensInSpans(tokens, spans)),
	}

	maxRetries := p.cfg.LLMMaxRetries
	var lastErr error
	for attempt := 0; attempt <= maxRetries; attempt++ {
		if ctx.Err() != nil {
			return
		}
		if attempt > 0 && !p.backoff(ctx, log, attempt) {
			return
		}

		addition, usage, err := p.llm.EnrichSpans(ctx, a, settings, opts, spans)
		if err != nil {
			// Graceful shutdown: a cancelled context is not a real enrich failure.
			// Bail out before logging ERROR / persisting enrich_failed / firing
			// Sentry, so a clean shutdown leaves the article topup-queued.
			if cancelled(ctx, err) {
				return
			}
			lastErr = err
			if isRetryable(err) {
				log.Warn("enrich: topup transient error, will retry", "attempt", attempt, "max_retries", maxRetries, "err", err)
				continue
			}
			log.Error("enrich: topup permanent error", "err", err)
			p.setFailed(ctx, a, model.StatusEnrichFailed, err)
			return
		}
		if addition == nil {
			addition = &model.Enrichment{}
		}

		// Drop individually-invalid additions instead of failing the whole pass
		// (mirrors the per-chunk path): a malformed entry costs only itself, and
		// any still-uncovered span surfaces again on the next top-up.
		clean, report := sanitizeEnrichment(*addition, tokens, spans, knownFilter{known: known, targetLang: settings.TargetLanguage})
		logSanitizeReport(log, "enrich: topup dropped invalid annotations", report, len(tokens), len(addition.Sentences))
		merged := mergeEnrichment(existing, clean)

		if err := p.store.SaveEnrichment(ctx, a.ID, merged, time.Now().UTC(), usage.Model); err != nil {
			if errors.Is(err, ports.ErrNotFound) {
				log.Info("enrich: article deleted during topup, skipping")
				return
			}
			if cancelled(ctx, err) {
				return
			}
			lastErr = err
			log.Error("enrich: topup save enrichment failed", "err", err)
			if isRetryable(err) {
				continue
			}
			p.setFailed(ctx, a, model.StatusEnrichFailed, err)
			return
		}

		a.Status = model.StatusEnriched
		log.Info("enrich: article topped up (incremental)",
			"spans", len(spans),
			"prompt_tokens", usage.PromptTokens,
			"completion_tokens", usage.CompletionTokens,
			"total_tokens", usage.TotalTokens,
		)
		return
	}

	log.Error("enrich: topup retries exhausted", "attempts", maxRetries+1, "last_err", lastErr)
	if lastErr != nil {
		p.setFailed(ctx, a, model.StatusEnrichFailed, lastErr)
	}
}

// ErrBotWall is returned (terminal, non-retryable) when the fetched content is
// recognised as a bot-verification / captcha interstitial (e.g. Cloudflare's
// "Just a moment", a Vercel Security Checkpoint) rather than the real article.
// It is detected in the fetch stage before any LLM call, so no tokens are spent
// annotating a challenge page. The matched signature is included for diagnostics.
var ErrBotWall = errors.New("content blocked by bot-verification / captcha")

// botWallMaxWords is the upper bound on the body word count for content to be
// treated as a bot-wall on a signature match. Challenge pages are a handful of
// words; real articles are far longer, so a long body with a matching phrase is
// almost certainly an article discussing the topic, not the wall itself.
const botWallMaxWords = 120

// botWallSignaturesFor returns the signature list to match against: the user's
// custom override (Settings.BotWallSignatures, one per line) when set, otherwise
// the built-in model.DefaultBotWallSignatures.
func botWallSignaturesFor(settings model.Settings) []string {
	if sigs := model.ParseBotWallSignatures(settings.BotWallSignatures); len(sigs) > 0 {
		return sigs
	}
	return model.DefaultBotWallSignatures
}

// detectBotWall reports a non-empty reason (the matched signature) when result
// looks like a bot-verification / captcha interstitial: a known signature in the
// title or body AND a body short enough to be a challenge page. It returns "" for
// real content. signatures are expected lowercased (see model.ParseBotWallSignatures).
// Detection happens before SaveContent and any LLM stage.
func detectBotWall(result *ports.ExtractResult, signatures []string) string {
	if result == nil {
		return ""
	}
	if len(strings.Fields(result.Text)) > botWallMaxWords {
		return ""
	}
	hay := strings.ToLower(result.Title + "\n" + result.Text)
	for _, sig := range signatures {
		if strings.Contains(hay, sig) {
			return sig
		}
	}
	return ""
}

// runFetch performs the fetch/extract stage: it flips the article to
// status=fetching, extracts and tokenizes the content with retries, and on
// success persists it (status=fetched), updating a in place so the enrich stage
// can proceed. It returns true when the content was saved and enrichment should
// continue, false on terminal failure, deletion, or cancellation.
func (p *Pool) runFetch(ctx context.Context, log *slog.Logger, a *model.Article) bool {
	p.setStatus(ctx, log, a.ID, model.StatusFetching, "")
	p.setStage(ctx, log, a.ID, stageFetching)

	// Load the bot-wall signature list once for this fetch. A settings read error
	// must not block fetching — fall back to the built-in defaults.
	settings, err := p.store.GetSettings(ctx)
	if err != nil {
		log.Warn("enrich: get settings for bot-wall detection failed, using defaults", "err", err)
	}
	signatures := botWallSignaturesFor(settings)

	maxRetries := p.cfg.LLMMaxRetries
	var lastErr error
	for attempt := 0; attempt <= maxRetries; attempt++ {
		if ctx.Err() != nil {
			return false
		}
		if attempt > 0 && !p.backoff(ctx, log, attempt) {
			return false
		}

		extractCtx := ports.WithProgressReporter(ctx, func(stage string) { p.setStage(ctx, log, a.ID, stage) })
		result, err := p.ex.Extract(extractCtx, a.SourceURL)
		if err != nil {
			// Graceful shutdown: a cancelled context is not a real fetch failure.
			// Bail out before logging ERROR / persisting fetch_failed / firing
			// Sentry, so a clean shutdown leaves the article queued for next boot.
			if cancelled(ctx, err) {
				return false
			}
			lastErr = err
			if isRetryable(err) {
				log.Warn("enrich: transient fetch error, will retry", "attempt", attempt, "max_retries", maxRetries, "err", err)
				continue
			}
			log.Error("enrich: permanent fetch error", "err", err)
			p.setFailed(ctx, a, model.StatusFetchFailed, err)
			return false
		}

		// Guard against bot-verification / captcha interstitials: markdown.new (and
		// the readability fallback) happily convert a challenge page into "content",
		// so catch it here — before SaveContent and any LLM call — and mark the
		// article blocked rather than spending tokens annotating a captcha. Not
		// retried automatically (the wall won't clear on its own); a manual retry
		// re-runs the fetch.
		// A comment thread comes from a site API, not from a scraped page, so
		// there is no interstitial to detect — and a short thread discussing
		// captchas would otherwise trip the signature match.
		skipHTMLCleanup := result.SourceType == model.SourceTypeComments || result.SourceType == model.SourceTypeAudio
		if !skipHTMLCleanup {
			if reason := detectBotWall(result, signatures); reason != "" {
				log.Warn("enrich: bot-wall/captcha detected, aborting before LLM", "reason", reason)
				p.setFailed(ctx, a, model.StatusBlocked, fmt.Errorf("%w: %s", ErrBotWall, reason))
				return false
			}
		}

		// Decode HTML entities before tokenizing so token byte offsets stay
		// consistent with the stored OriginalText. A comment source hands over
		// text it already decoded field by field, so decoding again here would
		// eat the escapes a commenter typed on purpose ("&amp;" written to show
		// an entity would collapse to "&").
		text := result.Text
		title := result.Title
		author := result.Author
		if !skipHTMLCleanup {
			text = html.UnescapeString(text)
			title = html.UnescapeString(title)
			author = html.UnescapeString(author)
		}

		// Normalize the extracted body — strip leftover navigation / chrome /
		// boilerplate — BEFORE tokenizing, so tokens (and every downstream
		// enrichment span) align with the cleaned text. Best-effort: a normalize
		// failure leaves the original text in place. A comment thread skips the
		// pass entirely: it was assembled field by field from an API, so there is
		// no chrome to strip, and the LLM would flatten the Markdown structure
		// (the author headings and reply nesting) that IS the content there.
		if !skipHTMLCleanup {
			p.setStage(ctx, log, a.ID, stageNormalizing)
			text = p.runNormalize(ctx, log, title, text, settings)
		}
		tokens := lemma.Apply(p.lem, tokenize.Tokenize(text))

		update := ports.ContentUpdate{
			SourceURL:     result.CanonicalURL,
			Title:         title,
			Author:        author,
			SourceDomain:  result.Domain,
			Lang:          result.Lang,
			Text:          text,
			Tokens:        tokens,
			SourceType:    result.SourceType,
			ContentFormat: result.ContentFormat,
		}
		if err := p.store.SaveContent(ctx, a.ID, update); err != nil {
			if errors.Is(err, ports.ErrNotFound) {
				log.Info("enrich: article deleted during fetch, skipping")
				return false
			}
			if cancelled(ctx, err) {
				return false
			}
			lastErr = err
			log.Error("enrich: save content failed", "err", err)
			if isRetryable(err) {
				continue
			}
			p.setFailed(ctx, a, model.StatusFetchFailed, err)
			return false
		}

		// Reflect the saved content into the in-memory article for the enrich
		// stage (token count drives enrichment validation).
		a.SourceURL = update.SourceURL
		a.Title = update.Title
		a.Author = update.Author
		a.SourceDomain = update.SourceDomain
		a.Lang = update.Lang
		a.OriginalText = update.Text
		a.Tokens = update.Tokens
		a.SourceType = update.SourceType
		a.ContentFormat = update.ContentFormat
		a.Status = model.StatusFetched

		log.Info("enrich: content fetched", "domain", update.SourceDomain, "token_count", len(tokens))
		return true
	}

	log.Error("enrich: fetch retries exhausted", "attempts", maxRetries+1, "last_err", lastErr)
	if lastErr != nil {
		p.setFailed(ctx, a, model.StatusFetchFailed, lastErr)
	}
	return false
}

// runEnrich performs the step-wise enrichment stage. Rather than asking the LLM
// to annotate the whole article in one completion (which truncates the JSON on
// long articles), it: (1) produces a short summary (best-effort, used as
// cross-chunk context), (2) splits the token stream into sentence-aligned
// chunks, and (3) annotates each chunk with its own bounded LLM call, merging
// and persisting the result after every chunk so progress survives a crash and
// the coverage signal grows incrementally. Only the final chunk flips the
// article to status=enriched; intermediate saves keep it in status=enriching so
// an interrupted article is re-selected and resumed. On terminal failure it
// records status=enrich_failed, preserving whatever chunks already succeeded.
func (p *Pool) runEnrich(ctx context.Context, log *slog.Logger, a *model.Article) {
	settings, err := p.store.GetSettings(ctx)
	if err != nil {
		log.Error("enrich: get settings failed", "err", err)
		return
	}

	// Imported content can arrive without the optional normalization pass,
	// because the client that downloaded it was told to leave processing to the
	// server. Run it once before chunking so the summary and translations see the
	// same cleaned text a server-side fetch would have produced.
	if a.NeedsNormalization && a.SourceType != model.SourceTypeComments {
		p.setStage(ctx, log, a.ID, stageNormalizing)
		text := p.runNormalize(ctx, log, a.Title, a.OriginalText, settings)
		if ctx.Err() != nil {
			return
		}
		tokens := lemma.Apply(p.lem, tokenize.Tokenize(text))
		update := ports.ContentUpdate{
			SourceURL:     a.SourceURL,
			Title:         a.Title,
			Author:        a.Author,
			SourceDomain:  a.SourceDomain,
			Lang:          a.Lang,
			Text:          text,
			Tokens:        tokens,
			SourceType:    a.SourceType,
			ContentFormat: a.ContentFormat,
		}
		if err := p.store.SaveContent(ctx, a.ID, update); err != nil {
			if errors.Is(err, ports.ErrNotFound) {
				log.Info("enrich: article deleted during import normalization, skipping")
				return
			}
			log.Error("enrich: save normalized import failed", "err", err)
			return
		}
		a.OriginalText = text
		a.Tokens = tokens
		a.NeedsNormalization = false
	}

	p.setStatus(ctx, log, a.ID, model.StatusEnriching, "")

	// Step 1: summary (best-effort — a summary failure must not block
	// translation). Skipped entirely when the user turned the step off: the
	// chunks then run without cross-chunk context and the article keeps no
	// summary, saving one LLM call.
	if settings.SkipSummary {
		log.Info("enrich: summary step skipped (skip_summary is on)")
	} else if strings.TrimSpace(a.Summary) == "" {
		p.setStage(ctx, log, a.ID, stageSummarizing)
		if summary, ok := p.runSummarize(ctx, log, a, settings); ok {
			a.Summary = summary
		}
	}

	// The user's collected vocabulary, loaded once per article rather than per
	// chunk: it narrows each prompt and drives the authoritative post-filter
	// (WORD-CACHE-ARCH.md §9). Empty when vocab_assist is off.
	known := p.loadKnownVocabulary(ctx, settings, log)

	// Resume support: load any enrichment a prior (interrupted or partially
	// failed) run already persisted so covered chunks are skipped.
	running := p.loadExistingEnrichment(ctx, log, a.ID)

	chunks := chunkSpans(a.OriginalText, a.Tokens, p.chunkTokens(settings))
	if len(chunks) == 0 {
		// No tokens to annotate — persist (possibly empty) enrichment as enriched.
		// No LLM call ran, so pass "" to keep any previously recorded model.
		if err := p.store.SaveEnrichment(ctx, a.ID, running, time.Now().UTC(), ""); err != nil && !errors.Is(err, ports.ErrNotFound) {
			log.Error("enrich: save (no chunks) failed", "err", err)
		}
		a.Status = model.StatusEnriched
		return
	}

	total := len(chunks)
	// Count chunks a prior run already annotated. When non-zero this is a resume
	// after an interruption (a crash, a restart, or a retry of a partially-failed
	// run); log it explicitly and seed the progress label so the UI shows where
	// processing picked back up rather than restarting the count from zero.
	done := 0
	for _, span := range chunks {
		if spanCovered(running, span) {
			done++
		}
	}
	if done > 0 {
		log.Info("enrich: resuming step-wise enrichment", "chunks_done", done, "of", total)
	} else {
		log.Info("enrich: starting step-wise enrichment", "chunks", total)
	}
	p.setStage(ctx, log, a.ID, stageTranslating(done, total))

	var lastErr error
	// lastModel is the model that produced the most recent chunk, stamped onto the
	// article on the final SaveEnrichment. It stays "" when every chunk was already
	// covered by a prior run (resume), so SaveEnrichment keeps the prior model.
	var lastModel string
	for ci, span := range chunks {
		if ctx.Err() != nil {
			return
		}
		if spanCovered(running, span) {
			continue // already annotated by a prior run
		}

		merged, chunkModel, err := p.enrichChunk(ctx, log, a, settings, known, running, span, ci, total)
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			lastErr = err
			continue // keep going; preserve the chunks that did succeed
		}
		running = merged
		lastModel = chunkModel

		if err := p.store.SaveEnrichmentProgress(ctx, a.ID, running); err != nil {
			if errors.Is(err, ports.ErrNotFound) {
				log.Info("enrich: article deleted during enrichment, skipping")
				return
			}
			lastErr = err
			log.Error("enrich: save progress failed", "chunk", ci, "err", err)
		}

		// Advance the progress label after each persisted chunk so the UI tracks
		// translation as it goes. A failed chunk (continued above) does not bump
		// the count, so the label reflects only chunks actually committed.
		done++
		p.setStage(ctx, log, a.ID, stageTranslating(done, total))
	}

	if lastErr != nil {
		log.Error("enrich: one or more chunks failed", "chunks", len(chunks), "last_err", lastErr)
		p.setFailed(ctx, a, model.StatusEnrichFailed, lastErr)
		return
	}

	// All chunks done — flip to enriched, stamping the model that produced them.
	if err := p.store.SaveEnrichment(ctx, a.ID, running, time.Now().UTC(), lastModel); err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			log.Info("enrich: article deleted during enrichment, skipping")
			return
		}
		log.Error("enrich: final save enrichment failed", "err", err)
		p.setFailed(ctx, a, model.StatusEnrichFailed, err)
		return
	}
	a.Status = model.StatusEnriched
	log.Info("enrich: article enriched (step-wise)", "chunks", total)
}

// runSummarize runs the summary step with retry/backoff and persists the result.
// It returns the summary and ok=true on success. A summary failure is
// non-terminal (the article can still be translated without it), so ok=false
// just means "continue without a summary".
func (p *Pool) runSummarize(ctx context.Context, log *slog.Logger, a *model.Article, settings model.Settings) (string, bool) {
	maxRetries := p.cfg.LLMMaxRetries
	for attempt := 0; attempt <= maxRetries; attempt++ {
		if ctx.Err() != nil {
			return "", false
		}
		if attempt > 0 && !p.backoff(ctx, log, attempt) {
			return "", false
		}

		summary, usage, err := p.llm.Summarize(ctx, a, settings)
		if err != nil {
			if isRetryable(err) {
				log.Warn("enrich: summary transient error, will retry", "attempt", attempt, "max_retries", maxRetries, "err", err)
				continue
			}
			log.Warn("enrich: summary failed, continuing without it", "err", err)
			return "", false
		}
		if strings.TrimSpace(summary) == "" {
			log.Warn("enrich: summary empty, continuing without it")
			return "", false
		}

		if err := p.store.SaveSummary(ctx, a.ID, summary); err != nil {
			if errors.Is(err, ports.ErrNotFound) {
				return "", false
			}
			log.Warn("enrich: save summary failed, continuing", "err", err)
			return summary, true // we still have it in memory for chunk context
		}
		log.Info("enrich: summary generated",
			"summary_bytes", len(summary),
			"prompt_tokens", usage.PromptTokens,
			"completion_tokens", usage.CompletionTokens,
		)
		return summary, true
	}
	log.Warn("enrich: summary retries exhausted, continuing without it")
	return "", false
}

// runNormalize performs the content-normalization step of the fetch stage: an
// LLM pass that strips leftover navigation / chrome / boilerplate the extractor
// leaked into the article body. It runs after extraction and before
// tokenization so the resulting tokens — and every downstream enrichment span —
// align with the cleaned text. It is best-effort and non-terminal: any error
// (or a guard rejection inside llm.Normalize) leaves the original text in place,
// so normalization can only improve the body, never block the fetch. Transient
// errors are retried with the shared back-off.
func (p *Pool) runNormalize(ctx context.Context, log *slog.Logger, title, text string, settings model.Settings) string {
	if strings.TrimSpace(text) == "" {
		return text
	}
	maxRetries := p.cfg.LLMMaxRetries
	for attempt := 0; attempt <= maxRetries; attempt++ {
		if ctx.Err() != nil {
			return text
		}
		if attempt > 0 && !p.backoff(ctx, log, attempt) {
			return text
		}

		cleaned, usage, err := p.llm.Normalize(ctx, title, text, settings)
		if err != nil {
			if isRetryable(err) {
				log.Warn("enrich: normalize transient error, will retry", "attempt", attempt, "max_retries", maxRetries, "err", err)
				continue
			}
			log.Warn("enrich: normalize failed, using unnormalized text", "err", err)
			return text
		}
		if cleaned != text {
			log.Info("enrich: content normalized",
				"original_bytes", len(text),
				"normalized_bytes", len(cleaned),
				"prompt_tokens", usage.PromptTokens,
				"completion_tokens", usage.CompletionTokens,
			)
		}
		return cleaned
	}
	log.Warn("enrich: normalize retries exhausted, using unnormalized text")
	return text
}

// enrichChunk annotates a single token span with retry/backoff, merges the
// addition into the running enrichment, validates the merged result, and returns
// it together with the model name that produced the chunk. It returns
// errArticleDeleted if the article vanished, ctx.Err() on cancellation, or the
// last error after exhausting retries.
func (p *Pool) enrichChunk(ctx context.Context, log *slog.Logger, a *model.Article, settings model.Settings, known knownVocabulary, existing model.Enrichment, span model.Span, idx, total int) (model.Enrichment, string, error) {
	// Narrow the known-term list to the tokens this chunk actually sends: a
	// whole-vocabulary list would cost more prompt than the annotations it saves.
	opts := ports.EnrichOptions{
		EnrichmentVersion: p.cfg.EnrichmentVersion,
		KnownTerms:        known.narrowForTokens(settings.TargetLanguage, tokensInSpan(a.Tokens, span)),
	}

	maxRetries := p.cfg.LLMMaxRetries
	var lastErr error
	for attempt := 0; attempt <= maxRetries; attempt++ {
		if ctx.Err() != nil {
			return model.Enrichment{}, "", ctx.Err()
		}
		if attempt > 0 && !p.backoff(ctx, log, attempt) {
			return model.Enrichment{}, "", ctx.Err()
		}

		addition, usage, err := p.llm.EnrichSpans(ctx, a, settings, opts, []model.Span{span})
		if err != nil {
			lastErr = err
			if isRetryable(err) {
				log.Warn("enrich: chunk transient error, will retry", "chunk", idx+1, "of", total, "attempt", attempt, "err", err)
				continue
			}
			log.Error("enrich: chunk permanent error", "chunk", idx+1, "of", total, "err", err)
			return model.Enrichment{}, "", err
		}
		if addition == nil {
			addition = &model.Enrichment{}
		}

		// Drop any individually-invalid annotation instead of failing the whole
		// chunk: a single empty translation or drifted phrase costs only that one
		// entry, and whatever stays uncovered is picked up by a later top-up pass.
		clean, report := sanitizeEnrichment(*addition, a.Tokens, []model.Span{span}, knownFilter{known: known, targetLang: settings.TargetLanguage})
		logSanitizeReport(log.With("chunk", idx+1, "of", total), "enrich: chunk dropped invalid annotations", report, span.End-span.Start+1, len(addition.Sentences))
		merged := mergeEnrichment(existing, clean)

		log.Info("enrich: chunk done",
			"chunk", idx+1, "of", total,
			"span_start", span.Start, "span_end", span.End,
			"prompt_tokens", usage.PromptTokens,
			"completion_tokens", usage.CompletionTokens,
		)
		return merged, usage.Model, nil
	}

	log.Error("enrich: chunk retries exhausted", "chunk", idx+1, "of", total, "attempts", maxRetries+1, "last_err", lastErr)
	return model.Enrichment{}, "", lastErr
}

// chunkTokens resolves the effective step-wise enrichment window size: the
// user's per-settings override (Settings.ChunkTokens) when set to a positive
// value, otherwise the deployment default (config.LLMChunkTokens).
func (p *Pool) chunkTokens(settings model.Settings) int {
	if settings.ChunkTokens > 0 {
		return settings.ChunkTokens
	}
	return p.cfg.LLMChunkTokens
}

// loadExistingEnrichment returns the enrichment already persisted for the
// article (for resuming a partially-completed run), or an empty enrichment when
// none exists or the lookup fails (treated as "start fresh").
func (p *Pool) loadExistingEnrichment(ctx context.Context, log *slog.Logger, id string) model.Enrichment {
	payload, err := p.store.GetArticlePayload(ctx, id)
	if err != nil {
		if !errors.Is(err, ports.ErrNotFound) {
			log.Warn("enrich: load existing enrichment failed, starting fresh", "err", err)
		}
		return model.Enrichment{}
	}
	if payload.Enrichment != nil {
		return *payload.Enrichment
	}
	return model.Enrichment{}
}

// spanCovered reports whether every token in span is already covered by a
// sentence in e — i.e. the chunk was annotated by a prior run and can be skipped.
func spanCovered(e model.Enrichment, span model.Span) bool {
	for i := span.Start; i <= span.End; i++ {
		if !tokenCovered(e, i) {
			return false
		}
	}
	return true
}

// tokenCovered reports whether token index i falls within at least one sentence
// range in e.
func tokenCovered(e model.Enrichment, i int) bool {
	for _, s := range e.Sentences {
		if i >= s.StartIndex && i <= s.EndIndex {
			return true
		}
	}
	return false
}

// backoff sleeps for the attempt's exponential back-off, returning false if ctx
// is cancelled during the wait.
func (p *Pool) backoff(ctx context.Context, log *slog.Logger, attempt int) bool {
	wait := backoffDuration(attempt, baseBackoff, maxBackoff)
	log.Info("enrich: backing off before retry", "attempt", attempt, "wait_ms", wait.Milliseconds())
	select {
	case <-ctx.Done():
		return false
	case <-time.After(wait):
		return true
	}
}

// setStatus updates the article's status (best-effort; logs on failure). Used
// for the in-flight states (fetching/enriching) where a failure to flip the UI
// state must not abort the pipeline.
func (p *Pool) setStatus(ctx context.Context, log *slog.Logger, id, status, errMsg string) {
	if err := p.store.SetStatus(ctx, id, status, errMsg); err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return // article deleted; the next store call handles it
		}
		log.Warn("enrich: set status failed", "status", status, "err", err)
	}
}

// setStage records the article's current pipeline step (a human-readable label
// the UI shows during processing) and logs the transition. Best-effort: a store
// error other than the article being deleted is logged but never aborts the
// pipeline. The store side bumps updated_at so the change rides the next delta
// sync to the client.
func (p *Pool) setStage(ctx context.Context, log *slog.Logger, id, stage string) {
	log.Info("enrich: stage", "stage", stage)
	if err := p.store.SetProgressStage(ctx, id, stage); err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return // article deleted; the next store call handles it
		}
		log.Warn("enrich: set progress stage failed", "stage", stage, "err", err)
	}
}

// setFailed records a terminal stage failure with its error message and reflects
// the failed status onto the in-memory article so the processing-finished log
// reports the true outcome. When the error carries a raw LLM response that failed
// to decode (rawResponseOf), that response is persisted alongside the error so
// the UI can show it verbatim.
func (p *Pool) setFailed(ctx context.Context, a *model.Article, status string, err error) {
	a.Status = status
	if setErr := p.store.SetFailed(ctx, a.ID, status, err.Error(), rawResponseOf(err)); setErr != nil {
		slog.Error("enrich: failed to set failed status",
			"article_id", a.ID,
			"status", status,
			"set_err", setErr,
			"original_err", err,
		)
	}
}

// ---------------------------------------------------------------------------
// Sanitization
// ---------------------------------------------------------------------------

type sanitizeReport struct {
	KnownWordsFiltered, KnownPhrasesFiltered                   int
	RebasedChunkOffsets, RealignedPhrases, BackfilledPhraseTxt int
	ClampedSentenceEnds, RecoveredFromGloss                    int
	OutOfRange, OutsideSpan, InvertedRange                     int
	EmptyTranslation, EchoedSource, PhraseTextMismatch         int
	KeptWords, KeptPhrases, KeptSentences                      int
}

func (r sanitizeReport) InvalidDropped() int {
	return r.OutOfRange + r.OutsideSpan + r.InvertedRange + r.EmptyTranslation + r.EchoedSource + r.PhraseTextMismatch
}

func (r sanitizeReport) kept() int { return r.KeptWords + r.KeptPhrases + r.KeptSentences }

func logSanitizeReport(log *slog.Logger, message string, r sanitizeReport, tokenCount, inputSentences int) {
	if r.InvalidDropped() == 0 {
		return
	}
	args := []any{
		"invalid_dropped", r.InvalidDropped(), "known_filtered", r.KnownWordsFiltered + r.KnownPhrasesFiltered,
		"kept_words", r.KeptWords, "kept_phrases", r.KeptPhrases, "kept_sentences", r.KeptSentences,
		"out_of_range", r.OutOfRange, "outside_span", r.OutsideSpan, "inverted_range", r.InvertedRange,
		"empty_translation", r.EmptyTranslation, "echoed_source", r.EchoedSource, "phrase_text_mismatch", r.PhraseTextMismatch,
		"rebased", r.RebasedChunkOffsets, "realigned_phrases", r.RealignedPhrases,
		"backfilled_phrase_text", r.BackfilledPhraseTxt, "clamped_sentence_ends", r.ClampedSentenceEnds,
		"recovered_from_glossary", r.RecoveredFromGloss,
	}
	if (tokenCount > 0 && inputSentences > 0 && r.KeptSentences == 0) || r.InvalidDropped() > r.kept() {
		log.Warn(message, args...)
	} else {
		log.Info(message, args...)
	}
}

func inSpans(start, end int, spans []model.Span) bool {
	if len(spans) == 0 {
		return true
	}
	for _, span := range spans {
		if start >= span.Start && end <= span.End {
			return true
		}
	}
	return false
}

// chunkOffset accepts a shift only when every annotation is chunk-relative and
// at least one word or phrase provides a better text match after shifting.
func chunkOffset(e model.Enrichment, tokens []model.Token, spans []model.Span) int {
	if len(spans) != 1 || spans[0].Start <= 0 {
		return 0
	}
	span := spans[0]
	length := span.End - span.Start + 1
	indices, anchors := 0, 0
	check := func(start, end int) bool {
		indices++
		return start >= 0 && end < length && end >= start && (end < span.Start || start > span.End)
	}
	for _, w := range e.DifficultWords {
		if !check(w.TokenIndex, w.TokenIndex) {
			return 0
		}
		shifted := normalizePhraseText(tokens[w.TokenIndex+span.Start].Text)
		current := normalizePhraseText(tokens[w.TokenIndex].Text)
		lemma := normalizePhraseText(w.Lemma)
		if lemma != "" && lemma == shifted && lemma != current {
			anchors++
		}
	}
	for _, p := range e.Phrases {
		if !check(p.StartIndex, p.EndIndex) {
			return 0
		}
		want := normalizePhraseText(p.Text)
		if want != "" && want == normalizePhraseText(joinTokenText(tokens, p.StartIndex+span.Start, p.EndIndex+span.Start)) && want != normalizePhraseText(joinTokenText(tokens, p.StartIndex, p.EndIndex)) {
			anchors++
		}
	}
	for _, s := range e.Sentences {
		end := s.EndIndex
		if end == length {
			end--
		}
		if !check(s.StartIndex, end) {
			return 0
		}
	}
	if indices > 0 && anchors > 0 {
		return span.Start
	}
	return 0
}

func realignPhrase(ph model.Phrase, tokens []model.Token, spans []model.Span) (model.Phrase, bool) {
	want := normalizePhraseText(ph.Text)
	if want == "" {
		return ph, false
	}
	k := len(strings.Fields(want))
	if k < 1 || k > 8 {
		return ph, false
	}
	start := max(0, ph.StartIndex-3)
	end := min(len(tokens)-k, ph.EndIndex+3)
	found := -1
	for i := start; i <= end; i++ {
		if !inSpans(i, i+k-1, spans) {
			continue
		}
		if normalizePhraseText(joinTokenText(tokens, i, i+k-1)) == want {
			if found >= 0 {
				return ph, false
			}
			found = i
		}
	}
	if found < 0 {
		return ph, false
	}
	ph.StartIndex, ph.EndIndex = found, found+k-1
	return ph, true
}

func sanitizeEnrichment(e model.Enrichment, tokens []model.Token, spans []model.Span, known knownFilter) (model.Enrichment, sanitizeReport) {
	var out model.Enrichment
	var report sanitizeReport
	out.Glossary = e.Glossary
	offset := chunkOffset(e, tokens, spans)
	if offset > 0 {
		report.RebasedChunkOffsets++
	}
	for _, dw := range e.DifficultWords {
		dw.TokenIndex += offset
		if dw.TokenIndex < 0 || dw.TokenIndex >= len(tokens) {
			report.OutOfRange++
			continue
		}
		if !inSpans(dw.TokenIndex, dw.TokenIndex, spans) {
			report.OutsideSpan++
			continue
		}
		if strings.TrimSpace(dw.Translation) == "" {
			report.EmptyTranslation++
			continue
		}
		if known.knowsWord(tokens[dw.TokenIndex]) {
			report.KnownWordsFiltered++
			continue
		}
		source := tokens[dw.TokenIndex].Text
		if translationEchoesSource(source, dw.Translation) {
			def := glossaryDefinitionFor(source, dw.Lemma, e.Glossary)
			if def == "" {
				report.EchoedSource++
				continue
			}
			dw.Translation, dw.Source = def, model.TranslationSourceGlossary
			report.RecoveredFromGloss++
		}
		out.DifficultWords = append(out.DifficultWords, dw)
		report.KeptWords++
	}
	for _, ph := range e.Phrases {
		ph.StartIndex += offset
		ph.EndIndex += offset
		if ph.StartIndex > ph.EndIndex {
			report.InvertedRange++
			continue
		}
		if strings.TrimSpace(ph.Translation) == "" {
			report.EmptyTranslation++
			continue
		}
		if ph.StartIndex < 0 || ph.EndIndex >= len(tokens) {
			report.OutOfRange++
			continue
		}
		if strings.TrimSpace(ph.Text) == "" {
			if !inSpans(ph.StartIndex, ph.EndIndex, spans) {
				report.OutsideSpan++
				continue
			}
			if ph.EndIndex-ph.StartIndex+1 > 6 {
				report.PhraseTextMismatch++
				continue
			}
			ph.Text = joinTokenText(tokens, ph.StartIndex, ph.EndIndex)
			report.BackfilledPhraseTxt++
		} else if !inSpans(ph.StartIndex, ph.EndIndex, spans) || normalizePhraseText(ph.Text) != normalizePhraseText(joinTokenText(tokens, ph.StartIndex, ph.EndIndex)) {
			var ok bool
			ph, ok = realignPhrase(ph, tokens, spans)
			if !ok {
				report.PhraseTextMismatch++
				continue
			}
			report.RealignedPhrases++
		}
		if !inSpans(ph.StartIndex, ph.EndIndex, spans) {
			report.OutsideSpan++
			continue
		}
		if known.knowsPhrase(tokens, ph.StartIndex, ph.EndIndex) {
			report.KnownPhrasesFiltered++
			continue
		}
		out.Phrases = append(out.Phrases, ph)
		report.KeptPhrases++
	}
	for _, s := range e.Sentences {
		s.StartIndex += offset
		s.EndIndex += offset
		if s.StartIndex > s.EndIndex {
			report.InvertedRange++
			continue
		}
		if strings.TrimSpace(s.Translation) == "" {
			report.EmptyTranslation++
			continue
		}
		boundary := len(tokens)
		if len(spans) == 1 {
			boundary = spans[0].End + 1
		}
		if s.EndIndex == boundary && s.StartIndex < boundary {
			s.EndIndex--
			report.ClampedSentenceEnds++
		}
		if s.StartIndex < 0 || s.EndIndex >= len(tokens) {
			report.OutOfRange++
			continue
		}
		if !inSpans(s.StartIndex, s.EndIndex, spans) {
			report.OutsideSpan++
			continue
		}
		out.Sentences = append(out.Sentences, s)
		report.KeptSentences++
	}
	return out, report
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

// uncoveredSpans returns the contiguous, inclusive token-index ranges in
// [0, tokenCount) that no sentence in e covers. It mirrors
// store.sentenceCoverage's covered-set computation (a token is covered when it
// falls within at least one sentence range) and returns the complementary gaps —
// the only ranges the incremental ("top up") enrich re-sends to the LLM. Returns
// nil when tokenCount <= 0 or every token is already covered.
func uncoveredSpans(e model.Enrichment, tokenCount int) []model.Span {
	if tokenCount <= 0 {
		return nil
	}
	covered := make([]bool, tokenCount)
	for _, s := range e.Sentences {
		start := max(s.StartIndex, 0)
		end := min(s.EndIndex, tokenCount-1)
		for i := start; i <= end; i++ {
			covered[i] = true
		}
	}

	var spans []model.Span
	for i := 0; i < tokenCount; {
		if covered[i] {
			i++
			continue
		}
		start := i
		for i < tokenCount && !covered[i] {
			i++
		}
		spans = append(spans, model.Span{Start: start, End: i - 1})
	}
	return spans
}

// mergeEnrichment combines an existing enrichment with the additions from an
// incremental ("top up") enrich pass. It is additive and the existing data
// always wins on conflict, so re-running a top up is idempotent:
//   - difficult_words: append additions for token indices not already present.
//   - phrases: append additions whose [start,end] range is not already present.
//   - glossary: append additions for terms not already present.
//   - sentences: append additions that do not overlap any token already covered
//     by an existing sentence, keeping the sentence set non-overlapping (the
//     reader maps each token to a single sentence).
//
// The returned enrichment uses fresh slices so the inputs are never mutated.
func mergeEnrichment(existing, addition model.Enrichment) model.Enrichment {
	merged := model.Enrichment{
		DifficultWords: append([]model.DifficultWord(nil), existing.DifficultWords...),
		Phrases:        append([]model.Phrase(nil), existing.Phrases...),
		Sentences:      append([]model.Sentence(nil), existing.Sentences...),
		Glossary:       append([]model.GlossaryItem(nil), existing.Glossary...),
	}

	seenWord := make(map[int]bool, len(existing.DifficultWords))
	for _, w := range existing.DifficultWords {
		seenWord[w.TokenIndex] = true
	}
	for _, w := range addition.DifficultWords {
		if seenWord[w.TokenIndex] {
			continue
		}
		seenWord[w.TokenIndex] = true
		merged.DifficultWords = append(merged.DifficultWords, w)
	}

	type phraseKey struct{ start, end int }
	seenPhrase := make(map[phraseKey]bool, len(existing.Phrases))
	for _, ph := range existing.Phrases {
		seenPhrase[phraseKey{ph.StartIndex, ph.EndIndex}] = true
	}
	for _, ph := range addition.Phrases {
		key := phraseKey{ph.StartIndex, ph.EndIndex}
		if seenPhrase[key] {
			continue
		}
		seenPhrase[key] = true
		merged.Phrases = append(merged.Phrases, ph)
	}

	seenTerm := make(map[string]bool, len(existing.Glossary))
	for _, g := range existing.Glossary {
		seenTerm[g.Term] = true
	}
	for _, g := range addition.Glossary {
		if seenTerm[g.Term] {
			continue
		}
		seenTerm[g.Term] = true
		merged.Glossary = append(merged.Glossary, g)
	}

	covered := make(map[int]bool)
	for _, s := range existing.Sentences {
		for i := s.StartIndex; i <= s.EndIndex; i++ {
			covered[i] = true
		}
	}
	for _, s := range addition.Sentences {
		if sentenceOverlaps(covered, s) {
			continue
		}
		merged.Sentences = append(merged.Sentences, s)
		for i := s.StartIndex; i <= s.EndIndex; i++ {
			covered[i] = true
		}
	}

	return merged
}

// sentenceOverlaps reports whether any token in s's inclusive range is already
// marked covered.
func sentenceOverlaps(covered map[int]bool, s model.Sentence) bool {
	for i := s.StartIndex; i <= s.EndIndex; i++ {
		if covered[i] {
			return true
		}
	}
	return false
}

// joinTokenText concatenates the text of tokens [start, end] (inclusive) with a
// single space between each. The range is assumed valid (callers validate
// indices first).
func joinTokenText(tokens []model.Token, start, end int) string {
	parts := make([]string, 0, end-start+1)
	for i := start; i <= end; i++ {
		parts = append(parts, tokens[i].Text)
	}
	return strings.Join(parts, " ")
}

// normalizePhraseText reduces a string to its lowercased word sequence: each run
// of non-alphanumeric runes (whitespace, punctuation) collapses to a single
// separating space, and leading/trailing separators are dropped. This makes the
// phrase-text comparison robust to punctuation and spacing differences between
// the model's echoed text and the tokenized source, so only the actual word
// sequence has to agree.
func normalizePhraseText(s string) string {
	return vocab.Normalize(s)
}

// translationEchoesSource reports whether translation is just the source text
// echoed back (case- and punctuation-insensitively) rather than an actual
// translation. An empty normalized translation is not treated as an echo — that
// case is handled by the empty-translation check.
func translationEchoesSource(source, translation string) bool {
	t := normalizePhraseText(translation)
	return t != "" && t == normalizePhraseText(source)
}

// glossaryDefinitionFor returns the glossary definition for a word, matching a
// glossary term (case- and punctuation-insensitively) against the word's surface
// form or its lemma. Returns "" when no glossary entry matches.
func glossaryDefinitionFor(word, lemma string, glossary []model.GlossaryItem) string {
	wn := normalizePhraseText(word)
	ln := normalizePhraseText(lemma)
	for _, g := range glossary {
		tn := normalizePhraseText(g.Term)
		if tn == "" {
			continue
		}
		if tn == wn || (ln != "" && tn == ln) {
			return strings.TrimSpace(g.Definition)
		}
	}
	return ""
}

// backoffDuration returns the capped exponential backoff for the given attempt
// (1-based: attempt=1 is the first retry).
func backoffDuration(attempt int, base, cap time.Duration) time.Duration {
	exp := math.Pow(2, float64(attempt-1))
	d := time.Duration(float64(base) * exp)
	if d > cap {
		return cap
	}
	return d
}

// isRetryable reports whether err is a transient condition worth retrying.
// It recognises the llm.APIError.Retryable() method if available.
type retryableErr interface {
	Retryable() bool
}

func isRetryable(err error) bool {
	if err == nil {
		return false
	}
	var re retryableErr
	if errors.As(err, &re) {
		return re.Retryable()
	}
	return false
}

// cancelled reports whether a stage error is the result of the worker's context
// being cancelled (graceful shutdown) rather than a genuine pipeline failure.
// It is true when ctx is already done, or when err wraps context.Canceled — the
// caller must then bail out without logging an ERROR, persisting a *_failed
// status, or firing Sentry: the article stays in its current queued/in-flight
// state and is re-selected on the next boot.
//
// Deliberately NOT matched: context.DeadlineExceeded. The worker context
// carries no deadline, so with a live ctx a DeadlineExceeded can only come from
// an HTTP client timeout (http.Client.Timeout wraps it since Go 1.16) — a slow
// provider or site, i.e. a real failure that must be retried and, if it keeps
// failing, recorded. Matching it here used to make every timed-out article
// bail out silently and sit in fetching/enriching forever.
func cancelled(ctx context.Context, err error) bool {
	if ctx.Err() != nil {
		return true
	}
	return errors.Is(err, context.Canceled)
}

// rawResponder is implemented by errors that carry the raw LLM output that
// failed to decode (llm.DecodeError). The accessor is duck-typed so this
// package need not import llm.
type rawResponder interface {
	RawResponse() string
}

// rawResponseOf returns the raw LLM response carried by err, or "" when err does
// not carry one (e.g. a fetch failure, an HTTP/network error, or a validation
// error).
func rawResponseOf(err error) string {
	if err == nil {
		return ""
	}
	var rr rawResponder
	if errors.As(err, &rr) {
		return rr.RawResponse()
	}
	return ""
}
