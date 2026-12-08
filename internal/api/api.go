// Package api implements the HTTP layer of Deep Reader: the Fiber v3 router,
// request handlers, middleware (bearer auth, slog request logging, panic
// recovery, dev-only CORS, ingestion rate limiting) and embedded static serving
// of the SvelteKit PWA.
//
// Route map (architecture spec §9), all JSON unless noted:
//
//	GET    /healthz                         (no auth) liveness
//	GET    /api/config                      (no auth) bootstrap / delta sync; carries the
//	                                        setup/auth flag, library data only when authed
//	POST   /api/setup                       (no auth) first-run account creation -> {token}
//	POST   /api/login                       (no auth) credentials -> {token}
//	POST   /api/passkeys/login/begin        (no auth) discoverable WebAuthn challenge
//	POST   /api/passkeys/login/finish       (no auth) assertion -> {token}
//	POST   /api/logout                      end the current session
//	GET    /api/passkeys                    registered passkeys
//	POST   /api/passkeys/register/begin     WebAuthn creation challenge
//	POST   /api/passkeys/register/finish    attestation -> 201 the stored passkey
//	PATCH  /api/passkeys/:id                {name} -> 204; rename a passkey
//	DELETE /api/passkeys/:id                revoke a passkey -> 204
//	GET    /api/articles/:id                full enriched payload (409 if not enriched)
//	GET    /api/articles/:id/raw            raw LLM response captured on enrich failure
//	POST   /api/articles                    {url} -> {id,status} (rate limited)
//	POST   /api/articles/import             pre-extracted article -> ArticleMeta (200 on dedup)
//	DELETE /api/articles/:id                remove from library
//	POST   /api/articles/:id/retry          resume failed article from its stage
//	POST   /api/articles/:id/reenrich       {mode:full|topup} -> re-run enrichment
//	PUT    /api/articles/:id/progress       LWW progress upsert -> {applied}
//	PUT    /api/articles/:id/collapse       LWW folded-branch upsert -> {applied}
//	PUT    /api/articles/:id/pin            {pinned} -> 204; toggle library pin
//	GET    /api/articles/:id/publish        current public-page link, 404 when none
//	POST   /api/articles/:id/publish        {title,description} -> 201 {token,url,expires_at}
//	DELETE /api/articles/:id/publish        revoke the public page -> 204
//	PATCH  /api/settings                    partial settings update
//	POST   /api/lookups                     {events} -> {accepted}; record word/phrase lookups
//	POST   /api/vocab/delete                {entry_key} -> 204; soft-delete a vocabulary entry
//	POST   /api/translate                   {kind,text,lemma,context} -> translation of one saved term
//	GET    /api/llm-providers               list LLM connection profiles (keys masked)
//	POST   /api/llm-providers               create a profile (first one becomes active)
//	PATCH  /api/llm-providers/:id           update a profile (api_key write-only)
//	DELETE /api/llm-providers/:id           remove a profile
//	POST   /api/llm-providers/:id/activate  make a profile the active connection
//	GET    /api/stats                        library counters
//	GET    /.well-known/apple-app-site-association  (no auth) iOS passkey association
//	GET    /.well-known/assetlinks.json     (no auth) Android passkey association
//	GET    /p/:token                        (no auth) published page, 404 once expired
//	GET    /*                               embedded PWA (no auth, SPA fallback)
//
// Construct with New (which uses the embedded web.FS and slog.Default) and call
// Server.App to obtain the *fiber.App for Listen / Test, or Server.Listen /
// Server.Shutdown for lifecycle management.
package api

import (
	"context"
	"errors"
	"io/fs"
	"log/slog"
	"strconv"
	"time"

	"github.com/gofiber/fiber/v3"
	"github.com/gofiber/fiber/v3/middleware/limiter"

	"deep-reader/internal/config"
	"deep-reader/internal/mcp"
	"deep-reader/internal/model"
	"deep-reader/internal/passkey"
	"deep-reader/internal/ports"
	"deep-reader/internal/publish"
	"deep-reader/web"
)

