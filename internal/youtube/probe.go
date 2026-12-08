package youtube

import (
	"encoding/json"
	"fmt"
	"sort"
)

type Chapter struct {
	Start float64 `json:"start_time"`
	End   float64 `json:"end_time"`
	Title string  `json:"title"`
}

type Video struct {
	ID         string    `json:"id"`
	Title      string    `json:"title"`
	Author     string    `json:"uploader"`
	Channel    string    `json:"channel"`
	Duration   float64   `json:"duration"`
	IsLive     bool      `json:"is_live"`
	LiveStatus string    `json:"live_status"`
	Chapters   []Chapter `json:"chapters"`
}

func ParseProbe(data []byte, maxDuration int) (Video, error) {
	var v Video
	if err := json.Unmarshal(data, &v); err != nil {
		return v, fmt.Errorf("invalid YouTube metadata: %w", err)
	}
	if !videoID.MatchString(v.ID) {
		return v, ErrVideoUnavailable
	}
	if v.IsLive || v.LiveStatus == "is_live" || v.LiveStatus == "is_upcoming" {
		return v, ErrLiveStreamNotSupported
	}
	if maxDuration > 0 && v.Duration > float64(maxDuration) {
		return v, ErrAudioTooLong
	}
	if v.Author == "" {
		v.Author = v.Channel
	}
	sort.Slice(v.Chapters, func(i, j int) bool { return v.Chapters[i].Start < v.Chapters[j].Start })
	return v, nil
}
