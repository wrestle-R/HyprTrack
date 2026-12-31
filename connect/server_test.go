package main

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/wrestle-R/HyprTrack/android/connect/engine"
)

// Only the discovery layer is replaced. Pairing, mutual TLS, the RPC link,
// server, routing, login file and encrypted settings all run for real.
type loopback struct{ net.Listener }

func newLoopback(context.Context, engine.Options) (engine.Transport, error) {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	return loopback{l}, nil
}
func (l loopback) Endpoint() string { return l.Addr().String() }
func (l loopback) AuthURL() string  { return "" }
func (l loopback) Dial(ctx context.Context, endpoint string) (net.Conn, error) {
	_, addr, ok := strings.Cut(endpoint, "@")
	host, _, err := net.SplitHostPort(addr)
	if !ok || err != nil || host != "127.0.0.1" {
		return nil, net.ErrClosed
	}
	var dialer net.Dialer
	return dialer.DialContext(ctx, "tcp4", addr)
}

func fakeReport(ctx context.Context, raw string) string {
	var q struct {
		From, Through, Zone string
		Cursor              int
	}
	if json.Unmarshal([]byte(raw), &q) != nil {
		return problem("invalid request")
	}
	start, err := time.Parse(time.DateOnly, q.From)
	if err != nil {
		return problem("invalid date")
	}
	end, err := time.Parse(time.DateOnly, q.Through)
	if err != nil {
		return problem("invalid date")
	}
	var days []any
	date := start.AddDate(0, 0, q.Cursor)
	for ; !date.After(end) && len(days) < 4; date = date.AddDate(0, 0, 1) {
		var hours [24]int
		for _, i := range []int{8, 9, 13, 17, 19, 20} {
			hours[i] = (i + date.Day()) * 30000
		}
		total := 0
		for _, value := range hours {
			total += value
		}
		days = append(days, map[string]any{"date": date.Format(time.DateOnly), "ms": total, "hours": hours, "detail": true,
			"pickups": 16, "unlocks": 12, "network": true, "rx": 104857600, "tx": 10240,
			"apps": map[string]int{"one": total - 600000, "two": 600000}, "traffic": map[string][2]int{"two": {104857600, 10240}}})
	}
	return encode(map[string]any{"v": 1, "days": days, "zone": q.Zone, "now": time.Now().UnixMilli(),
		"more": !date.After(end), "next": q.Cursor + len(days), "labels": map[string]string{"one": "Library", "two": "<b>Phone only</b>"}})
}

type demo struct {
	d     *dashboard
	phone node
	vault *vault
	base  string
}

func setupDemo(t *testing.T) *demo {
	t.Helper()
	dir := t.TempDir()
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	d := newDashboard(dir, listener.Addr().String())
	d.name = "Studio desktop"
	entry, err := fileEntry("linux", dir, filepath.Join(dir, "hyprtrack-connect"))
	if err != nil {
		t.Fatal(err)
	}
	d.login = entry
	v := &vault{path: filepath.Join(dir, "devices.enc"), keys: &memoryKeys{}}
	d.prepare = func() error { return v.unlock(true) }
	d.host = &desktopHost{changed: d.changed, save: v.store, stop: make(chan struct{}), query: func(context.Context, string) string { return `{"desktop":true}` }}
	factories := map[string]engine.Factory{"local": newLoopback}
	d.node = engine.New(d.host, d.name, true, factories)
	p := &desktopHost{changed: func() {}, save: func([]byte) error { return nil }, stop: make(chan struct{}), query: fakeReport}
	phone := engine.New(p, "Pixel", false, factories)
	ctx, cancel := context.WithCancel(t.Context())
	done := make(chan error, 1)
	go func() { done <- d.listen(ctx, listener) }()
	t.Cleanup(func() {
		cancel()
		if err := <-done; err != nil {
			t.Error(err)
		}
		phone.Close()
		d.node.Close()
	})
	waitFor(t, func() bool { _, err := os.Stat(filepath.Join(dir, "port")); return err == nil })
	return &demo{d, phone, v, "http://" + d.address}
}