// Server wires the Fiber app, dependencies, and configuration for the HTTP
// layer. Construct it with New.
type Server struct {
	audioTester ports.AudioTester
	cfg         *config.Config
	store       ports.Store
	ingest      ports.Ingestor
	log         *slog.Logger
	loginGuard  *loginGuard
	app         *fiber.App
	// pub stores the generated public article pages. It is nil when the page
	// directory could not be opened, which disables publishing but must not
	// keep the rest of the service from starting.
	pub *publish.Publisher

	// passkey is the WebAuthn relying party. It is nil when the deployment has no
	// usable PASSKEY_* configuration, and every passkey route then answers 501
	// while GET /api/config reports the feature as off — so a server without an
	// RP ID never offers a flow that can only fail.
	passkey *passkey.Service

	// llm serves POST /api/translate — the on-demand translation of a word the
	// user saved manually (WORD-CACHE-ARCH.md §18). It is nil when the server
	// was built without one, and the endpoint then answers 503 instead of
	// panicking: every other route must keep working.
	llm ports.LLMClient

	// extractor runs POST /api/articles/extract for clients that process the
	// content themselves. It is nil when the server has no extractor, and the
	// endpoint then answers 503.
	extractor ports.Extractor

	// enrich wakes the server pipeline after an import stores a fetched article.
	// It is nil in tests and in builds that drive the pool directly.
	enrich ports.EnrichmentWorker

	// lemmatizer auto-lemmatizes words saved via POST /api/v1/vocab when lemma
	// is omitted. Nil falls back to normalized lowercase text.
	lemmatizer ports.Lemmatizer

	// ingestMax overrides the POST /api/articles per-minute limit. Zero means
	// use the default; tests set a small value to trip the 429 deterministically.
	ingestMax int
	// translateMax overrides the POST /api/translate per-minute limit. Zero
	// means use the default.
	translateMax int
	// chatMax overrides the POST /api/articles/:id/chat per-minute limit. Zero
	// means use the default.
	chatMax int
	// passkeyMax overrides the passkey login per-minute limit. Zero means use
	// the default.
	passkeyMax int
}

// Option customises Server construction. It exists primarily so tests can
// inject a fake static filesystem and a discard logger; production code uses
// New, which applies the embedded web.FS and slog.Default.
type Option func(*serverOptions)

type serverOptions struct {
	audioTester ports.AudioTester
	siteFS      fs.FS
	log         *slog.Logger
	llm         ports.LLMClient
	passkey     *passkey.Service
	extractor   ports.Extractor
	enrich      ports.EnrichmentWorker
	lemmatizer  ports.Lemmatizer
}

func WithAudioTester(tester ports.AudioTester) Option {
	return func(o *serverOptions) { o.audioTester = tester }
}

// WithPasskeys supplies the WebAuthn relying party. Without it the passkey
// routes answer 501 and /api/config reports passkeys as unavailable, which is
// exactly what a deployment with no PASSKEY_* configuration should do.
func WithPasskeys(svc *passkey.Service) Option {
	return func(o *serverOptions) { o.passkey = svc }
}

// WithLLMClient supplies the client POST /api/translate calls. Without it that
// one route answers 503 and everything else is unaffected — which is also what
// keeps api.New's documented three-argument signature intact.
func WithLLMClient(client ports.LLMClient) Option {
	return func(o *serverOptions) { o.llm = client }
}

// WithExtractor supplies the extractor POST /api/articles/extract uses.
// Without it that route answers 503.
func WithExtractor(extractor ports.Extractor) Option {
	return func(o *serverOptions) { o.extractor = extractor }
}

// WithEnrichmentWorker supplies the pipeline that POST /api/articles/import
// wakes after storing a fetched article. Without it the imported article stays
// fetched until the next pool start or another notify.
func WithEnrichmentWorker(worker ports.EnrichmentWorker) Option {
	return func(o *serverOptions) { o.enrich = worker }
}

// WithLemmatizer supplies the lemmatizer used by POST /api/v1/vocab when
// lemma is omitted.
func WithLemmatizer(lem ports.Lemmatizer) Option {
	return func(o *serverOptions) { o.lemmatizer = lem }
}

// WithStaticFS overrides the embedded PWA filesystem (used in tests).
func WithStaticFS(siteFS fs.FS) Option {
	return func(o *serverOptions) { o.siteFS = siteFS }
}

// WithLogger overrides the request/error logger (used in tests).
func WithLogger(log *slog.Logger) Option {
	return func(o *serverOptions) { o.log = log }
}

