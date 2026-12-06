package auth

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"strings"
)

const (
	apiTokenPrefix         = "dr_"
	apiTokenPublicIDBytes  = 9
	apiTokenPublicIDLength = 12 // 9 bytes encoded with base64.RawURLEncoding
	apiTokenSecretBytes    = 32
	apiTokenSaltBytes      = 32
)

// GeneratedAPIToken holds a newly generated plaintext API token together with
// its public identifier, display prefix, per-token salt, and salted hash.
type GeneratedAPIToken struct {
	Token     string
	PublicID  string
	Prefix    string
	Salt      string
	TokenHash string
}

// ParsedAPIToken holds the structured components of a parsed API token.
type ParsedAPIToken struct {
	PublicID string
	Prefix   string
	Secret   string
}

// NewAPIToken generates a structured API token (dr_<public_id>_<secret>) with
// a unique 32-byte random salt and HMAC-SHA256 token hash.
func NewAPIToken() (GeneratedAPIToken, error) {
	publicIDRaw, err := randomBytes(apiTokenPublicIDBytes)
	if err != nil {
		return GeneratedAPIToken{}, fmt.Errorf("auth: generate api token public id: %w", err)
	}
	secretRaw, err := randomBytes(apiTokenSecretBytes)
	if err != nil {
		return GeneratedAPIToken{}, fmt.Errorf("auth: generate api token secret: %w", err)
	}
	saltRaw, err := randomBytes(apiTokenSaltBytes)
	if err != nil {
		return GeneratedAPIToken{}, fmt.Errorf("auth: generate api token salt: %w", err)
	}

	publicID := base64.RawURLEncoding.EncodeToString(publicIDRaw)
	secret := base64.RawURLEncoding.EncodeToString(secretRaw)
	prefix := apiTokenPrefix + publicID
	tokenHash := hex.EncodeToString(computeAPITokenMAC(saltRaw, secret))

	return GeneratedAPIToken{
		Token:     prefix + "_" + secret,
		PublicID:  publicID,
		Prefix:    prefix,
		Salt:      hex.EncodeToString(saltRaw),
		TokenHash: tokenHash,
	}, nil
}

// ParseAPIToken validates and splits a structured API token of the form
// dr_<public_id>_<secret>. It parses public_id by fixed length so base64url
// underscores inside public_id are handled unambiguously.
func ParseAPIToken(token string) (ParsedAPIToken, bool) {
	rest, ok := strings.CutPrefix(token, apiTokenPrefix)
	if !ok {
		return ParsedAPIToken{}, false
	}
	// Need 12 chars for public_id, 1 char for '_', and at least 1 char for secret.
	if len(rest) < apiTokenPublicIDLength+2 {
		return ParsedAPIToken{}, false
	}
	if rest[apiTokenPublicIDLength] != '_' {
		return ParsedAPIToken{}, false
	}

	publicID := rest[:apiTokenPublicIDLength]
	secret := rest[apiTokenPublicIDLength+1:]

	pubBytes, err := base64.RawURLEncoding.DecodeString(publicID)
	if err != nil || len(pubBytes) != apiTokenPublicIDBytes {
		return ParsedAPIToken{}, false
	}

	secBytes, err := base64.RawURLEncoding.DecodeString(secret)
	if err != nil || len(secBytes) != apiTokenSecretBytes {
		return ParsedAPIToken{}, false
	}

	return ParsedAPIToken{
		PublicID: publicID,
		Prefix:   apiTokenPrefix + publicID,
		Secret:   secret,
	}, true
}

// HashAPIToken computes the hex-encoded HMAC-SHA256 of secret keyed by the
// hex-encoded 32-byte salt.
func HashAPIToken(saltHex, secret string) (string, error) {
	if secret == "" {
		return "", fmt.Errorf("auth: hash api token: empty secret")
	}
	saltRaw, err := decodeAPITokenSalt(saltHex)
	if err != nil {
		return "", err
	}
	return hex.EncodeToString(computeAPITokenMAC(saltRaw, secret)), nil
}

// VerifyAPIToken reports whether secret matches expectedHashHex when hashed
// with saltHex using constant-time comparison.
func VerifyAPIToken(saltHex, expectedHashHex, secret string) bool {
	if secret == "" {
		return false
	}
	saltRaw, err := decodeAPITokenSalt(saltHex)
	if err != nil {
		return false
	}
	expectedHash, err := hex.DecodeString(expectedHashHex)
	if err != nil || len(expectedHash) != sha256.Size {
		return false
	}

	computed := computeAPITokenMAC(saltRaw, secret)
	return subtle.ConstantTimeCompare(computed, expectedHash) == 1
}

func randomBytes(n int) ([]byte, error) {
	buf := make([]byte, n)
	if _, err := rand.Read(buf); err != nil {
		return nil, err
	}
	return buf, nil
}

func decodeAPITokenSalt(saltHex string) ([]byte, error) {
	saltRaw, err := hex.DecodeString(saltHex)
	if err != nil || len(saltRaw) != apiTokenSaltBytes {
		return nil, fmt.Errorf("auth: invalid api token salt")
	}
	return saltRaw, nil
}

func computeAPITokenMAC(saltRaw []byte, secret string) []byte {
	mac := hmac.New(sha256.New, saltRaw)
	mac.Write([]byte(secret))
	return mac.Sum(nil)
}
