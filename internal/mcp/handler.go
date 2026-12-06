package mcp

import (
	"bytes"
	"encoding/json"
	"strings"

	"github.com/gofiber/fiber/v3"

	"deep-reader/internal/model"
	"deep-reader/internal/version"
)

// Option configures a Handler.
type Option func(*Handler)

// WithScopeFunc overrides how Handle extracts the authenticated token scope
// from a Fiber request context.
func WithScopeFunc(fn func(fiber.Ctx) (model.APITokenScope, bool)) Option {
	return func(h *Handler) {
		h.scopeFn = fn
	}
}

// Handler serves stateless Streamable HTTP MCP requests over Fiber v3.
type Handler struct {
	svc     Service
	scopeFn func(fiber.Ctx) (model.APITokenScope, bool)
}

// NewHandler constructs a Handler backed by svc.
func NewHandler(svc Service, opts ...Option) *Handler {
	h := &Handler{svc: svc}
	for _, opt := range opts {
		if opt != nil {
			opt(h)
		}
	}
	return h
}

// Handle is the Fiber route handler for /api/mcp. It reads the authenticated
// model.APITokenScope from c.Locals(ScopeLocalsKey) (or the configured
// WithScopeFunc) and delegates to HandleWithScope.
func (h *Handler) Handle(c fiber.Ctx) error {
	if c.Method() != fiber.MethodPost {
		c.Set(fiber.HeaderAllow, fiber.MethodPost)
		return c.Status(fiber.StatusMethodNotAllowed).JSON(fiber.Map{"error": "method not allowed"})
	}

	scope, ok := h.resolveScope(c)
	if !ok || !scope.Valid() {
		return c.Status(fiber.StatusUnauthorized).JSON(fiber.Map{"error": "authentication required"})
	}
	return h.HandleWithScope(c, scope)
}

// HandleWithScope processes a Streamable HTTP MCP request with an explicit
// token scope.
func (h *Handler) HandleWithScope(c fiber.Ctx, scope model.APITokenScope) error {
	if c.Method() != fiber.MethodPost {
		c.Set(fiber.HeaderAllow, fiber.MethodPost)
		return c.Status(fiber.StatusMethodNotAllowed).JSON(fiber.Map{"error": "method not allowed"})
	}
	if !acceptsJSON(c.Get(fiber.HeaderAccept)) {
		return c.Status(fiber.StatusNotAcceptable).JSON(fiber.Map{"error": "not acceptable"})
	}
	if !scope.Valid() {
		return c.Status(fiber.StatusUnauthorized).JSON(fiber.Map{"error": "authentication required"})
	}

	body := bytes.TrimSpace(c.Body())
	if len(body) == 0 {
		return sendRPCError(c, fiber.StatusBadRequest, json.RawMessage("null"), CodeParseError, "parse error")
	}

	var req Request
	if err := json.Unmarshal(body, &req); err != nil {
		return sendRPCError(c, fiber.StatusBadRequest, json.RawMessage("null"), CodeParseError, "parse error")
	}

	id := normalizedID(req.ID)
	if req.JSONRPC != "2.0" || strings.TrimSpace(req.Method) == "" {
		return sendRPCError(c, fiber.StatusBadRequest, id, CodeInvalidRequest, "invalid request")
	}

	switch req.Method {
	case "notifications/initialized":
		return c.Status(fiber.StatusAccepted).Send(nil)

	case "initialize":
		var params InitializeParams
		if err := decodeOptionalParams(req.Params, &params); err != nil {
			return sendRPCError(c, fiber.StatusOK, id, CodeInvalidParams, "invalid params")
		}
		return sendRPCResult(c, id, InitializeResult{
			ProtocolVersion: negotiateProtocolVersion(params.ProtocolVersion),
			Capabilities: ServerCapabilities{
				Tools: map[string]any{},
			},
			ServerInfo: ServerInfo{
				Name:    ServerName,
				Version: version.Version,
			},
		})

	case "ping":
		return sendRPCResult(c, id, map[string]any{})

	case "tools/list":
		return sendRPCResult(c, id, ListToolsResult{
			Tools: toolsForScope(scope),
		})

	case "tools/call":
		if err := validateJSONObject(req.Params); err != nil {
			return sendRPCError(c, fiber.StatusOK, id, CodeInvalidParams, "invalid params")
		}
		var params CallToolParams
		if err := decodeOptionalParams(req.Params, &params); err != nil {
			return sendRPCError(c, fiber.StatusOK, id, CodeInvalidParams, "invalid params")
		}
		res, rpcErr := executeTool(c.Context(), h.svc, scope, params)
		if rpcErr != nil {
			return sendRPCError(c, fiber.StatusOK, id, rpcErr.Code, rpcErr.Message)
		}
		return sendRPCResult(c, id, res)

	default:
		if strings.HasPrefix(req.Method, "notifications/") && len(bytes.TrimSpace(req.ID)) == 0 {
			return c.Status(fiber.StatusAccepted).Send(nil)
		}
		return sendRPCError(c, fiber.StatusOK, id, CodeMethodNotFound, "method not found")
	}
}

func (h *Handler) resolveScope(c fiber.Ctx) (model.APITokenScope, bool) {
	if h.scopeFn != nil {
		return h.scopeFn(c)
	}
	v, ok := c.Locals(ScopeLocalsKey).(model.APITokenScope)
	return v, ok
}

func negotiateProtocolVersion(requested string) string {
	switch strings.TrimSpace(requested) {
	case ProtocolVersion20250326:
		return ProtocolVersion20250326
	case ProtocolVersion20241105:
		return ProtocolVersion20241105
	default:
		return DefaultProtocolVersion
	}
}

func acceptsJSON(accept string) bool {
	if strings.TrimSpace(accept) == "" {
		return true
	}
	for _, part := range strings.Split(accept, ",") {
		mediaType := strings.ToLower(strings.TrimSpace(strings.SplitN(part, ";", 2)[0]))
		if mediaType == "*/*" || mediaType == "application/*" || mediaType == "application/json" {
			return true
		}
	}
	return false
}

func decodeOptionalParams(raw json.RawMessage, dst any) error {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 || bytes.Equal(trimmed, []byte("null")) {
		return nil
	}
	return json.Unmarshal(trimmed, dst)
}

func normalizedID(id json.RawMessage) json.RawMessage {
	trimmed := bytes.TrimSpace(id)
	if len(trimmed) == 0 {
		return json.RawMessage("null")
	}
	return trimmed
}

func sendRPCResult(c fiber.Ctx, id json.RawMessage, result any) error {
	c.Set(fiber.HeaderContentType, fiber.MIMEApplicationJSON)
	return c.Status(fiber.StatusOK).JSON(Response{
		JSONRPC: "2.0",
		ID:      id,
		Result:  result,
	})
}

func sendRPCError(c fiber.Ctx, status int, id json.RawMessage, code int, message string) error {
	c.Set(fiber.HeaderContentType, fiber.MIMEApplicationJSON)
	return c.Status(status).JSON(Response{
		JSONRPC: "2.0",
		ID:      id,
		Error: &RPCError{
			Code:    code,
			Message: message,
		},
	})
}
