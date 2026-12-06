package api

import (
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"testing"

	"deep-reader/internal/config"
	"deep-reader/internal/model"
)

func TestAPITokens_ListEmptyReturnsJSONArray(t *testing.T) {
	srv, _ := newTestServerWithStore(t)

	resp := doReq(t, srv, http.MethodGet, "/api/tokens", nil, testToken)
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("status = %d, want 200", resp.StatusCode)
	}
	raw, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatalf("read body: %v", err)
	}
	if strings.TrimSpace(string(raw)) != "[]" {
		t.Fatalf("body = %s, want []", string(raw))
	}
}

func TestAPITokens_CreateRevealAndListNeverLeaksSecrets(t *testing.T) {
	srv, _ := newTestServerWithStore(t)

	resp := doReq(t, srv, http.MethodPost, "/api/tokens", map[string]any{
		"name":  "  Claude Desktop  ",
		"scope": "read",
	}, testToken)
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("create status = %d, want 201", resp.StatusCode)
	}

	var created model.CreateAPITokenResponse
	decodeBody(t, resp, &created)
	if !strings.HasPrefix(created.Token, "dr_") {
		t.Fatalf("token = %q, want dr_ prefix", created.Token)
	}
	if created.Item.ID == "" {
		t.Fatal("item.id is empty")
	}
	if created.Item.Name != "Claude Desktop" {
		t.Errorf("item.name = %q, want %q", created.Item.Name, "Claude Desktop")
	}
	if created.Item.Scope != model.APITokenScopeRead {
		t.Errorf("item.scope = %q, want read", created.Item.Scope)
	}
	if !strings.HasPrefix(created.Token, created.Item.Prefix+"_") {
		t.Errorf("token %q does not start with prefix %q_", created.Token, created.Item.Prefix)
	}

	listResp := doReq(t, srv, http.MethodGet, "/api/tokens", nil, testToken)
	defer func() { _ = listResp.Body.Close() }()
	if listResp.StatusCode != http.StatusOK {
		t.Fatalf("list status = %d, want 200", listResp.StatusCode)
	}
	rawList, err := io.ReadAll(listResp.Body)
	if err != nil {
		t.Fatalf("read list body: %v", err)
	}
	for _, forbidden := range []string{created.Token, `"salt"`, `"token_hash"`, `"public_id"`} {
		if strings.Contains(string(rawList), forbidden) {
			t.Errorf("list response leaked %s: %s", forbidden, string(rawList))
		}
	}

	var items []model.APITokenView
	if err := json.Unmarshal(rawList, &items); err != nil {
		t.Fatalf("unmarshal list: %v", err)
	}
	if len(items) != 1 || items[0].ID != created.Item.ID {
		t.Fatalf("items = %+v, want 1 item with id %q", items, created.Item.ID)
	}
}

func TestAPITokens_UpdateMetadataWithoutRotatingSecret(t *testing.T) {
	cfg, st := newTestStore(t)
	cfg.PublicAPIEnabled = true
	srv := newTestServerCfg(t, st, &fakeIngestor{}, func(c *config.Config) {
		c.PublicAPIEnabled = true
	})

	createResp := doReq(t, srv, http.MethodPost, "/api/tokens", map[string]any{
		"name":  "CLI",
		"scope": "read",
	}, testToken)
	defer func() { _ = createResp.Body.Close() }()
	if createResp.StatusCode != http.StatusCreated {
		t.Fatalf("create status = %d, want 201", createResp.StatusCode)
	}
	var created model.CreateAPITokenResponse
	decodeBody(t, createResp, &created)

	// Read-only token is rejected on write route initially.
	writeAttempt := doReq(t, srv, http.MethodPost, "/api/v1/vocab/delete", map[string]any{
		"entry_key": "word:ru:test",
	}, created.Token)
	_ = writeAttempt.Body.Close()
	if writeAttempt.StatusCode != http.StatusForbidden {
		t.Fatalf("write before scope upgrade status = %d, want 403", writeAttempt.StatusCode)
	}

	// Update name and scope without rotating secret.
	patchResp := doReq(t, srv, http.MethodPatch, "/api/tokens/"+created.Item.ID, map[string]any{
		"name":  "  CLI Write  ",
		"scope": "write",
	}, testToken)
	defer func() { _ = patchResp.Body.Close() }()
	if patchResp.StatusCode != http.StatusOK {
		t.Fatalf("patch status = %d, want 200", patchResp.StatusCode)
	}
	rawPatch, err := io.ReadAll(patchResp.Body)
	if err != nil {
		t.Fatalf("read patch body: %v", err)
	}
	for _, forbidden := range []string{created.Token, `"salt"`, `"token_hash"`, `"public_id"`} {
		if strings.Contains(string(rawPatch), forbidden) {
			t.Errorf("patch response leaked %s", forbidden)
		}
	}
	var updated model.APITokenView
	if err := json.Unmarshal(rawPatch, &updated); err != nil {
		t.Fatalf("unmarshal patch: %v", err)
	}
	if updated.Name != "CLI Write" {
		t.Errorf("updated.name = %q, want CLI Write", updated.Name)
	}
	if updated.Scope != model.APITokenScopeWrite {
		t.Errorf("updated.scope = %q, want write", updated.Scope)
	}
	if updated.Prefix != created.Item.Prefix {
		t.Errorf("updated.prefix = %q, want unchanged %q", updated.Prefix, created.Item.Prefix)
	}

	// Original secret still works and now has write scope.
	writeAfter := doReq(t, srv, http.MethodPost, "/api/v1/vocab/delete", map[string]any{
		"entry_key": "word:ru:test",
	}, created.Token)
	_ = writeAfter.Body.Close()
	if writeAfter.StatusCode != http.StatusNoContent {
		t.Fatalf("write after scope upgrade status = %d, want 204", writeAfter.StatusCode)
	}

	notFound := doReq(t, srv, http.MethodPatch, "/api/tokens/does-not-exist", map[string]any{
		"name": "Nope",
	}, testToken)
	_ = notFound.Body.Close()
	if notFound.StatusCode != http.StatusNotFound {
		t.Fatalf("patch unknown status = %d, want 404", notFound.StatusCode)
	}
}

