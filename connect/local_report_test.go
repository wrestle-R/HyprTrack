package main

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/wrestle-R/HyprTrack/connect/reports"
)

// Pair the two loopback engines without requiring a system QR decoder.
func (s *demo) pair(t *testing.T, token string) string {
	t.Helper()
	const mode = `{"op":"mode","mode":"local"}`
	if s.post(t, "/api", token, mode, 200, nil) != "{}" || s.phone.Command(mode) != "{}" {
		t.Fatal("cannot enable loopback")
	}
	var invite struct{ QR string }
	if json.Unmarshal([]byte(s.d.node.Command(`{"op":"invite"}`)), &invite) != nil || invite.QR == "" {
		t.Fatal("no invitation")
	}
	done := make(chan string, 1)
	go func() { done <- s.phone.Command(encode(map[string]string{"op": "pair", "qr": invite.QR})) }()
	var state struct {
		Pending []struct{ ID string }
		Devices []struct{ Online bool }
	}
	update := func() {
		if json.Unmarshal([]byte(s.post(t, "/api", token, `{"op":"status"}`, 200, nil)), &state) != nil {
			t.Fatal("invalid pairing status")
		}
	}
	waitFor(t, func() bool { update(); return len(state.Pending) == 1 })
	id := state.Pending[0].ID
	if s.post(t, "/api", token, encode(command{Op: "accept", ID: id}), 200, nil) != "{}" {
		t.Fatal("cannot approve phone")
	}
	select {
	case reply := <-done:
		if reply != "{}" {
			t.Fatal("pairing failed")
		}
	case <-time.After(3 * time.Second):
		t.Fatal("pair timed out")
	}
	waitFor(t, func() bool { update(); return len(state.Devices) == 1 && state.Devices[0].Online })
	return id
}

func TestLocalReport(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	t.Setenv("LOCALAPPDATA", home)
	path, err := reports.DatabasePath()
	if err != nil || !strings.HasPrefix(path, home+string(os.PathSeparator)) {
		t.Fatal("expected disposable database path")
	}
	s := setupDemoWithReport(t, localReport)
	token := s.auth(t)
	id := s.pair(t, token)
	const day = `{"v":1,"kind":"day","from":"2025-01-15","through":"2025-01-15","zone":"Asia/Kolkata","tag":""}`
	body := func(peer, request string) string {
		return encode(command{Op: "localReport", ID: peer, Request: request})
	}
	get := func(request string) string { return s.post(t, "/api", token, body(id, request), 200, nil) }
	refused := func(reply string) {
		t.Helper()
		var result map[string]string
		if json.Unmarshal([]byte(reply), &result) != nil || len(result) != 1 || result["error"] == "" || strings.Contains(reply, home) {
			t.Fatal("expected only a safe error")
		}
	}
	refused(get(day))
	if _, err := os.Stat(path); !os.IsNotExist(err) {
		t.Fatal("created missing desktop history")
	}
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		t.Fatal(err)
	}
	db, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	for _, file := range []string{"../collector/network-schema.sql", "reports/testdata/desktop.sql"} {
		schema, err := os.ReadFile(file)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := db.Exec(string(schema)); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := db.Exec(`INSERT INTO activity_samples(sampled_at,ended_at,app_class,window_title,window_full)
		VALUES ('2025-01-14T18:45:00Z','2025-01-14T19:00:00Z','Notebook','private title','private details')`); err != nil {
		t.Fatal(err)
	}
	before, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	s.post(t, "/api", "", body(id, day), 401, nil)
	s.post(t, "/api", token, body(id, day), 403, func(r *http.Request) { r.Header.Del("Origin") })
	s.d.mu.Lock()
	s.d.sessions[digest(token)] = time.Now().Add(-time.Second)
	s.d.mu.Unlock()
	s.post(t, "/api", token, body(id, day), 401, nil)
	token = s.auth(t)
	// Neither an engine command nor a nested peer report can invoke the
	// local dashboard operation.
	refused(s.phone.Command(body(id, day)))
	var desktop struct{ ID string }
	if json.Unmarshal([]byte(s.d.node.Command(`{"op":"status"}`)), &desktop) != nil || desktop.ID == "" {
		t.Fatal("no desktop ID")
	}
	refused(s.phone.Command(encode(command{Op: "query", ID: desktop.ID, Request: body(id, day)})))
	for _, peer := range []string{"", "*", "other"} {
		refused(s.post(t, "/api", token, body(peer, day), 200, nil))
	}
	for _, invalid := range []string{
		strings.Replace(day, "day", "timeline", 1), strings.Replace(day, "day", "year", 1),
		strings.Replace(day, "Asia/Kolkata", "Local", 1), strings.Replace(day, `"v":1`, `"v":1,"path":"other.db"`, 1),
		strings.Replace(day, `"v":1`, `"v":2`, 1), day + day,
	} {
		refused(get(invalid))
	}
	var first struct {
		Tag, Zone string
		Days      []struct {
			MS                int64
			Hours             [24]int64
			Available, Detail bool
		}
	}
	reply := get(day)
	if json.Unmarshal([]byte(reply), &first) != nil || len(first.Days) != 1 || first.Zone != "Asia/Kolkata" ||
		!first.Days[0].Available || !first.Days[0].Detail || first.Days[0].MS != 900000 || first.Days[0].Hours[0] != 900000 ||
		len(first.Tag) != 43 || !strings.Contains(reply, "Notebook") || strings.Contains(reply, "private") {
		t.Fatal("unexpected laptop activity")
	}
	same := get(strings.Replace(day, `"tag":""`, `"tag":"`+first.Tag+`"`, 1))
	if len(same) > 64 || !strings.Contains(same, `"unchanged":true`) || !strings.Contains(same, `"now":`) {
		t.Fatal("missing compact report")
	}
	summary := strings.Replace(strings.Replace(day, "day", "summary", 1), "2025-01-15", "2025-01-14", 1)
	if reply := get(summary); !strings.Contains(reply, `"available":false`) || !strings.Contains(reply, `"available":true`) {
		t.Fatal("missing history was indistinguishable from a reading")
	}
	var spans struct {
		Detail    bool
		Intervals [][]int64
	}
	reply = get(strings.Replace(day, "day", "intervals", 1))
	if json.Unmarshal([]byte(reply), &spans) != nil || !spans.Detail || len(spans.Intervals) != 1 ||
		len(spans.Intervals[0]) != 2 || spans.Intervals[0][1]-spans.Intervals[0][0] != 900000 {
		t.Fatal("expected one anonymous 15-minute interval")
	}
	after, err := os.ReadFile(path)
	if err != nil || !bytes.Equal(before, after) {
		t.Fatal("changed desktop history")
	}
	s.d.host.failed.Store(true)
	refused(get(day))
}

