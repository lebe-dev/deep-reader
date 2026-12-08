package youtube

import (
	"fmt"
	"regexp"
	"sort"
	"strings"
)

type Segment struct {
	Start, End float64
	Text       string
}

var spaces = regexp.MustCompile(`\s+`)
var sentenceBoundary = regexp.MustCompile(`[.!?](?:["')\]]*)$`)
var numberedMarker = regexp.MustCompile(`^\d+[.)]\s`)

func normalizeText(s string) string { return spaces.ReplaceAllString(strings.TrimSpace(s), " ") }

func cleanSegments(input []Segment) []Segment {
	out := make([]Segment, 0, len(input))
	artifacts := map[string]bool{"music": true, "applause": true, "laughter": true, "silence": true, "no audio": true, "thank you for watching": true, "thanks for watching": true, "please subscribe": true, "subscribe to my channel": true, "subtitles by the amara.org community": true}
	for _, s := range input {
		s.Text = normalizeText(s.Text)
		key := strings.Trim(strings.ToLower(s.Text), "[](){}.,!?:; ")
		if s.Text == "" || artifacts[key] {
			continue
		}
		if s.Start < 0 {
			s.Start = 0
		}
		if s.End < s.Start {
			s.End = s.Start
		}
		if len(out) > 0 {
			prev := strings.Fields(out[len(out)-1].Text)
			cur := strings.Fields(s.Text)
			max := len(prev)
			if len(cur) < max {
				max = len(cur)
			}
			if max > 12 {
				max = 12
			}
			match := 0
			for n := 1; n <= max; n++ {
				if wordSliceEqual(prev[len(prev)-n:], cur[:n]) {
					match = n
				}
			}
			if match >= 2 || (match == 1 && len(wordKey(prev[len(prev)-1])) >= 6) {
				s.Text = strings.Join(cur[match:], " ")
			}
			if s.Text == "" {
				continue
			}
		}
		out = append(out, s)
	}
	return out
}

func wordKey(s string) string { return strings.Trim(strings.ToLower(s), "[](){}.,!?:;\"' ") }
func wordSliceEqual(a, b []string) bool {
	for i := range a {
		if wordKey(a[i]) != wordKey(b[i]) {
			return false
		}
	}
	return true
}

func timestamp(id string, sec float64) string {
	n := int(sec)
	if n < 0 {
		n = 0
	}
	label := fmt.Sprintf("%02d:%02d", (n%3600)/60, n%60)
	if n >= 3600 {
		label = fmt.Sprintf("%d:%s", n/3600, label)
	}
	return fmt.Sprintf("[%s](https://youtu.be/%s?t=%d)", label, id, n)
}

func escapeMarker(s string) string {
	if s == "" {
		return s
	}
	if strings.ContainsAny(s[:1], "#>`") || strings.HasPrefix(s, "- ") || strings.HasPrefix(s, "* ") || strings.HasPrefix(s, "+ ") || numberedMarker.MatchString(s) {
		return "\\" + s
	}
	return s
}

func Format(id string, segments []Segment, chapters []Chapter, timestamps bool) string {
	segments = cleanSegments(segments)
	if len(segments) == 0 {
		return ""
	}
	sort.Slice(chapters, func(i, j int) bool { return chapters[i].Start < chapters[j].Start })
	var blocks []string
	var para []Segment
	lastChapter := -2
	flush := func() {
		if len(para) == 0 {
			return
		}
		texts := make([]string, len(para))
		for i, s := range para {
			texts[i] = s.Text
		}
		body := strings.Join(texts, " ")
		if timestamps {
			body = timestamp(id, para[0].Start) + " " + body
		} else {
			body = escapeMarker(body)
		}
		blocks = append(blocks, body)
		para = nil
	}
	for _, s := range segments {
		chapter := -1
		for i, c := range chapters {
			if c.Start <= s.Start+1 {
				chapter = i
			} else {
				break
			}
		}
		if chapter != lastChapter {
			flush()
			if chapter >= 0 && strings.TrimSpace(chapters[chapter].Title) != "" {
				head := "## "
				if timestamps {
					head += timestamp(id, s.Start) + " "
				}
				blocks = append(blocks, head+normalizeText(chapters[chapter].Title))
			}
			lastChapter = chapter
		}
		if len(para) > 0 {
			prev := para[len(para)-1]
			length := 0
			for _, p := range para {
				length += len(p.Text) + 1
			}
			if s.Start-prev.End >= 1.5 || length >= 650 || (length >= 380 && sentenceBoundary.MatchString(prev.Text)) {
				flush()
			}
		}
		para = append(para, s)
	}
	flush()
	return strings.Join(blocks, "\n\n")
}
