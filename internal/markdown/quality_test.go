package markdown

import "testing"

func TestEvaluateQualityNormalProse(t *testing.T) {
	t.Parallel()

	raw := `# Understanding Systems

Good software evolves through clear boundaries and small iterations. Teams that measure outcomes catch regressions early and keep delivery predictable. See [the handbook](https://example.com/handbook) for background details.

When an article contains real paragraphs with punctuation, it should pass quality checks without triggering a fallback request.`

	clean := markdownToText(raw)
	q := evaluateQuality(raw, clean)
	if q.suspect() {
		t.Fatalf("expected healthy prose, got suspect reason %q (words=%d sentences=%d linkDensity=%.2f glued=%d truncated=%v)",
			q.reason, q.wordCount, q.sentenceCount, q.linkDensity, q.gluedLinkCount, q.trailingTruncated)
	}
	if q.linkCount != 1 {
		t.Errorf("linkCount = %d, want 1", q.linkCount)
	}
}

func TestEvaluateQualityMegaMenuDump(t *testing.T) {
	t.Parallel()

	raw := `[Books](/books)[Movies](/movies)[Series](/series)[Games](/games)[Comics](/comics)[Anime](/anime)[Podcasts](/podcasts)[Reviews](/reviews)[Lists](/lists)[News](/news)`
	clean := markdownToText(raw)
	q := evaluateQuality(raw, clean)
	if !q.suspect() {
		t.Fatalf("expected mega-menu dump to be suspect, got healthy report %+v", q)
	}
	if q.reason != "high_link_density" {
		t.Errorf("reason = %q, want high_link_density", q.reason)
	}
	if q.gluedLinkCount < 4 {
		t.Errorf("gluedLinkCount = %d, want >= 4", q.gluedLinkCount)
	}
}

func TestEvaluateQualityTruncatedFragment(t *testing.T) {
	t.Parallel()

	raw := `This article starts with a normal sentence about comic history and storytelling. It then continues introducing the author and his long career working on major titles across several decades Как Грант М`
	clean := markdownToText(raw)
	q := evaluateQuality(raw, clean)
	if !q.suspect() {
		t.Fatalf("expected truncated fragment to be suspect, got healthy report %+v", q)
	}
	if q.reason != "truncated_ending" {
		t.Errorf("reason = %q, want truncated_ending", q.reason)
	}
	if !q.trailingTruncated {
		t.Errorf("expected trailingTruncated=true")
	}
}

func TestEvaluateQualityShortTrailingFooterNotTruncated(t *testing.T) {
	t.Parallel()

	raw := `People will never not worry about it. There will always be a reason it's all about to collapse.

Toast this post

` + "```json\n" + `{"@type":"Article"}` + "\n```"
	clean := markdownToText(raw)
	q := evaluateQuality(raw, clean)
	if q.suspect() {
		t.Fatalf("expected short trailing footer after complete sentence to pass, got suspect %+v", q)
	}
	if q.trailingTruncated {
		t.Errorf("expected trailingTruncated=false")
	}
}

func TestEvaluateQualityLongTrailingLineStillTruncated(t *testing.T) {
	t.Parallel()

	raw := `This article starts with a complete first paragraph and ends cleanly.

This second paragraph begins explaining another idea in detail and cuts off mid`
	clean := markdownToText(raw)
	q := evaluateQuality(raw, clean)
	if !q.suspect() || q.reason != "truncated_ending" {
		t.Fatalf("expected truncated_ending for long trailing line, got %+v", q)
	}
}

func TestEvaluateQualityShortChangelogKeepsPrimaryWhenFallbackWorse(t *testing.T) {
	t.Parallel()

	raw := `Release notes for version 2.1:

- [Added search filter](/changelog/search)
- [Fixed sync retry](/changelog/sync)`
	clean := markdownToText(raw)
	primary := evaluateQuality(raw, clean)
	fallback := evaluateQuality("", "Short header.")

	if shouldChooseFallback(primary, fallback) {
		t.Fatalf("expected primary to be kept when fallback is weaker (primary=%+v, fallback=%+v)", primary, fallback)
	}
}

func TestShouldChooseFallback(t *testing.T) {
	t.Parallel()

	tests := []struct {
		name     string
		primary  qualityReport
		fallback qualityReport
		want     bool
	}{
		{
			name:     "empty fallback never replaces primary",
			primary:  qualityReport{wordCount: 50, reason: "high_link_density"},
			fallback: qualityReport{wordCount: 0},
			want:     false,
		},
		{
			name:     "healthy fallback with at least as many words replaces suspect primary",
			primary:  qualityReport{wordCount: 80, reason: "truncated_ending"},
			fallback: qualityReport{wordCount: 80},
			want:     true,
		},
		{
			name:     "healthy fallback slightly shorter replaces suspect primary",
			primary:  qualityReport{wordCount: 302, reason: "truncated_ending"},
			fallback: qualityReport{wordCount: 298},
			want:     true,
		},
		{
			name:     "healthy fallback much shorter does not replace suspect primary",
			primary:  qualityReport{wordCount: 302, reason: "truncated_ending"},
			fallback: qualityReport{wordCount: 250},
			want:     false,
		},
		{
			name:     "much larger fallback replaces primary",
			primary:  qualityReport{wordCount: 100, reason: "glued_links"},
			fallback: qualityReport{wordCount: 160, reason: "truncated_ending"},
			want:     true,
		},
		{
			name:     "shorter fallback does not replace suspect primary",
			primary:  qualityReport{wordCount: 40, reason: "high_link_density"},
			fallback: qualityReport{wordCount: 12},
			want:     false,
		},
	}

	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			t.Parallel()
			if got := shouldChooseFallback(tt.primary, tt.fallback); got != tt.want {
				t.Errorf("shouldChooseFallback() = %v, want %v", got, tt.want)
			}
		})
	}
}
