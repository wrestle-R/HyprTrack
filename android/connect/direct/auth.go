package direct

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/ed25519"
	"crypto/hkdf"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"strings"
)

var encoding = base64.RawURLEncoding.Strict()
var errUnauthorized = errors.New("direct: unauthorized signaling")

func decode32(s string) ([]byte, error) {
	if len(s) != 43 {
		return nil, errUnauthorized
	}
	b, err := encoding.DecodeString(s)
	if err != nil || len(b) != 32 {
		return nil, errUnauthorized
	}
	return b, nil
}

func nonce() string {
	var n [32]byte
	rand.Read(n[:])
	return encoding.EncodeToString(n[:])
}

func public(k ed25519.PrivateKey) string {
	return encoding.EncodeToString(k.Public().(ed25519.PublicKey))
}

// Scope the signaling identity to the destination. Only the two devices know
// the QR nonce / TLS exporter. Neither is used directly as a signing key.
type credential struct {
	identity ed25519.PrivateKey
	box      cipher.AEAD
}

func derive(room, secret string) (*credential, error) {
	raw, err := decode32(secret)
	if err != nil {
		return nil, err
	}
	signing, err := hkdf.Key(sha256.New, raw, []byte(room), "hyprtrack/v1/signing", ed25519.SeedSize)
	if err != nil {
		return nil, err
	}
	key, err := hkdf.Key(sha256.New, raw, []byte(room), "hyprtrack/v1/sdp", 32)
	if err != nil {
		return nil, err
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	box, err := cipher.NewGCMWithRandomNonce(block)
	if err != nil {
		return nil, err
	}
	return &credential{ed25519.NewKeyFromSeed(signing), box}, nil
}

// Both peers contribute independent freshness, even if the Worker reuses a
// challenge. Binding the frame type also prevents reflection.
type exchange struct {
	room, id, guestNonce, hostNonce, mode string
	cred                                  *credential
}

func (x exchange) aad(kind string) []byte {
	return []byte(strings.Join([]string{"hyprtrack/v1", x.room, x.id, x.guestNonce, x.hostNonce, x.mode, kind}, "\n"))
}

func (x exchange) seal(kind, sdp string) string {
	return encoding.EncodeToString(x.cred.box.Seal(nil, nil, []byte(sdp), x.aad(kind)))
}

func (x exchange) open(kind, data string) (string, error) {
	raw, err := encoding.DecodeString(data)
	if err != nil || len(raw) > 24576 {
		return "", errUnauthorized
	}
	sdp, err := x.cred.box.Open(nil, nil, raw, x.aad(kind))
	if err != nil {
		return "", errUnauthorized
	}
	return string(sdp), nil
}
