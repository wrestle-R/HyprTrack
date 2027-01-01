// Run only in the disposable, manually triggered Android connection test.
// The runner transfers a QR image and the expected public phone identity.
// Reports in both directions must go over the selected network connection.
package main

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync/atomic"
	"time"

	qr "github.com/skip2/go-qrcode"
	"github.com/wrestle-R/HyprTrack/android/connect/direct"
	"github.com/wrestle-R/HyprTrack/android/connect/engine"
	"github.com/wrestle-R/HyprTrack/connect/reports"
)

type desktop struct {
	path      string
	intervals atomic.Bool
	timelines atomic.Int32
	wrapped   atomic.Int32
}

func (h *desktop) Load() []byte { return nil }
func (h *desktop) Save([]byte)  {}
func (h *desktop) Changed()     {}
func (h *desktop) Query(q string) string {
	var req struct{ Kind, From, Through string }
	if json.Unmarshal([]byte(q), &req) == nil {
		switch req.Kind {
		case "intervals":
			h.intervals.Store(true)
		case "wrapped":
			h.wrapped.Add(1)
		case "timeline":
			if req.From == "" || req.From != req.Through {
				panic("requested unnecessary session history")
			}
			h.timelines.Add(1)
		}
	}
	result := reports.Query(h.path, q)
	if req.Kind == "wrapped" && strings.Contains(result, "OnlyNetworkProbe") {
		panic("Wrapped leaked a network app identifier")
	}
	if strings.Contains(result, "never transmit") {
		panic("a window title reached the response")
	}
	return result
}

func localOnly() bool {
	return os.Getenv("PROBE_PATH") == "local" || os.Getenv("PROBE_PATH") == "dashboard"
}

// The public probes must actually use the selected service.
type offline struct{}

func (offline) Endpoint() string                               { return "" }
func (offline) AuthURL() string                                { return "" }
func (offline) Accept() (net.Conn, error)                      { return nil, net.ErrClosed }
func (offline) Dial(context.Context, string) (net.Conn, error) { return nil, net.ErrClosed }
func (offline) Close() error                                   { return nil }

// AVD forwards this address to host loopback. The phone uses the regular
// on-link dialer. Only the disposable Linux peer knows about the emulator.
// No test port is exposed to other machines on the runner's network.
type emulatorLAN struct{ net.Listener }

func (l emulatorLAN) Endpoint() string {
	return fmt.Sprintf("10.0.2.2:%d", l.Addr().(*net.TCPAddr).Port)
}
func (emulatorLAN) AuthURL() string                                { return "" }
func (emulatorLAN) Dial(context.Context, string) (net.Conn, error) { return nil, net.ErrClosed }

func localTransport(ctx context.Context, _ engine.Options) (engine.Transport, error) {
	if !localOnly() {
		return offline{}, nil
	}
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	context.AfterFunc(ctx, func() { l.Close() })
	return emulatorLAN{l}, nil
}

type transport struct{ engine.AuthorizedTransport }

func (t transport) Accept() (net.Conn, error) {
	c, err := t.AuthorizedTransport.Accept()
	if err == nil {
		path := os.Getenv("PROBE_PATH")
		turn := false
		if s, ok := c.(interface{ ViaTURN() bool }); ok {
			turn = s.ViaTURN()
		}
		if path == "turn" && !turn {
			c.Close()
			return nil, errors.New("selected ICE pair was not relayed")
		}
		if path == "peer" && (turn || c.LocalAddr().Network() != "webrtc") {
			c.Close()
			return nil, errors.New("peer WebRTC required, relay refused")
		}
		switch c.LocalAddr().Network() {
		case "pipe":
			fmt.Println("Encrypted Worker relay accepted")
		case "webrtc":
			if path == "relay" {
				panic("relay was required")
			}
			if turn {
				fmt.Println("TURN WebRTC accepted (relay/relay)")
			} else {
				fmt.Println("Direct WebRTC accepted")
			}
		default:
			c.Close()
			return nil, errors.New("unexpected stream")
		}
	}
	return c, err
}