// New builds the HTTP server: it constructs the Fiber app, installs middleware,
// registers the API routes under /api (bearer-protected) plus the
// unauthenticated /healthz, and mounts the embedded PWA at the origin root.
//
// The signature matches the ports.go integration contract
// (New(cfg, store, ingestor)); functional options are additive and optional.
func New(cfg *config.Config, st ports.Store, ing ports.Ingestor, opts ...Option) *Server {
	o := &serverOptions{siteFS: web.FS(), log: slog.Default()}
	for _, opt := range opts {
		opt(o)
	}

	s := &Server{
		audioTester: o.audioTester,
		cfg:         cfg,
		store:       st,
		ingest:      ing,
		llm:         o.llm,
		extractor:   o.extractor,
		enrich:      o.enrich,
		lemmatizer:  o.lemmatizer,
		passkey:     o.passkey,
		log:         o.log,
		loginGuard:  newLoginGuard(cfg.LoginMaxAttempts, cfg.LoginAttemptWindow, cfg.LoginLockoutDuration),
	}

	// Public pages are an optional capability: if their directory cannot be
	// opened (read-only volume, bad path), publishing answers 503 while the
	// reader itself keeps working.
	if pub, err := publish.NewPublisher(cfg.PublicPagesDir); err != nil {
		o.log.Error("public pages disabled", slog.Any("error", err), slog.String("dir", cfg.PublicPagesDir))
	} else {
		s.pub = pub
	}

	s.app = s.buildApp(o.siteFS)
	return s
}

// App returns the underlying *fiber.App, e.g. for app.Test in unit tests.
func (s *Server) App() *fiber.App { return s.app }

// Listen starts serving on cfg.HTTPPort and blocks until the server stops.
func (s *Server) Listen() error {
	return s.app.Listen(":"+strconv.Itoa(s.cfg.HTTPPort), fiber.ListenConfig{
		DisableStartupMessage: true,
	})
}

// Shutdown gracefully stops the server, waiting up to the given timeout for
// in-flight requests to complete.
func (s *Server) Shutdown(timeout time.Duration) error {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	return s.app.ShutdownWithContext(ctx)
}

