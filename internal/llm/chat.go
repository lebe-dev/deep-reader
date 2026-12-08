package llm

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"strings"
	"unicode/utf8"

	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

// DefaultChatPromptTemplate is the built-in system prompt used for answering
// reader questions about an article when Settings.ChatPrompt is empty.
const DefaultChatPromptTemplate = "You are a reading assistant. Answer the reader's questions about the provided article accurately and concisely.\n\n" +
	"Rules:\n" +
	"1. Reply in {{target_language}} unless the reader explicitly asks in or requests another language.\n" +
	"2. Tailor explanations to a {{cefr_level}} English learner when explaining vocabulary, grammar, idioms, or nuances, keeping quoted English phrases in English where helpful.\n" +
	"3. Ground your answers in the article text. When the article does not contain enough information to answer, state that clearly before adding general background knowledge.\n" +
	"4. Format responses with clean Markdown (short paragraphs, bullet lists, or inline code) when it aids readability.\n"

type streamChunk struct {
	Choices []struct {
		Delta struct {
			Content string `json:"content"`
		} `json:"delta"`
		Message struct {
			Content string `json:"content"`
		} `json:"message"`
	} `json:"choices"`
	Usage *chatUsage `json:"usage,omitempty"`
	Error *struct {
		Message string `json:"message"`
	} `json:"error,omitempty"`
}

// StartChatStream opens a streaming chat completion for an article Q&A turn.
func (c *Client) StartChatStream(ctx context.Context, in ports.ChatInput, settings model.Settings) (ports.ChatStream, error) {
	cn, fromProfile := c.resolveConn(ctx)
	if strings.TrimSpace(cn.baseURL) == "" {
		return nil, &TransportError{Err: errors.New("llm: no active model provider configured")}
	}

	modelID := effectiveModel(cn, fromProfile, settings.LLMModel)
	if strings.TrimSpace(modelID) == "" {
		return nil, &TransportError{Err: errors.New("llm: model name is not configured")}
	}

	reqBody := chatRequest{
		Model:       modelID,
		Messages:    buildChatMessages(in, settings),
		Stream:      true,
		Temperature: temperature(0.3),
	}
	c.prepareRequest(cn, &reqBody)

	var resp *http.Response
	var err error
	for {
		resp, err = c.openChatStreamOnce(ctx, cn, reqBody)
		if err == nil {
			break
		}
		if reqBody.ReasoningEffort != "" && isReasoningUnsupported(err) {
			slog.Warn("llm: model rejected reasoning effort on chat stream, retrying without it", "model", reqBody.Model, "reasoning_effort", reqBody.ReasoningEffort, "err", err)
			c.markReasoningUnsupported(cn, reqBody.Model)
			reqBody.ReasoningEffort = ""
			continue
		}
		if reqBody.Temperature != nil && isTemperatureUnsupported(err) {
			slog.Info("llm: model rejected temperature on chat stream, retrying without it", "model", reqBody.Model, "temperature", *reqBody.Temperature, "err", err)
			c.markTemperatureUnsupported(cn, reqBody.Model)
			reqBody.Temperature = nil
			continue
		}
		break
	}
	if err != nil {
		return nil, err
	}

	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	if strings.Contains(ct, "application/json") {
		return readSingleJSONStream(resp, reqBody.Model)
	}

	scanner := bufio.NewScanner(io.LimitReader(resp.Body, maxResponseBytes))
	scanner.Buffer(make([]byte, 0, 64*1024), 1024*1024)
	return &sseChatStream{
		body:    resp.Body,
		scanner: scanner,
		usage:   ports.Usage{Model: reqBody.Model},
	}, nil
}

