package youtube

import (
	"context"

	"deep-reader/internal/ports"
)

type Router struct {
	Fallback ports.Extractor
	YouTube  *Extractor
}

var _ ports.Extractor = (*Router)(nil)

func NewRouter(fallback ports.Extractor, youtube *Extractor) *Router {
	return &Router{Fallback: fallback, YouTube: youtube}
}

func (r *Router) Extract(ctx context.Context, rawURL string) (*ports.ExtractResult, error) {
	if video, ok := ParseURL(rawURL); ok {
		return r.YouTube.Extract(ctx, video)
	}
	return r.Fallback.Extract(ctx, rawURL)
}
