// Package mcp implements a stateless Streamable HTTP Model Context Protocol
// (MCP) server speaking JSON-RPC 2.0 over Fiber v3.
package mcp

import (
	"context"
	"encoding/json"
	"time"

	"deep-reader/internal/model"
)

const (
	// ScopeLocalsKey is the Fiber c.Locals key used to pass the authenticated
	// model.APITokenScope to the MCP handler.
	ScopeLocalsKey = "api_token_scope"

	// ServerName is reported in MCP initialize responses.
	ServerName = "deep-reader"

	// ProtocolVersion20250326 is the current Streamable HTTP MCP protocol version.
	ProtocolVersion20250326 = "2025-03-26"
	// ProtocolVersion20241105 is the previous supported MCP protocol version.
	ProtocolVersion20241105 = "2024-11-05"
	// DefaultProtocolVersion is returned when the client omits or sends an
	// unsupported protocol version during initialize.
	DefaultProtocolVersion = ProtocolVersion20250326

	defaultListLimit = 50
	maxListLimit     = 200
)

// Standard JSON-RPC 2.0 error codes.
const (
	CodeParseError     = -32700
	CodeInvalidRequest = -32600
	CodeMethodNotFound = -32601
	CodeInvalidParams  = -32602
	CodeInternalError  = -32603
)

// Service defines the 12 backend operations exposed as MCP tools.
type Service interface {
	ListArticles(ctx context.Context, params ListArticlesParams) (*ListArticlesResult, error)
	GetArticle(ctx context.Context, id string) (*ArticleDetail, error)
	ListVocabulary(ctx context.Context, params ListVocabularyParams) (*ListVocabularyResult, error)
	GetStats(ctx context.Context) (*StatsResult, error)

	AddArticle(ctx context.Context, req model.AddArticleRequest) (*model.AddArticleResponse, error)
	RetryArticle(ctx context.Context, id string) (*model.AddArticleResponse, error)
	ReEnrichArticle(ctx context.Context, id string, mode string) (*model.AddArticleResponse, error)
	PinArticle(ctx context.Context, id string, pinned bool) error
	PublishArticle(ctx context.Context, id string, req model.PublishRequest) (*model.Publication, error)
	UnpublishArticle(ctx context.Context, id string) error
	AddVocab(ctx context.Context, req AddVocabParams) (*AddVocabResult, error)
	DeleteVocab(ctx context.Context, entryKey string) error
}

// ListArticlesParams filters and paginates the article library.
type ListArticlesParams struct {
	Status     string `json:"status,omitempty"`
	SourceType string `json:"source_type,omitempty"`
	Pinned     *bool  `json:"pinned,omitempty"`
	Query      string `json:"q,omitempty"`
	Limit      int    `json:"limit,omitempty"`
	Offset     int    `json:"offset,omitempty"`
}

// ArticleSummary combines article metadata with its read-only reading progress.
type ArticleSummary struct {
	model.ArticleMeta
	Progress *model.Progress `json:"progress,omitempty"`
}

// ListArticlesResult is returned by the list_articles tool.
type ListArticlesResult struct {
	Items  []ArticleSummary `json:"items"`
	Total  int              `json:"total"`
	Limit  int              `json:"limit"`
	Offset int              `json:"offset"`
}

// ArticleDetail is returned by the get_article tool. It intentionally omits
// raw byte-offset token arrays while preserving readable text, metadata,
// summary, reading progress, and enrichment annotations.
type ArticleDetail struct {
	ID                 string            `json:"id"`
	SourceURL          string            `json:"source_url"`
	Title              string            `json:"title"`
	Author             string            `json:"author"`
	SourceDomain       string            `json:"source_domain"`
	SourceType         string            `json:"source_type,omitempty"`
	ContentFormat      string            `json:"content_format,omitempty"`
	Lang               string            `json:"lang"`
	Status             string            `json:"status"`
	Error              string            `json:"error,omitempty"`
	Pinned             bool              `json:"pinned"`
	OriginalText       string            `json:"original_text"`
	Summary            string            `json:"summary,omitempty"`
	Enrichment         *model.Enrichment `json:"enrichment,omitempty"`
	EnrichmentVersion  int               `json:"enrichment_version"`
	EnrichmentCoverage float64           `json:"enrichment_coverage"`
	TokenCount         int               `json:"token_count"`
	LLMModel           string            `json:"llm_model,omitempty"`
	ProgressStage      string            `json:"progress_stage,omitempty"`
	PublicURL          string            `json:"public_url,omitempty"`
	CreatedAt          time.Time         `json:"created_at"`
	EnrichedAt         time.Time         `json:"enriched_at,omitzero"`
	UpdatedAt          time.Time         `json:"updated_at"`
	Progress           *model.Progress   `json:"progress,omitempty"`
}

