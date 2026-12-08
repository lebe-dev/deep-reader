package youtube

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strings"

	"deep-reader/internal/model"
)

type Outliner struct{ HTTP *http.Client }

func (o *Outliner) Outline(ctx context.Context, cfg model.AudioConfig, segments []Segment) []Chapter {
	if cfg.OutlineModel == "" || len(segments) == 0 {
		return nil
	}
	client := o.HTTP
	if client == nil {
		client = (&TranscriptionClient{}).httpClient()
	}
	var chapters []Chapter
	for start := 0; start < len(segments); {
		end := start
		length := 0
		for end < len(segments) && length < 20000 {
			length += len(segments[end].Text) + 1
			end++
		}
		var window strings.Builder
		for _, s := range segments[start:end] {
			_, _ = fmt.Fprintf(&window, "%.1fs", s.Start)
			window.WriteByte(' ')
			window.WriteString(s.Text)
			window.WriteByte('\n')
		}
		var parsed []Chapter
		success := false
		for _, format := range []string{"json_schema", "json_object", ""} {
			payload := map[string]any{"model": cfg.OutlineModel, "messages": []map[string]string{{"role": "system", "content": "Return JSON chapters as an object with chapters array. Each chapter has start_time, end_time, title. Use only the supplied transcript timestamps."}, {"role": "user", "content": window.String()}}}
			if format == "json_schema" {
				payload["response_format"] = map[string]any{"type": "json_schema", "json_schema": map[string]any{"name": "chapters", "schema": map[string]any{"type": "object", "properties": map[string]any{"chapters": map[string]any{"type": "array", "items": map[string]any{"type": "object", "properties": map[string]any{"start_time": map[string]string{"type": "number"}, "end_time": map[string]string{"type": "number"}, "title": map[string]string{"type": "string"}}}}}}}}
			}
			if format == "json_object" {
				payload["response_format"] = map[string]string{"type": "json_object"}
			}
			body, _ := json.Marshal(payload)
			req, err := http.NewRequestWithContext(ctx, http.MethodPost, strings.TrimRight(cfg.BaseURL, "/")+"/chat/completions", bytes.NewReader(body))
			if err != nil {
				return nil
			}
			req.Header.Set("Content-Type", "application/json")
			if cfg.APIKey != "" {
				req.Header.Set("Authorization", "Bearer "+cfg.APIKey)
			}
			resp, err := client.Do(req)
			if err != nil {
				return nil
			}
			data, _ := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
			_ = resp.Body.Close()
			if resp.StatusCode == 400 || resp.StatusCode == 415 || resp.StatusCode == 422 {
				continue
			}
			if resp.StatusCode < 200 || resp.StatusCode >= 300 {
				return nil
			}
			var answer struct {
				Choices []struct {
					Message struct {
						Content string `json:"content"`
					} `json:"message"`
				} `json:"choices"`
			}
			if json.Unmarshal(data, &answer) != nil || len(answer.Choices) == 0 {
				return nil
			}
			content := strings.TrimSpace(answer.Choices[0].Message.Content)
			content = strings.TrimPrefix(content, "```json")
			content = strings.TrimPrefix(content, "```")
			content = strings.TrimSuffix(content, "```")
			var result struct {
				Chapters []Chapter `json:"chapters"`
			}
			if json.Unmarshal([]byte(strings.TrimSpace(content)), &result) != nil {
				return nil
			}
			parsed = result.Chapters
			success = true
			break
		}
		if !success {
			return nil
		}
		chapters = append(chapters, parsed...)
		start = end
	}
	return chapters
}
