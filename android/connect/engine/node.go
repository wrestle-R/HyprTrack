package engine

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/tls"
	"encoding/json"
	"errors"
	"net"
	"sync"
	"time"
)

// Never put query, response or discovery data in settings. Endpoints below
// are addresses shared by an authenticated peer, never observed traffic.
type settings struct {
	Version    int
	Mode       string
	Seed, Cert []byte
	Peers      map[string]peer
	Adapters   map[string][]byte
}

type peer struct {
	Platform      string
	LastConnected int64
	Name, Secret  string
	Paused        bool
	Addresses     map[string]string
}

// A run is replaced on mode changes. Stale handshakes, callbacks and
// reconnect attempts may never grant access in the new run.
type run struct {
	context.Context
	cancel        context.CancelFunc
	mode          string
	local, remote Transport
	dials         map[string]context.CancelFunc
}

type Node struct {
	host      Host
	name, id  string
	desktop   bool
	cert      tls.Certificate
	factories map[string]Factory

	lifecycle, saveMu, secretMu sync.Mutex
	mu                          sync.Mutex
	state                       settings
	closed, invalid             bool
	active                      *run
	invite                      *invitation
	pending                     *approval
	joining                     *join
	links                       map[string]*link
	cancels                     map[string]context.CancelFunc
	handshakes, workers         chan struct{}
	events                      chan struct{}
	done                        chan struct{}
}

func New(host Host, name string, desktop bool, factories map[string]Factory) *Node {
	n := &Node{
		host: host, name: cleanName(name), desktop: desktop, factories: factories,
		links: make(map[string]*link), cancels: make(map[string]context.CancelFunc),
		handshakes: make(chan struct{}, 16), workers: make(chan struct{}, 8),
		events: make(chan struct{}, 1), done: make(chan struct{}),
	}
	if n.name == "" {
		if desktop {
			n.name = "Desktop"
		} else {
			n.name = "Phone"
		}
	}
	data := host.Load()
	s := &n.state
	if len(data) == 0 {
		s.Version, s.Mode = version, "off"
		s.Seed = make([]byte, ed25519.SeedSize)
		rand.Read(s.Seed)
		s.Peers = make(map[string]peer)
		s.Adapters = make(map[string][]byte)
	} else if json.Unmarshal(data, s) != nil || s.Version != version || s.Peers == nil || s.Adapters == nil || len(s.Cert) == 0 || !isMode(s.Mode) {
		n.invalid = true
		return n
	}
	for id, p := range s.Peers {
		if !validToken(id) || !validToken(p.Secret) || p.Addresses == nil {
			n.invalid = true
			return n
		}
	}
	cert, err := identity(s)
	if err != nil {
		n.invalid = true
		return n
	}
	n.cert, n.id = cert, fingerprint(s.Cert)
	go n.notifications()
	if s.Mode != "off" {
		mode := s.Mode
		// Embedded mode already included local networking. Retain pairings,
		// but never start a second VPN or opt into internet signaling.
		if mode == "tailscale" {
			mode = "local"
		}
		s.Mode = "off"
		// A missing adapter on restore fails closed. Never enable a different route.
		_ = n.setMode(mode)
	}
	return n
}

func isMode(mode string) bool {
	return mode == "off" || mode == "local" || mode == "tailscale" || mode == "direct"
}

func (n *Node) persist() {
	n.saveMu.Lock()
	defer n.saveMu.Unlock()
	n.mu.Lock()
	if n.closed {
		n.mu.Unlock()
		return
	}
	data, err := json.Marshal(n.state)
	n.mu.Unlock()
	if err == nil {
		n.host.Save(data)
	}
}

func (n *Node) changed() {
	select {
	case n.events <- struct{}{}:
	default:
	}
}

func (n *Node) notifications() {
	for {
		select {
		case <-n.done:
			return
		case <-n.events:
			n.host.Changed()
			n.publishAddresses()
		}
	}
}

