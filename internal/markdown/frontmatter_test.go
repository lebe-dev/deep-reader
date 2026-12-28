package markdown

import "testing"

func TestParseFrontmatter(t *testing.T) {
	t.Parallel()

	t.Run("obsidian web clipper frontmatter", func(t *testing.T) {
		t.Parallel()
		in := "---\n" +
			"title: \"Why tech bros are obsessed with \\\"taste\\\"\"\n" +
			"source: \"https://kylechayka.substack.com/p/why-tech-bros-are-obsessed-with-taste\"\n" +
			"author:\n" +
			"  - \"[[Kyle Chayka]]\"\n" +
			"published: 2026-03-26\n" +
			"created: 2026-12-23\n" +
			"description: \"& more recent writing\"\n" +
			"tags:\n" +
			"  - \"clippings\"\n" +
			"---\n" +
			"*This is the work newsletter of **Kyle Chayka**.*\n\n" +
			"Body paragraph."

		got := ParseFrontmatter(in)
		if !got.Found {
			t.Fatalf("Found = false, want true")
		}
		if got.Title != `Why tech bros are obsessed with "taste"` {
			t.Errorf("Title = %q", got.Title)
		}
		if got.SourceURL != "https://kylechayka.substack.com/p/why-tech-bros-are-obsessed-with-taste" {
			t.Errorf("SourceURL = %q", got.SourceURL)
		}
		if got.Author != "Kyle Chayka" {
			t.Errorf("Author = %q, want %q", got.Author, "Kyle Chayka")
		}
		wantBody := "*This is the work newsletter of **Kyle Chayka**.*\n\nBody paragraph."
		if got.Body != wantBody {
			t.Errorf("Body = %q, want %q", got.Body, wantBody)
		}
	})

	t.Run("multiple authors with wikilink alias and inline list", func(t *testing.T) {
		t.Parallel()
		in := "---\ntitle: 'Single ''quoted'' title'\nauthor: [\"[[Alice Smith|Alice]]\", 'Bob']\nurl: https://example.com/post\n---\nHello."
		got := ParseFrontmatter(in)
		if !got.Found {
			t.Fatalf("Found = false, want true")
		}
		if got.Title != "Single 'quoted' title" {
			t.Errorf("Title = %q", got.Title)
		}
		if got.Author != "Alice, Bob" {
			t.Errorf("Author = %q", got.Author)
		}
		if got.SourceURL != "https://example.com/post" {
			t.Errorf("SourceURL = %q", got.SourceURL)
		}
		if got.Body != "Hello." {
			t.Errorf("Body = %q", got.Body)
		}
	})

	t.Run("crlf frontmatter", func(t *testing.T) {
		t.Parallel()
		in := "---\r\ntitle: CRLF Title\r\n---\r\n\r\nBody text."
		got := ParseFrontmatter(in)
		if !got.Found {
			t.Fatalf("Found = false, want true")
		}
		if got.Title != "CRLF Title" {
			t.Errorf("Title = %q", got.Title)
		}
		if got.Body != "Body text." {
			t.Errorf("Body = %q", got.Body)
		}
	})

	t.Run("horizontal rules with prose are not frontmatter", func(t *testing.T) {
		t.Parallel()
		in := "---\n\nJust a paragraph between rules.\n\n---\n\nMore text."
		got := ParseFrontmatter(in)
		if got.Found {
			t.Fatalf("Found = true, want false")
		}
		if got.Body != in {
			t.Errorf("Body = %q, want unchanged", got.Body)
		}
	})

	t.Run("unclosed fence is not frontmatter", func(t *testing.T) {
		t.Parallel()
		in := "---\ntitle: Broken\nBody without closing fence."
		got := ParseFrontmatter(in)
		if got.Found {
			t.Fatalf("Found = true, want false")
		}
		if got.Body != in {
			t.Errorf("Body = %q, want unchanged", got.Body)
		}
	})

	t.Run("non-http source ignored", func(t *testing.T) {
		t.Parallel()
		in := "---\ntitle: T\nsource: javascript:alert(1)\n---\nBody."
		got := ParseFrontmatter(in)
		if !got.Found {
			t.Fatalf("Found = false, want true")
		}
		if got.SourceURL != "" {
			t.Errorf("SourceURL = %q, want empty", got.SourceURL)
		}
	})
}
