//go:build linux

package reports

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"github.com/wrestle-R/HyprTrack/android/connect/engine"
)

type measuredHost struct{ path string }

func (h measuredHost) Load() []byte            { return nil }
func (h measuredHost) Save([]byte)             {}
func (h measuredHost) Changed()                {}
func (h measuredHost) Query(raw string) string { return Query(h.path, raw) }

type trafficCounters struct{ sent, received atomic.Int64 }
type measuredConn struct {
	net.Conn
	*trafficCounters
}

func (c measuredConn) Write(b []byte) (int, error) {
	n, e := c.Conn.Write(b)
	c.sent.Add(int64(n))
	return n, e
}
func (c measuredConn) Read(b []byte) (int, error) {
	n, e := c.Conn.Read(b)
	c.received.Add(int64(n))
	return n, e
}

type measuredRoute struct {
	net.Listener
	*trafficCounters
}

func (r measuredRoute) Endpoint() string { return r.Addr().String() }
func (r measuredRoute) AuthURL() string  { return "" }
func (r measuredRoute) Dial(ctx context.Context, _ string) (net.Conn, error) {
	c, e := (&net.Dialer{}).DialContext(ctx, "tcp4", r.Endpoint())
	if e != nil {
		return nil, e
	}
	return measuredConn{c, r.trafficCounters}, nil
}

// Two real engines over a loopback-only link. Count at one endpoint just
// below TLS so the same bytes are never counted twice.
func TestReportTraffic(t *testing.T) {
	if os.Getenv("HYPRTRACK_TRAFFIC_FIXTURE") != "1" {
		t.Skip("opt-in synthetic database")
	}
	dir, err := os.MkdirTemp(".", ".scale-")
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(dir)
	if log, e := exec.Command("python3", "testdata/grow.py", dir, "40").CombinedOutput(); e != nil {
		t.Fatalf("%v %s", e, log)
	}
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	count := new(trafficCounters)
	routes := map[string]engine.Factory{"local": func(context.Context, engine.Options) (engine.Transport, error) {
		return measuredRoute{listener, count}, nil
	}}
	host := measuredHost{filepath.Join(dir, "synthetic.db")}
	d := engine.New(host, "Computer", true, routes)
	defer d.Close()
	p := engine.New(host, "Phone", false, routes)
	defer p.Close()
	for _, n := range []*engine.Node{d, p} {
		if n.Command(`{"op":"mode","mode":"local"}`) != "{}" {
			t.Fatal("local mode")
		}
	}
	var offer struct{ QR string }
	if json.Unmarshal([]byte(d.Command(`{"op":"invite"}`)), &offer) != nil || offer.QR == "" {
		t.Fatal("offer")
	}
	var status struct {
		ID      string
		Pending []struct{ ID string }
	}
	raw, _ := json.Marshal(map[string]string{"op": "pair", "qr": offer.QR})
	done := make(chan string, 1)
	go func() { done <- p.Command(string(raw)) }()
	until := time.Now().Add(5 * time.Second)
	for len(status.Pending) == 0 {
		if time.Now().After(until) {
			t.Fatal("waiting for approval")
		}
		time.Sleep(time.Millisecond)
		if json.Unmarshal([]byte(d.Command(`{"op":"status"}`)), &status) != nil {
			t.Fatal("status")
		}
	}
	if d.Command(fmt.Sprintf(`{"op":"accept","id":"%s"}`, status.Pending[0].ID)) != "{}" || <-done != "{}" {
		t.Fatal("pairing")
	}
	t.Logf("pair tx=%d rx=%d", count.sent.Load(), count.received.Load())
	for _, r := range []struct{ kind, from string }{{"day", "31"}, {"intervals", "31"}, {"timeline", "31"}, {"summary", "25"}, {"intervals", "25"}, {"summary", "02"}, {"intervals", "02"}} {
		tags := map[int]string{}
		for pass := 0; pass < 2; pass++ {
			if r.kind == "timeline" && pass == 1 {
				continue
			}
			start, stop := count.sent.Load(), count.received.Load()
			cursor := 0
			for {
				q := map[string]any{"v": 1, "kind": r.kind, "from": "2025-12-" + r.from, "through": "2025-12-31", "zone": "Asia/Kolkata", "cursor": cursor}
				if r.kind != "timeline" {
					q["tag"] = tags[cursor]
				}
				request, _ := json.Marshal(q)
				cmd, _ := json.Marshal(map[string]string{"op": "query", "id": status.ID, "request": string(request)})
				var page struct {
					V, Next         int
					More, Unchanged bool
					Tag             string
				}
				if json.Unmarshal([]byte(p.Command(string(cmd))), &page) != nil || page.V != 1 || page.Unchanged != (pass == 1) {
					t.Fatal("page", r.kind, pass)
				}
				if pass == 1 {
					next := -1
					for c := range tags {
						if c > cursor && (next == -1 || c < next) {
							next = c
						}
					}
					if next < 0 {
						break
					}
					cursor = next
				} else {
					tags[cursor] = page.Tag
					if !page.More {
						break
					}
					if page.Next <= cursor || page.Next > 100000 {
						t.Fatal("cursor")
					}
					cursor = page.Next
				}
			}
			t.Logf("%s from Dec %s pass=%d pages=%d tx=%d rx=%d", r.kind, r.from, pass, len(tags), count.sent.Load()-start, count.received.Load()-stop)
		}
	}
}
