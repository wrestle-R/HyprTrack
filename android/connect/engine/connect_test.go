package engine

import (
	"bytes"
	"context"
	"encoding/json"
	"net/netip"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

type testHost struct {
	mu     sync.Mutex
	secure []byte
	calls  atomic.Int32
	reply  string
}

func (h *testHost) Load() []byte  { h.mu.Lock(); defer h.mu.Unlock(); return bytes.Clone(h.secure) }
func (h *testHost) Save(b []byte) { h.mu.Lock(); defer h.mu.Unlock(); h.secure = bytes.Clone(b) }
func (h *testHost) Changed()      {}
func (h *testHost) Query(request string) string {
	h.calls.Add(1)
	if h.reply != "" {
		return h.reply
	}
	return request
}

// Exercise the production TCP listener, TLS, command and frame paths with
// an explicit loopback-only inventory. No real NIC or user data is used.
func loopback(ctx context.Context, o Options) (Transport, error) {
	return newLAN(ctx, o, func() []network { return []network{{subnet: netip.MustParsePrefix("127.0.0.1/32")}} }, nil), nil
}

func openNode(t testing.TB, h Host, desktop bool, factories map[string]Factory) *Node {
	t.Helper()
	name := "Synthetic phone"
	if desktop {
		name = "Synthetic desktop"
	}
	n := New(h, name, desktop, factories)
	t.Cleanup(n.Close)
	return n
}

func localNode(t testing.TB, h Host, desktop bool) *Node {
	t.Helper()
	n := openNode(t, h, desktop, map[string]Factory{"local": loopback})
	ok(t, n, command{Op: "mode", Mode: "local"})
	return n
}

func ok(t testing.TB, n *Node, c command) {
	t.Helper()
	if n.Command(encode(c)) != "{}" {
		t.Fatalf("%s failed", c.Op)
	}
}

func hasError(result string) bool {
	var v struct{ Error string }
	return json.Unmarshal([]byte(result), &v) == nil && v.Error != ""
}

func denied(t testing.TB, n *Node, c command) {
	t.Helper()
	if !hasError(n.Command(encode(c))) {
		t.Fatalf("expected %s to fail", c.Op)
	}
}

func state(t testing.TB, n *Node) status {
	t.Helper()
	var s status
	if !decode([]byte(n.Command(`{"op":"status"}`)), &s) || !validToken(s.ID) {
		t.Fatal("invalid status")
	}
	return s
}

func inviteQR(t testing.TB, n *Node) string {
	t.Helper()
	var v struct{ QR string }
	if !decode([]byte(n.Command(`{"op":"invite"}`)), &v) || v.QR == "" {
		t.Fatal("missing invite")
	}
	return v.QR
}

func await(t testing.TB, condition func() bool) {
	t.Helper()
	end := time.Now().Add(5 * time.Second)
	for !condition() {
		if time.Now().After(end) {
			t.Fatal("state change timed out")
		}
		time.Sleep(5 * time.Millisecond)
	}
}

func async(n *Node, c command) <-chan string {
	ch := make(chan string, 1)
	go func() { ch <- n.Command(encode(c)) }()
	return ch
}

func get(t testing.TB, ch <-chan string) string {
	t.Helper()
	select {
	case v := <-ch:
		return v
	case <-time.After(5 * time.Second):
		t.Fatal("command timed out")
		return ""
	}
}

func online(t testing.TB, n *Node, id string) bool {
	for _, d := range state(t, n).Devices {
		if d.ID == id {
			return d.Online
		}
	}
	return false
}

func approve(t testing.TB, d, p *Node, qr string) {
	t.Helper()
	done := async(p, command{Op: "pair", QR: qr})
	await(t, func() bool { return len(state(t, d).Pending) == 1 })
	s := state(t, d)
	if s.Pending[0].Name != "Synthetic phone" || s.Pending[0].ID != p.id {
		t.Fatal("wrong pending identity")
	}
	denied(t, p, command{Op: "query", ID: d.id, Request: `{}`})
	denied(t, d, command{Op: "query", ID: p.id, Request: `{}`})
	ok(t, d, command{Op: "accept", ID: p.id})
	if get(t, done) != "{}" {
		t.Fatal("pair failed after approval")
	}
	await(t, func() bool { return online(t, p, d.id) && online(t, d, p.id) })
}

func TestMutualPairingLiveQueriesAndRestart(t *testing.T) {
	desktop := &testHost{reply: `{"day":"synthetic-only","chart":"` + strings.Repeat("0123456789", 1600) + `"}`}
	phone := &testHost{reply: `{"phone":"synthetic-only"}`}
	d, p := localNode(t, desktop, true), localNode(t, phone, false)
	qr := inviteQR(t, d)
	var o offer
	if !decode([]byte(qr), &o) || o.ID != d.id || o.Name != "Synthetic desktop" || !validToken(o.Nonce) || o.Expires <= time.Now().Unix() {
		t.Fatal("bad QR metadata")
	}
	if strings.Contains(qr, base64url.EncodeToString(d.state.Seed)) || strings.Contains(qr, "Secret") {
		t.Fatal("private data in QR")
	}
	approve(t, d, p, qr)
	denied(t, p, command{Op: "pair", QR: qr})
	denied(t, d, command{Op: "accept", ID: p.id})
	beforeD, beforeP := desktop.Load(), phone.Load()
	queryD := command{Op: "query", ID: d.id, Request: `{"range":"synthetic-only"}`}
	queryP := command{Op: "query", ID: p.id, Request: `{"total":true}`}
	a, b := async(d, queryP), async(p, queryD)
	if get(t, a) != phone.reply || get(t, b) != desktop.reply {
		t.Fatal("response was altered")
	}
	if !bytes.Equal(beforeD, desktop.Load()) || !bytes.Equal(beforeP, phone.Load()) {
		t.Fatal("query changed persisted state")
	}
	for _, data := range [][]byte{beforeD, beforeP} {
		if bytes.Contains(data, []byte(o.Nonce)) || bytes.Contains(data, []byte("synthetic-only")) {
			t.Fatal("QR nonce or activity persisted")
		}
	}
	ok(t, p, command{Op: "rename", ID: d.id, Name: "Studio"})
	p.Close()
	denied(t, p, queryD)
	await(t, func() bool { return !online(t, d, p.id) })
	p = localNode(t, phone, false)
	await(t, func() bool { return online(t, p, d.id) && online(t, d, p.id) })
	if got := state(t, p).Devices[0]; got.Name != "Studio" || got.Route != "local" || got.Latency < 1 || got.LastConnected <= 0 || got.Platform != platform(runtime.GOOS) {
		t.Fatal("reconnect lost settings or diagnostics")
	}
	if p.Command(encode(queryD)) != desktop.reply {
		t.Fatal("restored RPC failed")
	}
	ok(t, p, command{Op: "disconnect", ID: d.id})
	await(t, func() bool { return !online(t, d, p.id) })
	denied(t, p, queryD)
	ok(t, p, command{Op: "reconnect", ID: d.id})
	await(t, func() bool { return online(t, p, d.id) })
	ok(t, d, command{Op: "revoke", ID: p.id})
	await(t, func() bool { return !online(t, p, d.id) })
	if len(state(t, d).Devices) != 0 {
		t.Fatal("revoked peer still stored")
	}
	denied(t, d, queryP)
	denied(t, p, command{Op: "pair", QR: qr})
	ok(t, p, command{Op: "revoke", ID: "*"})
	if len(state(t, p).Devices) != 0 {
		t.Fatal("disconnect all failed")
	}
}

func TestCancelPairDropsCodeAndPendingApprovalWithoutIssuingAnother(t *testing.T) {
	d := localNode(t, &testHost{}, true)
	p := localNode(t, &testHost{}, false)
	cancel := command{Op: "cancelPair"}
	denied(t, p, cancel)
	qr := inviteQR(t, d)
	ok(t, d, cancel)
	ok(t, d, cancel)
	denied(t, p, command{Op: "pair", QR: qr})

	qr = inviteQR(t, d)
	done := async(p, command{Op: "pair", QR: qr})
	await(t, func() bool { return len(state(t, d).Pending) == 1 })
	ok(t, d, cancel)
	if !hasError(get(t, done)) {
		t.Fatal("pairing succeeded after cancellation")
	}
	denied(t, d, command{Op: "accept", ID: p.id})
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.invite != nil || d.pending != nil || len(d.state.Peers) != 0 {
		t.Fatal("cancel left a live invitation or changed paired devices")
	}
}

func TestInvitationEnforcesPinNonceExpiryAndApproval(t *testing.T) {
	h := &testHost{}
	d, p := localNode(t, h, true), localNode(t, &testHost{}, false)
	qr := inviteQR(t, d)
	var o offer
	decode([]byte(qr), &o)
	for _, change := range []func(*offer){
		func(o *offer) { o.ID = randomToken() },
		func(o *offer) { o.Expires = time.Now().Add(-time.Second).Unix() },
		func(o *offer) { o.Nonce = randomToken() },
		func(o *offer) { o.Name = "Counterfeit desktop" },
		func(o *offer) { o.Version++ },
		func(o *offer) { o.Mode = "direct" },
	} {
		copy := o
		change(&copy)
		denied(t, p, command{Op: "pair", QR: encode(copy)})
	}
	replaced := qr
	qr = inviteQR(t, d)
	denied(t, p, command{Op: "pair", QR: replaced})
	done := async(p, command{Op: "pair", QR: qr})
	await(t, func() bool { return len(state(t, d).Pending) == 1 })
	other := localNode(t, &testHost{}, false)
	denied(t, other, command{Op: "pair", QR: qr})
	denied(t, d, command{Op: "accept", ID: other.id})
	ok(t, d, command{Op: "reject", ID: p.id})
	if !hasError(get(t, done)) {
		t.Fatal("rejection ignored")
	}
	denied(t, p, command{Op: "pair", QR: qr})
	if len(state(t, d).Devices) > 0 || len(state(t, d).Pending) > 0 || h.calls.Load() != 0 {
		t.Fatal("unauthorized access")
	}
	// Expire the server reservation even with a valid future client clock.
	qr = inviteQR(t, d)
	d.mu.Lock()
	d.invite.expires = time.Now().Add(-time.Second)
	d.mu.Unlock()
	denied(t, p, command{Op: "pair", QR: qr})
}

func TestMultipleDevicesRevokeAndModeIsolation(t *testing.T) {
	var starts atomic.Int32
	factories := map[string]Factory{
		"local": func(ctx context.Context, o Options) (Transport, error) { starts.Add(1); return loopback(ctx, o) },
		"direct": func(context.Context, Options) (Transport, error) {
			t.Error("disabled transport started")
			return nil, errUnavailable
		},
	}
	d := openNode(t, &testHost{}, true, factories)
	if state(t, d).Mode != "off" || starts.Load() != 0 {
		t.Fatal("standalone startup did network work")
	}
	denied(t, d, command{Op: "invite"})
	denied(t, d, command{Op: "mode", Mode: "tailscale"})
	denied(t, d, command{Op: "mode", Mode: "auto"})
	ok(t, d, command{Op: "mode", Mode: "local"})
	ok(t, d, command{Op: "mode", Mode: "local"})
	if starts.Load() != 1 {
		t.Fatal("mode was not idempotent")
	}
	a, b := localNode(t, &testHost{}, false), localNode(t, &testHost{}, false)
	approve(t, d, a, inviteQR(t, d))
	approve(t, d, b, inviteQR(t, d))
	ok(t, d, command{Op: "revoke", ID: a.id})
	await(t, func() bool { return !online(t, a, d.id) })
	if !online(t, b, d.id) || !online(t, d, b.id) {
		t.Fatal("revoked wrong device")
	}
	c := localNode(t, &testHost{}, false)
	waiting := async(c, command{Op: "pair", QR: inviteQR(t, d)})
	await(t, func() bool { return len(state(t, d).Pending) == 1 })
	ok(t, d, command{Op: "mode", Mode: "off"})
	if !hasError(get(t, waiting)) {
		t.Fatal("approval crossed mode change")
	}
	await(t, func() bool { return !online(t, b, d.id) })
	if len(state(t, d).Pending) != 0 || len(state(t, d).Devices) != 1 {
		t.Fatal("incorrect peers after disable")
	}
	denied(t, d, command{Op: "accept", ID: c.id})
	denied(t, d, command{Op: "invite"})
	d.Close()
	d.Close()
}

type blockedHost struct {
	testHost
	started, canceled chan bool
}

func (h *blockedHost) QueryContext(ctx context.Context, s string) string {
	if s != `{"slow":true}` {
		return s
	}
	h.started <- true
	<-ctx.Done()
	h.canceled <- true
	return `{"private":"late response"}`
}

func TestCancellationAndDisconnectDiscardReplies(t *testing.T) {
	h := &blockedHost{started: make(chan bool, 2), canceled: make(chan bool, 2)}
	d, p := localNode(t, h, true), localNode(t, &testHost{}, false)
	approve(t, d, p, inviteQR(t, d))
	for _, op := range []string{"cancel", "disconnect"} {
		waiting := async(p, command{Op: "query", ID: d.id, Token: "view", Request: `{"slow":true}`})
		select {
		case <-h.started:
		case <-time.After(time.Second):
			t.Fatal("RPC did not start")
		}
		if p.Command(encode(command{Op: "query", ID: d.id, Request: `[123]`})) != `[123]` {
			t.Fatal("other calls stalled")
		}
		ok(t, p, command{Op: op, ID: d.id, Token: "view"})
		if !hasError(get(t, waiting)) {
			t.Fatal("received stale response")
		}
		select {
		case <-h.canceled:
		case <-time.After(time.Second):
			t.Fatal("source query not canceled")
		}
	}
}

func TestCorruptStateFailsClosed(t *testing.T) {
	h := &testHost{secure: []byte("invalid")}
	n := openNode(t, h, true, nil)
	denied(t, n, command{Op: "mode", Mode: "local"})
	if string(h.Load()) != "invalid" {
		t.Fatal("overwrote unreadable credentials")
	}
}

func TestAbandonedApprovalIsRemoved(t *testing.T) {
	d, p := localNode(t, &testHost{}, true), localNode(t, &testHost{}, false)
	qr := inviteQR(t, d)
	waiting := async(p, command{Op: "pair", QR: qr})
	await(t, func() bool { return len(state(t, d).Pending) == 1 })
	ok(t, p, command{Op: "mode", Mode: "off"})
	if !hasError(get(t, waiting)) {
		t.Fatal("abandoned pairing succeeded")
	}
	await(t, func() bool { return len(state(t, d).Pending) == 0 })
	denied(t, d, command{Op: "accept", ID: p.id})
	ok(t, p, command{Op: "mode", Mode: "local"})
	denied(t, p, command{Op: "pair", QR: qr})
}
