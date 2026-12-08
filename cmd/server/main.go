// Command server is the Deep Reader backend entrypoint. It loads configuration
// from the environment, initialises structured logging, opens the SQLite store
// (running migrations), constructs the LLM client, extractor, enrichment worker
// pool and ingestion pipeline, builds the HTTP server (Fiber v3 + embedded PWA),
// starts the workers, and listens until SIGINT/SIGTERM triggers a graceful
// shutdown.
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/getsentry/sentry-go"

	"deep-reader/internal/api"
	"deep-reader/internal/comments"
	"deep-reader/internal/config"
	"deep-reader/internal/enrich"
	"deep-reader/internal/extract"
	"deep-reader/internal/ingest"
	"deep-reader/internal/lemma"
	"deep-reader/internal/llm"
	"deep-reader/internal/markdown"
	"deep-reader/internal/obs"
	"deep-reader/internal/passkey"
	"deep-reader/internal/ports"
	"deep-reader/internal/store"
	"deep-reader/internal/version"
	"deep-reader/internal/youtube"
)

// shutdownTimeout bounds how long graceful shutdown waits for in-flight
// requests before forcing the server down.
const shutdownTimeout = 15 * time.Second

func main() {
	if err := run(); err != nil {
		// Logging may not be configured yet; use the default logger.
		slog.Error("fatal", slog.Any("error", err))
		os.Exit(1)
	}
}

