package mcp

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"

	"deep-reader/internal/model"
)

type toolSpec struct {
	def       ToolDefinition
	writeOnly bool
	call      func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error)
}

var registeredTools = []toolSpec{
	{
		def: ToolDefinition{
			Name:        "list_articles",
			Description: "List articles in the library with optional filtering and pagination.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"status": map[string]any{
						"type":        "string",
						"description": "Filter by pipeline status (e.g. queued, fetching, fetched, enriching, enriched, fetch_failed, enrich_failed, blocked).",
					},
					"source_type": map[string]any{
						"type":        "string",
						"description": "Filter by source type (article, comments, audio).",
					},
					"pinned": map[string]any{
						"type":        "boolean",
						"description": "Filter by pinned status.",
					},
					"q": map[string]any{
						"type":        "string",
						"description": "Search query matching article title, author, or domain.",
					},
					"limit": map[string]any{
						"type":        "integer",
						"description": "Maximum number of articles to return (default 50, max 200).",
					},
					"offset": map[string]any{
						"type":        "integer",
						"description": "Number of matching articles to skip.",
					},
				},
			},
		},
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params ListArticlesParams
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			params.Limit, params.Offset = clampPagination(params.Limit, params.Offset)
			return svc.ListArticles(ctx, params)
		},
	},
	{
		def: ToolDefinition{
			Name:        "get_article",
			Description: "Retrieve an article's metadata, read-only reading progress, readable text, summary, and glossary/enrichment without raw token offset arrays.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"id": map[string]any{
						"type":        "string",
						"description": "Article ULID identifier.",
					},
				},
				"required": []string{"id"},
			},
		},
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params struct {
				ID string `json:"id"`
			}
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			id := strings.TrimSpace(params.ID)
			if id == "" {
				return nil, errors.New("id is required")
			}
			return svc.GetArticle(ctx, id)
		},
	},
	{
		def: ToolDefinition{
			Name:        "list_vocabulary",
			Description: "List or search active vocabulary entries.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"q": map[string]any{
						"type":        "string",
						"description": "Search query matching lemma, surface form, or translation.",
					},
					"limit": map[string]any{
						"type":        "integer",
						"description": "Maximum number of entries to return (default 50, max 200).",
					},
					"offset": map[string]any{
						"type":        "integer",
						"description": "Number of matching entries to skip.",
					},
				},
			},
		},
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params ListVocabularyParams
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			params.Limit, params.Offset = clampPagination(params.Limit, params.Offset)
			return svc.ListVocabulary(ctx, params)
		},
	},
	{
		def: ToolDefinition{
			Name:        "get_stats",
			Description: "Return library and vocabulary summary statistics.",
			InputSchema: map[string]any{
				"type":       "object",
				"properties": map[string]any{},
			},
		},
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params struct{}
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			return svc.GetStats(ctx)
		},
	},
	{
		def: ToolDefinition{
			Name:        "add_article",
			Description: "Submit a new article by URL or pasted text for ingestion and enrichment.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"url": map[string]any{
						"type":        "string",
						"description": "HTTP/HTTPS URL of the article to fetch.",
					},
					"text": map[string]any{
						"type":        "string",
						"description": "Pasted article text (used when url is omitted).",
					},
					"title": map[string]any{
						"type":        "string",
						"description": "Optional title for pasted text.",
					},
					"author": map[string]any{
						"type":        "string",
						"description": "Optional author attribution.",
					},
					"source_type": map[string]any{
						"type":        "string",
						"description": "Optional source type for pasted text: article or audio.",
					},
				},
			},
		},
		writeOnly: true,
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params model.AddArticleRequest
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			if strings.TrimSpace(params.URL) == "" && strings.TrimSpace(params.Text) == "" {
				return nil, errors.New("either url or text is required")
			}
			return svc.AddArticle(ctx, params)
		},
	},
	{
		def: ToolDefinition{
			Name:        "retry_article",
			Description: "Retry processing for a failed or stalled article.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"id": map[string]any{
						"type":        "string",
						"description": "Article ULID identifier.",
					},
				},
				"required": []string{"id"},
			},
		},
		writeOnly: true,
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params struct {
				ID string `json:"id"`
			}
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			id := strings.TrimSpace(params.ID)
			if id == "" {
				return nil, errors.New("id is required")
			}
			return svc.RetryArticle(ctx, id)
		},
	},
	{
		def: ToolDefinition{
			Name:        "reenrich_article",
			Description: "Trigger re-enrichment for an article in full or topup mode.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"id": map[string]any{
						"type":        "string",
						"description": "Article ULID identifier.",
					},
					"mode": map[string]any{
						"type":        "string",
						"description": "Re-enrichment mode: full (default) or topup.",
						"enum":        []string{"full", "topup"},
					},
				},
				"required": []string{"id"},
			},
		},
		writeOnly: true,
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params struct {
				ID   string `json:"id"`
				Mode string `json:"mode"`
			}
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			id := strings.TrimSpace(params.ID)
			if id == "" {
				return nil, errors.New("id is required")
			}
			mode := strings.TrimSpace(params.Mode)
			if mode == "" {
				mode = model.ReEnrichModeFull
			}
			if mode != model.ReEnrichModeFull && mode != model.ReEnrichModeTopup {
				return nil, errors.New("mode must be \"full\" or \"topup\"")
			}
			return svc.ReEnrichArticle(ctx, id, mode)
		},
	},
	{
		def: ToolDefinition{
			Name:        "pin_article",
			Description: "Pin or unpin an article in the library.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"id": map[string]any{
						"type":        "string",
						"description": "Article ULID identifier.",
					},
					"pinned": map[string]any{
						"type":        "boolean",
						"description": "Target pinned state.",
					},
				},
				"required": []string{"id", "pinned"},
			},
		},
		writeOnly: true,
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params struct {
				ID     string `json:"id"`
				Pinned *bool  `json:"pinned"`
			}
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			id := strings.TrimSpace(params.ID)
			if id == "" {
				return nil, errors.New("id is required")
			}
			if params.Pinned == nil {
				return nil, errors.New("pinned is required")
			}
			if err := svc.PinArticle(ctx, id, *params.Pinned); err != nil {
				return nil, err
			}
			return map[string]any{"id": id, "pinned": *params.Pinned}, nil
		},
	},
	{
		def: ToolDefinition{
			Name:        "publish_article",
			Description: "Publish a public share link for an article.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"id": map[string]any{
						"type":        "string",
						"description": "Article ULID identifier.",
					},
					"title": map[string]any{
						"type":        "string",
						"description": "Optional public page title override.",
					},
					"description": map[string]any{
						"type":        "string",
						"description": "Optional public page description override.",
					},
				},
				"required": []string{"id"},
			},
		},
		writeOnly: true,
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params struct {
				ID          string `json:"id"`
				Title       string `json:"title"`
				Description string `json:"description"`
			}
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			id := strings.TrimSpace(params.ID)
			if id == "" {
				return nil, errors.New("id is required")
			}
			return svc.PublishArticle(ctx, id, model.PublishRequest{
				Title:       params.Title,
				Description: params.Description,
			})
		},
	},
	{
		def: ToolDefinition{
			Name:        "unpublish_article",
			Description: "Revoke the public share link for an article.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"id": map[string]any{
						"type":        "string",
						"description": "Article ULID identifier.",
					},
				},
				"required": []string{"id"},
			},
		},
		writeOnly: true,
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params struct {
				ID string `json:"id"`
			}
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			id := strings.TrimSpace(params.ID)
			if id == "" {
				return nil, errors.New("id is required")
			}
			if err := svc.UnpublishArticle(ctx, id); err != nil {
				return nil, err
			}
			return map[string]any{"id": id, "unpublished": true}, nil
		},
	},
	{
		def: ToolDefinition{
			Name:        "add_vocab",
			Description: "Save a word or phrase to the vocabulary list, optionally translating it via the configured LLM provider.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"surface": map[string]any{
						"type":        "string",
						"description": "Surface word or phrase form to save.",
					},
					"lemma": map[string]any{
						"type":        "string",
						"description": "Optional dictionary lemma; auto-lemmatized for single words when omitted.",
					},
					"kind": map[string]any{
						"type":        "string",
						"description": "Optional kind: word or phrase.",
						"enum":        []string{"word", "phrase"},
					},
					"translation": map[string]any{
						"type":        "string",
						"description": "Translation text.",
					},
					"translate": map[string]any{
						"type":        "boolean",
						"description": "If true and translation is empty, translate using the configured LLM.",
					},
					"article_id": map[string]any{
						"type":        "string",
						"description": "Optional source article ID.",
					},
					"context_sentence": map[string]any{
						"type":        "string",
						"description": "Optional context sentence where the term appeared.",
					},
					"cefr_level": map[string]any{
						"type":        "string",
						"description": "Optional CEFR level for words (A1..C2).",
					},
					"phrase_type": map[string]any{
						"type":        "string",
						"description": "Optional phrase category for phrases.",
					},
				},
				"required": []string{"surface"},
			},
		},
		writeOnly: true,
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params AddVocabParams
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			params.Surface = strings.TrimSpace(params.Surface)
			if params.Surface == "" {
				return nil, errors.New("surface is required")
			}
			return svc.AddVocab(ctx, params)
		},
	},
	{
		def: ToolDefinition{
			Name:        "delete_vocab",
			Description: "Soft-delete a vocabulary entry by its entry_key.",
			InputSchema: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"entry_key": map[string]any{
						"type":        "string",
						"description": "Vocabulary entry_key to delete.",
					},
				},
				"required": []string{"entry_key"},
			},
		},
		writeOnly: true,
		call: func(ctx context.Context, svc Service, rawArgs json.RawMessage) (any, error) {
			var params struct {
				EntryKey string `json:"entry_key"`
			}
			if err := decodeToolArgs(rawArgs, &params); err != nil {
				return nil, err
			}
			key := strings.TrimSpace(params.EntryKey)
			if key == "" {
				return nil, errors.New("entry_key is required")
			}
			if err := svc.DeleteVocab(ctx, key); err != nil {
				return nil, err
			}
			return map[string]any{"entry_key": key, "deleted": true}, nil
		},
	},
}