// buildApp assembles the Fiber app, middleware chain, and routes.
func (s *Server) buildApp(siteFS fs.FS) *fiber.App {
	app := fiber.New(fiber.Config{
		AppName:      "deep-reader",
		ErrorHandler: s.errorHandler,
		// When deployed behind a reverse proxy (the documented setup), trust its
		// forwarded header so c.IP() — and therefore the per-IP login guard and
		// request logger — sees the real client address rather than the proxy's.
		TrustProxy:       s.cfg.TrustProxy,
		TrustProxyConfig: s.trustProxyConfig(),
		ProxyHeader:      fiber.HeaderXForwardedFor,
	})

	// Global middleware: assign a correlation id first so every downstream log
	// line (including a recovered panic and the request line) can carry it; then
	// recover so panics in anything below become 500s; then structured request
	// logging; then dev-only CORS.
	app.Use(newRequestID())
	app.Use(newRecover(s.log))
	app.Use(newRequestLogger(s.log))
	if c := newCORS(s.devMode()); c != nil {
		app.Use(c)
	}

	// Operational, unauthenticated.
	app.Get("/healthz", s.healthz)

	// Public auth/bootstrap endpoints, reachable before login. They are
	// registered directly on the app (ahead of the protected /api group below) so
	// the group's requireAuth middleware does not apply to them. /api/config
	// carries the setup/auth flag and only returns library data when the request
	// is authenticated.
	app.Get("/api/config", s.getConfig)
	app.Post("/api/setup", s.setup)
	app.Post("/api/login", s.login)
	// Passkey sign-in is unauthenticated by definition — it runs before a session
	// exists — so both halves of the ceremony are registered here, ahead of the
	// protected group, and carry their own rate limiter (left of the terminal
	// handler, as everywhere else).
	app.Post("/api/passkeys/login/begin", s.passkeyRateLimiter(), s.beginPasskeyLogin)
	app.Post("/api/passkeys/login/finish", s.passkeyRateLimiter(), s.finishPasskeyLogin)

	// Public REST API (/api/v1/*), registered directly on app ahead of the
	// session-authenticated /api group so session middleware does not run.
	v1 := app.Group("/api/v1", s.requirePublicAPIEnabled, s.requireAPIToken)
	v1.Get("/articles", s.v1ListArticles)
	v1.Get("/articles/:id", s.v1GetArticle)
	v1.Get("/vocab", s.v1ListVocab)
	v1.Get("/stats", s.getStats)

	v1.Post("/articles", s.requireWriteScope, s.ingestRateLimiter(), s.addArticle)
	v1.Post("/articles/:id/retry", s.requireWriteScope, s.retryArticle)
	v1.Post("/articles/:id/reenrich", s.requireWriteScope, s.reEnrichArticle)
	v1.Put("/articles/:id/pin", s.requireWriteScope, s.setPinned)
	v1.Post("/articles/:id/publish", s.requireWriteScope, s.publishArticle)
	v1.Delete("/articles/:id/publish", s.requireWriteScope, s.unpublishArticle)
	v1.Post("/vocab", s.requireWriteScope, s.vocabTranslateRateLimiter(s.translateRateLimiter()), s.v1AddVocab)
	v1.Post("/vocab/delete", s.requireWriteScope, s.deleteVocabEntry)
	v1.All("/*", func(c fiber.Ctx) error {
		return sendError(c, fiber.StatusNotFound, "not found")
	})

	// MCP Streamable HTTP endpoint (/api/mcp), registered directly on app ahead
	// of the session-authenticated /api group so session middleware does not run.
	mcpHandler := mcp.NewHandler(
		&mcpServiceAdapter{srv: s},
		mcp.WithScopeFunc(func(c fiber.Ctx) (model.APITokenScope, bool) {
			tok, ok := apiTokenOf(c)
			if !ok {
				return "", false
			}
			return tok.Scope, true
		}),
	)
	app.All("/api/mcp",
		s.requireMCPEnabled,
		s.requireAPIToken,
		s.mcpToolRateLimiter(s.ingestRateLimiter(), s.translateRateLimiter()),
		mcpHandler.Handle,
	)

	// All other /api/* routes require a valid session token.
	api := app.Group("/api", s.requireAuth)

	api.Post("/logout", s.logout)
	api.Get("/stats", s.getStats)

	api.Get("/articles/:id", s.getArticle)
	api.Get("/articles/:id/raw", s.getArticleRaw)
	// The rate limiter must precede the terminal handler: Fiber runs route
	// handlers left-to-right and addArticle never calls c.Next(), so a limiter
	// registered after it would never execute. Putting it first throttles the
	// endpoint as intended.
	api.Post("/articles", s.ingestRateLimiter(), s.addArticle)
	// Library migration fast path: the client uploads an article it already
	// extracted (and optionally enriched) locally. It fetches nothing and calls
	// no provider, so it needs no rate limiter; the article path is registered
	// ahead of the parameterised ones below like every other static segment.
	api.Post("/articles/import", s.importArticle)
	// Fetch-only path: a client asks the server to extract a page, then
	// normalizes and enriches it on the device. It shares the ingestion limiter
	// because it performs outbound requests.
	api.Post("/articles/extract", s.ingestRateLimiter(), s.extractArticle)
	api.Delete("/articles/:id", s.deleteArticle)
	api.Post("/articles/:id/retry", s.retryArticle)
	api.Post("/articles/:id/reenrich", s.reEnrichArticle)
	api.Put("/articles/:id/progress", s.putProgress)
	api.Put("/articles/:id/collapse", s.putThreadCollapse)
	api.Get("/articles/:id/chat", s.getArticleChat)
	api.Post("/articles/:id/chat", s.chatRateLimiter(), s.streamArticleChat)
	api.Put("/articles/:id/chat", s.putArticleChat)
	api.Put("/articles/:id/pin", s.setPinned)
	api.Get("/articles/:id/publish", s.getPublication)
	api.Post("/articles/:id/publish", s.publishArticle)
	api.Delete("/articles/:id/publish", s.unpublishArticle)

	// Passkey management. Registration is authenticated: a passkey is added to an
	// account the caller already controls.
	api.Get("/passkeys", s.listPasskeys)
	api.Post("/passkeys/register/begin", s.beginPasskeyRegistration)
	api.Post("/passkeys/register/finish", s.finishPasskeyRegistration)
	api.Patch("/passkeys/:id", s.renamePasskey)
	api.Delete("/passkeys/:id", s.deletePasskey)

	api.Patch("/settings", s.patchSettings)

	// Word cache writes. The read side is the /api/config delta.
	api.Post("/lookups", s.saveLookups)
	api.Post("/vocab/delete", s.deleteVocabEntry)
	// On-demand translation of one manually saved term. Rate-limited because it
	// is the only client-triggered LLM call in the app, and the limiter must sit
	// LEFT of the terminal handler (see ingestRateLimiter).
	api.Post("/translate", s.translateRateLimiter(), s.translateTerm)
	api.Get("/audio-config", s.getAudioConfig)
	api.Patch("/audio-config", s.updateAudioConfig)
	api.Post("/audio-config/test", s.translateRateLimiter(), s.testAudioConfig)

	api.Get("/llm-providers", s.listLLMProviders)
	api.Post("/llm-providers", s.createLLMProvider)
	api.Patch("/llm-providers/:id", s.updateLLMProvider)
	api.Delete("/llm-providers/:id", s.deleteLLMProvider)
	api.Post("/llm-providers/:id/activate", s.activateLLMProvider)

	api.Get("/tokens", s.listAPITokens)
	api.Post("/tokens", s.createAPIToken)
	api.Patch("/tokens/:id", s.updateAPIToken)
	api.Delete("/tokens/:id", s.deleteAPIToken)

	// Native app association, no auth. Both are read by the OS over plain HTTPS
	// before the app is ever signed in, and they must be registered ahead of the
	// static mount or the SPA fallback answers them with index.html.
	app.Get("/.well-known/apple-app-site-association", s.serveAppleAppSiteAssociation)
	app.Get("/.well-known/assetlinks.json", s.serveAssetLinks)

	// Public article pages, no auth. Registered ahead of the static mount so the
	// SPA fallback never swallows a share link, and behind its own path prefix
	// so it cannot collide with a client route.
	app.Get("/p/:token", s.servePublicPage)

	// Embedded PWA at the origin root, no auth, SPA fallback. Registered last so
	// it only handles paths not claimed by /healthz or /api.
	registerStatic(app, siteFS)

	return app
}

