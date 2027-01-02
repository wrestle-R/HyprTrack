package engine

import (
	"context"
	"net"
	"net/netip"
	"sort"
	"strings"
	"sync"
	"time"
)

// Each socket belongs to a specific LAN or system tunnel address.
// A carrier's shared address on a cellular adapter is never a LAN.
var overlayRange = netip.MustParsePrefix("100.64.0.0/10")

func systemTunnel(name string, p netip.Prefix) bool {
	name = strings.ToLower(name)
	return p.Bits() == 32 && overlayRange.Contains(p.Addr()) &&
		(strings.HasPrefix(name, "tailscale") || strings.HasPrefix(name, "utun") || strings.HasPrefix(name, "tun"))
}
func (nw network) overlay() bool {
	return nw.subnet.Bits() == 32 && overlayRange.Contains(nw.subnet.Addr())
}

type network struct {
	index  int
	subnet netip.Prefix // host bits retained for binding
}

func allowed(prefix netip.Prefix) bool {
	ip := prefix.Addr()
	if !ip.Is4() || !ip.IsPrivate() || prefix.Bits() >= 32 {
		return false
	}
	switch ip.As4()[0] {
	case 10:
		return prefix.Bits() >= 8
	case 172:
		return prefix.Bits() >= 12
	case 192:
		return prefix.Bits() >= 16
	}
	return false
}

func (nw network) contains(ip netip.Addr) bool {
	if nw.overlay() {
		return overlayRange.Contains(ip)
	}
	return ip.Is4() && nw.subnet.Contains(ip)
}

func (nw network) ip() net.IP { return net.IP(nw.subnet.Addr().AsSlice()) }

type binding struct {
	tcp    net.Listener
	mdns   *net.UDPConn
	cancel context.CancelFunc
}

// Closing a TCP listener leaves accepted sockets alive. Tie each stream
// to its interface so a removed address triggers rediscovery immediately.
type lanStream struct {
	net.Conn
	stop func() bool
}

func (s *lanStream) Close() error {
	s.stop()
	return s.Conn.Close()
}

func (b binding) close() {
	b.cancel()
	b.tcp.Close()
	if b.mdns != nil {
		b.mdns.Close()
	}
}

type lan struct {
	ctx       context.Context
	cancel    context.CancelFunc
	opts      Options
	inventory func() []network
	group     *net.UDPAddr
	mu        sync.Mutex
	bindings  map[network]binding
	incoming  chan net.Conn
}

func startLAN(parent context.Context, opts Options) (Transport, error) {
	return newLAN(parent, opts, networks, mdnsGroup), nil
}

func newLAN(parent context.Context, opts Options, inventory func() []network, group *net.UDPAddr) *lan {
	ctx, cancel := context.WithCancel(parent)
	l := &lan{ctx: ctx, cancel: cancel, opts: opts, inventory: inventory, group: group, bindings: make(map[network]binding), incoming: make(chan net.Conn)}
	if opts.Desktop {
		l.refresh()
		go func() {
			t := time.NewTicker(20 * time.Second)
			defer t.Stop()
			for {
				select {
				case <-ctx.Done():
					return
				case <-t.C:
					l.refresh()
				}
			}
		}()
	}
	return l
}

func (l *lan) refresh() {
	next := map[network]bool{}
	for _, nw := range l.inventory() {
		next[nw] = true
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.ctx.Err() != nil {
		return
	}
	changed := false
	for nw, b := range l.bindings {
		if !next[nw] {
			b.close()
			delete(l.bindings, nw)
			changed = true
		}
	}
	for nw := range next {
		if _, exists := l.bindings[nw]; exists || len(l.bindings) >= 12 {
			continue
		}
		// Multicast does not traverse the tunnel. Reuse the advertised port
		// on restart, falling back only if another instance owns it.
		addr := &net.TCPAddr{IP: nw.ip()}
		if nw.overlay() {
			addr.Port = 47821
		}
		listener, err := net.ListenTCP("tcp4", addr)
		if err != nil && addr.Port != 0 {
			addr.Port = 0
			listener, err = net.ListenTCP("tcp4", addr)
		}
		if err != nil {
			continue
		}
		ctx, cancel := context.WithCancel(l.ctx)
		b := binding{tcp: listener, cancel: cancel}
		if l.group != nil && !nw.overlay() {
			b.mdns = respond(nw, l.opts.ID, uint16(listener.Addr().(*net.TCPAddr).Port), l.group)
		}
		l.bindings[nw] = b
		changed = true
		go l.accept(ctx, nw, listener)
	}
	if changed {
		l.opts.Changed()
	}
}

func (l *lan) accept(ctx context.Context, nw network, listener *net.TCPListener) {
	for {
		c, err := listener.AcceptTCP()
		if err != nil {
			return
		}
		ip := c.RemoteAddr().(*net.TCPAddr).AddrPort().Addr().Unmap()
		if !nw.contains(ip) {
			c.Close()
			continue
		}
		stream := &lanStream{Conn: c, stop: context.AfterFunc(ctx, func() { c.Close() })}
		select {
		case l.incoming <- stream:
		case <-ctx.Done():
			stream.Close()
			return
		}
	}
}

func (l *lan) Endpoint() string {
	l.mu.Lock()
	defer l.mu.Unlock()
	var list []string
	for _, b := range l.bindings {
		list = append(list, b.tcp.Addr().String())
	}
	sort.Strings(list)
	return strings.Join(list, ",")
}

func (l *lan) AuthURL() string { return "" }

func (l *lan) Accept() (net.Conn, error) {
	select {
	case <-l.ctx.Done():
		return nil, net.ErrClosed
	case c := <-l.incoming:
		return c, nil
	}
}

func (l *lan) Close() error {
	l.cancel()
	l.mu.Lock()
	defer l.mu.Unlock()
	for nw, b := range l.bindings {
		b.close()
		delete(l.bindings, nw)
	}
	return nil
}

// A desktop can have several adapters. Try only numeric addresses on a
// currently attached subnet, then locate that same identity with mDNS.
func (l *lan) Dial(ctx context.Context, endpoint string) (net.Conn, error) {
	id, endpoints, ok := strings.Cut(endpoint, "@")
	if !ok || !validToken(id) || len(endpoints) > 512 {
		return nil, errUnavailable
	}
	nets := l.inventory()
	for _, endpoint := range strings.Split(endpoints, ",") {
		addr, err := netip.ParseAddrPort(endpoint)
		if err != nil || addr.Port() == 0 {
			continue
		}
		for _, nw := range nets {
			if !nw.contains(addr.Addr()) {
				continue
			}
			if c, err := nw.dial(ctx, addr); err == nil {
				return c, nil
			}
		}
	}
	if l.group != nil && len(nets) != 0 && ctx.Err() == nil {
		return discover(ctx, nets, id, l.group)
	}
	return nil, errUnavailable
}

func (nw network) dial(ctx context.Context, addr netip.AddrPort) (net.Conn, error) {
	if !nw.contains(addr.Addr()) {
		return nil, errUnavailable
	}
	d := net.Dialer{LocalAddr: &net.TCPAddr{IP: nw.ip()}, Timeout: 900 * time.Millisecond}
	return d.DialContext(ctx, "tcp4", addr.String())
}
