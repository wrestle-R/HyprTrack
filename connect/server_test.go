package main

import (
	"context"
	"crypto/sha256"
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

// Keep the sample cutoff fixed between pages, even during a live session.
func demoQuery(desktop bool) func(context.Context, string) string {
	cutoff := time.Now()
	return func(_ context.Context, raw string) string { return fakeReport(desktop, raw, cutoff) }
}

// Use the same sessions for totals, hourly bars and overlap in browser tests.
func fakeReport(desktop bool, raw string, cutoff time.Time) string {
	var q struct {
		Kind, From, Through, Zone string
		Cursor                    int
		Tag                       *string
	}
	if json.Unmarshal([]byte(raw), &q) != nil || q.Cursor < 0 {
		return problem("invalid request")
	}
	loc, err := time.LoadLocation(q.Zone)
	if err != nil {
		return problem("invalid zone")
	}
	start, err := time.ParseInLocation(time.DateOnly, q.From, loc)
	if err != nil {
		return problem("invalid date")
	}
	end, err := time.ParseInLocation(time.DateOnly, q.Through, loc)
	if err != nil || end.Before(start) || !end.Before(start.AddDate(0, 0, 31)) {
		return problem("invalid date")
	}
	type session struct {
		hour, minute, duration int
		app                    string
	}
	labels := map[string]string{"one": "Library", "two": "Messages", "three": "<b>Phone only</b>"}
	rx, tx := 100<<20, 10<<20
	if desktop {
		labels = map[string]string{"one": "Editor", "two": "Browser", "three": "Terminal"}
		rx, tx = 620<<20, 78<<20
	}
	complete := true
	var days []any
	spans := make([][2]int64, 0)
	for date := start; !date.After(end); date = date.AddDate(0, 0, 1) {
		extra := date.Day() % 5
		sessions := []session{
			{0, 0, 10, "three"}, {7, 30, 30, "one"}, {9, 30, 20, "two"}, {11, 45, 15, "two"},
			{13, 0, 45, "one"}, {16, 15, 25, "two"}, {19, 0, 40 + 5*extra, "one"},
		}
		if desktop {
			sessions = []session{
				{8, 45, 105, "one"}, {11, 0, 50, "two"}, {13, 30, 60, "two"},
				{15, 0, 90, "one"}, {17, 0, 45 - 10*extra, "three"}, {20, 0, 40, "one"},
			}
		}
		var hours [24]int
		apps := map[string]int{}
		total := 0
		for _, item := range sessions {
			begin := time.Date(date.Year(), date.Month(), date.Day(), item.hour, item.minute, 0, 0, loc)
			ms := int(min(int64(item.duration*60000), cutoff.Sub(begin).Milliseconds()))
			if ms <= 0 {
				continue
			}
			spans = append(spans, [2]int64{begin.UnixMilli(), begin.UnixMilli() + int64(ms)})
			apps[item.app] += ms
			total += ms
			for used := 0; used < ms; used += 60000 {
				hours[item.hour+(item.minute+used/60000)/60] += min(ms-used, 60000)
			}
		}
		complete = complete && total > 0
		day := map[string]any{"date": date.Format(time.DateOnly), "ms": total, "hours": hours, "detail": total > 0, "available": total > 0,
			"network": true, "rx": rx, "tx": tx, "apps": apps, "traffic": map[string][2]int{"two": {rx, tx}}}
		if !desktop {
			day["pickups"], day["unlocks"] = 16, 12
		}
		days = append(days, day)
	}
	result := map[string]any{"v": 1, "zone": q.Zone}
	if q.Kind == "intervals" && q.Cursor <= len(spans) {
		next := min(len(spans), q.Cursor+16)
		result["intervals"], result["detail"] = spans[q.Cursor:next], complete
		result["next"], result["more"] = next, next < len(spans)
		if desktop {
			delete(result, "zone")
		}
	} else if (q.Kind == "day" || q.Kind == "summary") && q.Cursor < len(days) {
		next := min(len(days), q.Cursor+4)
		result["days"], result["labels"] = days[q.Cursor:next], labels
		result["next"], result["more"] = next, next < len(days)
	} else {
		return problem("invalid request")
	}
	if q.Tag != nil {
		sum := sha256.Sum256([]byte(encode(result)))
		tag := base64.RawURLEncoding.EncodeToString(sum[:])
		if tag == *q.Tag {
			result = map[string]any{"v": 1, "unchanged": true}
		} else {
			result["tag"] = tag
		}
	}
	result["now"] = time.Now().UnixMilli()
	return encode(result)
}

type demo struct {
	d     *dashboard
	phone node
	vault *vault
	base  string
}

func setupDemo(t *testing.T) *demo {
	t.Helper()
	return setupDemoWithReport(t, demoQuery(true))
}

func setupDemoWithReport(t *testing.T, query func(context.Context, string) string) *demo {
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
	d.host = &desktopHost{changed: d.changed, save: v.store, stop: make(chan struct{}), query: query}
	factories := map[string]engine.Factory{"local": newLoopback}
	d.node = engine.New(d.host, d.name, true, factories)
	p := &desktopHost{changed: func() {}, save: func([]byte) error { return nil }, stop: make(chan struct{}), query: demoQuery(false)}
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
	const day = `{"v":1,"kind":"day","from":"2025-01-15","through":"2025-01-15","zone":"UTC"}`
	local := func() string { return api(command{Op: "localReport", ID: peer, Request: day}) }
	for _, decision := range []string{"reject", "accept"} {
		var invitation struct {
			Image, Code string
			Expires     int64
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
		if invitation.Code != "HT1."+base64.RawURLEncoding.EncodeToString([]byte(strings.TrimSpace(string(qr)))) {
			t.Fatal("copy code and QR disagree")
		}
		result := make(chan string, 1)
		go func() {
			result <- s.phone.Command(encode(map[string]string{"op": "pair", "qr": strings.TrimSpace(string(qr))}))
		}()
		waitFor(t, func() bool { update(); return len(state.Pending) == 1 })
		peer = state.Pending[0].ID
		if len(state.Devices) != 0 || !strings.Contains(api(command{Op: "query", ID: peer, Request: day}), "error") || !strings.Contains(local(), "error") {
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
	if !strings.Contains(s.phone.Command(encode(command{Op: "query", ID: state.ID, Request: day})), "Editor") {
		t.Fatal("reverse query failed")
	}
	get := func() string {
		return api(command{Op: "query", ID: peer, Request: day})
	}
	if !strings.Contains(get(), "Library") {
		t.Fatal("missing phone report")
	}
	if api(command{Op: "rename", Name: "Mobile", ID: peer}) != "{}" {
		t.Fatal("rename failed")
	}
	if api(command{Op: "disconnect", ID: peer}) != "{}" || !strings.Contains(get(), "error") || !strings.Contains(local(), "error") {
		t.Fatal("still serving after disconnect")
	}
	update()
	if state.Devices[0].Name != "Mobile" || !state.Devices[0].Paused {
		t.Fatal("lost pairing metadata")
	}
	api(command{Op: "reconnect", ID: peer})
	waitFor(t, func() bool { update(); return state.Devices[0].Online })
	if !strings.Contains(local(), "Editor") {
		t.Fatal("missing local report after reconnect")
	}
	if api(command{Op: "revoke", ID: "*"}) != "{}" || !strings.Contains(get(), "error") || !strings.Contains(local(), "error") {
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
