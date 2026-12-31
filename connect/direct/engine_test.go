//go:build integration

package direct

import (
	"bytes"
	"context"
	"encoding/json"
	"net"
	"sync"
	"testing"
	"time"

	"github.com/wrestle-R/HyprTrack-Android/connect/engine"
)

// Simulate an unavailable LAN without opening discovery sockets.
type offline struct{}

func (offline) Endpoint() string                               { return "" }
func (offline) AuthURL() string                                { return "" }
func (offline) Accept() (net.Conn, error)                      { return nil, net.ErrClosed }
func (offline) Dial(context.Context, string) (net.Conn, error) { return nil, net.ErrClosed }
func (offline) Close() error                                   { return nil }

type syntheticDevice struct {
	mu       sync.Mutex
	settings []byte
}

func (d *syntheticDevice) Load() []byte {
	d.mu.Lock()
	defer d.mu.Unlock()
	return bytes.Clone(d.settings)
}
func (d *syntheticDevice) Save(b []byte) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.settings = bytes.Clone(b)
}
func (*syntheticDevice) Query(s string) string { return s }
func (*syntheticDevice) Changed()              {}

func eventually(t *testing.T, what string, check func() bool) {
	t.Helper()
	deadline := time.Now().Add(12 * time.Second)
	for time.Now().Before(deadline) {
		if check() {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatal("timeout waiting for", what)
}

func TestConnectEngine(t *testing.T) {
	for name, blocked := range map[string]bool{"WebRTC": false, "WorkerRelay": true} {
		t.Run(name, func(t *testing.T) {
			exerciseEngine(t, config{url: worker(t, nil), loopback: true, blockDirect: blocked, directTimeout: 2 * time.Second})
		})
	}
}

func exerciseEngine(t *testing.T, cfg config) {
	adapters := map[string]engine.Factory{
		"local":  func(context.Context, engine.Options) (engine.Transport, error) { return offline{}, nil },
		"direct": func(ctx context.Context, o engine.Options) (engine.Transport, error) { return start(ctx, o, cfg) },
	}
	desktopState, phoneState := new(syntheticDevice), new(syntheticDevice)
	desktop := engine.New(desktopState, "Computer", true, adapters)
	defer desktop.Close()
	phone := engine.New(phoneState, "Phone", false, adapters)
	defer phone.Close()
	for _, n := range []*engine.Node{desktop, phone} {
		if n.Command(`{"op":"mode","mode":"direct"}`) != "{}" {
			t.Fatal("mode unavailable")
		}
	}
	var invite struct{ QR string }
	eventually(t, "desktop signaling", func() bool {
		return json.Unmarshal([]byte(desktop.Command(`{"op":"invite"}`)), &invite) == nil && invite.QR != ""
	})
	// Correct room and QR nonce, incorrect pinned desktop certificate.
	// Neither the signaling server nor the relay can authorize this peer.
	var forged map[string]any
	if err := json.Unmarshal([]byte(invite.QR), &forged); err != nil {
		t.Fatal("invalid QR")
	}
	forged["id"] = nonce()
	forgedQR, _ := json.Marshal(forged)
	wrong, _ := json.Marshal(map[string]string{"op": "pair", "qr": string(forgedQR)})
	if result := phone.Command(string(wrong)); result != `{"error":"device authentication failed"}` {
		t.Fatal("expected certificate mismatch")
	}
	pair, _ := json.Marshal(map[string]string{"op": "pair", "qr": invite.QR})
	done := make(chan string, 1)
	go func() { done <- phone.Command(string(pair)) }()
	type summary struct {
		ID      string
		Pending []struct{ ID string }
		Devices []struct {
			Online bool
			Route  string
		}
	}
	status := func(n *engine.Node) summary {
		var s summary
		if err := json.Unmarshal([]byte(n.Command(`{"op":"status"}`)), &s); err != nil {
			t.Fatal("invalid status")
		}
		return s
	}
	desktopID, phoneID := status(desktop).ID, status(phone).ID
	eventually(t, "confirmation prompt", func() bool {
		s := status(desktop)
		return len(s.Pending) == 1 && s.Pending[0].ID == phoneID && len(s.Devices) == 0
	})
	if desktop.Command(`{"op":"accept","id":"`+phoneID+`"}`) != "{}" {
		t.Fatal("confirmation failed")
	}
	select {
	case response := <-done:
		if response != "{}" {
			t.Fatal("pairing failed")
		}
	case <-time.After(8 * time.Second):
		t.Fatal("pairing blocked")
	}
	query := func(local *engine.Node, remote string) string {
		request, _ := json.Marshal(map[string]string{"op": "query", "id": remote, "request": `"` + marker + `"`})
		return local.Command(string(request))
	}
	verify := func(phone *engine.Node) {
		t.Helper()
		eventually(t, "bidirectional session", func() bool {
			ds, ps := status(desktop), status(phone)
			return len(ds.Devices) == 1 && ds.Devices[0].Online && len(ps.Devices) == 1 && ps.Devices[0].Online && ps.Devices[0].Route == "direct"
		})
		if query(desktop, phoneID) != `"`+marker+`"` || query(phone, desktopID) != `"`+marker+`"` {
			t.Fatal("bidirectional request failed")
		}
	}
	verify(phone)
	phone.Close()
	// Restore the actual engine's TLS pin and exporter, with no QR in memory.
	restored := engine.New(phoneState, "Phone", false, adapters)
	defer restored.Close()
	verify(restored)
	if desktop.Command(`{"op":"revoke","id":"`+phoneID+`"}`) != "{}" {
		t.Fatal("revocation failed")
	}
	if len(status(desktop).Devices) != 0 || query(desktop, phoneID) == `"`+marker+`"` {
		t.Fatal("revocation did not stop queries")
	}
	if bytes.Contains(phoneState.Load(), []byte(marker)) || bytes.Contains(desktopState.Load(), []byte(marker)) {
		t.Fatal("remote data in settings")
	}
}
