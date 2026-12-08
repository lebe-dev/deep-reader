package youtube

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime/multipart"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"strconv"
	"strings"
	"time"

	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

type TranscriptionClient struct{ HTTP *http.Client }

var _ ports.AudioTester = (*TranscriptionClient)(nil)

func (c *TranscriptionClient) httpClient() *http.Client {
	if c.HTTP != nil {
		return c.HTTP
	}
	return &http.Client{Timeout: 5 * time.Minute}
}
func transcriptionURL(cfg model.AudioConfig) string {
	return strings.TrimRight(cfg.BaseURL, "/") + "/audio/transcriptions"
}
func isOpenRouter(cfg model.AudioConfig) bool {
	u, e := url.Parse(cfg.BaseURL)
	return e == nil && strings.EqualFold(u.Hostname(), "openrouter.ai")
}

func (c *TranscriptionClient) request(ctx context.Context, cfg model.AudioConfig, audio []byte, format, prompt, audioFormat string) (*http.Request, error) {
	endpoint := transcriptionURL(cfg)
	var body []byte
	contentType := "application/json"
	if format == "input_audio" {
		payload := map[string]any{"model": cfg.Model, "input_audio": map[string]string{"data": base64.StdEncoding.EncodeToString(audio), "format": audioFormat}}
		body, _ = json.Marshal(payload)
	} else {
		var buf bytes.Buffer
		w := multipart.NewWriter(&buf)
		name := "audio.mp3"
		if audioFormat == "wav" {
			name = "silence.wav"
		}
		file, err := w.CreateFormFile("file", name)
		if err != nil {
			return nil, err
		}
		if _, err = file.Write(audio); err != nil {
			return nil, err
		}
		_ = w.WriteField("model", cfg.Model)
		_ = w.WriteField("response_format", format)
		if format == "verbose_json" {
			_ = w.WriteField("timestamp_granularities[]", "segment")
		}
		if cfg.Language != "auto" && cfg.Language != "" {
			_ = w.WriteField("language", cfg.Language)
		}
		if prompt != "" {
			_ = w.WriteField("prompt", prompt)
		}
		if err := w.Close(); err != nil {
			return nil, err
		}
		body = buf.Bytes()
		contentType = w.FormDataContentType()
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", contentType)
	if cfg.APIKey != "" {
		req.Header.Set("Authorization", "Bearer "+cfg.APIKey)
	}
	return req, nil
}

func classifyStatus(code int) error {
	switch code {
	case 401, 403:
		return ErrUnauthorized
	case 404:
		return ErrModelNotFound
	case 413:
		return ErrPayloadTooLarge
	}
	if code == 429 || code >= 500 {
		return TransientError{Err: fmt.Errorf("audio provider temporarily unavailable (HTTP %d)", code)}
	}
	return fmt.Errorf("audio provider rejected request (HTTP %d)", code)
}
func rejected(code int) bool { return code == 400 || code == 415 || code == 422 }

func (c *TranscriptionClient) send(ctx context.Context, cfg model.AudioConfig, audio []byte, format, prompt, audioFormat string, retry bool) ([]byte, int, error) {
	for attempt := 0; ; attempt++ {
		req, err := c.request(ctx, cfg, audio, format, prompt, audioFormat)
		if err != nil {
			return nil, 0, err
		}
		resp, err := c.httpClient().Do(req)
		code := 0
		var retryAfter string
		if resp != nil {
			code = resp.StatusCode
			retryAfter = resp.Header.Get("Retry-After")
		}
		if err == nil && resp != nil {
			if code >= 200 && code < 300 {
				data, e := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
				_ = resp.Body.Close()
				return data, code, e
			}
			_ = resp.Body.Close()
			err = classifyStatus(code)
		} else if ctx.Err() != nil {
			return nil, 0, ctx.Err()
		} else {
			err = TransientError{Err: errors.New("audio provider could not be reached")}
		}
		var transient interface{ Retryable() bool }
		if !retry || attempt >= 3 || !errors.As(err, &transient) || !transient.Retryable() {
			return nil, code, err
		}
		wait := []time.Duration{2 * time.Second, 6 * time.Second, 18 * time.Second}[attempt]
		if n, e := strconv.Atoi(retryAfter); e == nil && n >= 0 {
			wait = time.Duration(n) * time.Second
			if wait > time.Minute {
				wait = time.Minute
			}
		}
		select {
		case <-ctx.Done():
			return nil, code, ctx.Err()
		case <-time.After(wait):
		}
	}
}

func (c *TranscriptionClient) Transcribe(ctx context.Context, cfg model.AudioConfig, chunks []Chunk) ([]Segment, error) {
	return c.TranscribeWithPrompt(ctx, cfg, chunks, "")
}

func (c *TranscriptionClient) TranscribeWithPrompt(ctx context.Context, cfg model.AudioConfig, chunks []Chunk, initialPrompt string) ([]Segment, error) {
	var all []Segment
	prompt := initialPrompt
	for _, chunk := range chunks {
		audio, err := os.ReadFile(chunk.Path)
		if err != nil {
			return nil, err
		}
		formats := []string{"verbose_json", "json"}
		if isOpenRouter(cfg) && len(audio) <= 10<<20 {
			formats = append(formats, "input_audio")
		}
		var data []byte
		for i, format := range formats {
			var code int
			var e error
			data, code, e = c.send(ctx, cfg, audio, format, prompt, "mp3", true)
			if e == nil {
				break
			}
			err = e
			if !rejected(code) || i == len(formats)-1 {
				return nil, err
			}
		}
		segments, text, err := decodeTranscript(data, chunk.Duration)
		if err != nil {
			return nil, err
		}
		for _, s := range segments {
			s.Start += chunk.Offset
			s.End += chunk.Offset
			all = append(all, s)
		}
		prompt = text
		if len(prompt) > 300 {
			prompt = prompt[len(prompt)-300:]
		}
	}
	return all, nil
}

var sentenceSplit = regexp.MustCompile(`[^.!?]+[.!?]*`)

func decodeTranscript(data []byte, duration float64) ([]Segment, string, error) {
	var payload struct {
		Text     string `json:"text"`
		Segments []struct {
			Start float64 `json:"start"`
			End   float64 `json:"end"`
			Text  string  `json:"text"`
		} `json:"segments"`
	}
	if err := json.Unmarshal(data, &payload); err != nil {
		return nil, "", errors.New("audio provider returned malformed transcription")
	}
	var out []Segment
	for _, s := range payload.Segments {
		if strings.TrimSpace(s.Text) != "" {
			out = append(out, Segment{Start: s.Start, End: s.End, Text: s.Text})
		}
	}
	text := strings.TrimSpace(payload.Text)
	if text == "" && len(out) == 0 {
		return nil, "", errors.New("audio provider returned an empty transcription")
	}
	if text == "" {
		for _, s := range out {
			text += s.Text + " "
		}
		text = strings.TrimSpace(text)
	}
	if len(out) == 0 {
		parts := sentenceSplit.FindAllString(text, -1)
		if len(parts) == 0 {
			parts = []string{text}
		}
		total := 0
		for _, p := range parts {
			total += len(p)
		}
		offset := 0
		for _, p := range parts {
			start := duration * float64(offset) / float64(total)
			offset += len(p)
			out = append(out, Segment{Start: start, End: duration * float64(offset) / float64(total), Text: strings.TrimSpace(p)})
		}
	}
	return out, text, nil
}

func (c *TranscriptionClient) TestConnection(ctx context.Context, cfg model.AudioConfig) model.AudioTestResult {
	if err := cfg.Validate(); err != nil {
		return model.AudioTestResult{Status: "error", Message: err.Error()}
	}
	audio := SilentWAV()
	_, code, err := c.send(ctx, cfg, audio, "json", "", "wav", false)
	if err != nil && rejected(code) && isOpenRouter(cfg) {
		_, _, err = c.send(ctx, cfg, audio, "input_audio", "", "wav", false)
	}
	if err == nil {
		return model.AudioTestResult{Status: "ok"}
	}
	if errors.Is(err, ErrUnauthorized) {
		return model.AudioTestResult{Status: "unauthorized", Message: "The provider rejected the API key."}
	}
	if errors.Is(err, ErrModelNotFound) {
		return model.AudioTestResult{Status: "model_not_found", Message: "The transcription model was not found."}
	}
	var transient interface{ Retryable() bool }
	if errors.As(err, &transient) {
		return model.AudioTestResult{Status: "unreachable", Message: "The provider could not be reached."}
	}
	return model.AudioTestResult{Status: "error", Message: "The provider rejected the test request."}
}
