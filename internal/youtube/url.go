package youtube

import (
	"net/url"
	"regexp"
	"strings"
)

var videoID = regexp.MustCompile(`^[A-Za-z0-9_-]{11}$`)

type VideoURL struct{ ID, Canonical string }

func ParseURL(raw string) (VideoURL, bool) {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.User != nil || u.Port() != "" {
		return VideoURL{}, false
	}
	host := strings.ToLower(u.Hostname())
	path := strings.Trim(u.EscapedPath(), "/")
	var id string
	switch host {
	case "youtu.be":
		if !strings.Contains(path, "/") {
			id = path
		}
	case "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com":
		parts := strings.Split(path, "/")
		if path == "watch" {
			id = u.Query().Get("v")
		} else if len(parts) == 2 {
			switch parts[0] {
			case "shorts", "live", "embed", "v", "e":
				id = parts[1]
			}
		}
	}
	if !videoID.MatchString(id) {
		return VideoURL{}, false
	}
	return VideoURL{ID: id, Canonical: "https://www.youtube.com/watch?v=" + id}, true
}
