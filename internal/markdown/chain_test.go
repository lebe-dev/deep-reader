package markdown

import (
	"context"
	"errors"
	"testing"

	"deep-reader/internal/ports"
)

func TestChainQualityGateHealthyProseSkipsFallback(t *testing.T) {
	t.Parallel()

	raw := "# Clear Prose\n\nThis is a normal article paragraph with proper punctuation. It discusses architecture and testing in plain language. Every sentence ends cleanly so extraction quality looks healthy."
	primary := &fakeExtractor{result: &ports.ExtractResult{
		Title: "from markdown",
		HTML:  raw,
		Text:  markdownToText(raw),
	}}
	fallback := &fakeExtractor{result: &ports.ExtractResult{
		Title: "from readability",
		Text:  "Fallback content that should not be used.",
	}}
	budget := &fakeBudget{allow: true}

	chain := NewChain(primary, fallback, budget, testConfig("https://markdown.new"))
	res, err := chain.Extract(context.Background(), "https://example.com/article")
	if err != nil {
		t.Fatalf("Extract: %v", err)
	}
	if res.Title != "from markdown" {
		t.Errorf("expected primary result, got %q", res.Title)
	}
	if primary.calls != 1 || fallback.calls != 0 {
		t.Errorf("primary=%d fallback=%d, want 1 and 0", primary.calls, fallback.calls)
	}
	if budget.consumed != 50 || budget.refunded != 0 {
		t.Errorf("consumed=%d refunded=%d, want 50 and 0", budget.consumed, budget.refunded)
	}
}

func TestChainQualityGateSuspectPrimaryUsesFallbackAndRefunds(t *testing.T) {
	t.Parallel()

	megaMenu := `[Books](/books)[Movies](/movies)[Series](/series)[Games](/games)[Comics](/comics)[Anime](/anime)[Podcasts](/podcasts)[Reviews](/reviews)[Lists](/lists)[News](/news)`
	fullArticle := "This is the real article extracted by Readability. It contains multiple complete sentences with clear prose and context. The reader can follow the entire story without seeing navigation clutter."
	primary := &fakeExtractor{result: &ports.ExtractResult{
		Title: "menu dump",
		HTML:  megaMenu,
		Text:  markdownToText(megaMenu),
	}}
	fallback := &fakeExtractor{result: &ports.ExtractResult{
		Title: "from readability",
		Text:  fullArticle,
	}}
	budget := &fakeBudget{allow: true}

	chain := NewChain(primary, fallback, budget, testConfig("https://markdown.new"))
	res, err := chain.Extract(context.Background(), "https://example.com/menu")
	if err != nil {
		t.Fatalf("Extract: %v", err)
	}
	if res.Title != "from readability" {
		t.Errorf("expected fallback result, got %q", res.Title)
	}
	if primary.calls != 1 || fallback.calls != 1 {
		t.Errorf("primary=%d fallback=%d, want 1 and 1", primary.calls, fallback.calls)
	}
	if budget.consumed != 50 || budget.refunded != 50 {
		t.Errorf("consumed=%d refunded=%d, want 50 and 50", budget.consumed, budget.refunded)
	}
}

func TestChainQualityGateFallbackErrorKeepsPrimaryAndBudget(t *testing.T) {
	t.Parallel()

	truncated := "This article starts with a normal sentence about comic history and storytelling. It then continues introducing the author and his long career working on major titles across several decades Как Грант М"
	primary := &fakeExtractor{result: &ports.ExtractResult{
		Title: "truncated markdown",
		HTML:  truncated,
		Text:  markdownToText(truncated),
	}}
	fallback := &fakeExtractor{err: errors.New("network timeout")}
	budget := &fakeBudget{allow: true}

	chain := NewChain(primary, fallback, budget, testConfig("https://markdown.new"))
	res, err := chain.Extract(context.Background(), "https://example.com/truncated")
	if err != nil {
		t.Fatalf("Extract: %v", err)
	}
	if res.Title != "truncated markdown" {
		t.Errorf("expected primary result, got %q", res.Title)
	}
	if primary.calls != 1 || fallback.calls != 1 {
		t.Errorf("primary=%d fallback=%d, want 1 and 1", primary.calls, fallback.calls)
	}
	if budget.consumed != 50 || budget.refunded != 0 {
		t.Errorf("consumed=%d refunded=%d, want 50 and 0", budget.consumed, budget.refunded)
	}
}

func TestChainQualityGateWeakerFallbackKeepsPrimaryAndBudget(t *testing.T) {
	t.Parallel()

	megaMenu := `[Books](/books)[Movies](/movies)[Series](/series)[Games](/games)[Comics](/comics)[Anime](/anime)[Podcasts](/podcasts)[Reviews](/reviews)[Lists](/lists)[News](/news)`
	primary := &fakeExtractor{result: &ports.ExtractResult{
		Title: "menu dump",
		HTML:  megaMenu,
		Text:  markdownToText(megaMenu),
	}}
	fallback := &fakeExtractor{result: &ports.ExtractResult{
		Title: "weak readability",
		Text:  "Tiny stub.",
	}}
	budget := &fakeBudget{allow: true}

	chain := NewChain(primary, fallback, budget, testConfig("https://markdown.new"))
	res, err := chain.Extract(context.Background(), "https://example.com/weak")
	if err != nil {
		t.Fatalf("Extract: %v", err)
	}
	if res.Title != "menu dump" {
		t.Errorf("expected primary result, got %q", res.Title)
	}
	if primary.calls != 1 || fallback.calls != 1 {
		t.Errorf("primary=%d fallback=%d, want 1 and 1", primary.calls, fallback.calls)
	}
	if budget.consumed != 50 || budget.refunded != 0 {
		t.Errorf("consumed=%d refunded=%d, want 50 and 0", budget.consumed, budget.refunded)
	}
}
