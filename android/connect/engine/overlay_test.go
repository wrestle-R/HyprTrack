package engine

import (
	"net/netip"
	"testing"
)

func TestSystemTunnelPeer(t *testing.T) {
	nw := network{subnet: netip.MustParsePrefix("100.82.37.9/32")}
	if !nw.contains(netip.MustParseAddr("100.93.2.10")) {
		t.Error("system tunnel cannot reach another tailnet address")
	}
	for _, s := range []string{"100.63.255.255", "100.128.0.1", "192.168.1.1", "1.1.1.1", "::1"} {
		if nw.contains(netip.MustParseAddr(s)) {
			t.Fatal(s)
		}
	}
}

func TestTunnelInventory(t *testing.T) {
	p := netip.MustParsePrefix("100.81.2.3/32")
	for _, name := range []string{"tailscale0", "Tailscale", "utun5", "tun0"} {
		if !systemTunnel(name, p) {
			t.Error(name)
		}
	}
	for _, name := range []string{"rmnet_data0", "wlan0", "eth0"} {
		if systemTunnel(name, p) {
			t.Error(name)
		}
	}
	if systemTunnel("tun0", netip.MustParsePrefix("100.81.2.3/10")) {
		t.Error("broad route")
	}
}
