package youtube

import (
	"context"
	"errors"
	"fmt"
	"os"

	"deep-reader/internal/config"
	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

type Extractor struct {
	Config      *config.Config
	Resolver    ports.AudioConfigResolver
	Runner      MediaRunner
	Transcriber *TranscriptionClient
	Outliner    *Outliner
	semaphore   chan struct{}
}

func NewExtractor(cfg *config.Config, resolver ports.AudioConfigResolver, runner MediaRunner, transcriber *TranscriptionClient, outliner *Outliner) *Extractor {
	return &Extractor{Config: cfg, Resolver: resolver, Runner: runner, Transcriber: transcriber, Outliner: outliner, semaphore: make(chan struct{}, 1)}
}

func (e *Extractor) Extract(ctx context.Context, video VideoURL) (*ports.ExtractResult, error) {
	select {
	case e.semaphore <- struct{}{}:
		defer func() { <-e.semaphore }()
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	cfg, err := e.Resolver.GetAudioConfig(ctx)
	if err != nil {
		return nil, err
	}
	if !cfg.IsConfigured() {
		return nil, ErrAudioNotConfigured
	}
	if !e.Runner.Available() {
		return nil, ErrExtractorUnavailable
	}
	dir, err := os.MkdirTemp("", "deep-reader-yt-*")
	if err != nil {
		return nil, err
	}
	defer func() { _ = os.RemoveAll(dir) }()
	ports.ReportProgress(ctx, "Checking video")
	meta, err := e.Runner.Probe(ctx, video.Canonical)
	if err != nil {
		return nil, fmt.Errorf("%w: metadata probe failed", ErrVideoUnavailable)
	}
	maxDuration := e.Config.YtDlpMaxDurationSec
	if maxDuration <= 0 {
		maxDuration = 14400
	}
	v, err := ParseProbe(meta, maxDuration)
	if err != nil {
		return nil, err
	}
	if v.ID != video.ID {
		return nil, ErrVideoUnavailable
	}
	ports.ReportProgress(ctx, "Downloading audio")
	source, err := e.Runner.Download(ctx, video.Canonical, dir)
	if err != nil {
		return nil, err
	}
	ports.ReportProgress(ctx, "Preparing audio")
	chunks, err := e.Runner.Prepare(ctx, source, dir)
	if err != nil {
		return nil, err
	}
	if len(chunks) == 0 {
		return nil, ErrTranscodeFailed
	}
	// Sequential requests preserve context from the previous audio chunk.
	var segments []Segment
	prompt := ""
	for i, chunk := range chunks {
		ports.ReportProgress(ctx, fmt.Sprintf("Transcribing (%d/%d)", i+1, len(chunks)))
		part, err := e.Transcriber.TranscribeWithPrompt(ctx, cfg, []Chunk{chunk}, prompt)
		if err != nil {
			return nil, err
		}
		segments = append(segments, part...)
		for _, s := range part {
			prompt += s.Text + " "
		}
		if len(prompt) > 300 {
			prompt = prompt[len(prompt)-300:]
		}
	}
	chapters := v.Chapters
	if len(chapters) < 2 && e.Outliner != nil {
		chapters = e.Outliner.Outline(ctx, cfg, segments)
	}
	ports.ReportProgress(ctx, "Formatting transcript")
	transcript := Format(video.ID, segments, chapters, cfg.IncludeTimestamps)
	if transcript == "" {
		return nil, errors.New("audio provider returned an empty transcript")
	}
	return &ports.ExtractResult{CanonicalURL: video.Canonical, Title: v.Title, Author: v.Author, Domain: "youtube.com", Lang: cfg.Language, Text: transcript, SourceType: model.SourceTypeAudio, ContentFormat: model.ContentFormatMarkdown}, nil
}