func TestAPITokens_ValidationErrors(t *testing.T) {
	srv, _ := newTestServerWithStore(t)

	longName := strings.Repeat("a", 65)
	badCreates := []map[string]any{
		{"name": "", "scope": "read"},
		{"name": "   ", "scope": "read"},
		{"name": longName, "scope": "read"},
		{"name": "Valid", "scope": "admin"},
		{"name": "Valid", "scope": ""},
	}
	for _, body := range badCreates {
		resp := doReq(t, srv, http.MethodPost, "/api/tokens", body, testToken)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusBadRequest {
			t.Errorf("POST /api/tokens %v: status = %d, want 400", body, resp.StatusCode)
		}
	}

	// Create one valid token to test PATCH validation.
	createResp := doReq(t, srv, http.MethodPost, "/api/tokens", map[string]any{
		"name":  "Valid",
		"scope": "read",
	}, testToken)
	defer func() { _ = createResp.Body.Close() }()
	var created model.CreateAPITokenResponse
	decodeBody(t, createResp, &created)

	badPatches := []map[string]any{
		{},
		{"name": ""},
		{"name": "   "},
		{"name": longName},
		{"scope": "owner"},
	}
	for _, body := range badPatches {
		resp := doReq(t, srv, http.MethodPatch, "/api/tokens/"+created.Item.ID, body, testToken)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusBadRequest {
			t.Errorf("PATCH /api/tokens %v: status = %d, want 400", body, resp.StatusCode)
		}
	}
}

func TestAPITokens_Delete(t *testing.T) {
	srv, _ := newTestServerWithStore(t)

	createResp := doReq(t, srv, http.MethodPost, "/api/tokens", map[string]any{
		"name":  "Temp",
		"scope": "read",
	}, testToken)
	defer func() { _ = createResp.Body.Close() }()
	var created model.CreateAPITokenResponse
	decodeBody(t, createResp, &created)

	delResp := doReq(t, srv, http.MethodDelete, "/api/tokens/"+created.Item.ID, nil, testToken)
	_ = delResp.Body.Close()
	if delResp.StatusCode != http.StatusNoContent {
		t.Fatalf("delete status = %d, want 204", delResp.StatusCode)
	}

	delAgain := doReq(t, srv, http.MethodDelete, "/api/tokens/"+created.Item.ID, nil, testToken)
	_ = delAgain.Body.Close()
	if delAgain.StatusCode != http.StatusNotFound {
		t.Fatalf("second delete status = %d, want 404", delAgain.StatusCode)
	}

	listResp := doReq(t, srv, http.MethodGet, "/api/tokens", nil, testToken)
	defer func() { _ = listResp.Body.Close() }()
	var items []model.APITokenView
	decodeBody(t, listResp, &items)
	if len(items) != 0 {
		t.Fatalf("items after delete = %+v, want empty", items)
	}
}

func TestAPITokens_RejectedOnSessionOnlyRoutes(t *testing.T) {
	srv, _ := newTestServerWithStore(t)

	createResp := doReq(t, srv, http.MethodPost, "/api/tokens", map[string]any{
		"name":  "Write Token",
		"scope": "write",
	}, testToken)
	defer func() { _ = createResp.Body.Close() }()
	var created model.CreateAPITokenResponse
	decodeBody(t, createResp, &created)

	sessionRoutes := []struct {
		method string
		path   string
		body   any
	}{
		{http.MethodGet, "/api/tokens", nil},
		{http.MethodPost, "/api/tokens", map[string]any{"name": "x", "scope": "read"}},
		{http.MethodPatch, "/api/settings", map[string]any{"target_language": "de"}},
		{http.MethodGet, "/api/passkeys", nil},
		{http.MethodGet, "/api/llm-providers", nil},
	}
	for _, tc := range sessionRoutes {
		resp := doReq(t, srv, tc.method, tc.path, tc.body, created.Token)
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusUnauthorized {
			t.Errorf("%s %s with API token: status = %d, want 401", tc.method, tc.path, resp.StatusCode)
		}
	}
}
