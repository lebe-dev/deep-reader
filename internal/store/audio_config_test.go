package store

import (
	"context"
	"path/filepath"
	"testing"

	"deep-reader/internal/config"
	"deep-reader/internal/model"
)

func TestAudioConfigSeedAndPatch(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "audio.db")
	seed := &config.Config{DatabasePath: path, AudioAPIBaseURL: "https://api.openai.com/v1", AudioAPIKey: "saved-key", AudioModel: "whisper-1", AudioLanguage: "en"}
	st, err := NewSQLite(ctx, seed)
	if err != nil {
		t.Fatal(err)
	}
	c, err := st.GetAudioConfig(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if c.APIKey != "saved-key" || c.Model != "whisper-1" || !c.IncludeTimestamps {
		t.Fatalf("bad seed: %+v", c)
	}
	modelName := "new-model"
	c, err = st.UpdateAudioConfig(ctx, model.AudioConfigPatch{Model: &modelName})
	if err != nil {
		t.Fatal(err)
	}
	if c.APIKey != "saved-key" || c.Model != modelName {
		t.Fatalf("partial patch lost key: %+v", c)
	}
	bad := "ftp://invalid"
	if _, err = st.UpdateAudioConfig(ctx, model.AudioConfigPatch{BaseURL: &bad}); err == nil {
		t.Fatal("invalid base accepted")
	}
	c, err = st.GetAudioConfig(ctx)
	if err != nil || c.BaseURL != "https://api.openai.com/v1" {
		t.Fatalf("invalid patch persisted: %+v %v", c, err)
	}
	if err = st.Close(); err != nil {
		t.Fatal(err)
	}
	seed.AudioAPIKey = "changed-env"
	seed.AudioModel = "changed-env"
	st, err = NewSQLite(ctx, seed)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = st.Close() }()
	c, err = st.GetAudioConfig(ctx)
	if err != nil || c.APIKey != "saved-key" || c.Model != modelName {
		t.Fatalf("restart overwrote config: %+v %v", c, err)
	}
	empty := ""
	c, err = st.UpdateAudioConfig(ctx, model.AudioConfigPatch{APIKey: &empty})
	if err != nil || c.APIKey != "" {
		t.Fatalf("key clear failed: %+v %v", c, err)
	}
}
