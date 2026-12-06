package auth

import (
	"encoding/base64"
	"encoding/hex"
	"strings"
	"testing"
)

func TestNewAPITokenFormatAndRoundTrip(t *testing.T) {
	gen, err := NewAPIToken()
	if err != nil {
		t.Fatalf("NewAPIToken: %v", err)
	}

	if !strings.HasPrefix(gen.Token, "dr_") {
		t.Fatalf("token %q must start with dr_", gen.Token)
	}
	if len(gen.PublicID) != apiTokenPublicIDLength {
		t.Fatalf("public_id length = %d, want %d", len(gen.PublicID), apiTokenPublicIDLength)
	}
	if gen.Prefix != "dr_"+gen.PublicID {
		t.Fatalf("prefix = %q, want %q", gen.Prefix, "dr_"+gen.PublicID)
	}
	if len(gen.Salt) != apiTokenSaltBytes*2 {
		t.Fatalf("salt hex length = %d, want %d", len(gen.Salt), apiTokenSaltBytes*2)
	}
	if _, err := hex.DecodeString(gen.Salt); err != nil {
		t.Fatalf("salt is not valid hex: %v", err)
	}
	if len(gen.TokenHash) != 64 {
		t.Fatalf("token_hash hex length = %d, want 64", len(gen.TokenHash))
	}
	if _, err := hex.DecodeString(gen.TokenHash); err != nil {
		t.Fatalf("token_hash is not valid hex: %v", err)
	}

	parsed, ok := ParseAPIToken(gen.Token)
	if !ok {
		t.Fatalf("ParseAPIToken(%q) returned false", gen.Token)
	}
	if parsed.PublicID != gen.PublicID {
		t.Errorf("parsed.PublicID = %q, want %q", parsed.PublicID, gen.PublicID)
	}
	if parsed.Prefix != gen.Prefix {
		t.Errorf("parsed.Prefix = %q, want %q", parsed.Prefix, gen.Prefix)
	}
	if parsed.Secret == "" {
		t.Fatal("parsed.Secret must be non-empty")
	}
	if gen.Token != gen.Prefix+"_"+parsed.Secret {
		t.Errorf("token %q != prefix + _ + secret", gen.Token)
	}

	rehashed, err := HashAPIToken(gen.Salt, parsed.Secret)
	if err != nil {
		t.Fatalf("HashAPIToken: %v", err)
	}
	if rehashed != gen.TokenHash {
		t.Errorf("HashAPIToken = %q, want %q", rehashed, gen.TokenHash)
	}

	if !VerifyAPIToken(gen.Salt, gen.TokenHash, parsed.Secret) {
		t.Error("VerifyAPIToken rejected valid secret")
	}
}

func TestParseAPITokenWithUnderscoreInPublicID(t *testing.T) {
	// 9 bytes chosen so base64.RawURLEncoding produces '_' (0xFF -> "//8" in std, "__8" in url) and '-'.
	rawPub := []byte{0xff, 0xfe, 0xfd, 0xfb, 0xff, 0xfe, 0xfd, 0xfb, 0xff}
	pubID := base64.RawURLEncoding.EncodeToString(rawPub)
	if !strings.Contains(pubID, "_") || !strings.Contains(pubID, "-") {
		t.Fatalf("test setup expected '_' and '-' in public_id, got %q", pubID)
	}

	secret := base64.RawURLEncoding.EncodeToString(make([]byte, apiTokenSecretBytes))
	token := "dr_" + pubID + "_" + secret

	parsed, ok := ParseAPIToken(token)
	if !ok {
		t.Fatalf("ParseAPIToken(%q) failed", token)
	}
	if parsed.PublicID != pubID {
		t.Errorf("PublicID = %q, want %q", parsed.PublicID, pubID)
	}
	if parsed.Secret != secret {
		t.Errorf("Secret = %q, want %q", parsed.Secret, secret)
	}
}

func TestNewAPITokenUniqueSaltsAndTokens(t *testing.T) {
	const count = 32
	salts := make(map[string]struct{}, count)
	publicIDs := make(map[string]struct{}, count)
	tokens := make(map[string]struct{}, count)

	for i := 0; i < count; i++ {
		gen, err := NewAPIToken()
		if err != nil {
			t.Fatalf("NewAPIToken[%d]: %v", i, err)
		}
		if _, dup := salts[gen.Salt]; dup {
			t.Fatalf("duplicate salt generated: %s", gen.Salt)
		}
		if _, dup := publicIDs[gen.PublicID]; dup {
			t.Fatalf("duplicate public_id generated: %s", gen.PublicID)
		}
		if _, dup := tokens[gen.Token]; dup {
			t.Fatalf("duplicate token generated")
		}
		salts[gen.Salt] = struct{}{}
		publicIDs[gen.PublicID] = struct{}{}
		tokens[gen.Token] = struct{}{}
	}
}

