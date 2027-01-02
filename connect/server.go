package main

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/skip2/go-qrcode"
)

type node interface {
	Command(string) string
	Close()
}

type dashboard struct {
	address, dir, name string
	login              loginEntry
	node               node
	host               *desktopHost
	prepare            func() error
	mu                 sync.Mutex
	launches, sessions map[string]time.Time
	activity           time.Time
	revision           uint64
	event              chan struct{}
	mutations          sync.Mutex
	requests           chan struct{}
}

func newDashboard(dir, address string) *dashboard {
	return &dashboard{address: address, dir: dir, launches: map[string]time.Time{}, sessions: map[string]time.Time{},
		activity: time.Now(), event: make(chan struct{}), revision: 1, requests: make(chan struct{}, 16)}
}

func (d *dashboard) changed() {
	d.mu.Lock()
	defer d.mu.Unlock()
	close(d.event)
	d.event = make(chan struct{})
	d.revision++
}

func (d *dashboard) watch(ctx context.Context, revision uint64) uint64 {
	d.mu.Lock()
	if d.revision == revision {
		event := d.event
		d.mu.Unlock()
		select {
		case <-ctx.Done():
		case <-event:
		case <-time.After(15 * time.Second):
		}
		d.mu.Lock()
	}
	defer d.mu.Unlock()
	return d.revision
}

func digest(secret string) string {
	sum := sha256.Sum256([]byte(secret))
	return hex.EncodeToString(sum[:])
}

func secret() string {
	var b [32]byte
	rand.Read(b[:])
	return base64.RawURLEncoding.EncodeToString(b[:])
}

func prune(m map[string]time.Time) {
	for key, deadline := range m {
		if !time.Now().Before(deadline) {
			delete(m, key)
		}
	}
}

