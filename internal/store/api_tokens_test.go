package store_test

import (
	"context"
	"errors"
	"testing"
	"time"

	"deep-reader/internal/model"
	"deep-reader/internal/ports"
)

func sampleAPIToken(id, publicID, name string, scope model.APITokenScope, ts time.Time) model.APIToken {
	return model.APIToken{
		ID:        id,
		Name:      name,
		PublicID:  publicID,
		Prefix:    "dr_tok_" + publicID,
		Salt:      "salt-" + publicID,
		TokenHash: "hash-" + publicID,
		Scope:     scope,
		CreatedAt: ts,
		UpdatedAt: ts,
	}
}

func TestAPITokenScope_Valid(t *testing.T) {
	if !model.APITokenScopeRead.Valid() {
		t.Error("read scope should be valid")
	}
	if !model.APITokenScopeWrite.Valid() {
		t.Error("write scope should be valid")
	}
	if model.APITokenScope("admin").Valid() {
		t.Error("admin scope should be invalid")
	}
	if model.APITokenScope("").Valid() {
		t.Error("empty scope should be invalid")
	}
}

func TestAPITokens_EmptyListIsNotNil(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	list, err := s.ListAPITokens(ctx)
	if err != nil {
		t.Fatalf("ListAPITokens: %v", err)
	}
	if list == nil || len(list) != 0 {
		t.Fatalf("got %#v, want non-nil empty slice", list)
	}
}

func TestAPITokens_CRUD(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	t1 := time.Date(2026, 12, 1, 10, 0, 0, 0, time.UTC)
	t2 := t1.Add(10 * time.Second)
	t3 := t2.Add(30 * time.Second)

	tok1 := sampleAPIToken("01ARZ3NDEKTSV4RRFFQ69G5FA1", "pub1", "Reader CLI", model.APITokenScopeRead, t1)
	tok2 := sampleAPIToken("01ARZ3NDEKTSV4RRFFQ69G5FA2", "pub2", "Extension", model.APITokenScopeWrite, t2)

	if err := s.CreateAPIToken(ctx, tok1); err != nil {
		t.Fatalf("CreateAPIToken(1): %v", err)
	}
	if err := s.CreateAPIToken(ctx, tok2); err != nil {
		t.Fatalf("CreateAPIToken(2): %v", err)
	}

	got, err := s.GetAPITokenByPublicID(ctx, "pub1")
	if err != nil {
		t.Fatalf("GetAPITokenByPublicID: %v", err)
	}
	if got.ID != tok1.ID || got.Name != tok1.Name || got.PublicID != tok1.PublicID ||
		got.Prefix != tok1.Prefix || got.Salt != tok1.Salt || got.TokenHash != tok1.TokenHash ||
		got.Scope != model.APITokenScopeRead || !got.CreatedAt.Equal(t1) || !got.UpdatedAt.Equal(t1) ||
		got.LastUsedAt != nil {
		t.Fatalf("GetAPITokenByPublicID mismatch: %+v", got)
	}

	list, err := s.ListAPITokens(ctx)
	if err != nil {
		t.Fatalf("ListAPITokens: %v", err)
	}
	if len(list) != 2 {
		t.Fatalf("len(list) = %d, want 2", len(list))
	}
	// Newest first.
	if list[0].ID != tok2.ID || list[1].ID != tok1.ID {
		t.Fatalf("unexpected order: %+v", list)
	}

	// Update name only.
	newName := "Reader CLI v2"
	upd, err := s.UpdateAPIToken(ctx, tok1.ID, &newName, nil, t3)
	if err != nil {
		t.Fatalf("UpdateAPIToken(name): %v", err)
	}
	if upd.Name != newName || upd.Scope != model.APITokenScopeRead || !upd.UpdatedAt.Equal(t3) {
		t.Fatalf("UpdateAPIToken(name) mismatch: %+v", upd)
	}

	// Update scope only.
	newScope := model.APITokenScopeWrite
	t4 := t3.Add(5 * time.Second)
	upd, err = s.UpdateAPIToken(ctx, tok1.ID, nil, &newScope, t4)
	if err != nil {
		t.Fatalf("UpdateAPIToken(scope): %v", err)
	}
	if upd.Name != newName || upd.Scope != model.APITokenScopeWrite || !upd.UpdatedAt.Equal(t4) {
		t.Fatalf("UpdateAPIToken(scope) mismatch: %+v", upd)
	}

	// Delete token.
	if err := s.DeleteAPIToken(ctx, tok1.ID); err != nil {
		t.Fatalf("DeleteAPIToken: %v", err)
	}
	if _, err := s.GetAPITokenByPublicID(ctx, "pub1"); !errors.Is(err, ports.ErrNotFound) {
		t.Fatalf("GetAPITokenByPublicID after delete = %v, want ErrNotFound", err)
	}
}

