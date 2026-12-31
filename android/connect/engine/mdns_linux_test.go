package engine

import (
	"context"
	"net"
	"net/netip"
	"sync/atomic"
	"testing"
)

// Exercise multicast only on the loopback interface with a disposable UDP
// port, far from real mDNS traffic. The old desktop IP disappears entirely.
func TestMDNSRediscoveryOnAddressChange(t *testing.T) {
	iface, err := net.InterfaceByName("lo")
	if err != nil {
		t.Fatal(err)
	}
	port, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	group := &net.UDPAddr{IP: mdnsGroup.IP, Port: port.LocalAddr().(*net.UDPAddr).Port}
	port.Close()

	var moved atomic.Bool
	var desktop *lan
	factories := map[string]Factory{"local": func(ctx context.Context, o Options) (Transport, error) {
		inventory := func() []network {
			addr := "127.0.0.1/8"
			if o.Desktop && moved.Load() {
				addr = "127.0.0.2/8"
			}
			return []network{{index: iface.Index, subnet: netip.MustParsePrefix(addr)}}
		}
		lan := newLAN(ctx, o, inventory, group)
		if o.Desktop {
			desktop = lan
		}
		return lan, nil
	}}
	h := &testHost{}
	d := openNode(t, h, true, factories)
	phone := &testHost{}
	p := openNode(t, phone, false, factories)
	ok(t, d, command{Op: "mode", Mode: "local"})
	ok(t, p, command{Op: "mode", Mode: "local"})
	approve(t, d, p, inviteQR(t, d))
	old, oldID := desktop.Endpoint(), d.id
	moved.Store(true)
	desktop.refresh()
	await(t, func() bool {
		var s settings
		return decode(phone.Load(), &s) && s.Peers[oldID].Addresses["local"] == desktop.Endpoint()
	})
	d.Close()
	await(t, func() bool { return !online(t, p, oldID) })
	d = openNode(t, h, true, factories)
	if d.id != oldID || desktop.Endpoint() == old {
		t.Fatal("expected a new listener for the same identity")
	}
	await(t, func() bool { return online(t, p, d.id) && online(t, d, p.id) })
	if p.Command(encode(command{Op: "query", ID: d.id, Request: `{"ok":true}`})) != `{"ok":true}` {
		t.Fatal("RPC failed after address change")
	}
}
