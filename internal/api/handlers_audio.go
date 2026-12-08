package api

import (
	"github.com/gofiber/fiber/v3"

	"deep-reader/internal/model"
	"deep-reader/internal/youtube"
)

func (s *Server) audioView(c model.AudioConfig) model.AudioConfigView {
	return c.View(youtube.YtDlpAvailable(s.cfg), youtube.FFmpegAvailable(s.cfg))
}

func (s *Server) getAudioConfig(c fiber.Ctx) error {
	cfg, err := s.store.GetAudioConfig(c.Context())
	if err != nil {
		return s.serverError(c, "get audio config", err)
	}
	return c.JSON(s.audioView(cfg))
}

func (s *Server) updateAudioConfig(c fiber.Ctx) error {
	var patch model.AudioConfigPatch
	if err := c.Bind().Body(&patch); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	current, err := s.store.GetAudioConfig(c.Context())
	if err != nil {
		return s.serverError(c, "get audio config", err)
	}
	if patch.BaseURL != nil {
		current.BaseURL = *patch.BaseURL
	}
	if patch.Model != nil {
		current.Model = *patch.Model
	}
	if patch.Language != nil {
		current.Language = *patch.Language
	}
	if err := current.Validate(); err != nil {
		return sendError(c, fiber.StatusBadRequest, err.Error())
	}
	cfg, err := s.store.UpdateAudioConfig(c.Context(), patch)
	if err != nil {
		return s.serverError(c, "update audio config", err)
	}
	return c.JSON(s.audioView(cfg))
}

func (s *Server) testAudioConfig(c fiber.Ctx) error {
	if s.audioTester == nil {
		return sendError(c, fiber.StatusServiceUnavailable, "audio connection test is unavailable")
	}
	var req model.AudioTestRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	stored, err := s.store.GetAudioConfig(c.Context())
	if err != nil {
		return s.serverError(c, "get audio config", err)
	}
	cfg := model.AudioConfig{BaseURL: req.BaseURL, Model: req.Model, Language: req.Language}
	if cfg.Language == "" {
		cfg.Language = stored.Language
	}
	if req.APIKey != nil {
		cfg.APIKey = *req.APIKey
	} else if model.SameAudioOrigin(req.BaseURL, stored.BaseURL) {
		cfg.APIKey = stored.APIKey
	}
	if err := cfg.Validate(); err != nil {
		return sendError(c, fiber.StatusBadRequest, err.Error())
	}
	return c.JSON(s.audioTester.TestConnection(c.Context(), cfg))
}