func TestAPITokens_UniquePublicID(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()
	ts := time.Date(2026, 12, 1, 10, 0, 0, 0, time.UTC)

	tok1 := sampleAPIToken("01ARZ3NDEKTSV4RRFFQ69G5FA1", "dup-pub", "First", model.APITokenScopeRead, ts)
	tok2 := sampleAPIToken("01ARZ3NDEKTSV4RRFFQ69G5FA2", "dup-pub", "Second", model.APITokenScopeWrite, ts)

	if err := s.CreateAPIToken(ctx, tok1); err != nil {
		t.Fatalf("CreateAPIToken(1): %v", err)
	}
	err := s.CreateAPIToken(ctx, tok2)
	if !errors.Is(err, ports.ErrDuplicate) {
		t.Fatalf("CreateAPIToken(2) error = %v, want ErrDuplicate", err)
	}
}

func TestAPITokens_ScopeConstraint(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()
	ts := time.Date(2026, 12, 1, 10, 0, 0, 0, time.UTC)

	bad := sampleAPIToken("01ARZ3NDEKTSV4RRFFQ69G5FA1", "pub-bad", "Bad", model.APITokenScope("admin"), ts)
	err := s.CreateAPIToken(ctx, bad)
	if err == nil {
		t.Fatal("expected CHECK constraint error for invalid scope")
	}
	if errors.Is(err, ports.ErrDuplicate) {
		t.Fatalf("unexpected ErrDuplicate for scope CHECK failure: %v", err)
	}

	good := sampleAPIToken("01ARZ3NDEKTSV4RRFFQ69G5FA2", "pub-good", "Good", model.APITokenScopeRead, ts)
	if err := s.CreateAPIToken(ctx, good); err != nil {
		t.Fatalf("CreateAPIToken(good): %v", err)
	}
	badScope := model.APITokenScope("superuser")
	if _, err := s.UpdateAPIToken(ctx, good.ID, nil, &badScope, ts.Add(time.Second)); err == nil {
		t.Fatal("expected CHECK constraint error on UpdateAPIToken with invalid scope")
	}
}

func TestAPITokens_NotFound(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	if _, err := s.GetAPITokenByPublicID(ctx, "missing"); !errors.Is(err, ports.ErrNotFound) {
		t.Fatalf("GetAPITokenByPublicID = %v, want ErrNotFound", err)
	}
	name := "renamed"
	if _, err := s.UpdateAPIToken(ctx, "missing", &name, nil, time.Now()); !errors.Is(err, ports.ErrNotFound) {
		t.Fatalf("UpdateAPIToken = %v, want ErrNotFound", err)
	}
	if err := s.DeleteAPIToken(ctx, "missing"); !errors.Is(err, ports.ErrNotFound) {
		t.Fatalf("DeleteAPIToken = %v, want ErrNotFound", err)
	}
}

func TestAPITokens_TouchLastUsedThrottled(t *testing.T) {
	s := openStore(t)
	ctx := context.Background()

	t0 := time.Date(2026, 12, 1, 10, 0, 0, 0, time.UTC)
	tok := sampleAPIToken("01ARZ3NDEKTSV4RRFFQ69G5FA1", "pub-touch", "Touch", model.APITokenScopeRead, t0)
	if err := s.CreateAPIToken(ctx, tok); err != nil {
		t.Fatalf("CreateAPIToken: %v", err)
	}

	// First touch: NULL -> t1.
	t1 := t0.Add(10 * time.Second)
	if err := s.TouchAPITokenLastUsed(ctx, tok.ID, t1); err != nil {
		t.Fatalf("TouchAPITokenLastUsed(1): %v", err)
	}
	got, err := s.GetAPITokenByPublicID(ctx, "pub-touch")
	if err != nil {
		t.Fatalf("GetAPITokenByPublicID(1): %v", err)
	}
	if got.LastUsedAt == nil || !got.LastUsedAt.Equal(t1) {
		t.Fatalf("LastUsedAt after 1st touch = %v, want %v", got.LastUsedAt, t1)
	}

	// Within 1 minute (59s later): throttled, must stay t1.
	if err := s.TouchAPITokenLastUsed(ctx, tok.ID, t1.Add(59*time.Second)); err != nil {
		t.Fatalf("TouchAPITokenLastUsed(throttled): %v", err)
	}
	got, err = s.GetAPITokenByPublicID(ctx, "pub-touch")
	if err != nil {
		t.Fatalf("GetAPITokenByPublicID(2): %v", err)
	}
	if got.LastUsedAt == nil || !got.LastUsedAt.Equal(t1) {
		t.Fatalf("LastUsedAt after throttled touch = %v, want %v", got.LastUsedAt, t1)
	}

	// At 1 minute (60s later): updated to t2.
	t2 := t1.Add(time.Minute)
	if err := s.TouchAPITokenLastUsed(ctx, tok.ID, t2); err != nil {
		t.Fatalf("TouchAPITokenLastUsed(3): %v", err)
	}
	got, err = s.GetAPITokenByPublicID(ctx, "pub-touch")
	if err != nil {
		t.Fatalf("GetAPITokenByPublicID(3): %v", err)
	}
	if got.LastUsedAt == nil || !got.LastUsedAt.Equal(t2) {
		t.Fatalf("LastUsedAt after 60s touch = %v, want %v", got.LastUsedAt, t2)
	}

	// Unknown ID is a no-op.
	if err := s.TouchAPITokenLastUsed(ctx, "nonexistent", t2); err != nil {
		t.Fatalf("TouchAPITokenLastUsed(nonexistent) = %v, want nil", err)
	}
}