func TestVerifyAPITokenFailures(t *testing.T) {
	genA, err := NewAPIToken()
	if err != nil {
		t.Fatalf("NewAPIToken A: %v", err)
	}
	genB, err := NewAPIToken()
	if err != nil {
		t.Fatalf("NewAPIToken B: %v", err)
	}

	parsedA, ok := ParseAPIToken(genA.Token)
	if !ok {
		t.Fatal("ParseAPIToken A failed")
	}
	parsedB, ok := ParseAPIToken(genB.Token)
	if !ok {
		t.Fatal("ParseAPIToken B failed")
	}

	if VerifyAPIToken(genA.Salt, genA.TokenHash, parsedB.Secret) {
		t.Error("VerifyAPIToken accepted wrong secret")
	}
	if VerifyAPIToken(genB.Salt, genA.TokenHash, parsedA.Secret) {
		t.Error("VerifyAPIToken accepted wrong salt")
	}

	corruptedHash := "00" + genA.TokenHash[2:]
	if corruptedHash == genA.TokenHash {
		corruptedHash = "ff" + genA.TokenHash[2:]
	}
	if VerifyAPIToken(genA.Salt, corruptedHash, parsedA.Secret) {
		t.Error("VerifyAPIToken accepted corrupted hash")
	}

	if VerifyAPIToken(genA.Salt, genA.TokenHash, "") {
		t.Error("VerifyAPIToken accepted empty secret")
	}
	if VerifyAPIToken("not-hex", genA.TokenHash, parsedA.Secret) {
		t.Error("VerifyAPIToken accepted invalid hex salt")
	}
	if VerifyAPIToken("abcd", genA.TokenHash, parsedA.Secret) {
		t.Error("VerifyAPIToken accepted short salt")
	}
	if VerifyAPIToken(genA.Salt, "not-hex", parsedA.Secret) {
		t.Error("VerifyAPIToken accepted invalid hex hash")
	}
	if VerifyAPIToken(genA.Salt, "abcd", parsedA.Secret) {
		t.Error("VerifyAPIToken accepted short hash")
	}
}

func TestParseAPITokenRejectsMalformed(t *testing.T) {
	validPub := base64.RawURLEncoding.EncodeToString(make([]byte, apiTokenPublicIDBytes))
	validSecret := base64.RawURLEncoding.EncodeToString(make([]byte, apiTokenSecretBytes))

	cases := []struct {
		name  string
		token string
	}{
		{name: "empty", token: ""},
		{name: "wrong prefix", token: "xx_" + validPub + "_" + validSecret},
		{name: "missing prefix", token: validPub + "_" + validSecret},
		{name: "missing separator", token: "dr_" + validPub + "-" + validSecret},
		{name: "short public_id", token: "dr_abc_" + validSecret},
		{name: "invalid public_id chars", token: "dr_abc!def@ghi+_" + validSecret},
		{name: "empty secret", token: "dr_" + validPub + "_"},
		{name: "invalid secret base64", token: "dr_" + validPub + "_not!valid*base64"},
		{name: "short secret", token: "dr_" + validPub + "_" + base64.RawURLEncoding.EncodeToString([]byte{1, 2, 3})},
		{name: "padded secret", token: "dr_" + validPub + "_" + validSecret + "="},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if _, ok := ParseAPIToken(tc.token); ok {
				t.Errorf("ParseAPIToken(%q) succeeded, want false", tc.token)
			}
		})
	}
}

func TestHashAPITokenErrors(t *testing.T) {
	validSalt := hex.EncodeToString(make([]byte, apiTokenSaltBytes))

	if _, err := HashAPIToken(validSalt, ""); err == nil {
		t.Error("HashAPIToken accepted empty secret")
	}
	if _, err := HashAPIToken("not-hex", "secret"); err == nil {
		t.Error("HashAPIToken accepted invalid hex salt")
	}
	if _, err := HashAPIToken("abcd", "secret"); err == nil {
		t.Error("HashAPIToken accepted short salt")
	}
}
