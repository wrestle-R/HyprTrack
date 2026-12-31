package engine

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"errors"
	"math/big"
	"net"
	"time"
)

const version = 1
const protocol = "hyprtrack/1"

var (
	base64url      = base64.RawURLEncoding.Strict()
	errAuth        = errors.New("device authentication failed")
	errOffline     = errors.New("device offline")
	errUnavailable = errors.New("connection unavailable")
)

func randomToken() string {
	var token [32]byte
	rand.Read(token[:])
	return base64url.EncodeToString(token[:])
}

func validToken(value string) bool {
	b, err := base64url.DecodeString(value)
	return err == nil && len(value) == 43 && len(b) == 32
}

func fingerprint(der []byte) string {
	digest := sha256.Sum256(der)
	return base64url.EncodeToString(digest[:])
}

// Credential storage owns the original DER as well as the seed. A library
// upgrade must not change the fingerprint by regenerating the certificate.
func identity(state *settings) (tls.Certificate, error) {
	if len(state.Seed) != ed25519.SeedSize {
		return tls.Certificate{}, errAuth
	}
	key := ed25519.NewKeyFromSeed(state.Seed)
	if len(state.Cert) == 0 {
		template := &x509.Certificate{
			SerialNumber: big.NewInt(1),
			NotBefore:    time.Date(2020, 1, 1, 0, 0, 0, 0, time.UTC),
			NotAfter:     time.Date(2120, 1, 1, 0, 0, 0, 0, time.UTC),
			KeyUsage:     x509.KeyUsageDigitalSignature,
			ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth, x509.ExtKeyUsageClientAuth},
		}
		der, err := x509.CreateCertificate(rand.Reader, template, template, key.Public(), key)
		if err != nil {
			return tls.Certificate{}, errAuth
		}
		state.Cert = der
	}
	leaf, err := x509.ParseCertificate(state.Cert)
	if err != nil || !key.Public().(ed25519.PublicKey).Equal(leaf.PublicKey) || !selfSigned(leaf) {
		return tls.Certificate{}, errAuth
	}
	return tls.Certificate{Certificate: [][]byte{state.Cert}, PrivateKey: key, Leaf: leaf}, nil
}

func selfSigned(c *x509.Certificate) bool {
	return c.PublicKeyAlgorithm == x509.Ed25519 && bytes.Equal(c.RawIssuer, c.RawSubject) &&
		c.CheckSignature(c.SignatureAlgorithm, c.RawTBSCertificate, c.Signature) == nil &&
		!time.Now().Before(c.NotBefore) && time.Now().Before(c.NotAfter)
}

// Both peers prove key possession in TLS. The scanner must match the exact
// certificate in the QR (or its stored pin) before sending any bytes. On
// the desktop the only exception to pinning is an active invitation, which
// still requires the nonce and explicit approval before RPC is available.
func (n *Node) handshake(ctx context.Context, raw net.Conn, pin string) (*tls.Conn, string, error) {
	cfg := &tls.Config{
		Certificates: []tls.Certificate{n.cert},
		MinVersion:   tls.VersionTLS13, MaxVersion: tls.VersionTLS13,
		NextProtos: []string{protocol}, SessionTicketsDisabled: true,
		VerifyConnection: func(s tls.ConnectionState) error {
			if s.NegotiatedProtocol != protocol || len(s.PeerCertificates) != 1 || !selfSigned(s.PeerCertificates[0]) {
				return errAuth
			}
			id := fingerprint(s.PeerCertificates[0].Raw)
			if id == n.id {
				return errAuth
			}
			if !n.desktop {
				if pin != id {
					return errAuth
				}
			} else {
				n.mu.Lock()
				peer := n.state.Peers[id]
				inviting := n.invite != nil && time.Now().Before(n.invite.expires)
				n.mu.Unlock()
				if (peer.Secret == "" || peer.Paused) && !inviting {
					return errAuth
				}
			}
			return nil
		},
	}
	var c *tls.Conn
	if n.desktop {
		cfg.ClientAuth = tls.RequireAnyClientCert
		c = tls.Server(raw, cfg)
	} else {
		cfg.InsecureSkipVerify = true // Private PKI. VerifyConnection above checks the exact DER pin.
		c = tls.Client(raw, cfg)
	}
	if err := c.HandshakeContext(ctx); err != nil {
		return nil, "", errAuth
	}
	return c, fingerprint(c.ConnectionState().PeerCertificates[0].Raw), nil
}

// Only an authenticated TLS session can derive the shared signaling secret.
// It never appears in an application message, a QR code or a status event.
func pairSecret(c *tls.Conn) (string, error) {
	state := c.ConnectionState()
	key, err := state.ExportKeyingMaterial("EXPORTER-HyprTrack-Connect-pair-v1", nil, 32)
	if err != nil {
		return "", errAuth
	}
	return base64url.EncodeToString(key), nil
}