// devMode reports whether the server runs in development mode, which loosens
// CORS. We key this off LOG_LEVEL=debug per the task brief.
func (s *Server) devMode() bool {
	return s.cfg.LogLevel == "debug"
}

// trustProxyConfig builds the Fiber trusted-proxy allowlist. With an explicit
// TRUSTED_PROXIES list we trust exactly those peers; with none we fall back to
// trusting the loopback, private, and link-local ranges, which covers the
// documented reverse-proxy-on-loopback / Docker deployment without extra config.
// It is only consulted by Fiber when cfg.TrustProxy is true.
func (s *Server) trustProxyConfig() fiber.TrustProxyConfig {
	if len(s.cfg.TrustedProxies) > 0 {
		return fiber.TrustProxyConfig{Proxies: s.cfg.TrustedProxies}
	}
	return fiber.TrustProxyConfig{Loopback: true, Private: true, LinkLocal: true}
}

// defaultIngestMax is the per-minute cap on POST /api/articles. The user is
// single, so this only guards against a runaway script, not abuse.
const defaultIngestMax = 20

// ingestRateLimiter limits POST /api/articles to a modest rate. It must be
// registered AHEAD of the terminal addArticle handler: Fiber runs route
// handlers left-to-right and addArticle never calls c.Next(), so a limiter
// registered after it would never run.
func (s *Server) ingestRateLimiter() fiber.Handler {
	max := defaultIngestMax
	if s.ingestMax > 0 {
		max = s.ingestMax
	}
	return limiter.New(limiter.Config{
		Max:        max,
		Expiration: time.Minute,
		LimitReached: func(c fiber.Ctx) error {
			return sendError(c, fiber.StatusTooManyRequests, "rate limit exceeded; slow down")
		},
	})
}

// defaultTranslateMax is the per-minute cap on POST /api/translate. Saving a
// word is a deliberate, one-at-a-time action, so this is generous for a reader
// and still bounds what a stuck client can spend at the provider.
const defaultTranslateMax = 60

// translateRateLimiter limits POST /api/translate. Like ingestRateLimiter it
// must be registered ahead of the terminal handler.
func (s *Server) translateRateLimiter() fiber.Handler {
	max := defaultTranslateMax
	if s.translateMax > 0 {
		max = s.translateMax
	}
	return limiter.New(limiter.Config{
		Max:        max,
		Expiration: time.Minute,
		LimitReached: func(c fiber.Ctx) error {
			return sendError(c, fiber.StatusTooManyRequests, "rate limit exceeded; slow down")
		},
	})
}

// defaultChatMax is the per-minute cap on POST /api/articles/:id/chat.
const defaultChatMax = 30

