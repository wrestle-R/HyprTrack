package engine

import (
	"context"
	"crypto/tls"
	"net"
	"runtime"
	"strings"
	"time"
)

type Addresses struct {
	Local  string `json:"local,omitempty"`
	Remote string `json:"remote,omitempty"`
	Method string `json:"method"`
}

func (a Addresses) valid() bool {
	return len(a.Local) <= 512 && len(a.Remote) <= 1024 && isMode(a.Method) && a.Method != "off" &&
		(a.Method != "local" || a.Remote == "") && strings.IndexFunc(a.Remote, func(r rune) bool { return r < 33 || r > 126 }) < 0
}

func (r *run) addresses() Addresses {
	a := Addresses{Local: r.local.Endpoint(), Method: r.mode}
	if r.remote != nil {
		a.Remote = r.remote.Endpoint()
	}
	return a
}

func (a Addresses) apply(p peer) bool {
	changed := false
	for _, addr := range [][2]string{{"local", a.Local}, {a.Method, a.Remote}} {
		method, value := addr[0], addr[1]
		if value != "" && p.Addresses[method] != value {
			p.Addresses[method] = value
			changed = true
		}
	}
	return changed
}

func (n *Node) publishAddresses() {
	if !n.desktop {
		return
	}
	n.mu.Lock()
	r := n.active
	n.mu.Unlock()
	if r == nil {
		return
	}
	a := r.addresses()
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.active != r || !a.valid() {
		return
	}
	for _, l := range n.links {
		if l.advertised != a {
			l.advertised = a
			l.send(frame{kind: addressUpdate, body: []byte(encode(a))})
		}
	}
}

func (n *Node) remember(l *link, a Addresses) {
	n.mu.Lock()
	changed := n.links[l.peer] == l && a.apply(n.state.Peers[l.peer])
	n.mu.Unlock()
	if changed {
		n.persist()
	}
}

func platform(os string) string {
	switch os {
	case "android", "linux", "darwin", "windows":
		return os
	default:
		return ""
	}
}

type hello struct {
	Platform      string `json:",omitempty"`
	Version       int
	Name          string
	Nonce, Target string `json:",omitempty"`
	Addresses
}

func receiveHello(conn *tls.Conn, kind byte) (hello, error) {
	var h hello
	f, err := readFrame(conn, kind)
	if err != nil || !decode(f.body, &h) || h.Version != version || cleanName(h.Name) == "" || h.Name != cleanName(h.Name) {
		return hello{}, errProtocol
	}
	return h, nil
}

func (n *Node) incoming(r *run, raw net.Conn, route string) error {
	stop := context.AfterFunc(r, func() { raw.Close() })
	defer stop()
	raw.SetDeadline(time.Now().Add(10 * time.Second))
	c, id, err := n.handshake(r, raw, "")
	if err != nil {
		return err
	}
	h, err := receiveHello(c, greeting)
	if err != nil {
		return err
	}
	n.mu.Lock()
	known := n.state.Peers[id]
	n.mu.Unlock()
	var p *approval
	var waiting chan error
	if h.Nonce != "" {
		p, err = n.reserve(r, id, h)
		if err != nil {
			return err
		}
		defer func() {
			n.mu.Lock()
			if n.pending == p {
				n.pending = nil
				n.changed()
			}
			n.mu.Unlock()
		}()
		// While the prompt is visible a dead phone connection must remove
		// it immediately. An early acknowledgement is not a confirmation.
		c.SetReadDeadline(p.expires)
		waiting = make(chan error, 1)
		go func() {
			_, err := readFrame(c, ack)
			waiting <- err
		}()
		select {
		case <-r.Done():
			return errOffline
		case <-waiting:
			return errPair
		case accepted := <-p.answer:
			if !accepted || time.Now().After(p.expires) {
				return errPair
			}
		}
	} else if known.Secret == "" || known.Paused {
		return errAuth
	}

	c.SetDeadline(time.Now().Add(10 * time.Second))
	reply := hello{Version: version, Platform: runtime.GOOS, Name: n.name, Addresses: r.addresses()}
	started := time.Now()
	if writeFrame(c, frame{kind: approved, body: []byte(encode(reply))}) != nil {
		return errOffline
	}
	if waiting != nil {
		err = <-waiting
	} else {
		_, err = readFrame(c, ack)
	}
	if err != nil {
		return err
	}
	latency := time.Since(started)
	secret := known.Secret
	if p != nil {
		secret, err = pairSecret(c)
		if err != nil {
			return err
		}
	}
	n.mu.Lock()
	current := n.state.Peers[id]
	if n.active != r || (p != nil && (n.pending != p || time.Now().After(p.expires))) ||
		(p == nil && (current.Secret != secret || current.Paused)) {
		n.mu.Unlock()
		return errAuth
	}
	if p != nil {
		current = peer{Name: h.Name, Secret: secret, Addresses: map[string]string{}}
		n.pending = nil
	}
	current.Platform = platform(h.Platform)
	current.LastConnected = time.Now().UnixMilli()
	n.state.Peers[id] = current
	n.mu.Unlock()
	n.persist()
	if p != nil {
		n.refreshSecrets()
		n.changed()
	}
	if writeFrame(c, frame{kind: ready}) != nil {
		return errOffline
	}
	l := newLink(n, r, c, id, route)
	l.latency.Store(max(1, latency.Milliseconds()))
	l.advertised = reply.Addresses
	return n.attach(r, l, secret)
}

