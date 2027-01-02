package engine

import (
	"context"
	"encoding/hex"
	"net"
	"net/netip"
	"time"

	"golang.org/x/net/dns/dnsmessage"
	"golang.org/x/net/ipv4"
)

var mdnsGroup = &net.UDPAddr{IP: net.IPv4(224, 0, 0, 251), Port: 5353}

// A known-instance SRV query avoids browsing for every user's devices.
// Only a truncated public fingerprint is used on the LAN. No display name,
// invite, credential or activity ever appears in discovery packets.
func service(id string) dnsmessage.Name {
	b, _ := base64url.DecodeString(id)
	return dnsmessage.MustNewName("ht-" + hex.EncodeToString(b[:16]) + "._hyprtrack._tcp.local.")
}

func question(name dnsmessage.Name) dnsmessage.Question {
	return dnsmessage.Question{Name: name, Type: dnsmessage.TypeSRV, Class: dnsmessage.ClassINET}
}

func answer(packet []byte, name dnsmessage.Name, addr netip.AddrPort) []byte {
	var m dnsmessage.Message
	if m.Unpack(packet) != nil || m.Response || m.OpCode != 0 || len(m.Questions) != 1 || m.Questions[0] != question(name) {
		return nil
	}
	m.Header = dnsmessage.Header{ID: m.ID, Response: true, Authoritative: true}
	target := dnsmessage.MustNewName(name.String()[:35] + ".local.")
	m.Answers = []dnsmessage.Resource{{
		Header: dnsmessage.ResourceHeader{Name: name, Type: dnsmessage.TypeSRV, Class: dnsmessage.ClassINET, TTL: 10},
		Body:   &dnsmessage.SRVResource{Port: addr.Port(), Target: target},
	}}
	m.Authorities = nil
	m.Additionals = []dnsmessage.Resource{{
		Header: dnsmessage.ResourceHeader{Name: target, Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET, TTL: 10},
		Body:   &dnsmessage.AResource{A: addr.Addr().As4()},
	}}
	out, _ := m.Pack()
	return out
}

func respond(nw network, id string, port uint16, group *net.UDPAddr) *net.UDPConn {
	socket, err := net.ListenMulticastUDP("udp4", &net.Interface{Index: nw.index}, group)
	if err != nil {
		return nil
	}
	pc := ipv4.NewPacketConn(socket)
	// Some systems do not expose incoming interface indices. The source
	// subnet check below is mandatory even when packet info is available.
	_ = pc.SetControlMessage(ipv4.FlagInterface, true)
	name := service(id)
	addr := netip.AddrPortFrom(nw.subnet.Addr(), port)
	go func() {
		var buf [1500]byte
		var last time.Time
		for {
			size, cm, src, err := pc.ReadFrom(buf[:])
			if err != nil {
				return
			}
			if cm != nil && cm.IfIndex != 0 && cm.IfIndex != nw.index {
				continue
			}
			remote := src.(*net.UDPAddr).AddrPort()
			if remote.Port() < 1024 || int(remote.Port()) == group.Port || !nw.contains(remote.Addr().Unmap()) || time.Since(last) < 100*time.Millisecond {
				continue
			}
			b := answer(buf[:size], name, addr)
			if len(b) == 0 {
				continue
			}
			last = time.Now()
			_, _ = pc.WriteTo(b, &ipv4.ControlMessage{IfIndex: nw.index, Src: nw.ip()}, src)
		}
	}()
	return socket
}

// Legacy unicast mDNS (RFC 6762 section 5.1) lets a phone ask only when
// disconnected. No multicast receiver, polling service or wake lock.
func discover(parent context.Context, nets []network, id string, group *net.UDPAddr) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(parent, 1200*time.Millisecond)
	defer cancel()
	results := make(chan net.Conn)
	active := 0
	for _, nw := range nets {
		if nw.overlay() {
			continue
		}
		if active >= 12 {
			break
		}
		active++
		go func() {
			conn := nw.resolve(ctx, service(id), group)
			select {
			case results <- conn:
			case <-ctx.Done():
				if conn != nil {
					conn.Close()
				}
			}
		}()
	}
	for ; active > 0; active-- {
		select {
		case c := <-results:
			if c != nil {
				return c, nil
			}
		case <-ctx.Done():
			return nil, errUnavailable
		}
	}
	return nil, errUnavailable
}

func (nw network) resolve(ctx context.Context, name dnsmessage.Name, group *net.UDPAddr) net.Conn {
	s, err := net.ListenUDP("udp4", &net.UDPAddr{IP: nw.ip()})
	if err != nil {
		return nil
	}
	defer s.Close()
	stop := context.AfterFunc(ctx, func() { s.Close() })
	defer stop()
	pc := ipv4.NewPacketConn(s)
	if pc.SetMulticastInterface(&net.Interface{Index: nw.index}) != nil || pc.SetMulticastTTL(255) != nil {
		return nil
	}
	id := uint16(s.LocalAddr().(*net.UDPAddr).Port)
	m := dnsmessage.Message{Header: dnsmessage.Header{ID: id}, Questions: []dnsmessage.Question{question(name)}}
	buf, err := m.Pack()
	if err != nil {
		return nil
	}
	if _, err = s.WriteToUDP(buf, group); err != nil {
		return nil
	}
	var data [1500]byte
	for {
		size, src, err := s.ReadFromUDPAddrPort(data[:])
		if err != nil {
			return nil
		}
		ip := src.Addr().Unmap()
		if int(src.Port()) != group.Port || !nw.contains(ip) {
			continue
		}
		var reply dnsmessage.Message
		if reply.Unpack(data[:size]) != nil || reply.ID != id || !reply.Response {
			continue
		}
		for _, rr := range reply.Answers {
			srv, ok := rr.Body.(*dnsmessage.SRVResource)
			if !ok || srv.Port == 0 || rr.Header.Name != name {
				continue
			}
			// The packet source is the only permitted host. A DNS record
			// cannot redirect a connection to another machine or network.
			if c, err := nw.dial(ctx, netip.AddrPortFrom(ip, srv.Port)); err == nil {
				return c
			}
		}
	}
}