func check(err error) {
	if err != nil {
		panic(err)
	}
}
func wait(label string, limit time.Duration, ready func() bool) {
	end := time.Now().Add(limit)
	for time.Now().Before(end) {
		if ready() {
			return
		}
		time.Sleep(100 * time.Millisecond)
	}
	panic("Timed out waiting for " + label)
}
func main() {
	if os.Getenv("GITHUB_ACTIONS") != "true" || os.Getenv("HYPRTRACK_SIGNAL_URL") != "https://hyprtrack-connect.vidyoyo.workers.dev" {
		panic("manual probe only")
	}
	mode := "direct"
	if localOnly() {
		mode = "local"
	} else {
		direct.SignalURL = os.Getenv("HYPRTRACK_SIGNAL_URL")
	}
	dir := os.Args[1]
	path := filepath.Join(dir, "fixture.db")
	db, err := sql.Open("sqlite", path)
	check(err)
	for _, schema := range []string{"../collector/network-schema.sql", "reports/testdata/desktop.sql"} {
		b, err := os.ReadFile(schema)
		check(err)
		_, err = db.Exec(string(b))
		check(err)
	}
	// The transport benchmark always uses a fixed UTC date. The UI test
	// shows Yesterday in the actual phone's time zone, including on DST days.
	dashboard := os.Getenv("PROBE_PATH") == "dashboard"
	seed := func(date, zone, app string) {
		loc, err := time.LoadLocation(zone)
		check(err)
		start, err := time.ParseInLocation("2006-01-02 15:04", date+" 08:00", loc)
		check(err)
		_, err = db.Exec("INSERT INTO activity_samples(sampled_at,ended_at,app_class,window_title,window_full) VALUES(?,?,?,'never transmit','never transmit')", start.Format(time.RFC3339), start.Add(23*time.Minute).Format(time.RFC3339), app)
		check(err)
		if dashboard {
			_, err = db.Exec("INSERT INTO network_samples VALUES(?, 'OnlyNetworkProbe', 'OnlyNetworkProbe', 'app', 100003, 497)", start.Unix())
			check(err)
		}
		check(db.Close())
	}
	if !dashboard {
		seed("2025-01-05", "UTC", "editor")
	}
	host := &desktop{path: path}
	node := engine.New(host, "Linux fixture", true, map[string]engine.Factory{
		"local": localTransport,
		"direct": func(ctx context.Context, o engine.Options) (engine.Transport, error) {
			t, err := direct.Start(ctx, o)
			if err != nil {
				return nil, err
			}
			return transport{t.(engine.AuthorizedTransport)}, nil
		},
	})
	defer node.Close()
	command := func(op, id, request string) string {
		b, _ := json.Marshal(map[string]string{"op": op, "id": id, "request": request})
		return node.Command(string(b))
	}
	b, _ := json.Marshal(map[string]string{"op": "mode", "mode": mode})
	if node.Command(string(b)) != "{}" {
		panic("requested connection unavailable")
	}
	var invitation struct{ QR string }
	wait("invitation", 30*time.Second, func() bool {
		return json.Unmarshal([]byte(command("invite", "", "")), &invitation) == nil && invitation.QR != ""
	})
	check(qr.WriteFile(invitation.QR, qr.Medium, 1000, filepath.Join(dir, "qr.png")))
	check(os.Rename(filepath.Join(dir, "qr.png"), filepath.Join(dir, "scan.png")))
	var expected struct{ ID, Date, Zone string }
	wait("Android identity", 55*time.Second, func() bool {
		data, err := os.ReadFile(filepath.Join(dir, "identity"))
		return err == nil && json.Unmarshal(data, &expected) == nil && regexp.MustCompile("^[A-Za-z0-9_-]{43}$").MatchString(expected.ID)
	})
	if dashboard {
		seed(expected.Date, expected.Zone, "DeskEditor")
	}
	wait("pinned Android handshake", 55*time.Second, func() bool {
		var s struct{ Pending []struct{ ID string } }
		return json.Unmarshal([]byte(command("status", "", "")), &s) == nil && len(s.Pending) == 1 && s.Pending[0].ID == expected.ID
	})
	if command("accept", expected.ID, "") != "{}" {
		panic("approval failed")
	}
	fmt.Println("Accepted the expected phone")
	wait("selected route", 20*time.Second, func() bool {
		var s struct {
			Devices []struct {
				ID, Route string
				Online    bool
			}
		}
		return json.Unmarshal([]byte(command("status", "", "")), &s) == nil &&
			len(s.Devices) == 1 && s.Devices[0].ID == expected.ID && s.Devices[0].Online && s.Devices[0].Route == mode
	})
	fmt.Println("Peer confirmed the selected connection mode:", mode)
	request, _ := json.Marshal(map[string]any{"v": 1, "kind": "day", "from": expected.Date, "through": expected.Date, "zone": expected.Zone})
	wait("phone report", 20*time.Second, func() bool {
		var result struct{ Days []struct{ MS int64 } }
		return json.Unmarshal([]byte(command("query", expected.ID, string(request))), &result) == nil && len(result.Days) == 1 && result.Days[0].MS > 0
	})
	fmt.Println("Android report read on Linux")
	wait("end of Android measurements", 60*time.Second, func() bool {
		_, err := os.Stat(filepath.Join(dir, "complete"))
		return err == nil
	})
	if dashboard && !host.intervals.Load() {
		panic("Combined did not request the desktop intervals")
	}
	if dashboard && host.wrapped.Load() != 1 {
		panic("expected one Wrapped continuation")
	}
	if dashboard && host.timelines.Load() != 1 {
		panic("expected a single one-day timeline for the session comparison")
	}
	if command("revoke", expected.ID, "") != "{}" {
		panic("revoke failed")
	}
	var result struct{ Error string }
	check(json.Unmarshal([]byte(command("query", expected.ID, string(request))), &result))
	if result.Error == "" {
		panic("revoked phone still accessible")
	}
	fmt.Println("Revocation verified")
}