func (c *Client) openChatStreamOnce(ctx context.Context, cn conn, req chatRequest) (*http.Response, error) {
	body, err := json.Marshal(req)
	if err != nil {
		return nil, fmt.Errorf("llm: marshal chat request: %w", err)
	}

	url := cn.baseURL + "/chat/completions"
	httpReq, err := http.NewRequestWithContext(ctx, http.MethodPost, url, bytes.NewReader(body))
	if err != nil {
		return nil, fmt.Errorf("llm: create chat request: %w", err)
	}
	httpReq.Header.Set("Content-Type", "application/json")
	httpReq.Header.Set("Accept", "text/event-stream")
	if cn.apiKey != "" {
		httpReq.Header.Set("Authorization", "Bearer "+cn.apiKey)
	}

	// Streaming completions can run longer than a single chunk timeout; lifetime
	// is governed by ctx rather than c.httpClient.Timeout.
	streamClient := &http.Client{Transport: c.httpClient.Transport}
	resp, err := streamClient.Do(httpReq)
	if err != nil {
		return nil, &TransportError{Err: fmt.Errorf("llm: http: %w", err)}
	}

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		defer func() { _ = resp.Body.Close() }()
		respBody, _ := io.ReadAll(io.LimitReader(resp.Body, maxErrorBodyBytes+1))
		snippet := string(respBody)
		if len(snippet) > maxErrorBodyBytes {
			snippet = snippet[:maxErrorBodyBytes] + "..."
		}
		return nil, &APIError{StatusCode: resp.StatusCode, Body: snippet}
	}

	return resp, nil
}

func readSingleJSONStream(resp *http.Response, modelID string) (ports.ChatStream, error) {
	defer func() { _ = resp.Body.Close() }()
	respBody, err := io.ReadAll(io.LimitReader(resp.Body, maxResponseBytes+1))
	if err != nil {
		return nil, &TransportError{Err: fmt.Errorf("llm: read response body: %w", err)}
	}
	if int64(len(respBody)) > maxResponseBytes {
		return nil, &DecodeError{
			Err:       fmt.Errorf("llm: response body exceeds %d bytes", maxResponseBytes),
			Transient: true,
		}
	}
	var chatResp chatResponse
	if err := json.Unmarshal(respBody, &chatResp); err != nil {
		return nil, &DecodeError{Raw: string(respBody), Err: fmt.Errorf("llm: unmarshal response: %w", err), Transient: true}
	}
	if len(chatResp.Choices) == 0 {
		return nil, &DecodeError{Raw: string(respBody), Err: errors.New("llm: response contains no choices"), Transient: true}
	}
	usage := ports.Usage{Model: modelID}
	if chatResp.Usage != nil {
		usage.PromptTokens = chatResp.Usage.PromptTokens
		usage.CompletionTokens = chatResp.Usage.CompletionTokens
		usage.TotalTokens = chatResp.Usage.TotalTokens
	}
	return &singleChunkStream{
		content: chatResp.Choices[0].Message.Content,
		usage:   usage,
	}, nil
}

type singleChunkStream struct {
	content string
	done    bool
	usage   ports.Usage
}

func (s *singleChunkStream) Next() (string, bool) {
	if s.done || s.content == "" {
		s.done = true
		return "", false
	}
	s.done = true
	return s.content, true
}

func (s *singleChunkStream) Err() error         { return nil }
func (s *singleChunkStream) Usage() ports.Usage { return s.usage }
func (s *singleChunkStream) Close() error       { return nil }

type sseChatStream struct {
	body    io.ReadCloser
	scanner *bufio.Scanner
	done    bool
	err     error
	usage   ports.Usage
}

func (s *sseChatStream) Next() (string, bool) {
	if s.done {
		return "", false
	}
	for s.scanner.Scan() {
		line := strings.TrimSpace(s.scanner.Text())
		if line == "" || strings.HasPrefix(line, ":") {
			continue
		}
		if !strings.HasPrefix(line, "data:") {
			continue
		}
		payload := strings.TrimSpace(strings.TrimPrefix(line, "data:"))
		if payload == "[DONE]" {
			s.done = true
			return "", false
		}
		var chunk streamChunk
		if err := json.Unmarshal([]byte(payload), &chunk); err != nil {
			s.err = &DecodeError{Raw: payload, Err: fmt.Errorf("llm: unmarshal stream chunk: %w", err), Transient: true}
			s.done = true
			return "", false
		}
		if chunk.Error != nil && chunk.Error.Message != "" {
			s.err = &APIError{StatusCode: http.StatusBadGateway, Body: chunk.Error.Message}
			s.done = true
			return "", false
		}
		if chunk.Usage != nil {
			s.usage.PromptTokens = chunk.Usage.PromptTokens
			s.usage.CompletionTokens = chunk.Usage.CompletionTokens
			s.usage.TotalTokens = chunk.Usage.TotalTokens
		}
		if len(chunk.Choices) == 0 {
			continue
		}
		delta := chunk.Choices[0].Delta.Content
		if delta == "" {
			delta = chunk.Choices[0].Message.Content
		}
		if delta != "" {
			return delta, true
		}
	}
	if err := s.scanner.Err(); err != nil {
		s.err = &TransportError{Err: fmt.Errorf("llm: read stream: %w", err)}
	}
	s.done = true
	return "", false
}

