//go:build ts_omit_logtail && ts_omit_netlog && ts_omit_cachenetmap && ts_omit_portmapper

package mesh

import (
	"errors"
	"net"
	"sync/atomic"
	"testing"

	"tailscale.com/net/netmon"
)

// Simulate the Android interface fallback returning no outbound route, then
// a source address once connectivity recovers. This only exercises the Go
// retry path. Android sandbox behavior needs an actual Android runtime.
func TestNoRouteAtStartup(t *testing.T) {
	c := controlServer(t)
	var failed atomic.Bool
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		if !failed.Swap(true) {
			return nil, errors.New("no outbound route")
		}
		return []netmon.Interface{{
			Interface: &net.Interface{Name: "sim", Index: 1, MTU: 1500, Flags: net.FlagUp | net.FlagRunning},
			AltAddrs:  []net.Addr{&net.IPNet{IP: net.IPv4(192, 0, 2, 2), Mask: net.CIDRMask(32, 32)}},
		}}, nil
	})
	t.Cleanup(func() { netmon.RegisterInterfaceGetter(nil) })
	d := startDevice(t, t.Context(), c, false, nil)
	d.login(t, c)
	if !failed.Load() {
		t.Fatal("route lookup never attempted")
	}
}
