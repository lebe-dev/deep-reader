package youtube

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"deep-reader/internal/config"
)

func TestExecRunnerArgumentsAndCancellation(t *testing.T) {
	dir := t.TempDir()
	log := filepath.Join(dir, "args.txt")
	script := filepath.Join(dir, "yt-dlp")
	content := "#!/bin/sh\nprintf '%s\\n' \"$@\" > \"" + log + "\"\nprintf '{\"id\":\"dQw4w9WgXcQ\"}'\n"
	if err := os.WriteFile(script, []byte(content), 0700); err != nil {
		t.Fatal(err)
	}
	ffmpeg := filepath.Join(dir, "ffmpeg")
	if err := os.WriteFile(ffmpeg, []byte("#!/bin/sh\nexit 0\n"), 0700); err != nil {
		t.Fatal(err)
	}
	r := &ExecMediaRunner{Config: &config.Config{YtDlpPath: script, FFmpegPath: ffmpeg, YtDlpCookiesFile: "/private/cookies.txt", YtDlpProxy: "http://proxy.example"}}
	if !r.Available() {
		t.Fatal("stub binaries unavailable")
	}
	if _, err := r.Probe(context.Background(), "https://youtu.be/dQw4w9WgXcQ"); err != nil {
		t.Fatal(err)
	}
	args, err := os.ReadFile(log)
	if err != nil {
		t.Fatal(err)
	}
	for _, value := range []string{"--cookies\n/private/cookies.txt", "--proxy\nhttp://proxy.example", "--dump-single-json", "--skip-download"} {
		if !strings.Contains(string(args), value) {
			t.Fatalf("missing %q in %q", value, args)
		}
	}
	content = "#!/bin/sh\nexec sleep 10\n"
	if err := os.WriteFile(script, []byte(content), 0700); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	start := time.Now()
	go func() { time.Sleep(50 * time.Millisecond); cancel() }()
	_, err = r.Probe(ctx, "https://youtu.be/dQw4w9WgXcQ")
	if !errors.Is(err, context.Canceled) || time.Since(start) > 3*time.Second {
		t.Fatalf("cancellation err=%v duration=%s", err, time.Since(start))
	}
}

func TestExecRunnerPrepareChunks(t *testing.T) {
	dir := t.TempDir()
	ffmpeg := filepath.Join(dir, "ffmpeg")
	log := filepath.Join(dir, "ffmpeg-args.txt")
	script := "#!/bin/sh\nprintf '%s\\n' \"$@\" > \"" + log + "\"\nfor value in \"$@\"; do last=\"$value\"; done\noutdir=${last%/*}\ntouch \"$outdir/chunk-000.mp3\" \"$outdir/chunk-001.mp3\" \"$outdir/chunk-002.mp3\"\n"
	if err := os.WriteFile(ffmpeg, []byte(script), 0700); err != nil {
		t.Fatal(err)
	}
	ffprobe := filepath.Join(dir, "ffprobe")
	if err := os.WriteFile(ffprobe, []byte("#!/bin/sh\necho 1200\n"), 0700); err != nil {
		t.Fatal(err)
	}
	r := &ExecMediaRunner{Config: &config.Config{FFmpegPath: ffmpeg}}
	chunks, err := r.Prepare(context.Background(), filepath.Join(dir, "source.mp3"), dir)
	if err != nil || len(chunks) != 3 || chunks[2].Offset != 2400 {
		t.Fatalf("chunks=%+v err=%v", chunks, err)
	}
	args, err := os.ReadFile(log)
	if err != nil {
		t.Fatal(err)
	}
	for _, value := range []string{"-ac\n1", "-ar\n16000", "-b:a\n32k", "-segment_time\n1200"} {
		if !strings.Contains(string(args), value) {
			t.Fatalf("missing %q in %q", value, args)
		}
	}
}
