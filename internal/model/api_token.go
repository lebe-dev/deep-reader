package model

import "time"

// APITokenScope defines the access level granted to a personal API token.
type APITokenScope string

const (
	// APITokenScopeRead allows read-only API access.
	APITokenScopeRead APITokenScope = "read"
	// APITokenScopeWrite allows read and write API access.
	APITokenScopeWrite APITokenScope = "write"
)

// Valid reports whether s is a supported API token scope.
func (s APITokenScope) Valid() bool {
	return s == APITokenScopeRead || s == APITokenScopeWrite
}

// APIToken is the full persistent record for a personal API token.
type APIToken struct {
	ID         string        `json:"id"`
	Name       string        `json:"name"`
	PublicID   string        `json:"public_id"`
	Prefix     string        `json:"prefix"`
	Salt       string        `json:"-"`
	TokenHash  string        `json:"-"`
	Scope      APITokenScope `json:"scope"`
	CreatedAt  time.Time     `json:"created_at"`
	UpdatedAt  time.Time     `json:"updated_at"`
	LastUsedAt *time.Time    `json:"last_used_at"`
}

// View returns the client-safe projection of the token without secret material.
func (t APIToken) View() APITokenView {
	return APITokenView{
		ID:         t.ID,
		Name:       t.Name,
		Prefix:     t.Prefix,
		Scope:      t.Scope,
		CreatedAt:  t.CreatedAt,
		UpdatedAt:  t.UpdatedAt,
		LastUsedAt: t.LastUsedAt,
	}
}

// APITokenView is the client-facing projection of an API token.
type APITokenView struct {
	ID         string        `json:"id"`
	Name       string        `json:"name"`
	Prefix     string        `json:"prefix"`
	Scope      APITokenScope `json:"scope"`
	CreatedAt  time.Time     `json:"created_at"`
	UpdatedAt  time.Time     `json:"updated_at"`
	LastUsedAt *time.Time    `json:"last_used_at"`
}

// CreateAPITokenRequest is the request payload for creating an API token.
type CreateAPITokenRequest struct {
	Name  string        `json:"name"`
	Scope APITokenScope `json:"scope"`
}

// CreateAPITokenResponse is the response payload returned once when an API token is created.
type CreateAPITokenResponse struct {
	Token string       `json:"token"`
	Item  APITokenView `json:"item"`
}

// UpdateAPITokenRequest is the partial update payload for an API token.
type UpdateAPITokenRequest struct {
	Name  *string        `json:"name,omitempty"`
	Scope *APITokenScope `json:"scope,omitempty"`
}