func (n *Node) attach(r *run, l *link, secret string) error {
	l.conn.SetDeadline(time.Time{})
	n.mu.Lock()
	p := n.state.Peers[l.peer]
	if n.active != r || p.Paused || p.Secret != secret {
		n.mu.Unlock()
		l.close()
		return errAuth
	}
	old := n.links[l.peer]
	n.links[l.peer] = l
	n.mu.Unlock()
	if old != nil {
		old.close()
	}
	go l.serve()
	n.changed()
	return nil
}

// A private address can be reassigned to an unrelated TLS service. Only
// select a route after checking its pin, BEFORE sending a pairing nonce.
func (n *Node) pinned(ctx context.Context, raw net.Conn, id string) (*tls.Conn, error) {
	handshake, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	c, _, err := n.handshake(handshake, raw, id)
	if err != nil {
		raw.Close()
	}
	return c, err
}

func (n *Node) dial(ctx context.Context, r *run, id string, a Addresses, secret string) (*tls.Conn, string, error) {
	lan, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	raw, err := r.local.Dial(lan, id+"@"+a.Local)
	if err == nil {
		// Reserve part of the deadline for discovery if a stale address
		// accepts TCP but does not complete a valid TLS handshake.
		first, end := context.WithTimeout(lan, 1500*time.Millisecond)
		c, e := n.pinned(first, raw, id)
		end()
		if e == nil {
			return c, "local", nil
		}
		if a.Local != "" && lan.Err() == nil {
			if raw, e = r.local.Dial(lan, id+"@"); e == nil {
				if c, e = n.pinned(lan, raw, id); e == nil {
					return c, "local", nil
				}
			}
		}
	}
	cancel()
	if r.remote == nil || a.Remote == "" || ctx.Err() != nil {
		return nil, "", errUnavailable
	}
	dial, end := context.WithTimeout(ctx, 45*time.Second)
	defer end()
	if t, ok := r.remote.(AuthorizedTransport); ok {
		raw, err = t.DialAuthorized(dial, a.Remote, secret)
	} else {
		raw, err = r.remote.Dial(dial, a.Remote)
	}
	if err != nil {
		return nil, "", errUnavailable
	}
	c, err := n.pinned(ctx, raw, id)
	return c, r.mode, err
}

