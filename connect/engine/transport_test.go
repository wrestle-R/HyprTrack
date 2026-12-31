package engine

import (
	"context"
	"net"
	"net/netip"
	"slices"
	"sync"
	"sync/atomic"
	"testing"
)

// Test only the engine side of an optional adapter. The synthetic route
// uses loopback and knows nothing about the application RPC protocol.
type testRemote struct {
	Transport
	server  *testRemote
	mu      sync.Mutex
	secrets []string
}

func (r *testRemote) SetSecrets(s []string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.secrets = slices.Clone(s)
}

func (r *testRemote) allows(s string) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	return slices.Contains(r.secrets, s)
}

func (r *testRemote) DialAuthorized(ctx context.Context, endpoint, secret string) (net.Conn, error) {
	if !r.server.allows(secret) {
		return nil, errAuth
	}
	return (&net.Dialer{}).DialContext(ctx, "tcp4", endpoint)
}

func (r *testRemote) AuthURL() string { return "https://example.invalid/synthetic" }

func TestAuthorizedTransportAndStrictLocalSwitch(t *testing.T) {
	var server *testRemote
	var wifi atomic.Bool
	factories := map[string]Factory{
		"local": func(ctx context.Context, o Options) (Transport, error) {
			return newLAN(ctx, o, func() []network {
				if o.Desktop || wifi.Load() {
					return []network{{subnet: netip.MustParsePrefix("127.0.0.1/32")}}
				}
				return nil
			}, nil), nil
		},
		"direct": func(ctx context.Context, o Options) (Transport, error) {
			l, _ := loopback(ctx, o)
			r := &testRemote{Transport: l, server: server}
			if o.Desktop {
				server = r
			}
			return r, nil
		},
	}
	dh, ph := &testHost{}, &testHost{}
	d := openNode(t, dh, true, factories)
	p := openNode(t, ph, false, factories)
	ok(t, d, command{Op: "mode", Mode: "direct"})
	ok(t, p, command{Op: "mode", Mode: "direct"})
	qr := inviteQR(t, d)
	var o offer
	if !decode([]byte(qr), &o) || !server.allows(o.Nonce) {
		t.Fatal("QR did not authorize signaling")
	}
	approve(t, d, p, qr)
	if server.allows(o.Nonce) {
		t.Fatal("redeemed nonce still accepted for signaling")
	}
	if state(t, p).Devices[0].Route != "direct" {
		t.Fatal("unexpected route")
	}
	var s settings
	decode(ph.Load(), &s)
	secret := s.Peers[d.id].Secret
	if !validToken(secret) || !server.allows(secret) || secret == o.Nonce {
		t.Fatal("session credential missing")
	}
	ok(t, p, command{Op: "mode", Mode: "local"})
	await(t, func() bool { return !online(t, d, p.id) })
	if state(t, p).AuthURL != "" || state(t, p).Mode != "local" {
		t.Fatal("remote adapter still active")
	}
	denied(t, p, command{Op: "pair", QR: qr})
	ok(t, p, command{Op: "mode", Mode: "direct"})
	await(t, func() bool { return online(t, d, p.id) && online(t, p, d.id) })
	// Trigger the same probe used on an idle heartbeat without waiting
	// through the sleep interval. Failed probes must not break the link.
	p.mu.Lock()
	remote := p.links[d.id]
	p.mu.Unlock()
	p.preferLocal(remote)
	if !online(t, p, d.id) || state(t, p).Devices[0].Route != "direct" {
		t.Fatal("probe disrupted active stream")
	}
	wifi.Store(true)
	p.preferLocal(remote)
	await(t, func() bool { return state(t, p).Devices[0].Route == "local" && state(t, d).Devices[0].Route == "local" })
	if p.Command(encode(command{Op: "query", ID: d.id, Request: "{}"})) != "{}" {
		t.Fatal("LAN handoff lost RPC")
	}
	ok(t, d, command{Op: "revoke", ID: "*"})
	if server.allows(secret) {
		t.Fatal("revoked signaling credential retained")
	}
}

func TestNoExternalListenersOrDials(t *testing.T) {
	for _, s := range []string{"192.168.2.4/24", "10.0.0.5/8", "172.19.10.1/12"} {
		if !allowed(netip.MustParsePrefix(s)) {
			t.Fatalf("expected private prefix %s", s)
		}
	}
	for _, s := range []string{"0.0.0.0/0", "127.0.0.1/8", "100.64.0.1/10", "192.168.1.1/8", "10.1.1.1/0", "172.16.0.2/8", "192.0.2.1/24", "224.0.0.251/24", "169.254.0.1/16", "::/0", "2001:db8::1/64"} {
		if allowed(netip.MustParsePrefix(s)) {
			t.Fatalf("unsafe prefix %s", s)
		}
	}
	lan, err := loopback(t.Context(), Options{})
	if err != nil {
		t.Fatal(err)
	}
	defer lan.Close()
	for _, s := range []string{"example.invalid:1234", "192.0.2.2:1234", "[::1]:1234", "127.0.0.1:0"} {
		if c, err := lan.Dial(t.Context(), randomToken()+"@"+s); c != nil || err != errUnavailable {
			t.Fatal("nonlocal endpoint allowed")
		}
	}
}