func TestLocalReportOffline(t *testing.T) {
	s := setupDemo(t)
	token := s.auth(t)
	id := s.pair(t, token)
	read := func() string {
		return s.post(t, "/api", token, encode(command{Op: "localReport", ID: id, Request: `{"v":1,"kind":"day","from":"2025-01-15","through":"2025-01-15","zone":"UTC"}`}), 200, nil)
	}
	if !strings.Contains(read(), "Editor") || s.phone.Command(`{"op":"mode","mode":"off"}`) != "{}" {
		t.Fatal("could not stop phone")
	}
	waitFor(t, func() bool {
		var status struct {
			Devices []struct{ Online, Paused bool }
		}
		return json.Unmarshal([]byte(s.post(t, "/api", token, `{"op":"status"}`, 200, nil)), &status) == nil &&
			len(status.Devices) == 1 && !status.Devices[0].Online && !status.Devices[0].Paused
	})
	if !strings.Contains(read(), "error") {
		t.Fatal("offline pairing allowed a desktop report")
	}
	s.post(t, "/api", token, `{"op":"mode","mode":"off"}`, 200, nil)
	if !strings.Contains(read(), "error") {
		t.Fatal("sharing off allowed a desktop report")
	}
}

func TestLocalReportDisconnectedDuringRead(t *testing.T) {
	started, resume := make(chan struct{}), make(chan struct{})
	s := setupDemoWithReport(t, func(ctx context.Context, raw string) string {
		close(started)
		select {
		case <-resume:
			return fakeReport(true, raw, time.Now())
		case <-ctx.Done():
			return problem("canceled")
		}
	})
	token := s.auth(t)
	id := s.pair(t, token)
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	done := make(chan string, 1)
	go func() {
		done <- s.d.run(ctx, command{Op: "localReport", ID: id, Request: `{"v":1,"kind":"day","from":"2025-01-15","through":"2025-01-15","zone":"UTC"}`})
	}()
	select {
	case <-started:
	case <-ctx.Done():
		t.Fatal("local read did not start")
	}
	s.post(t, "/api", token, encode(command{Op: "disconnect", ID: id}), 200, nil)
	close(resume)
	if reply := <-done; !strings.Contains(reply, "error") || strings.Contains(reply, "Editor") {
		t.Fatal("returned laptop activity after disconnect")
	}
}
