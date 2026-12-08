package api

import (
	"context"
	"net/http"
	"strings"
	"testing"

	"deep-reader/internal/model"
)

type recordingAudioTester struct{ config model.AudioConfig }

func (t *recordingAudioTester) TestConnection(_ context.Context, c model.AudioConfig) model.AudioTestResult {
	t.config = c
	return model.AudioTestResult{Status: "ok"}
}

func TestAudioConfigSessionAndKeyHandling(t *testing.T) {
	st := &fakeStore{audioConfig: model.AudioConfig{BaseURL: "https://api.openai.com/v1", Model: "whisper-1", APIKey: "secret-1234", Language: "en"}}
	tester := &recordingAudioTester{}
	s := newTestServerCfg(t, st, &fakeIngestor{}, nil, WithAudioTester(tester))
	resp := doReq(t, s, http.MethodGet, "/api/audio-config", nil, testToken)
	if resp.StatusCode != 200 {
		t.Fatal(resp.StatusCode)
	}
	view := decode[model.AudioConfigView](t, resp)
	if view.KeyPreview != "••••1234" || !view.HasKey {
		t.Fatalf("view: %+v", view)
	}
	resp = doReq(t, s, http.MethodPatch, "/api/audio-config", map[string]any{"model": "new-model"}, testToken)
	if resp.StatusCode != 200 || st.audioConfig.APIKey != "secret-1234" {
		t.Fatalf("patch status %d key %q", resp.StatusCode, st.audioConfig.APIKey)
	}
	_ = resp.Body.Close()
	resp = doReq(t, s, http.MethodPatch, "/api/audio-config", map[string]any{"base_url": "ftp://bad"}, testToken)
	if resp.StatusCode != 400 || st.audioConfig.BaseURL != "https://api.openai.com/v1" {
		t.Fatalf("invalid patch %d %+v", resp.StatusCode, st.audioConfig)
	}
	_ = resp.Body.Close()
	resp = doReq(t, s, http.MethodPost, "/api/audio-config/test", map[string]any{"base_url": "https://api.openai.com/v2", "model": "new-model"}, testToken)
	if resp.StatusCode != 200 || tester.config.APIKey != "secret-1234" {
		t.Fatalf("same origin %d key %q", resp.StatusCode, tester.config.APIKey)
	}
	_ = resp.Body.Close()
	resp = doReq(t, s, http.MethodPost, "/api/audio-config/test", map[string]any{"base_url": "https://other.example/v1", "model": "new-model"}, testToken)
	if resp.StatusCode != 200 || tester.config.APIKey != "" {
		t.Fatalf("cross origin %d key %q", resp.StatusCode, tester.config.APIKey)
	}
	_ = resp.Body.Close()
	for _, method := range []string{http.MethodGet, http.MethodPatch, http.MethodPost} {
		path := "/api/audio-config"
		if method == http.MethodPost {
			path += "/test"
		}
		resp = doReq(t, s, method, path, nil, "dr_fake_api_token")
		if resp.StatusCode != 401 {
			t.Errorf("%s %s: %d", method, path, resp.StatusCode)
		}
		_ = resp.Body.Close()
	}
	resp = doReq(t, s, http.MethodGet, "/api/config", nil, testToken)
	body := decode[model.ConfigResponse](t, resp)
	if !body.ServerInfo.AudioConfigured {
		t.Fatal("server info not configured")
	}
	if strings.Contains(string(body.ServerInfo.BotWallSignaturesDefault), "secret-1234") {
		t.Fatal("key leaked")
	}
}