// ListVocabularyParams filters and paginates active vocabulary entries.
type ListVocabularyParams struct {
	Query  string `json:"q,omitempty"`
	Limit  int    `json:"limit,omitempty"`
	Offset int    `json:"offset,omitempty"`
}

// ListVocabularyResult is returned by the list_vocabulary tool.
type ListVocabularyResult struct {
	Items  []model.VocabEntry `json:"items"`
	Total  int                `json:"total"`
	Limit  int                `json:"limit"`
	Offset int                `json:"offset"`
}

// StatsResult is returned by the get_stats tool.
type StatsResult struct {
	ArticlesTotal     int            `json:"articles_total"`
	ArticlesByStatus  map[string]int `json:"articles_by_status"`
	ArticlesRead      int            `json:"articles_read"`
	ArticlesPinned    int            `json:"articles_pinned"`
	ArticlesPublished int            `json:"articles_published"`
	VocabTotal        int            `json:"vocab_total"`
	VocabWords        int            `json:"vocab_words"`
	VocabPhrases      int            `json:"vocab_phrases"`
}

// AddVocabParams is the input for the add_vocab tool.
type AddVocabParams struct {
	Surface         string `json:"surface"`
	Lemma           string `json:"lemma,omitempty"`
	Kind            string `json:"kind,omitempty"`
	Translation     string `json:"translation,omitempty"`
	Translate       bool   `json:"translate,omitempty"`
	ArticleID       string `json:"article_id,omitempty"`
	ContextSentence string `json:"context_sentence,omitempty"`
	CEFRLevel       string `json:"cefr_level,omitempty"`
	PhraseType      string `json:"phrase_type,omitempty"`
}

// AddVocabResult is returned by the add_vocab tool.
type AddVocabResult struct {
	EntryKey    string `json:"entry_key"`
	Kind        string `json:"kind"`
	Lemma       string `json:"lemma"`
	Surface     string `json:"surface"`
	Translation string `json:"translation"`
	CEFRLevel   string `json:"cefr_level,omitempty"`
	PhraseType  string `json:"phrase_type,omitempty"`
	Accepted    int    `json:"accepted"`
}

// Request represents an inbound JSON-RPC 2.0 message.
type Request struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id,omitempty"`
	Method  string          `json:"method"`
	Params  json.RawMessage `json:"params,omitempty"`
}

// Response represents an outbound JSON-RPC 2.0 message.
type Response struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id"`
	Result  any             `json:"result,omitempty"`
	Error   *RPCError       `json:"error,omitempty"`
}

// RPCError is a JSON-RPC 2.0 error object.
type RPCError struct {
	Code    int    `json:"code"`
	Message string `json:"message"`
	Data    any    `json:"data,omitempty"`
}

// InitializeParams is the params payload for the initialize method.
type InitializeParams struct {
	ProtocolVersion string `json:"protocolVersion,omitempty"`
}

// InitializeResult is returned by the initialize method.
type InitializeResult struct {
	ProtocolVersion string             `json:"protocolVersion"`
	Capabilities    ServerCapabilities `json:"capabilities"`
	ServerInfo      ServerInfo         `json:"serverInfo"`
}

// ServerCapabilities advertises supported MCP capabilities.
type ServerCapabilities struct {
	Tools map[string]any `json:"tools"`
}

// ServerInfo identifies this MCP server.
type ServerInfo struct {
	Name    string `json:"name"`
	Version string `json:"version"`
}

// ToolDefinition describes a single MCP tool in tools/list.
type ToolDefinition struct {
	Name        string         `json:"name"`
	Description string         `json:"description"`
	InputSchema map[string]any `json:"inputSchema"`
}

// ListToolsResult is returned by tools/list.
type ListToolsResult struct {
	Tools []ToolDefinition `json:"tools"`
}

// CallToolParams is the params payload for tools/call.
type CallToolParams struct {
	Name      string          `json:"name"`
	Arguments json.RawMessage `json:"arguments,omitempty"`
}

// CallToolResult is returned by tools/call.
type CallToolResult struct {
	Content []ToolContent `json:"content"`
	IsError bool          `json:"isError,omitempty"`
}

// ToolContent represents a single content block in a tool response.
type ToolContent struct {
	Type string `json:"type"`
	Text string `json:"text"`
}
