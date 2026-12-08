package model

import (
	"fmt"
	"net/url"
	"strings"
	"time"
)

const (
	DefaultAudioBaseURL  = "https://openrouter.ai/api/v1"
	DefaultAudioModel    = "openai/gpt-transcribe"
	DefaultAudioLanguage = "en"
)

type AudioConfig struct {
	BaseURL           string    `json:"base_url"`
	Model             string    `json:"model"`
	OutlineModel      string    `json:"outline_model"`
	APIKey            string    `json:"-"`
	Language          string    `json:"language"`
	IncludeTimestamps bool      `json:"include_timestamps"`
	UpdatedAt         time.Time `json:"updated_at"`
}

type AudioConfigPatch struct {
	BaseURL           *string `json:"base_url"`
	Model             *string `json:"model"`
	OutlineModel      *string `json:"outline_model"`
	APIKey            *string `json:"api_key"`
	Language          *string `json:"language"`
	IncludeTimestamps *bool   `json:"include_timestamps"`
}

type AudioConfigView struct {
	BaseURL           string    `json:"base_url"`
	Model             string    `json:"model"`
	OutlineModel      string    `json:"outline_model"`
	HasKey            bool      `json:"has_key"`
	KeyPreview        string    `json:"key_preview"`
	Language          string    `json:"language"`
	IncludeTimestamps bool      `json:"include_timestamps"`
	IsConfigured      bool      `json:"is_configured"`
	YtDlpAvailable    bool      `json:"yt_dlp_available"`
	FFmpegAvailable   bool      `json:"ffmpeg_available"`
	UpdatedAt         time.Time `json:"updated_at"`
}

type AudioTestRequest struct {
	BaseURL  string  `json:"base_url"`
	Model    string  `json:"model"`
	APIKey   *string `json:"api_key"`
	Language string  `json:"language"`
}

type AudioTestResult struct {
	Status  string `json:"status"`
	Message string `json:"message,omitempty"`
}

func (c AudioConfig) View(ytDlp, ffmpeg bool) AudioConfigView {
	return AudioConfigView{BaseURL: c.BaseURL, Model: c.Model, OutlineModel: c.OutlineModel,
		HasKey: c.APIKey != "", KeyPreview: MaskSecret(c.APIKey), Language: c.Language,
		IncludeTimestamps: c.IncludeTimestamps, IsConfigured: c.IsConfigured(),
		YtDlpAvailable: ytDlp, FFmpegAvailable: ffmpeg, UpdatedAt: c.UpdatedAt}
}

func (c AudioConfig) Validate() error {
	u, err := url.Parse(c.BaseURL)
	if err != nil || u == nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" || u.User != nil {
		return fmt.Errorf("base_url must be an HTTP or HTTPS URL")
	}
	if strings.TrimSpace(c.Model) == "" {
		return fmt.Errorf("model is required")
	}
	if !ValidAudioLanguage(c.Language) {
		return fmt.Errorf("language must be auto or a two-letter ISO-639-1 code")
	}
	return nil
}

func ValidAudioLanguage(language string) bool {
	if language == "auto" {
		return true
	}
	_, valid := audioLanguages[language]
	return valid
}

var audioLanguages = func() map[string]struct{} {
	const codes = "aa ab ae af ak am an ar as av ay az ba be bg bh bi bm bn bo br bs ca ce ch co cr cs cu cv cy da de dv dz ee el en eo es et eu fa ff fi fj fo fr fy ga gd gl gn gu gv ha he hi ho hr ht hu hy hz ia id ie ig ii ik io is it iu ja jv ka kg ki kj kk kl km kn ko kr ks ku kv kw ky la lb lg li ln lo lt lu lv mg mh mi mk ml mn mr ms mt my na nb nd ne ng nl nn no nr nv ny oc oj om or os pa pi pl ps pt qu rm rn ro ru rw sa sc sd se sg si sk sl sm sn so sq sr ss st su sv sw ta te tg th ti tk tl tn to tr ts tt tw ty ug uk ur uz ve vi vo wa wo xh yi yo za zh zu"
	out := make(map[string]struct{})
	for _, code := range strings.Fields(codes) {
		out[code] = struct{}{}
	}
	return out
}()

func (c AudioConfig) IsConfigured() bool {
	if c.Validate() != nil {
		return false
	}
	u, _ := url.Parse(c.BaseURL)
	host := strings.ToLower(u.Hostname())
	return (host != "openrouter.ai" && host != "api.openai.com") || c.APIKey != ""
}

func SameAudioOrigin(a, b string) bool {
	x, xe := url.Parse(a)
	y, ye := url.Parse(b)
	if xe != nil || ye != nil || x.Host == "" || y.Host == "" {
		return false
	}
	return strings.EqualFold(x.Scheme, y.Scheme) && strings.EqualFold(x.Hostname(), y.Hostname()) && audioPort(x) == audioPort(y)
}

func audioPort(u *url.URL) string {
	if u.Port() != "" {
		return u.Port()
	}
	if u.Scheme == "https" {
		return "443"
	}
	if u.Scheme == "http" {
		return "80"
	}
	return ""
}