// run performs startup, blocks on the server, and orchestrates graceful
// shutdown. Returning an error from here surfaces a non-zero exit code.
func run() error {
	cfg, err := config.Load()
	if err != nil {
		return err
	}

	log := newLogger(cfg)
	slog.SetDefault(log)
	log.Info("starting deep-reader",
		slog.String("version", version.Version),
		slog.Int("http_port", cfg.HTTPPort),
		slog.String("database_path", cfg.DatabasePath),
		slog.String("llm_base_url", cfg.LLMAPIBaseURL),
		slog.String("llm_model", cfg.LLMModel),
		slog.Int("llm_max_concurrent", cfg.LLMMaxConcurrent),
		slog.Int("llm_max_retries", cfg.LLMMaxRetries),
		slog.Duration("llm_request_timeout", cfg.LLMRequestTimeout),
		slog.Duration("readability_timeout", cfg.ReadabilityTimeout),
		slog.Int("enrichment_version", cfg.EnrichmentVersion),
		slog.String("log_level", cfg.LogLevel),
		slog.String("log_format", cfg.LogFormat),
	)

	// Error tracking: only initialise Sentry when a DSN is configured; otherwise
	// the global hub stays client-less and every CaptureException/Recover call
	// elsewhere is a safe no-op. Flush on shutdown so buffered events are sent.
	if cfg.SentryDSN != "" {
		if err := sentry.Init(sentry.ClientOptions{
			Dsn:           cfg.SentryDSN,
			Environment:   cfg.SentryEnvironment,
			Release:       version.Version,
			EnableTracing: false,
		}); err != nil {
			return err
		}
		defer sentry.Flush(2 * time.Second)
		log.Info("sentry error tracking enabled", slog.String("environment", cfg.SentryEnvironment))
	}

	// rootCtx is cancelled on the first SIGINT/SIGTERM; it drives both the
	// worker pool lifetime and the shutdown sequence.
	rootCtx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	st, err := store.NewSQLite(rootCtx, cfg)
	if err != nil {
		return err
	}
	defer func() {
		if cerr := st.Close(); cerr != nil {
			log.Error("store close failed", slog.Any("error", cerr))
		}
	}()

	llmClient := llm.New(cfg, llm.WithProviderResolver(st))

	// Extraction: readability is always available; when markdown.new is enabled
	// it becomes the primary source with readability as the budgeted fallback.
	readabilityExtractor := extract.New(cfg)
	var extractor ports.Extractor = readabilityExtractor
	if cfg.MarkdownEnabled {
		extractor = markdown.NewChain(markdown.New(cfg), readabilityExtractor, st, cfg)
		log.Info("markdown.new extraction enabled",
			slog.String("base_url", cfg.MarkdownBaseURL),
			slog.Int("daily_limit", cfg.MarkdownDailyLimit),
			slog.Int("cost_per_article", cfg.MarkdownCostPerArticle),
		)
	}

	// Comment sources sit in front of the article extractors: a discussion-thread
	// URL is read through the site's own API and rendered as Markdown, everything
	// else falls through to the article path unchanged.
	extractor = comments.NewRouter(extractor, comments.NewHackerNews(cfg))
	audioClient := &youtube.TranscriptionClient{}
	ytExtractor := youtube.NewExtractor(cfg, st, &youtube.ExecMediaRunner{Config: cfg}, audioClient, &youtube.Outliner{})
	extractor = youtube.NewRouter(extractor, ytExtractor)

	// The lemmatizer annotates tokens with dictionary lemmas in the fetch stage,
	// which is what lets the vocabulary cache match a collected word in any
	// inflection (WORD-CACHE-ARCH.md §4). Loading its dictionary is the only
	// failure mode; it is not worth aborting the server over, so a failure logs
	// and leaves the pipeline running without lemmas.
	var lemmatizer ports.Lemmatizer
	if lem, lerr := lemma.New(); lerr != nil {
		log.Error("lemmatizer unavailable, tokens will carry no lemmas", slog.Any("error", lerr))
	} else {
		lemmatizer = lem
		// Articles ingested before this feature have lemma-less tokens. Repair
		// them in the background: batched, rate-limited and resumable, so it
		// never starves the enrichment workers (WORD-CACHE-ARCH.md §4.5).
		go lem.RunBackfill(rootCtx, st, log)
	}

	// Drop vocabulary tombstones past their retention window (§11.3). Best
	// effort: a failure here must not keep the server from starting.
	if pruned, perr := st.PruneVocabTombstones(rootCtx); perr != nil {
		log.Warn("vocabulary tombstone prune failed", slog.Any("error", perr))
	} else if pruned > 0 {
		log.Info("vocabulary tombstones pruned", slog.Int("count", pruned))
	}

	pool := enrich.NewPool(cfg, st, extractor, llmClient, lemmatizer)
	ingestor := ingest.New(cfg, st, pool, lemmatizer)
	log.Debug("components initialised: llm client, extractor, enrichment pool, ingestor")

	// Start the worker pool in its own goroutine; it blocks until rootCtx is
	// cancelled.
	go pool.Start(rootCtx)

	// The WebAuthn relying party is optional: without a resolvable RP ID (no
	// PASSKEY_RP_ID and no PUBLIC_BASE_URL) passkeys stay off and the rest of the
	// service starts normally. A malformed value, though, is an operator mistake
	// worth failing loudly for — silently ignoring it would leave the deployment
	// convinced passkeys work.
	var passkeys *passkey.Service
	switch svc, perr := passkey.New(cfg); {
	case perr == nil:
		passkeys = svc
		log.Info("passkeys enabled", slog.String("rp_id", svc.RPID()), slog.Any("origins", svc.Origins()))
	case errors.Is(perr, passkey.ErrDisabled):
		log.Info("passkeys disabled: set PASSKEY_RP_ID (or PUBLIC_BASE_URL) to enable them")
	default:
		return fmt.Errorf("passkey setup: %w", perr)
	}

	srv := api.New(cfg, st, ingestor,
		api.WithLogger(log),
		api.WithLLMClient(llmClient),
		api.WithPasskeys(passkeys),
		api.WithExtractor(extractor),
		api.WithAudioTester(audioClient),
		api.WithEnrichmentWorker(pool),
		api.WithLemmatizer(lemmatizer),
	)

	// Reclaim disk from public pages whose TTL ran out (and from files orphaned
	// when their article was deleted). Expiry is enforced on every request
	// regardless, so this sweep is housekeeping, not enforcement.
	go srv.RunPublicationSweeper(rootCtx)

	// Serve in a goroutine so main can wait on the signal context.
	serveErr := make(chan error, 1)
	go func() {
		log.Info("listening", slog.Int("port", cfg.HTTPPort))
		serveErr <- srv.Listen()
	}()

	select {
	case err := <-serveErr:
		// Listen returned before a signal — propagate the failure.
		return err
	case <-rootCtx.Done():
		log.Info("shutdown signal received; draining")
	}

	if err := srv.Shutdown(shutdownTimeout); err != nil {
		log.Error("graceful shutdown failed", slog.Any("error", err))
		return err
	}
	log.Info("shutdown complete")
	return nil
}

// newLogger builds a slog.Logger honouring cfg.LogLevel (debug|info|warn|error)
// and cfg.LogFormat (json|text), writing to stderr.
func newLogger(cfg *config.Config) *slog.Logger {
	opts := &slog.HandlerOptions{Level: parseLevel(cfg.LogLevel)}

	var handler slog.Handler
	if cfg.LogFormat == "text" {
		handler = slog.NewTextHandler(os.Stderr, opts)
	} else {
		handler = slog.NewJSONHandler(os.Stderr, opts)
	}
	// Forward ERROR-and-above records to Sentry. The wrapper is a no-op while
	// the global hub has no client (Sentry not configured) and is non-blocking
	// when it is, so a slow or unreachable Sentry never stalls logging.
	handler = obs.NewSentryHandler(handler)
	return slog.New(handler)
}

// parseLevel maps the config log level string to a slog.Level. Validation in
// config.Load guarantees one of the four values, so the default is unreachable
// in practice but kept for safety.
func parseLevel(level string) slog.Level {
	switch level {
	case "debug":
		return slog.LevelDebug
	case "warn":
		return slog.LevelWarn
	case "error":
		return slog.LevelError
	default:
		return slog.LevelInfo
	}
}
