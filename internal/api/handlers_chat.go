package api

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"strings"
	"time"

	"github.com/gofiber/fiber/v3"

	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

const chatStreamTimeout = 5 * time.Minute

type chatDeltaEvent struct {
	Delta string `json:"delta"`
}

type chatDoneEvent struct {
	Chat model.ArticleChat `json:"chat"`
}

type chatErrorEvent struct {
	Error string `json:"error"`
}

// getArticleChat handles GET /api/articles/:id/chat.
func (s *Server) getArticleChat(c fiber.Ctx) error {
	id := c.Params("id")
	chat, err := s.store.GetArticleChat(c.Context(), id)
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "get article chat", err)
	}
	return c.JSON(chat)
}

// putArticleChat handles PUT /api/articles/:id/chat, applying LWW state (such
// as clearing the conversation or replaying offline/local state).
func (s *Server) putArticleChat(c fiber.Ctx) error {
	id := c.Params("id")

	var body model.ChatPutRequest
	if err := c.Bind().Body(&body); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	if msg, ok := validateChatPutRequest(body); !ok {
		return sendError(c, fiber.StatusBadRequest, msg)
	}

	applied, err := s.store.UpsertArticleChat(c.Context(), model.ArticleChat{
		ArticleID: id,
		Messages:  body.Messages,
		UpdatedAt: body.UpdatedAt.UTC(),
	})
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "upsert article chat", err)
	}
	return c.JSON(progressResponse{Applied: applied})
}

// streamArticleChat handles POST /api/articles/:id/chat over Server-Sent Events.
func (s *Server) streamArticleChat(c fiber.Ctx) error {
	if s.llm == nil {
		return sendError(c, fiber.StatusServiceUnavailable, "the model provider is not configured")
	}

	id := c.Params("id")
	var req model.ChatAskRequest
	if err := c.Bind().Body(&req); err != nil {
		return sendError(c, fiber.StatusBadRequest, "invalid JSON body")
	}
	question := strings.TrimSpace(req.Question)
	quote := strings.TrimSpace(req.Quote)
	if question == "" {
		return sendError(c, fiber.StatusBadRequest, "question must not be empty")
	}
	if len(question) > model.MaxChatQuestionLen {
		return sendError(c, fiber.StatusBadRequest, "question is too long")
	}
	if len(quote) > model.MaxChatQuoteLen {
		return sendError(c, fiber.StatusBadRequest, "quote is too long")
	}

	payload, err := s.store.GetArticlePayload(c.Context(), id)
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "get article payload for chat", err)
	}
	if strings.TrimSpace(payload.OriginalText) == "" {
		return sendError(c, fiber.StatusConflict, "article content is not ready yet")
	}

	existingChat, err := s.store.GetArticleChat(c.Context(), id)
	if err != nil {
		if errors.Is(err, ports.ErrNotFound) {
			return sendError(c, fiber.StatusNotFound, "article not found")
		}
		return s.serverError(c, "get article chat history", err)
	}

	settings, err := s.store.GetSettings(c.Context())
	if err != nil {
		return s.serverError(c, "get settings for chat", err)
	}

	streamCtx, cancel := context.WithTimeout(context.Background(), chatStreamTimeout)
	stream, err := s.llm.StartChatStream(streamCtx, ports.ChatInput{
		ArticleID:    id,
		ArticleTitle: payload.Title,
		Author:       payload.Author,
		Summary:      payload.Summary,
		ArticleText:  payload.OriginalText,
		History:      existingChat.Messages,
		Question:     question,
		Quote:        quote,
	}, settings)
	if err != nil {
		cancel()
		s.log.Error("article chat provider call failed",
			slog.String("article_id", id),
			slog.Int("question_bytes", len(question)),
			slog.Any("error", err),
		)
		return sendError(c, fiber.StatusBadGateway, "the model provider failed; try again")
	}

	articleID := id
	st := s.store
	log := s.log
	askedAt := time.Now().UTC()

	c.Set(fiber.HeaderContentType, "text/event-stream; charset=utf-8")
	c.Set(fiber.HeaderCacheControl, "no-cache")
	c.Set(fiber.HeaderConnection, "keep-alive")
	c.Set("X-Accel-Buffering", "no")

	return c.SendStreamWriter(func(w *bufio.Writer) {
		defer cancel()
		defer func() { _ = stream.Close() }()

		var answer strings.Builder
		for {
			delta, ok := stream.Next()
			if !ok {
				break
			}
			if answer.Len() < model.MaxChatMessageContentLen {
				remaining := model.MaxChatMessageContentLen - answer.Len()
				if len(delta) > remaining {
					answer.WriteString(delta[:remaining])
				} else {
					answer.WriteString(delta)
				}
			}
			if err := writeSSEEvent(w, "delta", chatDeltaEvent{Delta: delta}); err != nil {
				cancel()
				return
			}
		}

		if err := stream.Err(); err != nil {
			log.Error("article chat stream interrupted",
				slog.String("article_id", articleID),
				slog.Any("error", err),
			)
			_ = writeSSEEvent(w, "error", chatErrorEvent{Error: "the model stream was interrupted; try again"})
			return
		}

		finalAnswer := strings.TrimSpace(answer.String())
		if finalAnswer == "" {
			_ = writeSSEEvent(w, "error", chatErrorEvent{Error: "the model returned an empty answer; try again"})
			return
		}

		usage := stream.Usage()
		saveCtx, saveCancel := context.WithTimeout(context.Background(), 10*time.Second)
		savedChat, err := st.AppendArticleChat(
			saveCtx,
			articleID,
			model.ChatMessage{
				Role:      model.ChatRoleUser,
				Content:   question,
				Quote:     quote,
				CreatedAt: askedAt,
			},
			model.ChatMessage{
				Role:      model.ChatRoleAssistant,
				Content:   finalAnswer,
				Model:     usage.Model,
				CreatedAt: time.Now().UTC(),
			},
		)
		saveCancel()
		if err != nil {
			log.Error("save article chat failed",
				slog.String("article_id", articleID),
				slog.Any("error", err),
			)
			_ = writeSSEEvent(w, "error", chatErrorEvent{Error: "failed to save conversation"})
			return
		}

		log.Debug("article chat turn completed",
			slog.String("article_id", articleID),
			slog.String("model", usage.Model),
			slog.Int("total_tokens", usage.TotalTokens),
		)
		_ = writeSSEEvent(w, "done", chatDoneEvent{Chat: savedChat})
	})
}

func writeSSEEvent(w *bufio.Writer, event string, data any) error {
	payload, err := json.Marshal(data)
	if err != nil {
		return err
	}
	if _, err := fmt.Fprintf(w, "event: %s\ndata: %s\n\n", event, payload); err != nil {
		return err
	}
	return w.Flush()
}

func validateChatPutRequest(req model.ChatPutRequest) (string, bool) {
	if req.UpdatedAt.IsZero() {
		return "updated_at is required", false
	}
	if len(req.Messages) > model.MaxStoredChatMessages {
		return fmt.Sprintf("at most %d messages are accepted", model.MaxStoredChatMessages), false
	}
	for _, m := range req.Messages {
		if m.Role != model.ChatRoleUser && m.Role != model.ChatRoleAssistant {
			return "message role must be user or assistant", false
		}
		if strings.TrimSpace(m.Content) == "" {
			return "message content must not be empty", false
		}
		if len(m.Content) > model.MaxChatMessageContentLen {
			return "message content is too long", false
		}
		if len(m.Quote) > model.MaxChatQuoteLen {
			return "message quote is too long", false
		}
	}
	return "", true
}
