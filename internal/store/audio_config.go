package store

import (
	"context"
	"fmt"
	"strings"

	"deep-reader/internal/config"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

var _ ports.Store = (*SQLite)(nil)
var _ ports.AudioConfigResolver = (*SQLite)(nil)

func (s *SQLite) GetAudioConfig(ctx context.Context) (model.AudioConfig, error) {
	return scanAudioConfig(s.db.QueryRowContext(ctx, `SELECT base_url, model, outline_model, api_key, language, include_timestamps, updated_at FROM audio_config WHERE id = 1`))
}

func scanAudioConfig(row rowScanner) (model.AudioConfig, error) {
	var c model.AudioConfig
	var timestamps int
	var updated string
	if err := row.Scan(&c.BaseURL, &c.Model, &c.OutlineModel, &c.APIKey, &c.Language, &timestamps, &updated); err != nil {
		return c, err
	}
	c.IncludeTimestamps = timestamps != 0
	var err error
	c.UpdatedAt, err = parseTime(updated)
	return c, err
}

func (s *SQLite) UpdateAudioConfig(ctx context.Context, patch model.AudioConfigPatch) (model.AudioConfig, error) {
	s.wmu.Lock()
	defer s.wmu.Unlock()
	cur, err := scanAudioConfig(s.write.QueryRowContext(ctx, `SELECT base_url, model, outline_model, api_key, language, include_timestamps, updated_at FROM audio_config WHERE id = 1`))
	if err != nil {
		return cur, err
	}
	if patch.BaseURL != nil {
		cur.BaseURL = strings.TrimSpace(*patch.BaseURL)
	}
	if patch.Model != nil {
		cur.Model = strings.TrimSpace(*patch.Model)
	}
	if patch.OutlineModel != nil {
		cur.OutlineModel = strings.TrimSpace(*patch.OutlineModel)
	}
	if patch.APIKey != nil {
		cur.APIKey = *patch.APIKey
	}
	if patch.Language != nil {
		cur.Language = strings.TrimSpace(*patch.Language)
	}
	if patch.IncludeTimestamps != nil {
		cur.IncludeTimestamps = *patch.IncludeTimestamps
	}
	if err := cur.Validate(); err != nil {
		return model.AudioConfig{}, err
	}
	cur.UpdatedAt = now()
	_, err = s.write.ExecContext(ctx, `UPDATE audio_config SET base_url=?, model=?, outline_model=?, api_key=?, language=?, include_timestamps=?, updated_at=? WHERE id=1`, cur.BaseURL, cur.Model, cur.OutlineModel, cur.APIKey, cur.Language, cur.IncludeTimestamps, fmtTime(cur.UpdatedAt))
	if err != nil {
		return model.AudioConfig{}, fmt.Errorf("store: update audio config: %w", err)
	}
	return cur, nil
}

func (s *SQLite) seedAudioConfig(ctx context.Context, cfg *config.Config) error {
	c := model.AudioConfig{BaseURL: model.DefaultAudioBaseURL, Model: model.DefaultAudioModel, Language: model.DefaultAudioLanguage, IncludeTimestamps: true, UpdatedAt: now()}
	if cfg.AudioAPIBaseURL != "" {
		c.BaseURL = cfg.AudioAPIBaseURL
	}
	if cfg.AudioModel != "" {
		c.Model = cfg.AudioModel
	}
	if cfg.AudioLanguage != "" {
		c.Language = cfg.AudioLanguage
	}
	c.APIKey = cfg.AudioAPIKey
	c.OutlineModel = cfg.AudioOutlineModel
	if err := c.Validate(); err != nil {
		return fmt.Errorf("store: audio config seed: %w", err)
	}
	_, err := s.write.ExecContext(ctx, `INSERT OR IGNORE INTO audio_config (id, base_url, model, outline_model, api_key, language, include_timestamps, updated_at) VALUES (1, ?, ?, ?, ?, ?, ?, ?)`, c.BaseURL, c.Model, c.OutlineModel, c.APIKey, c.Language, c.IncludeTimestamps, fmtTime(c.UpdatedAt))
	return err
}
