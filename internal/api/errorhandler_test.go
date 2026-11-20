package api

import (
	"bytes"
	"errors"
	"strings"
	"testing"

	"github.com/gofiber/fiber/v3"
	"github.com/valyala/fasthttp"
)

// TestErrorHandlerLogLevels pins which errors reach the ERROR log — and through
// the slog Sentry handler, Sentry. A client dropping the connection before
// sending a request surfaces from fasthttp as 502, and a request fasthttp cannot
// parse at all surfaces as 501; both must stay below WARN, otherwise every
// scanner probe and every client speaking the wrong protocol to the port becomes
// an incident.
func TestErrorHandlerLogLevels(t *testing.T) {
	cases := []struct {
		name       string
		err        error
		wantStatus int
		wantLevel  string // empty: nothing logged at all
	}{
		{"client dropped connection", fiber.ErrBadGateway, fiber.StatusBadGateway, "level=DEBUG"},
		{"unparseable request", fiber.ErrNotImplemented, fiber.StatusNotImplemented, "level=DEBUG"},
		{"plain error", errors.New("boom"), fiber.StatusInternalServerError, "level=ERROR"},
		{"explicit 500", fiber.ErrInternalServerError, fiber.StatusInternalServerError, "level=ERROR"},
		{"service unavailable", fiber.ErrServiceUnavailable, fiber.StatusServiceUnavailable, "level=ERROR"},
		{"client error", fiber.ErrBadRequest, fiber.StatusBadRequest, ""},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			var buf bytes.Buffer
			s := newTestServerLogged(t, &fakeStore{}, &fakeIngestor{}, &buf)
			buf.Reset() // drop construction-time logs
			c := s.app.AcquireCtx(&fasthttp.RequestCtx{})
			defer s.app.ReleaseCtx(c)

			if err := s.errorHandler(c, tc.err); err != nil {
				t.Fatalf("error handler: %v", err)
			}
			if got := c.Response().StatusCode(); got != tc.wantStatus {
				t.Fatalf("status = %d, want %d", got, tc.wantStatus)
			}
			logged := buf.String()
			if tc.wantLevel == "" {
				if logged != "" {
					t.Fatalf("expected no log, got %q", logged)
				}
				return
			}
			if strings.Count(logged, "\n") != 1 || !strings.Contains(logged, tc.wantLevel) {
				t.Fatalf("expected one %s line, got %q", tc.wantLevel, logged)
			}
		})
	}
}