// chatRateLimiter limits POST /api/articles/:id/chat ahead of the terminal handler.
func (s *Server) chatRateLimiter() fiber.Handler {
	max := defaultChatMax
	if s.chatMax > 0 {
		max = s.chatMax
	}
	return limiter.New(limiter.Config{
		Max:        max,
		Expiration: time.Minute,
		LimitReached: func(c fiber.Ctx) error {
			return sendError(c, fiber.StatusTooManyRequests, "rate limit exceeded; slow down")
		},
	})
}

// defaultPasskeyMax is the per-minute cap on the unauthenticated passkey login
// ceremony. A real sign-in is one or two calls; the cap bounds what an anonymous
// caller can make the server spend on challenge state and signature validation.
const defaultPasskeyMax = 30

// passkeyRateLimiter limits the public passkey login endpoints. Like the other
// limiters it must be registered ahead of the terminal handler.
func (s *Server) passkeyRateLimiter() fiber.Handler {
	max := defaultPasskeyMax
	if s.passkeyMax > 0 {
		max = s.passkeyMax
	}
	return limiter.New(limiter.Config{
		Max:        max,
		Expiration: time.Minute,
		LimitReached: func(c fiber.Ctx) error {
			return sendError(c, fiber.StatusTooManyRequests, "rate limit exceeded; slow down")
		},
	})
}

// errorHandler is the app-wide fallback for errors returned by handlers or
// raised by middleware (including recovered panics, surfaced as *fiber.Error
// with status 500). It emits the standard JSON apiError envelope and never
// leaks internals.
//
// 5xx errors are reported to Sentry only through the ERROR log line: the slog
// Sentry handler (internal/obs) turns it into an event carrying method, path
// and request_id as tags. Capturing here as well used to file every incident
// twice, once of them as an untitled "Unknown error".
func (s *Server) errorHandler(c fiber.Ctx, err error) error {
	status := fiber.StatusInternalServerError
	msg := "internal server error"

	var fe *fiber.Error
	if errors.As(err, &fe) {
		status = fe.Code
		if status < 500 {
			msg = fe.Message
		}
	}
	if status < 500 {
		// A 400 reaches this handler only for a request Fiber refused to read:
		// every handler answers 400 itself through sendError and returns nil, so
		// this one is Fiber's mapping of bytes fasthttp could not parse (a
		// malformed header, chunk framing, or request line; a rejected method
		// token is the 501 case below). Log the reason at DEBUG — the request
		// line is logged by newRequestLogger, also below WARN — because no route
		// ran and nobody receives the response.
		if status == fiber.StatusBadRequest {
			s.log.Log(c.Context(), slog.LevelDebug, "client sent a request that could not be parsed",
				slog.String("method", c.Method()),
				slog.String("path", c.Path()),
				slog.String("request_id", requestIDOf(c)),
				slog.Any("error", err),
			)
		}
		return sendError(c, status, msg)
	}

	level := slog.LevelError
	logMsg := "unhandled error"
	// The two statuses below never originate in our handlers — they are
	// produced by Fiber's serverErrorHandler — so they describe bytes fasthttp
	// could not turn into a request. In both cases no route ran, nobody receives
	// the response, and it is not our failure: at ERROR they would page Sentry
	// for every scanner probe and every client that speaks the wrong protocol
	// to the port.
	switch status {
	case fiber.StatusBadGateway:
		// No handler here answers 502 through the error handler (the vocab
		// endpoint sends its own 502 directly), so a 502 can only come from
		// Fiber's serverErrorHandler, which maps any non-timeout net.Error
		// raised while fasthttp reads a request — typically a client or the
		// reverse proxy resetting the connection — to ErrBadGateway.
		level = slog.LevelDebug
		logMsg = "client connection dropped before the request was read"
	case fiber.StatusNotImplemented:
		// Likewise no route of ours answers 501 through here (the passkey
		// routes write their own response), so a 501 is Fiber's mapping of an
		// unparseable request line — a method token fasthttp rejects, such as
		// the HTTP/2 preface or a TLS handshake sent to the plain-text port —
		// or of an unknown transfer-encoding.
		level = slog.LevelDebug
		logMsg = "client sent a request that could not be parsed"
	}
	s.log.Log(c.Context(), level, logMsg,
		slog.String("method", c.Method()),
		slog.String("path", c.Path()),
		slog.String("request_id", requestIDOf(c)),
		slog.Any("error", err),
	)
	return sendError(c, status, msg)
}