// The phone establishes the stream. Both devices can query it. This avoids
// a phone-side listener and simultaneous reconnects after a network change.
func (n *Node) connect(ctx context.Context, r *run, id string, a Addresses, secret, target string, j *join) error {
	c, route, err := n.dial(ctx, r, id, a, secret)
	if err != nil {
		return err
	}
	raw := c.NetConn()
	kept := false
	stop := context.AfterFunc(ctx, func() { raw.Close() })
	defer func() {
		stop()
		if !kept {
			raw.Close()
		}
	}()
	c.SetDeadline(time.Now().Add(10 * time.Second))
	h := hello{Version: version, Platform: runtime.GOOS, Name: n.name}
	if j != nil {
		h.Nonce, h.Target = secret, target
		deadline, _ := ctx.Deadline()
		c.SetDeadline(deadline)
	}
	if writeFrame(c, frame{kind: greeting, body: []byte(encode(h))}) != nil {
		return errOffline
	}
	reply, err := receiveHello(c, approved)
	if err != nil || !reply.Addresses.valid() || (j != nil && target != reply.Name) {
		return errPair
	}
	started := time.Now()
	c.SetDeadline(started.Add(10 * time.Second))
	if writeFrame(c, frame{kind: ack}) != nil {
		return errOffline
	}
	if _, err = readFrame(c, ready); err != nil {
		return errOffline
	}
	if j != nil {
		secret, err = pairSecret(c)
		if err != nil {
			return err
		}
	}
	l := newLink(n, r, c, id, route)
	l.latency.Store(max(1, time.Since(started).Milliseconds()))
	n.mu.Lock()
	p := n.state.Peers[id]
	if n.active != r || ctx.Err() != nil || (j != nil && n.joining != j) || (j == nil && (p.Secret != secret || p.Paused)) {
		n.mu.Unlock()
		l.close()
		return errOffline
	}
	if j != nil {
		p = peer{Name: reply.Name, Secret: secret, Addresses: map[string]string{}}
	}
	p.Platform = platform(reply.Platform)
	p.LastConnected = time.Now().UnixMilli()
	reply.Addresses.apply(p)
	n.state.Peers[id] = p
	n.mu.Unlock()
	n.persist()
	if !stop() {
		l.close()
		return errOffline
	}
	if err = n.attach(r, l, secret); err != nil {
		return err
	}
	kept = true
	return nil
}

func (n *Node) reconnectLocked(id string) {
	r := n.active
	p := n.state.Peers[id]
	if n.desktop || r == nil || p.Paused || p.Secret == "" || r.dials[id] != nil || n.links[id] != nil {
		return
	}
	ctx, cancel := context.WithCancel(r)
	r.dials[id] = cancel
	go func() {
		defer cancel()
		for backoff := time.Second; ctx.Err() == nil; backoff = min(backoff*2, time.Minute) {
			n.mu.Lock()
			p := n.state.Peers[id]
			if n.active != r || ctx.Err() != nil {
				n.mu.Unlock()
				return
			}
			if p.Secret == "" || p.Paused || n.links[id] != nil {
				delete(r.dials, id)
				n.mu.Unlock()
				return
			}
			a := Addresses{Local: p.Addresses["local"], Method: r.mode}
			if r.remote != nil {
				a.Remote = p.Addresses[r.mode]
			}
			n.mu.Unlock()
			if n.connect(ctx, r, id, a, p.Secret, "", nil) == nil {
				n.mu.Lock()
				if ctx.Err() == nil {
					delete(r.dials, id)
					n.reconnectLocked(id)
				}
				n.mu.Unlock()
				return
			}
			select {
			case <-ctx.Done():
				return
			case <-time.After(backoff):
			}
		}
	}()
}

// While on a remote route, occasionally try to upgrade to a pinned LAN
// stream. Keep the existing stream usable until the replacement is ready.
func (n *Node) preferLocal(l *link) {
	n.mu.Lock()
	r := n.active
	id := l.peer
	if r == nil || n.desktop || l.route == "local" || n.links[id] != l || r.dials[id] != nil {
		n.mu.Unlock()
		return
	}
	p := n.state.Peers[id]
	ctx, cancel := context.WithCancel(r)
	r.dials[id] = cancel
	a := Addresses{Local: p.Addresses["local"], Method: r.mode}
	n.mu.Unlock()
	defer cancel()
	probe, end := context.WithTimeout(ctx, 6*time.Second)
	_ = n.connect(probe, r, id, a, p.Secret, "", nil)
	end()
	n.mu.Lock()
	if ctx.Err() == nil {
		delete(r.dials, id)
		n.reconnectLocked(id)
	}
	n.mu.Unlock()
}
