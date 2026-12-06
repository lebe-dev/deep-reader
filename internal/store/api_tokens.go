package store

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"time"

	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

const (
	apiTokenColumns     = "id, name, public_id, prefix, salt, token_hash, scope, created_at, updated_at, last_used_at"
	apiTokenViewColumns = "id, name, prefix, scope, created_at, updated_at, last_used_at"
)

// CreateAPIToken persists a new personal API token. A UNIQUE violation on
// public_id is mapped to [ports.ErrDuplicate].
func (s *SQLite) CreateAPIToken(ctx context.Context, token model.APIToken) error {
	s.wmu.Lock()
	defer s.wmu.Unlock()

	if token.ID == "" {
		token.ID = newID()
	}
	t := now()
	if token.CreatedAt.IsZero() {
		token.CreatedAt = t
	}
	if token.UpdatedAt.IsZero() {
		token.UpdatedAt = token.CreatedAt
	}

	var lastUsed any
	if token.LastUsedAt != nil {
		lastUsed = fmtTime(*token.LastUsedAt)
	}

	const q = `INSERT INTO api_tokens (` + apiTokenColumns + `) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
	if _, err := s.write.ExecContext(ctx, q,
		token.ID,
		token.Name,
		token.PublicID,
		token.Prefix,
		token.Salt,
		token.TokenHash,
		string(token.Scope),
		fmtTime(token.CreatedAt),
		fmtTime(token.UpdatedAt),
		lastUsed,
	); err != nil {
		if isSQLiteUnique(err) {
			return ports.ErrDuplicate
		}
		return fmt.Errorf("store: CreateAPIToken: %w", err)
	}
	return nil
}

// ListAPITokens returns all API tokens as client-safe views, newest first.
func (s *SQLite) ListAPITokens(ctx context.Context) ([]model.APITokenView, error) {
	const q = `SELECT ` + apiTokenViewColumns + ` FROM api_tokens ORDER BY created_at DESC, id DESC`
	rows, err := s.db.QueryContext(ctx, q)
	if err != nil {
		return nil, fmt.Errorf("store: ListAPITokens: %w", err)
	}
	defer func() { _ = rows.Close() }()

	out := make([]model.APITokenView, 0)
	for rows.Next() {
		v, err := scanAPITokenView(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, v)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("store: ListAPITokens: %w", err)
	}
	return out, nil
}

// GetAPITokenByPublicID looks up a token by its public identifier, or returns
// [ports.ErrNotFound].
func (s *SQLite) GetAPITokenByPublicID(ctx context.Context, publicID string) (*model.APIToken, error) {
	const q = `SELECT ` + apiTokenColumns + ` FROM api_tokens WHERE public_id = ?`
	tok, err := scanAPIToken(s.db.QueryRowContext(ctx, q, publicID))
	if err != nil {
		return nil, err
	}
	return &tok, nil
}

// UpdateAPIToken applies non-nil name/scope updates and sets updated_at,
// returning the updated view or [ports.ErrNotFound].
func (s *SQLite) UpdateAPIToken(ctx context.Context, id string, name *string, scope *model.APITokenScope, updatedAt time.Time) (*model.APITokenView, error) {
	s.wmu.Lock()
	defer s.wmu.Unlock()

	const selQ = `SELECT ` + apiTokenViewColumns + ` FROM api_tokens WHERE id = ?`
	v, err := scanAPITokenView(s.write.QueryRowContext(ctx, selQ, id))
	if err != nil {
		return nil, err
	}

	if name != nil {
		v.Name = *name
	}
	if scope != nil {
		v.Scope = *scope
	}
	if updatedAt.IsZero() {
		updatedAt = now()
	} else {
		updatedAt = updatedAt.UTC().Truncate(time.Second)
	}
	v.UpdatedAt = updatedAt

	const updQ = `UPDATE api_tokens SET name = ?, scope = ?, updated_at = ? WHERE id = ?`
	if _, err := s.write.ExecContext(ctx, updQ, v.Name, string(v.Scope), fmtTime(v.UpdatedAt), id); err != nil {
		return nil, fmt.Errorf("store: UpdateAPIToken: %w", err)
	}
	return &v, nil
}

// DeleteAPIToken removes an API token by id, returning [ports.ErrNotFound] when
// no row matched.
func (s *SQLite) DeleteAPIToken(ctx context.Context, id string) error {
	s.wmu.Lock()
	defer s.wmu.Unlock()

	res, err := s.write.ExecContext(ctx, `DELETE FROM api_tokens WHERE id = ?`, id)
	if err != nil {
		return fmt.Errorf("store: DeleteAPIToken: %w", err)
	}
	return requireAffected(res, "DeleteAPIToken")
}

// TouchAPITokenLastUsed stamps last_used_at with t if it is NULL or at least
// one minute older than t. Throttled updates are a no-op and return nil.
func (s *SQLite) TouchAPITokenLastUsed(ctx context.Context, id string, t time.Time) error {
	s.wmu.Lock()
	defer s.wmu.Unlock()

	cutoff := fmtTime(t.Add(-time.Minute))
	const q = `UPDATE api_tokens
	           SET last_used_at = ?
	           WHERE id = ? AND (last_used_at IS NULL OR last_used_at <= ?)`
	if _, err := s.write.ExecContext(ctx, q, fmtTime(t), id, cutoff); err != nil {
		return fmt.Errorf("store: TouchAPITokenLastUsed: %w", err)
	}
	return nil
}

func scanAPIToken(sc rowScanner) (model.APIToken, error) {
	var (
		tok          model.APIToken
		scopeStr     string
		createdAtStr string
		updatedAtStr string
		lastUsedStr  sql.NullString
	)
	if err := sc.Scan(
		&tok.ID,
		&tok.Name,
		&tok.PublicID,
		&tok.Prefix,
		&tok.Salt,
		&tok.TokenHash,
		&scopeStr,
		&createdAtStr,
		&updatedAtStr,
		&lastUsedStr,
	); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return model.APIToken{}, ports.ErrNotFound
		}
		return model.APIToken{}, fmt.Errorf("store: scan api token: %w", err)
	}
	tok.Scope = model.APITokenScope(scopeStr)

	var err error
	if tok.CreatedAt, err = parseTime(createdAtStr); err != nil {
		return model.APIToken{}, err
	}
	if tok.UpdatedAt, err = parseTime(updatedAtStr); err != nil {
		return model.APIToken{}, err
	}
	if lastUsedStr.Valid {
		lu, err := parseTime(lastUsedStr.String)
		if err != nil {
			return model.APIToken{}, err
		}
		tok.LastUsedAt = &lu
	}
	return tok, nil
}

func scanAPITokenView(sc rowScanner) (model.APITokenView, error) {
	var (
		v            model.APITokenView
		scopeStr     string
		createdAtStr string
		updatedAtStr string
		lastUsedStr  sql.NullString
	)
	if err := sc.Scan(
		&v.ID,
		&v.Name,
		&v.Prefix,
		&scopeStr,
		&createdAtStr,
		&updatedAtStr,
		&lastUsedStr,
	); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return model.APITokenView{}, ports.ErrNotFound
		}
		return model.APITokenView{}, fmt.Errorf("store: scan api token view: %w", err)
	}
	v.Scope = model.APITokenScope(scopeStr)

	var err error
	if v.CreatedAt, err = parseTime(createdAtStr); err != nil {
		return model.APITokenView{}, err
	}
	if v.UpdatedAt, err = parseTime(updatedAtStr); err != nil {
		return model.APITokenView{}, err
	}
	if lastUsedStr.Valid {
		lu, err := parseTime(lastUsedStr.String)
		if err != nil {
			return model.APITokenView{}, err
		}
		v.LastUsedAt = &lu
	}
	return v, nil
}