// An open command places only a short-lived hash in the owner's private
// directory. A stale port or unrelated service cannot prove it read the file.
func (d *dashboard) launch(nonce string) string {
	if b, err := hex.DecodeString(nonce); err != nil || len(b) != 32 {
		return ""
	}
	path := filepath.Join(d.dir, "open-"+nonce)
	info, err := os.Lstat(path)
	if err != nil || !info.Mode().IsRegular() || info.Size() != 64 || time.Since(info.ModTime()) > time.Minute {
		return ""
	}
	data, err := os.ReadFile(path)
	if err != nil || os.Remove(path) != nil {
		return ""
	}
	if _, err := hex.DecodeString(string(data)); err != nil {
		return ""
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	prune(d.launches)
	if len(d.launches) >= 16 {
		return ""
	}
	d.launches[string(data)] = time.Now().Add(time.Minute)
	d.activity = time.Now()
	return string(data)
}

func (d *dashboard) authorize(bearer string, exchange bool) (string, bool) {
	if !strings.HasPrefix(bearer, "Bearer ") || len(bearer) != 50 {
		return "", false
	}
	key := digest(bearer[7:])
	d.mu.Lock()
	defer d.mu.Unlock()
	prune(d.launches)
	prune(d.sessions)
	if exchange {
		if _, ok := d.launches[key]; !ok {
			return "", false
		}
		delete(d.launches, key)
		if len(d.sessions) >= 8 {
			var oldest string
			for id, deadline := range d.sessions {
				if oldest == "" || deadline.Before(d.sessions[oldest]) {
					oldest = id
				}
			}
			delete(d.sessions, oldest)
		}
		token := secret()
		d.sessions[digest(token)] = time.Now().Add(8 * time.Hour)
		d.activity = time.Now()
		return token, true
	}
	if _, ok := d.sessions[key]; !ok {
		return "", false
	}
	d.activity = time.Now()
	return "", true
}

func (d *dashboard) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	h := w.Header()
	h.Set("Cache-Control", "no-store, private")
	h.Set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'; object-src 'none'; worker-src 'none'")
	h.Set("Referrer-Policy", "no-referrer")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("X-Frame-Options", "DENY")
	h.Set("Cross-Origin-Resource-Policy", "same-origin")
	h.Set("Cross-Origin-Opener-Policy", "same-origin")
	h.Set("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
	ip, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil || ip != "127.0.0.1" || r.Host != d.address || r.URL.IsAbs() || r.URL.RawQuery != "" {
		w.WriteHeader(http.StatusForbidden)
		return
	}
	if r.Method == http.MethodGet {
		serveUI(w, r.URL.Path)
		return
	}
	if r.Method != http.MethodPost {
		w.WriteHeader(http.StatusMethodNotAllowed)
		return
	}
	origins := r.Header.Values("Origin")
	site := r.Header.Get("Sec-Fetch-Site")
	if r.URL.Path == "/launch" && len(origins) == 0 && site == "" {
		if proof := d.launch(r.Header.Get("X-Connect-Launch")); proof != "" {
			io.WriteString(w, proof)
			return
		}
		w.WriteHeader(http.StatusForbidden)
		return
	}
	if len(origins) != 1 || origins[0] != "http://"+d.address || (site != "" && site != "same-origin") ||
		r.Header.Get("Content-Type") != "application/json" || (r.URL.Path != "/session" && r.URL.Path != "/api") {
		w.WriteHeader(http.StatusForbidden)
		return
	}
	exchange := r.URL.Path == "/session"
	token, ok := d.authorize(r.Header.Get("Authorization"), exchange)
	if !ok {
		w.WriteHeader(http.StatusUnauthorized)
		return
	}
	h.Set("Content-Type", "application/json")
	if exchange {
		json.NewEncoder(w).Encode(map[string]string{"token": token})
		return
	}
	select {
	case d.requests <- struct{}{}:
		defer func() { <-d.requests }()
	default:
		w.WriteHeader(http.StatusTooManyRequests)
		return
	}
	var c command
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192))
	dec.DisallowUnknownFields()
	if dec.Decode(&c) != nil || !errors.Is(dec.Decode(new(any)), io.EOF) {
		w.WriteHeader(http.StatusBadRequest)
		return
	}
	io.WriteString(w, d.run(r.Context(), c))
}

type command struct {
	Op       string `json:"op"`
	Mode     string `json:"mode,omitempty"`
	ID       string `json:"id,omitempty"`
	Name     string `json:"name,omitempty"`
	Request  string `json:"request,omitempty"`
	Revision uint64 `json:"revision,omitempty"`
	Enabled  *bool  `json:"enabled,omitempty"`
}

func encode(value any) string       { data, _ := json.Marshal(value); return string(data) }
func problem(message string) string { return encode(map[string]string{"error": message}) }

// Only approved peers appear in devices. Check the handshake time as well
// as the ID to detect a reconnect while a local snapshot is being read.
func (d *dashboard) phoneConnection(id string) int64 {
	var state struct {
		Mode    string
		Devices []struct {
			ID             string
			Online, Paused bool
			LastConnected  int64
		}
	}
	if id == "" || d.host.failed.Load() || json.Unmarshal([]byte(d.node.Command(`{"op":"status"}`)), &state) != nil {
		return 0
	}
	switch state.Mode {
	case "local", "direct", "tailscale":
		for _, device := range state.Devices {
			if device.ID == id && device.Online && !device.Paused {
				return device.LastConnected
			}
		}
	}
	return 0
}

