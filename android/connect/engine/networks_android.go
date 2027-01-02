//go:build android && cgo

package engine

/*
// Android restricts RTM_GETLINK for app UIDs. Bionic getifaddrs is
// available on all supported Android API levels and needs no VPN service.
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <arpa/inet.h>

static int lan_address(struct ifaddrs *i, unsigned int *ip, unsigned int *mask) {
	if (!i->ifa_addr || !i->ifa_netmask || i->ifa_addr->sa_family != AF_INET ||
	    !(i->ifa_flags & IFF_UP) || (i->ifa_flags & IFF_LOOPBACK)) return 0;
	*ip = ntohl(((struct sockaddr_in *)i->ifa_addr)->sin_addr.s_addr);
	*mask = ntohl(((struct sockaddr_in *)i->ifa_netmask)->sin_addr.s_addr);
	return if_nametoindex(i->ifa_name);
}
*/
import "C"

import (
	"math/bits"
	"net/netip"
)

func networks() []network {
	var head *C.struct_ifaddrs
	if C.getifaddrs(&head) != 0 {
		return nil
	}
	defer C.freeifaddrs(head)
	var result []network
	for i := head; i != nil; i = i.ifa_next {
		var ip, mask C.uint
		idx := int(C.lan_address(i, &ip, &mask))
		if idx == 0 {
			continue
		}
		addr := netip.AddrFrom4([4]byte{byte(ip >> 24), byte(ip >> 16), byte(ip >> 8), byte(ip)})
		prefix := netip.PrefixFrom(addr, bits.OnesCount32(uint32(mask)))
		if systemTunnel(C.GoString(i.ifa_name), prefix) || i.ifa_flags&C.IFF_POINTOPOINT == 0 && allowed(prefix) {
			result = append(result, network{idx, prefix})
		}
	}
	return result
}
