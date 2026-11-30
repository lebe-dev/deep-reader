package api

import (
	"fmt"
	"slices"
	"strings"

	"github.com/oklog/ulid/v2"

	"deep-reader/internal/model"
)

// validateImportArticleRequest checks the POST /api/articles/import body before
// anything is persisted: required content, structural format/source enums,
// token offsets that actually index OriginalText, and enrichment spans that
// point into the token slice. It returns a human-readable message and false on
// the first violation.
func validateImportArticleRequest(req model.ImportArticleRequest) (string, bool) {
	if req.ID != "" {
		if _, err := ulid.ParseStrict(req.ID); err != nil {
			return "id must be a ULID", false
		}
	}
	if strings.TrimSpace(req.OriginalText) == "" {
		return "original_text is required", false
	}
	if len(req.OriginalText) > model.MaxImportArticleTextLen {
		return fmt.Sprintf("original_text must be at most %d bytes", model.MaxImportArticleTextLen), false
	}
	if len(req.Tokens) == 0 {
		return "tokens is required", false
	}
	if req.SourceType != "" && !slices.Contains(model.SourceTypes, req.SourceType) {
		return "source_type must be \"article\", \"comments\", or \"audio\"", false
	}
	if req.ContentFormat != "" && !slices.Contains(model.ContentFormats, req.ContentFormat) {
		return "content_format must be \"plain\" or \"markdown\"", false
	}
	if req.EnrichmentVersion < 0 {
		return "enrichment_version must not be negative", false
	}
	if req.EnrichmentCoverage < 0 || req.EnrichmentCoverage > 1 {
		return "enrichment_coverage must be between 0 and 1", false
	}
	if msg, ok := validateImportTokens(req.Tokens, req.OriginalText); !ok {
		return msg, false
	}
	if req.Enrichment != nil {
		if msg, ok := validateImportEnrichment(*req.Enrichment, len(req.Tokens)); !ok {
			return msg, false
		}
	}
	return "", true
}

// validateImportTokens checks that the imported tokens describe the imported
// text: dense indices, ordered non-overlapping byte offsets inside the text,
// and Text matching the bytes those offsets select. Readers slice OriginalText
// with these offsets, so a mismatch would render the wrong words.
func validateImportTokens(tokens []model.Token, text string) (string, bool) {
	prevEnd := 0
	for i, tok := range tokens {
		if tok.Index != i {
			return fmt.Sprintf("tokens[%d].index must be %d", i, i), false
		}
		if tok.Text == "" {
			return fmt.Sprintf("tokens[%d].text must not be empty", i), false
		}
		if tok.Start < prevEnd || tok.End < tok.Start || tok.End > len(text) {
			return fmt.Sprintf("tokens[%d] has byte offsets outside original_text", i), false
		}
		if text[tok.Start:tok.End] != tok.Text {
			return fmt.Sprintf("tokens[%d].text does not match original_text at its offsets", i), false
		}
		prevEnd = tok.End
	}
	return "", true
}

// validateImportEnrichment checks that every annotation references a token that
// exists and carries the fields the reader depends on. Out-of-range spans would
// otherwise surface as broken highlights.
func validateImportEnrichment(e model.Enrichment, tokenCount int) (string, bool) {
	for i, w := range e.DifficultWords {
		if w.TokenIndex < 0 || w.TokenIndex >= tokenCount {
			return fmt.Sprintf("enrichment.difficult_words[%d].token_index is outside tokens", i), false
		}
		if strings.TrimSpace(w.Translation) == "" {
			return fmt.Sprintf("enrichment.difficult_words[%d].translation is required", i), false
		}
		if w.CEFRLevel != "" && !slices.Contains(model.CEFRLevels, w.CEFRLevel) {
			return fmt.Sprintf("enrichment.difficult_words[%d].cefr_level must be one of A2, B1, B2, C1, C2", i), false
		}
	}
	for i, p := range e.Phrases {
		if p.StartIndex < 0 || p.EndIndex < p.StartIndex || p.EndIndex >= tokenCount {
			return fmt.Sprintf("enrichment.phrases[%d] has token indices outside tokens", i), false
		}
		if !slices.Contains(model.PhraseTypes, p.Type) {
			return fmt.Sprintf("enrichment.phrases[%d].type must be one of idiom, phrasal_verb, term", i), false
		}
		if strings.TrimSpace(p.Text) == "" || strings.TrimSpace(p.Translation) == "" {
			return fmt.Sprintf("enrichment.phrases[%d].text and translation are required", i), false
		}
	}
	for i, s := range e.Sentences {
		if s.StartIndex < 0 || s.EndIndex < s.StartIndex || s.EndIndex >= tokenCount {
			return fmt.Sprintf("enrichment.sentences[%d] has token indices outside tokens", i), false
		}
		if strings.TrimSpace(s.Translation) == "" {
			return fmt.Sprintf("enrichment.sentences[%d].translation is required", i), false
		}
	}
	for i, g := range e.Glossary {
		if strings.TrimSpace(g.Term) == "" {
			return fmt.Sprintf("enrichment.glossary[%d].term is required", i), false
		}
	}
	return "", true
}

