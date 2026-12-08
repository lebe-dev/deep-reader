package youtube

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"

	"deep-reader/internal/config"
)

type Chunk struct {
	Path             string
	Offset, Duration float64
}

type MediaRunner interface {
	Available() bool
	Probe(context.Context, string) ([]byte, error)
	Download(context.Context, string, string) (string, error)
	Prepare(context.Context, string, string) ([]Chunk, error)
}

type ExecMediaRunner struct{ Config *config.Config }

func (r *ExecMediaRunner) ytPath() string {
	if r.Config.YtDlpPath != "" {
		return r.Config.YtDlpPath
	}
	return "yt-dlp"
}
func (r *ExecMediaRunner) ffPath() string {
	if r.Config.FFmpegPath != "" {
		return r.Config.FFmpegPath
	}
	return "ffmpeg"
}
func (r *ExecMediaRunner) Available() bool {
	_, a := exec.LookPath(r.ytPath())
	_, b := exec.LookPath(r.ffPath())
	return a == nil && b == nil
}
func YtDlpAvailable(cfg *config.Config) bool {
	p := cfg.YtDlpPath
	if p == "" {
		p = "yt-dlp"
	}
	_, err := exec.LookPath(p)
	return err == nil
}
func FFmpegAvailable(cfg *config.Config) bool {
	p := cfg.FFmpegPath
	if p == "" {
		p = "ffmpeg"
	}
	_, err := exec.LookPath(p)
	return err == nil
}

func (r *ExecMediaRunner) ytArgs(args ...string) []string {
	out := []string{"--no-playlist", "--no-warnings"}
	if r.Config.YtDlpCookiesFile != "" {
		out = append(out, "--cookies", r.Config.YtDlpCookiesFile)
	}
	if r.Config.YtDlpProxy != "" {
		out = append(out, "--proxy", r.Config.YtDlpProxy)
	}
	return append(out, args...)
}

type tailWriter struct {
	data []byte
	max  int
}

func (w *tailWriter) Write(p []byte) (int, error) {
	n := len(p)
	w.data = append(w.data, p...)
	if len(w.data) > w.max {
		w.data = w.data[len(w.data)-w.max:]
	}
	return n, nil
}
func (r *ExecMediaRunner) run(ctx context.Context, timeout time.Duration, path string, args ...string) ([]byte, error) {
	ctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	cmd := exec.CommandContext(ctx, path, args...)
	var out bytes.Buffer
	stderr := &tailWriter{max: 2048}
	cmd.Stdout = &out
	cmd.Stderr = stderr
	if err := cmd.Run(); err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, fmt.Errorf("%s failed: %w", filepath.Base(path), err)
	}
	return out.Bytes(), nil
}

func (r *ExecMediaRunner) Probe(ctx context.Context, url string) ([]byte, error) {
	return r.run(ctx, time.Minute, r.ytPath(), r.ytArgs("--dump-single-json", "--skip-download", url)...)
}

func (r *ExecMediaRunner) Download(ctx context.Context, url, dir string) (string, error) {
	target := filepath.Join(dir, "source.%(ext)s")
	_, err := r.run(ctx, 15*time.Minute, r.ytPath(), r.ytArgs("-f", "bestaudio/best", "-o", target, url)...)
	if err != nil {
		return "", fmt.Errorf("%w: %v", ErrDownloadFailed, err)
	}
	matches, err := filepath.Glob(filepath.Join(dir, "source.*"))
	if err != nil || len(matches) == 0 {
		return "", ErrDownloadFailed
	}
	return matches[0], nil
}

func (r *ExecMediaRunner) Prepare(ctx context.Context, source, dir string) ([]Chunk, error) {
	pattern := filepath.Join(dir, "chunk-%03d.mp3")
	_, err := r.run(ctx, 10*time.Minute, r.ffPath(), "-nostdin", "-y", "-i", source, "-vn", "-ac", "1", "-ar", "16000", "-b:a", "32k", "-f", "segment", "-segment_time", "1200", "-reset_timestamps", "1", pattern)
	if err != nil {
		return nil, fmt.Errorf("%w: %v", ErrTranscodeFailed, err)
	}
	paths, err := filepath.Glob(filepath.Join(dir, "chunk-*.mp3"))
	if err != nil || len(paths) == 0 {
		return nil, ErrTranscodeFailed
	}
	sort.Strings(paths)
	chunks := make([]Chunk, 0, len(paths))
	offset := 0.0
	probePath := filepath.Join(filepath.Dir(r.ffPath()), "ffprobe")
	if !strings.ContainsRune(r.ffPath(), os.PathSeparator) {
		probePath = "ffprobe"
	}
	for _, p := range paths {
		data, e := r.run(ctx, 30*time.Second, probePath, "-v", "error", "-show_entries", "format=duration", "-of", "default=noprint_wrappers=1:nokey=1", p)
		duration := 1200.0
		if e == nil {
			if parsed, pe := strconv.ParseFloat(strings.TrimSpace(string(data)), 64); pe == nil && parsed > 0 {
				duration = parsed
			}
		}
		chunks = append(chunks, Chunk{Path: p, Offset: offset, Duration: duration})
		offset += duration
	}
	return chunks, nil
}

var _ io.Writer = (*tailWriter)(nil)
