// export_test.go exposes private helpers for whitebox testing.
package enrich

import (
	"log/slog"
	"time"

	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

// BackoffDuration exposes the unexported backoffDuration for unit tests.
func BackoffDuration(attempt int, base, cap time.Duration) time.Duration {
	return backoffDuration(attempt, base, cap)
}

// IsRetryable exposes the unexported isRetryable for unit tests.
func IsRetryable(err error) bool {
	return isRetryable(err)
}

// TryClaimForTest exposes the worker claim registry for unit tests.
func (p *Pool) TryClaimForTest(id string) bool { return p.tryClaim(id) }

// ReleaseClaimForTest exposes the claim release for unit tests.
func (p *Pool) ReleaseClaimForTest(id string) { p.release(id) }

// UncoveredSpans exposes the unexported uncoveredSpans for unit tests.
func UncoveredSpans(e model.Enrichment, tokenCount int) []model.Span {
	return uncoveredSpans(e, tokenCount)
}

// MergeEnrichment exposes the unexported mergeEnrichment for unit tests.
func MergeEnrichment(existing, addition model.Enrichment) model.Enrichment {
	return mergeEnrichment(existing, addition)
}

// ChunkSpans exposes the unexported chunkSpans for unit tests.
func ChunkSpans(text string, tokens []model.Token, maxTokens int) []model.Span {
	return chunkSpans(text, tokens, maxTokens)
}

// ExpandSpansToSentences exposes the unexported expandSpansToSentences for unit tests.
func ExpandSpansToSentences(text string, tokens []model.Token, spans []model.Span) []model.Span {
	return expandSpansToSentences(text, tokens, spans)
}

// SanitizeEnrichment exposes the unexported sanitizeEnrichment for unit tests,
// with an empty vocabulary (nothing is filtered as already-known).
func SanitizeEnrichment(e model.Enrichment, tokens []model.Token) model.Enrichment {
	clean, _ := sanitizeEnrichment(e, tokens, nil, knownFilter{})
	return clean
}

// SanitizeEnrichmentKnowing is SanitizeEnrichment with the user's collected
// vocabulary in force, for testing the §9.3 post-filter.
func SanitizeEnrichmentKnowing(e model.Enrichment, tokens []model.Token, entries []model.VocabEntry, targetLang string) model.Enrichment {
	filter := knownFilter{known: buildKnownVocabulary(entries), targetLang: targetLang}
	clean, _ := sanitizeEnrichment(e, tokens, nil, filter)
	return clean
}

// SanitizeEnrichmentWithReport exposes chunk sanitization to black-box tests.
func SanitizeEnrichmentWithReport(e model.Enrichment, tokens []model.Token, spans []model.Span, entries []model.VocabEntry, targetLang string) (model.Enrichment, sanitizeReport) {
	filter := knownFilter{known: buildKnownVocabulary(entries), targetLang: targetLang}
	return sanitizeEnrichment(e, tokens, spans, filter)
}

// LogSanitizeReport exposes diagnostic severity to black-box tests.
func LogSanitizeReport(log *slog.Logger, report sanitizeReport, tokenCount, inputSentences int) {
	logSanitizeReport(log, "enrich: dropped invalid annotations", report, tokenCount, inputSentences)
}

// NarrowKnownTerms exposes the prompt-narrowing step for unit tests.
func NarrowKnownTerms(entries []model.VocabEntry, targetLang string, tokens []model.Token) []string {
	return buildKnownVocabulary(entries).narrowForTokens(targetLang, tokens)
}

// MaxKnownTermsInPrompt exposes the per-request known-term cap.
const MaxKnownTermsInPrompt = maxKnownTermsInPrompt

// DetectBotWall exposes the unexported detectBotWall for unit tests.
func DetectBotWall(result *ports.ExtractResult, signatures []string) string {
	return detectBotWall(result, signatures)
}

// BotWallSignaturesFor exposes the unexported botWallSignaturesFor for unit tests.
func BotWallSignaturesFor(settings model.Settings) []string {
	return botWallSignaturesFor(settings)
}

// BotWallMaxWordsForTest exposes the unexported botWallMaxWords length guard.
func BotWallMaxWordsForTest() int {
	return botWallMaxWords
}
