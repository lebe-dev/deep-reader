package model

import "testing"

func TestAudioConfigValidationAndView(t *testing.T) {
	c := AudioConfig{BaseURL: DefaultAudioBaseURL, Model: DefaultAudioModel, Language: "en", APIKey: "secret1234"}
	if err := c.Validate(); err != nil {
		t.Fatal(err)
	}
	if !c.IsConfigured() {
		t.Fatal("hosted provider with key should be configured")
	}
	v := c.View(true, false)
	if v.KeyPreview != "••••1234" || !v.HasKey || !v.YtDlpAvailable || v.FFmpegAvailable {
		t.Fatalf("unexpected view: %+v", v)
	}
	c.APIKey = ""
	if c.IsConfigured() {
		t.Fatal("hosted provider without key is not configured")
	}
	c.BaseURL = "http://localhost:5000/v1"
	if !c.IsConfigured() {
		t.Fatal("self-hosted provider should work without key")
	}
	for _, language := range []string{"eng", "zz9", "EN", ""} {
		c.Language = language
		if c.Validate() == nil {
			t.Errorf("accepted language %q", language)
		}
	}
	c.Language = "auto"
	for _, base := range []string{"", "ftp://example.com", "https://user:pass@example.com"} {
		c.BaseURL = base
		if c.Validate() == nil {
			t.Errorf("accepted base URL %q", base)
		}
	}
}

func TestSameAudioOrigin(t *testing.T) {
	if !SameAudioOrigin("https://api.example/v1", "https://api.example:443/other") {
		t.Fatal("default and explicit port must match")
	}
	for _, other := range []string{"http://api.example/v1", "https://other.example/v1", "https://api.example:8443/v1"} {
		if SameAudioOrigin("https://api.example/v1", other) {
			t.Errorf("matched %s", other)
		}
	}
}