// validateSettingsPatch checks the supplied partial settings against the legal
// domain values. It returns a human-readable message and false on the first
// invalid field; ok is true when every present field is valid (nil fields are
// skipped — they leave the existing value unchanged).
func validateSettingsPatch(patch model.SettingsPatch) (msg string, ok bool) {
	if patch.CEFRLevel != nil && !slices.Contains(model.CEFRLevels, *patch.CEFRLevel) {
		return "cefr_level must be one of A2, B1, B2, C1, C2", false
	}
	if patch.MinDifficultyToHighlight != nil && !slices.Contains(model.CEFRLevels, *patch.MinDifficultyToHighlight) {
		return "min_difficulty_to_highlight must be one of A2, B1, B2, C1, C2", false
	}
	if patch.TargetLanguage != nil && *patch.TargetLanguage == "" {
		return "target_language must not be empty", false
	}
	if patch.LLMModel != nil && *patch.LLMModel == "" {
		return "llm_model must not be empty", false
	}
	if patch.MarkdownWarnThreshold != nil && (*patch.MarkdownWarnThreshold < 0 || *patch.MarkdownWarnThreshold > model.MaxMarkdownWarnThreshold) {
		return "markdown_warn_threshold must be between 0 and 100", false
	}
	// enrichment_prompt may be empty (= use the built-in default); only the
	// upper length bound is enforced.
	if patch.EnrichmentPrompt != nil && len(*patch.EnrichmentPrompt) > model.MaxEnrichmentPromptLen {
		return "enrichment_prompt is too long", false
	}
	// summary_prompt may be empty (= use the built-in default); only the upper
	// length bound is enforced.
	if patch.SummaryPrompt != nil && len(*patch.SummaryPrompt) > model.MaxEnrichmentPromptLen {
		return "summary_prompt is too long", false
	}
	// normalize_prompt may be empty (= use the built-in default); only the upper
	// length bound is enforced.
	if patch.NormalizePrompt != nil && len(*patch.NormalizePrompt) > model.MaxEnrichmentPromptLen {
		return "normalize_prompt is too long", false
	}
	// translate_prompt may be empty (= use the built-in default); only the upper
	// length bound is enforced.
	if patch.TranslatePrompt != nil && len(*patch.TranslatePrompt) > model.MaxEnrichmentPromptLen {
		return "translate_prompt is too long", false
	}
	if patch.ChatPrompt != nil && len(*patch.ChatPrompt) > model.MaxEnrichmentPromptLen {
		return "chat_prompt is too long", false
	}
	// bot_wall_signatures may be empty (= use the built-in defaults); only the
	// upper length bound is enforced.
	if patch.BotWallSignatures != nil && len(*patch.BotWallSignatures) > model.MaxBotWallSignaturesLen {
		return "bot_wall_signatures is too long", false
	}
	// chunk_tokens: 0 means "use the deployment default"; any other value must
	// fall within the supported window-size range.
	if patch.ChunkTokens != nil && *patch.ChunkTokens != 0 &&
		(*patch.ChunkTokens < model.MinChunkTokens || *patch.ChunkTokens > model.MaxChunkTokens) {
		return "chunk_tokens must be 0 (default) or between 50 and 2000", false
	}
	if patch.FontSize != nil && !slices.Contains(model.FontSizes, *patch.FontSize) {
		return "font_size must be one of s, m, l, xl", false
	}
	if patch.LineHeight != nil && !slices.Contains(model.LineHeights, *patch.LineHeight) {
		return "line_height must be one of compact, normal, relaxed", false
	}
	// public_page_ttl_hours: 0 means "published links never expire"; any other
	// value must fall within the supported range.
	if patch.PublicPageTTLHours != nil && *patch.PublicPageTTLHours != 0 &&
		(*patch.PublicPageTTLHours < model.MinPublicPageTTLHours || *patch.PublicPageTTLHours > model.MaxPublicPageTTLHours) {
		return "public_page_ttl_hours must be 0 (no expiry) or between 1 and 8760", false
	}
	// vocab_assist and skip_summary are plain booleans: both values are legal,
	// so there is nothing to reject.
	return "", true
}
