package markdown

import (
	"net/url"
	"strings"
)

// Frontmatter holds metadata extracted from a leading YAML frontmatter block
// (--- ... ---) in a Markdown document, plus the body text with that block
// removed.
type Frontmatter struct {
	Found     bool
	Body      string
	Title     string
	Author    string
	SourceURL string
}

// ParseFrontmatter extracts a leading YAML frontmatter block from text and
// returns the stripped body alongside recognized metadata fields (title,
// author, source/url). It is conservative: if the block does not open and
// close with a `---` fence on its own line, or does not look like YAML
// key-value pairs, Found is false and Body is the original text unchanged.
func ParseFrontmatter(text string) Frontmatter {
	normalized := strings.ReplaceAll(text, "\r\n", "\n")
	lines := strings.Split(normalized, "\n")
	if len(lines) < 3 || !isFrontmatterFence(lines[0]) {
		return Frontmatter{Body: text}
	}

	closeIdx := -1
	for i := 1; i < len(lines); i++ {
		if isFrontmatterFence(lines[i]) {
			closeIdx = i
			break
		}
	}
	if closeIdx < 0 {
		return Frontmatter{Body: text}
	}

	blockLines := lines[1:closeIdx]
	if !looksLikeYAMLFrontmatter(blockLines) {
		return Frontmatter{Body: text}
	}

	fm := Frontmatter{
		Found: true,
		Body:  strings.TrimSpace(strings.Join(lines[closeIdx+1:], "\n")),
	}
	fields := parseYAMLFields(blockLines)

	if v := firstNonEmpty(fields["title"]); v != "" {
		fm.Title = v
	}
	if authors := fields["author"]; len(authors) > 0 {
		cleaned := make([]string, 0, len(authors))
		for _, a := range authors {
			a = stripWikilink(a)
			if a != "" {
				cleaned = append(cleaned, a)
			}
		}
		fm.Author = strings.Join(cleaned, ", ")
	}
	for _, key := range []string{"source", "url"} {
		if candidate := firstNonEmpty(fields[key]); candidate != "" && isHTTPURL(candidate) {
			fm.SourceURL = candidate
			break
		}
	}

	return fm
}

func isFrontmatterFence(line string) bool {
	return strings.TrimRight(line, " \t") == "---"
}

func looksLikeYAMLFrontmatter(lines []string) bool {
	hasKey := false
	for _, line := range lines {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" || strings.HasPrefix(trimmed, "#") {
			continue
		}
		if strings.HasPrefix(trimmed, "- ") || trimmed == "-" {
			if !hasKey {
				return false
			}
			continue
		}
		if key, _, ok := splitYAMLKeyValue(line); ok && key != "" {
			hasKey = true
			continue
		}
		// Indented continuation line inside a key value is allowed after a key.
		if hasKey && (strings.HasPrefix(line, " ") || strings.HasPrefix(line, "\t")) {
			continue
		}
		return false
	}
	return hasKey
}

func parseYAMLFields(lines []string) map[string][]string {
	fields := make(map[string][]string)
	currentKey := ""

	for _, line := range lines {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" || strings.HasPrefix(trimmed, "#") {
			continue
		}
		if strings.HasPrefix(trimmed, "- ") && currentKey != "" {
			item := unquoteYAML(strings.TrimSpace(strings.TrimPrefix(trimmed, "- ")))
			if item != "" {
				fields[currentKey] = append(fields[currentKey], item)
			}
			continue
		}
		if key, val, ok := splitYAMLKeyValue(line); ok {
			currentKey = strings.ToLower(key)
			if val == "" {
				continue
			}
			if strings.HasPrefix(val, "[") && strings.HasSuffix(val, "]") {
				inner := strings.TrimSpace(val[1 : len(val)-1])
				if inner != "" {
					for _, part := range strings.Split(inner, ",") {
						item := unquoteYAML(strings.TrimSpace(part))
						if item != "" {
							fields[currentKey] = append(fields[currentKey], item)
						}
					}
				}
				continue
			}
			item := unquoteYAML(val)
			if item != "" {
				fields[currentKey] = append(fields[currentKey], item)
			}
		}
	}
	return fields
}

func splitYAMLKeyValue(line string) (key, val string, ok bool) {
	if strings.HasPrefix(line, " ") || strings.HasPrefix(line, "\t") {
		return "", "", false
	}
	idx := strings.IndexByte(line, ':')
	if idx <= 0 {
		return "", "", false
	}
	key = strings.TrimSpace(line[:idx])
	if key == "" || strings.ContainsAny(key, " \t") {
		return "", "", false
	}
	rest := line[idx+1:]
	if rest != "" && rest[0] != ' ' && rest[0] != '\t' {
		return "", "", false
	}
	return key, strings.TrimSpace(rest), true
}

func unquoteYAML(s string) string {
	s = strings.TrimSpace(s)
	if len(s) >= 2 && s[0] == '"' && s[len(s)-1] == '"' {
		inner := s[1 : len(s)-1]
		var b strings.Builder
		b.Grow(len(inner))
		for i := 0; i < len(inner); i++ {
			if inner[i] == '\\' && i+1 < len(inner) {
				next := inner[i+1]
				if next == '"' || next == '\\' {
					b.WriteByte(next)
					i++
					continue
				}
			}
			b.WriteByte(inner[i])
		}
		return strings.TrimSpace(b.String())
	}
	if len(s) >= 2 && s[0] == '\'' && s[len(s)-1] == '\'' {
		inner := s[1 : len(s)-1]
		return strings.TrimSpace(strings.ReplaceAll(inner, "''", "'"))
	}
	return s
}

func stripWikilink(s string) string {
	s = strings.TrimSpace(s)
	if strings.HasPrefix(s, "[[") && strings.HasSuffix(s, "]]") {
		inner := strings.TrimSpace(s[2 : len(s)-2])
		if bar := strings.IndexByte(inner, '|'); bar >= 0 {
			return strings.TrimSpace(inner[bar+1:])
		}
		return inner
	}
	return s
}

func isHTTPURL(raw string) bool {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil || u.Host == "" {
		return false
	}
	return strings.EqualFold(u.Scheme, "http") || strings.EqualFold(u.Scheme, "https")
}

func firstNonEmpty(vals []string) string {
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	return ""
}