func (d *dashboard) run(ctx context.Context, c command) string {
	if c.Op == "status" {
		rev := d.watch(ctx, c.Revision)
		var result map[string]any
		if d.host.failed.Load() || json.Unmarshal([]byte(d.node.Command(`{"op":"status"}`)), &result) != nil || result["mode"] == nil {
			return problem(errStorage.Error())
		}
		login, err := d.login.enabled()
		result["login"], result["loginError"] = login, err != nil
		result["name"], result["revision"] = d.name, rev
		result["direct"], result["mesh"] = hasDirect(), hasMesh
		return encode(result)
	}
	if c.Op == "login" && c.Enabled != nil {
		d.mutations.Lock()
		defer d.mutations.Unlock()
		if err := d.login.set(*c.Enabled); err != nil {
			return problem(errLogin.Error())
		}
		d.changed()
		return "{}"
	}
	if d.host.failed.Load() {
		return problem(errStorage.Error())
	}
	if c.Op == "localReport" {
		// This command belongs only to the authenticated loopback dashboard.
		// Use the same read-only provider as incoming reports, never a peer RPC.
		var q struct {
			V    int
			Kind string
		}
		if json.Unmarshal([]byte(c.Request), &q) != nil || q.V != 1 || (q.Kind != "day" && q.Kind != "summary" && q.Kind != "intervals" && q.Kind != "timeline") {
			return problem("Invalid report request.")
		}
		connection := d.phoneConnection(c.ID)
		if connection == 0 || ctx.Err() != nil {
			return problem("Phone unavailable.")
		}
		result := d.host.QueryContext(ctx, c.Request)
		if ctx.Err() != nil || d.phoneConnection(c.ID) != connection || !json.Valid([]byte(result)) {
			return problem("Desktop unavailable.")
		}
		return result
	}
	if c.Op == "query" {
		token := secret()
		done := context.AfterFunc(ctx, func() { d.node.Command(encode(map[string]string{"op": "cancel", "token": token})) })
		defer done()
		result := d.node.Command(encode(map[string]string{"op": "query", "id": c.ID, "request": c.Request, "token": token}))
		if ctx.Err() != nil || d.host.failed.Load() || !json.Valid([]byte(result)) {
			return problem("Phone unavailable.")
		}
		return result
	}
	d.mutations.Lock()
	defer d.mutations.Unlock()
	if d.host.failed.Load() {
		return problem(errStorage.Error())
	}
	switch c.Op {
	case "mode":
		switch c.Mode {
		case "local", "off":
		case "direct":
			if !hasDirect() {
				return problem("Direct internet needs a configured signaling service.")
			}
		case "tailscale":
			if !hasMesh {
				return problem("This build does not include Tailscale.")
			}
		default:
			return problem("Unknown mode.")
		}
		if c.Mode != "off" && d.prepare() != nil {
			return problem(errStorage.Error())
		}
	case "invite", "cancelPair", "accept", "reject", "rename", "revoke", "disconnect", "reconnect":
	default:
		return problem("Unknown action.")
	}
	result := d.node.Command(encode(c))
	if d.host.failed.Load() {
		return problem(errStorage.Error())
	}
	if integrated && c.Op == "mode" && result == "{}" {
		// A zero-data hint lets the desktop skip even opening the keyring
		// for an inactive service. The encrypted mode is always authoritative.
		if err := resumeHint(d.dir, c.Mode != "off"); err != nil {
			return problem("Cannot update connection startup. Check disk access.")
		}
	}
	if c.Op == "invite" {
		var invite struct{ QR string }
		var offer struct{ Expires int64 }
		if json.Unmarshal([]byte(result), &invite) != nil || invite.QR == "" {
			return result
		}
		png, err := qrcode.Encode(invite.QR, qrcode.Medium, -5)
		if err != nil || json.Unmarshal([]byte(invite.QR), &offer) != nil {
			return problem("Cannot display the pairing code.")
		}
		return encode(map[string]any{"image": "data:image/png;base64," + base64.StdEncoding.EncodeToString(png), "expires": offer.Expires, "code": "HT1." + base64.RawURLEncoding.EncodeToString([]byte(invite.QR))})
	}
	return result
}

func resumeHint(dir string, enabled bool) error {
	path := filepath.Join(dir, "resume")
	if enabled {
		return replaceFile(path, []byte("1"))
	}
	err := os.Remove(path)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	return err
}
