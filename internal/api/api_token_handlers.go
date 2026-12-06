package api

import (
	"errors"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/gofiber/fiber/v3"
	"github.com/oklog/ulid/v2"

	"deep-reader/internal/auth"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

const (
	minAPITokenNameRunes = 1
	maxAPITokenNameRunes = 64
)

// listAPITokens handles GET /api/tokens, returning client-safe views without
// secret material.
func (s *Server) listAPITokens(c fiber.Ctx) error {
	tokens, err := s.store.ListAPITokens(c.Context())
	if err != nil {
		return s.serverError(c, "list api tokens", err)
	}
	if tokens == nil {
		tokens = []model.APITokenView{}
	}
	return c.JSON(tokens)
}

// createAPIToken handles POST /api/tokens, generating a new scoped API token
// and returning the plaintext secret once.
func (s *Server) createAPIToken(c fiber.Ctx) error {
	var req model.CreateAPITokenRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}

	name, ok := validateAPITokenName(req.Name)
	if !ok {
		return sendError(c, fiber.StatusBadRequest, "name must be 1 to 64 characters")
	}
	if !req.Scope.Valid() {
		return sendError(c, fiber.StatusBadRequest, "scope must be \"read\" or \"write\"")
	}

	gen, err := auth.NewAPIToken()
	if err != nil {
		return s.serverError(c, "generate api token", err)
	}

	now := time.Now().UTC().Truncate(time.Second)
	tok := model.APIToken{
		ID:        ulid.Make().String(),
		Name:      name,
		PublicID:  gen.PublicID,
		Prefix:    gen.Prefix,
		Salt:      gen.Salt,
		TokenHash: gen.TokenHash,
		Scope:     req.Scope,
		CreatedAt: now,
		UpdatedAt: now,
	}
	if err := s.store.CreateAPIToken(c.Context(), tok); err != nil {
		return s.serverError(c, "create api token", err)
	}

	return c.Status(fiber.StatusCreated).JSON(model.CreateAPITokenResponse{
		Token: gen.Token,
		Item:  tok.View(),
	})
}

// updateAPIToken handles PATCH /api/tokens/:id, updating name and/or scope
// without rotating the token secret.
func (s *Server) updateAPIToken(c fiber.Ctx) error {
	id := c.Params("id")

	var req model.UpdateAPITokenRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	if req.Name == nil && req.Scope == nil {
		return sendError(c, fiber.StatusBadRequest, "name or scope must be provided")
	}

	var namePtr *string
	if req.Name != nil {
		name, ok := validateAPITokenName(*req.Name)
		if !ok {
			return sendError(c, fiber.StatusBadRequest, "name must be 1 to 64 characters")
		}
		namePtr = &name
	}
	if req.Scope != nil && !req.Scope.Valid() {
		return sendError(c, fiber.StatusBadRequest, "scope must be \"read\" or \"write\"")
	}

	updated, err := s.store.UpdateAPIToken(c.Context(), id, namePtr, req.Scope, time.Now().UTC())
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "API token not found")
		}
		return s.serverError(c, "update api token", err)
	}
	return c.JSON(updated)
}

// deleteAPIToken handles DELETE /api/tokens/:id, revoking a token.
func (s *Server) deleteAPIToken(c fiber.Ctx) error {
	id := c.Params("id")
	if err := s.store.DeleteAPIToken(c.Context(), id); err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "API token not found")
		}
		return s.serverError(c, "delete api token", err)
	}
	return c.SendStatus(fiber.StatusNoContent)
}

func validateAPITokenName(raw string) (string, bool) {
	trimmed := strings.TrimSpace(raw)
	n := utf8.RuneCountInString(trimmed)
	if n < minAPITokenNameRunes || n > maxAPITokenNameRunes {
		return "", false
	}
	return trimmed, true
}
