package markdown

import (
	"strings"
	"unicode"
)

const (
	maxLinkDensity          = 0.55
	maxWordsPerSentence     = 60
	minWordsForSentenceGate = 40
	minGluedLinks           = 4
	maxWordsForGluedLinks   = 1000
	minSentencesForGlued    = 4
	minWordsForTruncation   = 20
	maxTrailingFooterWords  = 6
	fallbackHealthyMinRatio = 0.9
	fallbackWordRatio       = 1.5
)

type qualityReport struct {
	wordCount         int
	sentenceCount     int
	linkCount         int
	gluedLinkCount    int
	linkDensity       float64
	trailingTruncated bool
	reason            string
}

func (q qualityReport) suspect() bool {
	return q.reason != ""
}

// evaluateQuality checks whether an extracted document looks like usable prose
// or a degraded navigation dump / truncated fragment.
func evaluateQuality(rawMarkdown, cleanText string) qualityReport {
	words := countWords(cleanText)
	sentences := countSentences(cleanText)
	totalChars := countNonSpaceRunes(cleanText)

	linkStats := scanMarkdownLinks(rawMarkdown)
	var linkDensity float64
	if totalChars > 0 {
		linkDensity = float64(linkStats.labelChars) / float64(totalChars)
	}

	truncated := words >= minWordsForTruncation && isTrailingTruncated(cleanText)

	report := qualityReport{
		wordCount:         words,
		sentenceCount:     sentences,
		linkCount:         linkStats.count,
		gluedLinkCount:    linkStats.gluedCount,
		linkDensity:       linkDensity,
		trailingTruncated: truncated,
	}

	switch {
	case linkDensity > maxLinkDensity && (sentences < 2 || (words > 0 && float64(words)/float64(max(sentences, 1)) > maxWordsPerSentence)):
		report.reason = "high_link_density"
	case words >= minWordsForSentenceGate && (sentences == 0 || float64(words)/float64(sentences) > maxWordsPerSentence):
		report.reason = "low_sentence_density"
	case linkStats.gluedCount >= minGluedLinks && (words < maxWordsForGluedLinks || sentences < minSentencesForGlued):
		report.reason = "glued_links"
	case truncated:
		report.reason = "truncated_ending"
	}

	return report
}

// shouldChooseFallback reports whether the fallback extraction should replace
// the primary result.
func shouldChooseFallback(primary, fallback qualityReport) bool {
	if fallback.wordCount == 0 {
		return false
	}
	if !fallback.suspect() && primary.suspect() &&
		float64(fallback.wordCount) >= fallbackHealthyMinRatio*float64(primary.wordCount) {
		return true
	}
	return float64(fallback.wordCount) >= fallbackWordRatio*float64(primary.wordCount)
}

type linkStats struct {
	count      int
	gluedCount int
	labelChars int
}

func countLinks(rawMarkdown string) int {
	return scanMarkdownLinks(rawMarkdown).count
}

func scanMarkdownLinks(rawMarkdown string) linkStats {
	if rawMarkdown == "" {
		return linkStats{}
	}
	normalized := stripFrontmatter(strings.ReplaceAll(rawMarkdown, "\r\n", "\n"))
	normalized = unescapeMarkdown(normalized)
	normalized = imageRe.ReplaceAllString(normalized, "")

	matches := anyLinkRe.FindAllStringSubmatchIndex(normalized, -1)
	if len(matches) == 0 {
		return linkStats{}
	}

	var stats linkStats
	prevEnd := -1
	prevNonEmpty := false

	for _, m := range matches {
		if m[0] != prevEnd {
			prevNonEmpty = false
		}
		stats.count++
		label := normalized[m[2]:m[3]]
		nonEmpty := strings.TrimSpace(label) != ""
		if nonEmpty {
			if prevNonEmpty && m[0] == prevEnd {
				stats.gluedCount++
			}
			stats.labelChars += countNonSpaceRunes(inlineClean(label))
			prevNonEmpty = true
		}
		prevEnd = m[1]
	}

	return stats
}

func countWords(text string) int {
	count := 0
	for _, field := range strings.Fields(text) {
		for _, r := range field {
			if unicode.IsLetter(r) || unicode.IsDigit(r) {
				count++
				break
			}
		}
	}
	return count
}

func countSentences(text string) int {
	rs := []rune(text)
	count := 0
	for i, r := range rs {
		if r == '.' || r == '!' || r == '?' {
			if i == len(rs)-1 || unicode.IsSpace(rs[i+1]) {
				count++
			}
		}
	}
	return count
}

func countNonSpaceRunes(text string) int {
	count := 0
	for _, r := range text {
		if !unicode.IsSpace(r) {
			count++
		}
	}
	return count
}

func isTrailingTruncated(text string) bool {
	lines := strings.Split(text, "\n")
	lastIdx := -1
	for i := len(lines) - 1; i >= 0; i-- {
		if strings.TrimSpace(lines[i]) != "" {
			lastIdx = i
			break
		}
	}
	if lastIdx < 0 {
		return false
	}

	lastLine := strings.TrimSpace(lines[lastIdx])
	if endsWithSentenceRune(lastLine) {
		return false
	}

	// Ignore a short trailing line (e.g. a footer label) when the preceding
	// non-empty line ends cleanly as a sentence.
	if countWords(lastLine) <= maxTrailingFooterWords {
		for i := lastIdx - 1; i >= 0; i-- {
			prev := strings.TrimSpace(lines[i])
			if prev != "" {
				if endsWithSentenceRune(prev) {
					return false
				}
				break
			}
		}
	}

	return true
}

func endsWithSentenceRune(line string) bool {
	rs := []rune(line)
	if len(rs) == 0 {
		return false
	}
	return isSentenceEndingRune(rs[len(rs)-1])
}

func isSentenceEndingRune(r rune) bool {
	switch r {
	case '.', '!', '?', '"', '\'', ')', ']', '>',
		'\u2026', // ellipsis
		'\u201d', // right double quotation mark
		'\u2019', // right single quotation mark
		'\u00bb', // right-pointing double angle quotation mark
		'\u203a', // single right-pointing angle quotation mark
		'\u300d', // corner bracket
		'\u300f', // white corner bracket
		'\u3011', // black lenticular bracket
		'\uff09': // fullwidth right parenthesis
		return true
	default:
		return false
	}
}