func (s *sseChatStream) Err() error         { return s.err }
func (s *sseChatStream) Usage() ports.Usage { return s.usage }
func (s *sseChatStream) Close() error       { return s.body.Close() }

func buildChatMessages(in ports.ChatInput, settings model.Settings) []chatMessage {
	tpl := settings.ChatPrompt
	if tpl == "" {
		tpl = DefaultChatPromptTemplate
	}
	rendered := strings.TrimSpace(renderPrompt(tpl, settings, ports.EnrichOptions{}))

	var sys strings.Builder
	sys.WriteString(rendered)
	sys.WriteString("\n\n---\n")
	if title := strings.TrimSpace(in.ArticleTitle); title != "" {
		sys.WriteString("Article title: ")
		sys.WriteString(title)
		sys.WriteByte('\n')
	}
	if author := strings.TrimSpace(in.Author); author != "" {
		sys.WriteString("Author: ")
		sys.WriteString(author)
		sys.WriteByte('\n')
	}
	if summary := strings.TrimSpace(in.Summary); summary != "" {
		sys.WriteString("Summary: ")
		sys.WriteString(summary)
		sys.WriteByte('\n')
	}
	articleBody, truncated := truncateUTF8Bytes(strings.TrimSpace(in.ArticleText), model.MaxChatArticleContextBytes)
	sys.WriteString("\nArticle text:\n")
	sys.WriteString(articleBody)
	if truncated {
		sys.WriteString("\n\n[Article text truncated to fit context window.]")
	}

	history := in.History
	if len(history) > model.MaxChatHistoryMessages {
		history = history[len(history)-model.MaxChatHistoryMessages:]
	}

	msgs := make([]chatMessage, 0, 2+len(history))
	msgs = append(msgs, chatMessage{
		Role:    "system",
		Content: sys.String(),
	})
	for _, m := range history {
		if m.Role != model.ChatRoleUser && m.Role != model.ChatRoleAssistant {
			continue
		}
		if strings.TrimSpace(m.Content) == "" {
			continue
		}
		content := m.Content
		if m.Role == model.ChatRoleUser {
			content = formatUserChatTurn(m.Content, m.Quote)
		}
		msgs = append(msgs, chatMessage{
			Role:    m.Role,
			Content: content,
		})
	}
	msgs = append(msgs, chatMessage{
		Role:    "user",
		Content: formatUserChatTurn(in.Question, in.Quote),
	})
	return msgs
}

func formatUserChatTurn(question, quote string) string {
	q := strings.TrimSpace(question)
	quoted := strings.TrimSpace(quote)
	if quoted == "" {
		return q
	}
	var b strings.Builder
	b.WriteString("Selected passage:\n")
	for _, line := range strings.Split(quoted, "\n") {
		b.WriteString("> ")
		b.WriteString(line)
		b.WriteByte('\n')
	}
	b.WriteString("\nQuestion:\n")
	b.WriteString(q)
	return b.String()
}

func truncateUTF8Bytes(s string, maxBytes int) (string, bool) {
	if maxBytes <= 0 || len(s) <= maxBytes {
		return s, false
	}
	cut := maxBytes
	for cut > 0 && !utf8.RuneStart(s[cut]) {
		cut--
	}
	return strings.TrimRight(s[:cut], " \t\r\n"), true
}