func waitFor(t *testing.T, condition func() bool) {
	t.Helper()
	end := time.Now().Add(5 * time.Second)
	for !condition() {
		if time.Now().After(end) {
			t.Fatal("timed out waiting for state change")
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func (s *demo) launch(t *testing.T) string {
	t.Helper()
	var uri string
	err := launchDashboard(s.d.dir, func() error { return errors.New("unexpected second process") }, func(s string) error { uri = s; return nil })
	if err != nil {
		t.Fatal(err)
	}
	return uri
}

func (s *demo) post(t *testing.T, path, key, body string, status int, modify func(*http.Request)) string {
	t.Helper()
	req, err := http.NewRequest(http.MethodPost, s.base+path, strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Origin", s.base)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+key)
	if modify != nil {
		modify(req)
	}
	client := http.Client{Timeout: 5 * time.Second, Transport: &http.Transport{DisableKeepAlives: true}}
	response, err := client.Do(req)
	if err != nil {
		t.Fatal("loopback request failed")
	}
	defer response.Body.Close()
	if response.StatusCode != status {
		t.Fatalf("HTTP %d, expected %d", response.StatusCode, status)
	}
	if !strings.Contains(response.Header.Get("Cache-Control"), "no-store") || response.Header.Get("Access-Control-Allow-Origin") != "" ||
		!strings.Contains(response.Header.Get("Content-Security-Policy"), "frame-ancestors 'none'") {
		t.Fatal("missing response protection")
	}
	data, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatal(err)
	}
	return string(data)
}

func (s *demo) auth(t *testing.T) string {
	t.Helper()
	u, err := url.Parse(s.launch(t))
	if err != nil || u.RawQuery != "" || u.Fragment == "" {
		t.Fatal("invalid launch")
	}
	var session struct{ Token string }
	result := s.post(t, "/session", u.Fragment, "{}", 200, nil)
	if json.Unmarshal([]byte(result), &session) != nil || session.Token == "" {
		t.Fatal("no session")
	}
	s.post(t, "/session", u.Fragment, "{}", 401, nil)
	return session.Token
}

func TestDashboardAccess(t *testing.T) {
	s := setupDemo(t)
	token := s.auth(t)
	const change = `{"op":"mode","mode":"local"}`
	for _, modify := range []func(*http.Request){
		func(r *http.Request) { r.Host = "attacker.invalid" },
		func(r *http.Request) { r.Header.Del("Origin") },
		func(r *http.Request) { r.Header.Set("Origin", "null") },
		func(r *http.Request) { r.Header.Add("Origin", s.base) },
		func(r *http.Request) { r.Header.Set("Origin", "https://example.com") },
		func(r *http.Request) { r.Header.Set("Sec-Fetch-Site", "cross-site") },
		func(r *http.Request) { r.Header.Set("Content-Type", "text/plain") },
	} {
		s.post(t, "/api", token, change, 403, modify)
	}
	s.post(t, "/api", "", change, 401, nil)
	s.post(t, "/api", secret(), change, 401, nil)
	s.post(t, "/api", token, change+change, 400, nil)
	s.post(t, "/api", token, strings.Repeat(" ", 8193)+change, 400, nil)
	s.post(t, "/api", token, `{"op":"query","path":"/tmp/db"}`, 400, nil)
	s.post(t, "/launch", token, "{}", 403, nil)
	if !s.d.inactive() {
		t.Fatal("unauthorized activation")
	}
	if _, err := os.Stat(s.vault.path); !os.IsNotExist(err) {
		t.Fatal("unexpected persistent state")
	}
	if !strings.Contains(s.post(t, "/api", token, `{"op":"status"}`, 200, nil), `"mode":"off"`) {
		t.Fatal("wrong default mode")
	}
	s.d.mu.Lock()
	s.d.sessions[digest(token)] = time.Now().Add(-time.Second)
	s.d.mu.Unlock()
	s.post(t, "/api", token, change, 401, nil)
}

func TestLivePairing(t *testing.T) {
	if _, err := exec.LookPath("zbarimg"); err != nil {
		t.Skip("install zbarimg to scan the real PNG")
	}
	s := setupDemo(t)
	token := s.auth(t)
	api := func(c command) string { return s.post(t, "/api", token, encode(c), 200, nil) }
	type device struct {
		ID, Name       string
		Online, Paused bool
	}
	var state struct {
		ID, Mode         string
		Devices, Pending []device
	}
	update := func() {
		if json.Unmarshal([]byte(api(command{Op: "status"})), &state) != nil {
			t.Fatal("invalid status")
		}
	}
	if api(command{Op: "mode", Mode: "local"}) != "{}" || s.phone.Command(`{"op":"mode","mode":"local"}`) != "{}" {
		t.Fatal("cannot enable loopback")
	}
	var peer string
	for _, decision := range []string{"reject", "accept"} {
		var invitation struct {
			Image   string
			Expires int64
		}
		if json.Unmarshal([]byte(api(command{Op: "invite"})), &invitation) != nil || invitation.Expires <= time.Now().Unix() {
			t.Fatal("bad invitation")
		}
		png, err := base64.StdEncoding.DecodeString(strings.TrimPrefix(invitation.Image, "data:image/png;base64,"))
		if err != nil {
			t.Fatal(err)
		}
		scan := exec.Command("zbarimg", "--quiet", "--raw", "--nodbus", "-")
		scan.Stdin = strings.NewReader(string(png))
		qr, err := scan.Output()
		if err != nil {
			t.Fatal("unreadable pairing image")
		}
		result := make(chan string, 1)
		go func() {
			result <- s.phone.Command(encode(map[string]string{"op": "pair", "qr": strings.TrimSpace(string(qr))}))
		}()
		waitFor(t, func() bool { update(); return len(state.Pending) == 1 })
		peer = state.Pending[0].ID
		if len(state.Devices) != 0 || !strings.Contains(api(command{Op: "query", ID: peer, Request: "{}"}), "error") {
			t.Fatal("access before confirmation")
		}
		if api(command{Op: decision, ID: peer}) != "{}" {
			t.Fatal("confirmation failed")
		}
		select {
		case response := <-result:
			if (decision == "accept") != (response == "{}") {
				t.Fatal("wrong pairing outcome")
			}
		case <-time.After(3 * time.Second):
			t.Fatal("pair timed out")
		}
	}
	waitFor(t, func() bool { update(); return len(state.Devices) == 1 && state.Devices[0].Online })
	if !strings.Contains(s.phone.Command(encode(command{Op: "query", ID: state.ID, Request: "{}"})), `"desktop":true`) {
		t.Fatal("reverse query failed")
	}
	get := func() string {
		return api(command{Op: "query", ID: peer, Request: `{"v":1,"kind":"day","from":"2026-01-01","through":"2026-01-01","zone":"UTC"}`})
	}
	if !strings.Contains(get(), "Library") {
		t.Fatal("missing phone report")
	}
	if api(command{Op: "rename", Name: "Mobile", ID: peer}) != "{}" {
		t.Fatal("rename failed")
	}
	if api(command{Op: "disconnect", ID: peer}) != "{}" || !strings.Contains(get(), "error") {
		t.Fatal("still serving after disconnect")
	}
	update()
	if state.Devices[0].Name != "Mobile" || !state.Devices[0].Paused {
		t.Fatal("lost pairing metadata")
	}
	api(command{Op: "reconnect", ID: peer})
	waitFor(t, func() bool { update(); return state.Devices[0].Online })
	if api(command{Op: "revoke", ID: "*"}) != "{}" || !strings.Contains(get(), "error") {
		t.Fatal("still serving after revocation")
	}
	update()
	if len(state.Devices) != 0 {
		t.Fatal("revoked device remains")
	}
	api(command{Op: "mode", Mode: "off"})
	saved, err := s.vault.load()
	if err != nil || !strings.Contains(string(saved), `"Mode":"off"`) || strings.Contains(string(saved), "Library") || strings.Contains(string(saved), "Mobile") {
		t.Fatal("unexpected persisted state")
	}
}
