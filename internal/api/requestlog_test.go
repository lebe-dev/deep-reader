package api

import (
	"bytes"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/gofiber/fiber/v3"
)

// TestRefusedRequestLogsAtDebug pins that a request fasthttp could not read is
// logged at DEBUG, not WARN. The slog Sentry handler forwards WARN and above, so
// at WARN every scanner sending a malformed header to the public origin filed a
// Sentry event for a request that never reached a route — observed in
// production as a steady trickle of 400s on "/" from one bot.
func TestRefusedRequestLogsAtDebug(t *testing.T) {
	cases := []struct{ name, raw string }{
		{"malformed header", "GET / HTTP/1.1\r\nHost: example\r\nbroken header\r\n\r\n"},
		{"bad chunk framing", "GET / HTTP/1.1\r\nHost: example\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\n"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			var buf bytes.Buffer
			s := newTestServerLogged(t, &fakeStore{}, &fakeIngestor{}, &buf)
			buf.Reset() // drop construction-time logs

			if status := sendRawRequest(t, s, tc.raw); status != "400" {
				t.Fatalf("status = %s, want 400", status)
			}

			logged := buf.String()
			if !strings.Contains(logged, "msg=http_request") || !strings.Contains(logged, "level=DEBUG") {
				t.Fatalf("expected a DEBUG http_request line, got %q", logged)
			}
			if strings.Contains(logged, "level=WARN") || strings.Contains(logged, "level=ERROR") {
				t.Fatalf("refused request logged above DEBUG: %q", logged)
			}
		})
	}
}

// TestHandlerBadRequestStillWarns is the other half of the rule above: a 400 a
// handler decided on stays at WARN (and thus reaches Sentry), because it can
// only mean our own client sent something the server rejects.
func TestHandlerBadRequestStillWarns(t *testing.T) {
	var buf bytes.Buffer
	s := newTestServerLogged(t, &fakeStore{}, &fakeIngestor{}, &buf)
	buf.Reset()

	resp := doReq(t, s, http.MethodGet, "/api/config?since=not-a-time", nil, testToken)
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("status = %d, want 400", resp.StatusCode)
	}
	if logged := buf.String(); !strings.Contains(logged, "level=WARN") {
		t.Fatalf("handler 400 not logged at WARN: %q", logged)
	}
}

// sendRawRequest writes raw bytes to a real listener and returns the status code
// of the response. A request fasthttp refuses is rejected before routing, so
// app.Test — which starts from an already-parsed request — cannot exercise that
// path.
func sendRawRequest(t *testing.T, s *Server, raw string) string {
	t.Helper()

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	served := make(chan struct{})
	go func() {
		defer close(served)
		_ = s.App().Listener(ln, fiber.ListenConfig{DisableStartupMessage: true})
	}()

	conn, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatalf("dial: %v", err)
	}
	defer func() { _ = conn.Close() }()
	if _, err := conn.Write([]byte(raw)); err != nil {
		t.Fatalf("write request: %v", err)
	}
	_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	resp := make([]byte, 64)
	n, err := conn.Read(resp)
	if n == 0 {
		t.Fatalf("read response: %v", err)
	}
	_ = conn.Close()

	// Stop the server before the caller inspects the log buffer, so no handler
	// goroutine is still writing to it.
	if err := s.Shutdown(5 * time.Second); err != nil {
		t.Fatalf("shutdown: %v", err)
	}
	<-served

	fields := strings.Fields(string(resp[:n]))
	if len(fields) < 2 || !strings.HasPrefix(fields[0], "HTTP/") {
		t.Fatalf("unexpected response line: %q", string(resp[:n]))
	}
	return fields[1]
}