func (n *Node) refreshSecrets() {
	n.secretMu.Lock()
	defer n.secretMu.Unlock()
	n.mu.Lock()
	var adapter AuthorizedTransport
	if n.active != nil {
		adapter, _ = n.active.remote.(AuthorizedTransport)
	}
	var secrets []string
	if adapter != nil && n.desktop {
		for _, p := range n.state.Peers {
			if !p.Paused {
				secrets = append(secrets, p.Secret)
			}
		}
		if i := n.invite; i != nil && time.Now().Before(i.expires) {
			secrets = append(secrets, i.nonce)
		}
	}
	n.mu.Unlock()
	if adapter != nil {
		adapter.SetSecrets(secrets)
	}
}

func (n *Node) Close() {
	n.lifecycle.Lock()
	defer n.lifecycle.Unlock()
	n.mu.Lock()
	if n.closed {
		n.mu.Unlock()
		return
	}
	n.closed = true
	close(n.done)
	n.mu.Unlock()
	n.stop()
	// A restored node must not race a late write from its predecessor.
	n.saveMu.Lock()
	n.saveMu.Unlock()
}

func (n *Node) stop() {
	n.mu.Lock()
	r := n.active
	n.active = nil
	n.clearPairingLocked("*")
	links := n.links
	n.links = make(map[string]*link)
	n.mu.Unlock()
	if r == nil {
		return
	}
	r.cancel()
	for _, l := range links {
		l.close()
	}
	r.local.Close()
	if r.remote != nil {
		r.remote.Close()
	}
}

func (n *Node) setMode(mode string) error {
	n.lifecycle.Lock()
	defer n.lifecycle.Unlock()
	n.mu.Lock()
	if n.closed {
		n.mu.Unlock()
		return errUnavailable
	}
	same := n.state.Mode == mode
	n.mu.Unlock()
	if !isMode(mode) {
		return errors.New("unknown connection mode")
	}
	if same {
		return nil
	}
	if mode != "off" && mode != "local" && n.factories[mode] == nil {
		return errors.New("connection mode unavailable in this build")
	}
	n.stop()
	n.mu.Lock()
	n.state.Mode = "off"
	opts := Options{ID: n.id, Name: n.name, Desktop: n.desktop, State: append([]byte(nil), n.state.Adapters[mode]...), Changed: n.changed}
	n.mu.Unlock()
	defer n.changed()
	defer n.persist()
	if mode == "off" {
		return nil
	}
	ctx, cancel := context.WithCancel(context.Background())
	r := &run{Context: ctx, cancel: cancel, mode: mode, dials: make(map[string]context.CancelFunc)}
	local := startLAN
	if f := n.factories["local"]; f != nil {
		local = f
	}
	var err error
	r.local, err = local(ctx, Options{ID: n.id, Name: n.name, Desktop: n.desktop, Changed: n.changed})
	if err != nil {
		cancel()
		return errUnavailable
	}
	if mode != "local" {
		opts.Save = func(data []byte) {
			n.mu.Lock()
			if ctx.Err() != nil {
				n.mu.Unlock()
				return
			}
			n.state.Adapters[mode] = append([]byte(nil), data...)
			n.mu.Unlock()
			n.persist()
		}
		r.remote, err = n.factories[mode](ctx, opts)
		if err != nil {
			cancel()
			r.local.Close()
			return errUnavailable
		}
	}
	n.mu.Lock()
	n.state.Mode = mode
	n.active = r
	for id := range n.state.Peers {
		n.reconnectLocked(id)
	}
	n.mu.Unlock()
	n.refreshSecrets()
	if n.desktop {
		go n.accept(r, r.local, "local")
		if r.remote != nil {
			go n.accept(r, r.remote, mode)
		}
	}
	return nil
}

func (n *Node) accept(r *run, t Transport, route string) {
	for {
		raw, err := t.Accept()
		if err != nil {
			if r.Err() != nil || errors.Is(err, net.ErrClosed) {
				return
			}
			select {
			case <-r.Done():
				return
			case <-time.After(time.Second):
			}
			continue
		}
		select {
		case n.handshakes <- struct{}{}:
			go func() {
				defer func() { <-n.handshakes }()
				if err := n.incoming(r, raw, route); err != nil {
					raw.Close()
				}
			}()
		default:
			raw.Close()
		}
	}
}
