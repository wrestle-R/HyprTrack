//go:build ts_omit_logtail && ts_omit_netlog && ts_omit_cachenetmap && ts_omit_portmapper

package mesh

import (
	"bytes"
	"context"
	"encoding/json"
	"net"
	"slices"
	"sync"
	"testing"
	"time"

	"github.com/wrestle-R/HyprTrack/android/connect/engine"
)

// No LAN path. The phone must reconnect through the embedded node itself.
type noLocal struct{}

func (noLocal) Endpoint() string                               { return "" }
func (noLocal) AuthURL() string                                { return "" }
func (noLocal) Accept() (net.Conn, error)                      { return nil, net.ErrClosed }
func (noLocal) Dial(context.Context, string) (net.Conn, error) { return nil, net.ErrClosed }
func (noLocal) Close() error                                   { return nil }

type privateHost struct {
	sync.Mutex
	data []byte
}

func (h *privateHost) Load() []byte              { h.Lock(); defer h.Unlock(); return bytes.Clone(h.data) }
func (h *privateHost) Save(b []byte)             { h.Lock(); defer h.Unlock(); h.data = bytes.Clone(b) }
func (*privateHost) Query(request string) string { return request }
func (*privateHost) Changed()                    {}

func TestPairedReportsOverEmbeddedNetwork(t *testing.T) {
	control := controlServer(t)
	factories := map[string]engine.Factory{
		"local": func(context.Context, engine.Options) (engine.Transport, error) { return noLocal{}, nil },
		"tailscale": func(ctx context.Context, o engine.Options) (engine.Transport, error) {
			return start(ctx, o, control.HTTPTestServer.URL)
		},
	}
	type status struct {
		ID, AuthURL, Mode string
		Pending           []struct{ ID string }
		Devices           []struct {
			Online bool
			Route  string
		}
	}
	get := func(n *engine.Node) status {
		var s status
		if json.Unmarshal([]byte(n.Command(`{"op":"status"}`)), &s) != nil {
			t.Fatal("invalid status")
		}
		return s
	}
	wait := func(stage string, fn func() bool) {
		t.Helper()
		until := time.Now().Add(20 * time.Second)
		for time.Now().Before(until) {
			if fn() {
				return
			}
			time.Sleep(30 * time.Millisecond)
		}
		t.Fatal("timeout during " + stage)
	}
	enroll := func(h *privateHost, name string, server bool) *engine.Node {
		n := engine.New(h, name, server, factories)
		t.Cleanup(n.Close)
		if n.Command(`{"op":"mode","mode":"tailscale"}`) != "{}" {
			t.Fatal("enable failed")
		}
		wait("login", func() bool { return get(n).AuthURL != "" })
		if !control.CompleteAuth(get(n).AuthURL) {
			t.Fatal("synthetic sign-in failed")
		}
		wait("authorization", func() bool { return get(n).AuthURL == "" })
		return n
	}
	laptop, handset := new(privateHost), new(privateHost)
	d := enroll(laptop, "Test computer", true)
	p := enroll(handset, "Test phone", false)
	t.Log("Two embedded nodes authorized by the isolated Tailscale test control")
	var offer struct{ QR string }
	wait("invitation", func() bool {
		return json.Unmarshal([]byte(d.Command(`{"op":"invite"}`)), &offer) == nil && offer.QR != ""
	})
	req, _ := json.Marshal(map[string]string{"op": "pair", "qr": offer.QR})
	phoneID, computerID := get(p).ID, get(d).ID
	joined := make(chan string, 1)
	go func() { joined <- p.Command(string(req)) }()
	wait("pairing", func() bool {
		select {
		case <-joined:
			t.Fatal("pairing ended before desktop confirmation")
		default:
		}
		pending := get(d).Pending
		return len(pending) == 1 && pending[0].ID == phoneID
	})
	if d.Command(`{"op":"accept","id":"`+phoneID+`"}`) != "{}" || <-joined != "{}" {
		t.Fatal("confirmation failed")
	}
	t.Log("QR invitation confirmed over userspace TCP with LAN disabled")
	const marker = "private-report-marker"
	body := `{"label":"` + marker + `"}`
	query := func(n *engine.Node, id string) bool {
		b, _ := json.Marshal(map[string]string{"op": "query", "request": body, "id": id})
		return n.Command(string(b)) == body
	}
	online := func(n *engine.Node) bool {
		peers := get(n).Devices
		return len(peers) == 1 && peers[0].Online && peers[0].Route == "tailscale"
	}
	wait("online", func() bool { return online(p) && online(d) })
	var samples []time.Duration
	for range 21 {
		before := time.Now()
		if !query(p, computerID) {
			t.Fatal("report unavailable")
		}
		samples = append(samples, time.Since(before))
	}
	slices.Sort(samples)
	t.Logf("21 local embedded RPCs, median %s, p95 %s", samples[10], samples[19])
	if !query(d, phoneID) {
		t.Fatal("phone report unavailable")
	}
	p.Close()
	wait("disconnect", func() bool { return !online(d) })
	resumed := engine.New(handset, "Test phone", false, factories)
	defer resumed.Close()
	if migrated := get(resumed); migrated.Mode != "local" || migrated.ID != phoneID || len(migrated.Devices) != 1 || migrated.AuthURL != "" {
		t.Fatal("migration should preserve the pairing without automatically starting the embedded network")
	}
	// Exercise the old adapter explicitly in this isolated fixture.
	if resumed.Command(`{"op":"mode","mode":"tailscale"}`) != "{}" {
		t.Fatal("restore adapter")
	}
	wait("restore", func() bool { return online(resumed) && online(d) })
	if !query(resumed, computerID) || control.NumNodes() != 2 {
		t.Fatal("node identity not restored")
	}
	t.Log("Restarted phone rejoined with its original identity and fetched a fresh report")
	if d.Command(`{"op":"revoke","id":"`+phoneID+`"}`) != "{}" || query(d, phoneID) {
		t.Fatal("revocation failed")
	}
	if bytes.Contains(laptop.Load(), []byte(marker)) || bytes.Contains(handset.Load(), []byte(marker)) {
		t.Fatal("report persisted in settings")
	}
	t.Log("Revocation denied further queries. No report marker in either settings snapshot.")
}

func TestEndpointWait(t *testing.T) {
	for _, scenario := range []string{"ready", "disabled", "sign-in", "canceled"} {
		t.Run(scenario, func(t *testing.T) {
			life, stop := context.WithCancel(t.Context())
			defer stop()
			ctx, cancel := context.WithCancel(t.Context())
			defer cancel()
			tr := &transport{ctx: life, updated: make(chan struct{})}
			done := make(chan error, 1)
			go func() { done <- tr.waitForEndpoint(ctx) }()
			select {
			case <-done:
				t.Fatal("connection attempt ended before transition")
			case <-time.After(20 * time.Millisecond):
			}
			switch scenario {
			case "ready":
				tr.publish("ts1-1", "")
			case "disabled":
				stop()
			case "sign-in":
				tr.publish("", "https://login.tailscale.com/auth/fixture")
			case "canceled":
				cancel()
			}
			select {
			case err := <-done:
				if (err == nil) != (scenario == "ready") {
					t.Fatal("wrong readiness")
				}
			case <-time.After(time.Second):
				t.Fatal("stuck waiting for state")
			}
		})
	}
}
