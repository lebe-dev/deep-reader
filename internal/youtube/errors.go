package youtube

import "errors"

var (
	ErrAudioNotConfigured     = errors.New("audio transcription is not configured; open Audio settings")
	ErrVideoUnavailable       = errors.New("YouTube video is unavailable")
	ErrLiveStreamNotSupported = errors.New("active livestreams are not supported")
	ErrAudioTooLong           = errors.New("video exceeds the configured duration limit")
	ErrExtractorUnavailable   = errors.New("YouTube extraction requires yt-dlp and ffmpeg")
	ErrDownloadFailed         = errors.New("could not download YouTube audio")
	ErrTranscodeFailed        = errors.New("could not prepare YouTube audio")
	ErrUnauthorized           = errors.New("audio provider rejected the API key")
	ErrModelNotFound          = errors.New("audio transcription model was not found")
	ErrPayloadTooLarge        = errors.New("audio chunk is too large for this provider")
)

type TransientError struct{ Err error }

func (e TransientError) Error() string   { return e.Err.Error() }
func (e TransientError) Unwrap() error   { return e.Err }
func (e TransientError) Retryable() bool { return true }
