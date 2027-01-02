//go:build !android || !cgo

package engine

import (
	"net"
	"net/netip"
)

func networks() []network {
	var result []network
	ifaces, _ := net.Interfaces()
	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := iface.Addrs()
		for _, a := range addrs {
			prefix, err := netip.ParsePrefix(a.String())
			if err == nil && (systemTunnel(iface.Name, prefix) || iface.Flags&net.FlagPointToPoint == 0 && allowed(prefix)) {
				result = append(result, network{iface.Index, prefix})
			}
		}
	}
	return result
}
