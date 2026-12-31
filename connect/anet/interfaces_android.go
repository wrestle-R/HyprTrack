// Package anet implements the two interface queries used by Pion stdnet.
// Bionic provides getifaddrs from API 24 onwards. Avoid privileged netlink
// queries and dependencies on the Go runtime's internal IPv6 zone cache.
package anet

/*
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <string.h>

static int address_bytes(struct sockaddr *sa, unsigned char *buf) {
    if (!sa) return 0;
    if (sa->sa_family == AF_INET) {
        memcpy(buf, &((struct sockaddr_in *)sa)->sin_addr, 4);
        return 4;
    }
    if (sa->sa_family == AF_INET6) {
        memcpy(buf, &((struct sockaddr_in6 *)sa)->sin6_addr, 16);
        return 16;
    }
    return 0;
}
*/
import "C"

import (
	"net"
	"sort"
	"unsafe"
)

func enumerate(visit func(net.Interface, *net.IPNet)) error {
	var head *C.struct_ifaddrs
	if rc, err := C.getifaddrs(&head); rc != 0 {
		return err
	}
	defer C.freeifaddrs(head)
	for r := head; r != nil; r = r.ifa_next {
		if r.ifa_name == nil || r.ifa_flags&C.IFF_UP == 0 {
			continue
		}
		var ip, mask [16]byte
		n := int(C.address_bytes(r.ifa_addr, (*C.uchar)(unsafe.Pointer(&ip[0]))))
		if n == 0 || n != int(C.address_bytes(r.ifa_netmask, (*C.uchar)(unsafe.Pointer(&mask[0])))) {
			continue
		}
		idx := int(C.if_nametoindex(r.ifa_name))
		if idx <= 0 {
			continue
		}
		flags := net.FlagUp
		if r.ifa_flags&C.IFF_LOOPBACK != 0 {
			flags |= net.FlagLoopback
		}
		if r.ifa_flags&C.IFF_POINTOPOINT != 0 {
			flags |= net.FlagPointToPoint
		}
		if r.ifa_flags&C.IFF_MULTICAST != 0 {
			flags |= net.FlagMulticast
		}
		visit(net.Interface{Index: idx, Name: C.GoString(r.ifa_name), Flags: flags}, &net.IPNet{IP: ip[:n], Mask: mask[:n]})
	}
	return nil
}

func Interfaces() ([]net.Interface, error) {
	var result []net.Interface
	seen := map[int]bool{}
	err := enumerate(func(iface net.Interface, _ *net.IPNet) {
		if !seen[iface.Index] {
			seen[iface.Index] = true
			result = append(result, iface)
		}
	})
	sort.Slice(result, func(i, j int) bool { return result[i].Index < result[j].Index })
	return result, err
}

func InterfaceAddrsByInterface(iface *net.Interface) ([]net.Addr, error) {
	var result []net.Addr
	err := enumerate(func(it net.Interface, addr *net.IPNet) {
		if iface.Index == it.Index && iface.Name == it.Name {
			result = append(result, addr)
		}
	})
	return result, err
}