func toolsForScope(scope model.APITokenScope) []ToolDefinition {
	out := make([]ToolDefinition, 0, len(registeredTools))
	for _, t := range registeredTools {
		if t.writeOnly && scope != model.APITokenScopeWrite {
			continue
		}
		out = append(out, t.def)
	}
	return out
}

func findTool(name string) (toolSpec, bool) {
	for _, t := range registeredTools {
		if t.def.Name == name {
			return t, true
		}
	}
	return toolSpec{}, false
}

func executeTool(ctx context.Context, svc Service, scope model.APITokenScope, params CallToolParams) (*CallToolResult, *RPCError) {
	name := strings.TrimSpace(params.Name)
	if name == "" {
		return nil, &RPCError{Code: CodeInvalidParams, Message: "tool name is required"}
	}

	spec, ok := findTool(name)
	if !ok {
		return nil, &RPCError{Code: CodeInvalidParams, Message: fmt.Sprintf("unknown tool: %s", name)}
	}

	// Verify that raw arguments, if provided, form a JSON object before scope/domain checks.
	if err := validateJSONObject(params.Arguments); err != nil {
		return nil, &RPCError{Code: CodeInvalidParams, Message: "arguments must be a JSON object"}
	}

	if spec.writeOnly && scope != model.APITokenScopeWrite {
		return toolErrorResult("insufficient token scope: write scope required"), nil
	}

	res, err := spec.call(ctx, svc, params.Arguments)
	if err != nil {
		var decodeErr argDecodeError
		if errors.As(err, &decodeErr) {
			return nil, &RPCError{Code: CodeInvalidParams, Message: "invalid tool arguments"}
		}
		return toolErrorResult(err.Error()), nil
	}

	encoded, err := json.Marshal(res)
	if err != nil {
		return nil, &RPCError{Code: CodeInternalError, Message: "failed to encode tool result"}
	}

	return &CallToolResult{
		Content: []ToolContent{
			{Type: "text", Text: string(encoded)},
		},
	}, nil
}

type argDecodeError struct {
	err error
}

func (e argDecodeError) Error() string {
	return e.err.Error()
}

func decodeToolArgs(raw json.RawMessage, dst any) error {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 || bytes.Equal(trimmed, []byte("null")) {
		return nil
	}
	if err := json.Unmarshal(trimmed, dst); err != nil {
		return argDecodeError{err: err}
	}
	return nil
}

func validateJSONObject(raw json.RawMessage) error {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 || bytes.Equal(trimmed, []byte("null")) {
		return nil
	}
	var obj map[string]json.RawMessage
	return json.Unmarshal(trimmed, &obj)
}

func clampPagination(limit, offset int) (int, int) {
	if limit <= 0 {
		limit = defaultListLimit
	} else if limit > maxListLimit {
		limit = maxListLimit
	}
	if offset < 0 {
		offset = 0
	}
	return limit, offset
}

func toolErrorResult(msg string) *CallToolResult {
	payload, _ := json.Marshal(map[string]string{"error": msg})
	return &CallToolResult{
		Content: []ToolContent{
			{Type: "text", Text: string(payload)},
		},
		IsError: true,
	}
}
