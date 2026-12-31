//go:build !android

package anet

import "net"

func Interfaces() ([]net.Interface, error)                               { return net.Interfaces() }
func InterfaceAddrsByInterface(iface *net.Interface) ([]net.Addr, error) { return iface.Addrs() }
