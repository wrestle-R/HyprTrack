// Package mesh connects HyprTrack peers over an embedded userspace Tailscale
// node. The engine authenticates each stream independently with pinned TLS.
package mesh

import (
	"context"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"net"
	"net/netip"
	"net/url"
	"os"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/wrestle-R/HyprTrack-Android/connect/engine"
	"tailscale.com/client/local"
	"tailscale.com/feature/buildfeatures"
	"tailscale.com/ipn"
	"tailscale.com/net/tsaddr"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/types/logger"
)

const port = 47159
const safeBuild = !buildfeatures.HasLogTail && !buildfeatures.HasNetLog &&
	!buildfeatures.HasCacheNetMap && !buildfeatures.HasPortMapper

var errUnavailable = errors.New("Tailscale peer unavailable")

type transport struct {
	ctx       context.Context
	cancel    context.CancelFunc
	done      chan struct{}
	listening chan struct{}
	listener  net.Listener // set before closing listening
	changed   func()

	mu             sync.Mutex
	server         *tsnet.Server
	endpoint, auth string
	updated        chan struct{}
	streams        map[*stream]struct{}
	dials          sync.WaitGroup
}

// Start returns before contacting Tailscale. Cancel ctx or call Close to stop
// the node. Close waits until the embedded server and its streams have stopped.
func Start(ctx context.Context, opts engine.Options) (engine.Transport, error) {
	node, err := start(ctx, opts, ipn.DefaultControlURL)
	if err != nil {
		return nil, err
	}
	return node, nil
}

func start(ctx context.Context, opts engine.Options, controlURL string) (*transport, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if !safeBuild {
		return nil, errors.New("Tailscale requires the private build flags in mesh/NOTES.md")
	}
	// tsnet falls back to process credentials when no AuthKey is set.
	// Never accept ambient credentials or mutate the host's environment.
	for _, name := range []string{"TS_AUTHKEY", "TS_AUTH_KEY", "TS_CLIENT_SECRET", "TS_CLIENT_ID", "TS_ID_TOKEN", "TS_AUDIENCE"} {
		if os.Getenv(name) != "" {
			return nil, errors.New("unset Tailscale authentication variables to use interactive login")
		}
	}
	id, err := base64.RawURLEncoding.Strict().DecodeString(opts.ID)
	if err != nil || len(opts.ID) != 43 || len(id) != 32 {
		return nil, errors.New("invalid HyprTrack identity")
	}
	state, err := loadStore(opts.State, opts.Save)
	if err != nil {
		return nil, err
	}
	// Avoid putting the user's display name or full certificate ID in DNS.
	name := "hyprtrack-phone-"
	if opts.Desktop {
		name = "hyprtrack-desktop-"
	}
	ctx, cancel := context.WithCancel(ctx)
	t := &transport{
		ctx: ctx, cancel: cancel, changed: opts.Changed,
		done: make(chan struct{}), listening: make(chan struct{}), updated: make(chan struct{}),
		streams: make(map[*stream]struct{}),
	}
	go t.run(name+hex.EncodeToString(id[:5]), opts.Desktop, controlURL, state)
	return t, nil
}

func (t *transport) run(name string, desktop bool, controlURL string, state *store) {
	defer close(t.done)
	defer t.cancel()
	// tsnet requires a Dir even with a custom store. /proc/self can't
	// hold state files and avoids Android's inaccessible /data/local/tmp.
	// Other desktops get a private, disposable scratch directory.
	dir := "/proc/self"
	if runtime.GOOS != "linux" && runtime.GOOS != "android" {
		var err error
		dir, err = os.MkdirTemp("", "hyprtrack-mesh-")
		if err != nil {
			return
		}
		defer os.RemoveAll(dir)
	}
	for delay := time.Second; t.ctx.Err() == nil; delay = min(2*delay, 30*time.Second) {
		s := &tsnet.Server{
			Hostname: name, Dir: dir, ControlURL: controlURL, Store: state,
			UserLogf: logger.Discard, Logf: logger.Discard,
		}
		client, err := s.LocalClient() // calls Start, which must finish before Close
		if err != nil {
			s.Close()
			// Android's interface fallback needs an outbound route. Stay
			// interruptible and retry when started in airplane mode.
			select {
			case <-t.ctx.Done():
				return
			case <-time.After(delay):
				continue
			}
		}
		defer s.Close()
		if desktop {
			ln, err := s.Listen("tcp", ":"+strconv.Itoa(port))
			if err != nil {
				return
			}
			t.listener = ln
			close(t.listening)
		}
		t.mu.Lock()
		t.server = s
		t.mu.Unlock()
		t.watch(client, s)
		t.shutdown()
		return
	}
}

func (t *transport) watch(client *local.Client, s *tsnet.Server) {
	if runtime.GOOS == "android" {
		// Android's default polling interval is ten minutes because the
		// full VPN app supplies connectivity callbacks. We have no VPN.
		var wg sync.WaitGroup
		defer wg.Wait()
		wg.Go(func() {
			tick := time.NewTicker(30 * time.Second)
			defer tick.Stop()
			for {
				select {
				case <-t.ctx.Done():
					return
				case <-tick.C:
					s.Sys().NetMon.Get().InjectEvent()
				}
			}
		})
	}
	for t.ctx.Err() == nil {
		t.watchSession(client)
		t.publish("", "")
		select {
		case <-t.ctx.Done():
			return
		case <-time.After(time.Second):
		}
	}
}

func (t *transport) watchSession(client *local.Client) {
	w, err := client.WatchIPNBus(t.ctx, ipn.NotifyInitialState)
	if err != nil {
		return
	}
	defer w.Close()
	loginRequested := false
	for {
		n, err := w.Next()
		if err != nil {
			return
		}
		if n.State == nil && n.SelfChange == nil && n.BrowseToURL == nil && n.LoginFinished == nil {
			continue
		}
		// Read the current value from the private in-memory LocalAPI.
		// BrowseToURL may also be sent for unrelated admin notifications.
		st, err := client.StatusWithoutPeers(t.ctx)
		if err != nil {
			return
		}
		switch st.BackendState {
		case ipn.Running.String():
			loginRequested = false
			if st.Self != nil && st.Self.NodeID > 0 && len(st.TailscaleIPs) != 0 {
				t.publish(endpoint(st.Self.NodeID), "")
			} else {
				t.publish("", "")
			}
		case ipn.NeedsLogin.String():
			t.publish("", loginURL(st.AuthURL))
			if st.AuthURL == "" && !loginRequested {
				if client.StartLoginInteractive(t.ctx) != nil {
					return
				}
				loginRequested = true
			}
		default:
			t.publish("", "")
		}
	}
}

func loginURL(raw string) string {
	u, err := url.ParseRequestURI(raw)
	if err != nil || u.Scheme != "https" || u.Host != "login.tailscale.com" || u.User != nil || u.Path == "" {
		return ""
	}
	return raw
}

func (t *transport) publish(endpoint, auth string) {
	t.mu.Lock()
	changed := t.endpoint != endpoint || t.auth != auth
	t.endpoint, t.auth = endpoint, auth
	if changed {
		close(t.updated)
		t.updated = make(chan struct{})
	}
	t.mu.Unlock()
	if changed && t.changed != nil {
		t.changed()
	}
}

func (t *transport) Endpoint() string {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.endpoint
}

func (t *transport) AuthURL() string {
	t.mu.Lock()
	defer t.mu.Unlock()
	return t.auth
}

func endpoint(id tailcfg.NodeID) string {
	return "ts1-" + strconv.FormatInt(int64(id), 10)
}

// Login may finish before the node has received its first network map.
// Wait on state changes only. A pending login, shutdown or expired QR must
// never leave a goroutine waiting for an address.
func (t *transport) waitForEndpoint(ctx context.Context) error {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.endpoint != "" {
		return nil
	}
	timeout := time.NewTimer(10 * time.Second)
	defer timeout.Stop()
	for t.endpoint == "" {
		if t.auth != "" {
			return errUnavailable
		}
		updated := t.updated
		t.mu.Unlock()
		var err error
		select {
		case <-ctx.Done():
			err = ctx.Err()
		case <-t.ctx.Done():
			err = errUnavailable
		case <-timeout.C:
			err = errUnavailable
		case <-updated:
		}
		t.mu.Lock()
		if err != nil {
			return err
		}
	}
	return nil
}

func (t *transport) Dial(ctx context.Context, address string) (net.Conn, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	id, err := strconv.ParseInt(strings.TrimPrefix(address, "ts1-"), 10, 64)
	if err != nil || id <= 0 || address != endpoint(tailcfg.NodeID(id)) {
		return nil, errors.New("invalid Tailscale endpoint")
	}
	if err := t.waitForEndpoint(ctx); err != nil {
		return nil, err
	}
	t.mu.Lock()
	s := t.server
	if t.ctx.Err() != nil || s == nil || t.endpoint == "" || address == t.endpoint {
		t.mu.Unlock()
		return nil, errUnavailable
	}
	t.dials.Add(1)
	t.mu.Unlock()
	defer t.dials.Done()

	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	stop := context.AfterFunc(t.ctx, cancel)
	defer stop()

	// Resolve only a current peer's device addresses. Never accept a host,
	// port, DNS name or subnet route from an untrusted QR code.
	client, err := s.LocalClient()
	if err != nil {
		return nil, errUnavailable
	}
	peer, err := client.PeerByID(ctx, tailcfg.NodeID(id))
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if err != nil || peer == nil || peer.Expired {
		return nil, errUnavailable
	}
	v4, v6 := s.TailscaleIPs()
	for _, p := range peer.Addresses {
		ip := p.Addr()
		if !p.IsSingleIP() || !tsaddr.IsTailscaleIP(ip) || (ip.Is4() && !v4.IsValid()) || (ip.Is6() && !v6.IsValid()) {
			continue
		}
		// Server.Dial can fall back to the OS if a peer vanishes between
		// lookup and dial. Use tsnet's userspace TCP dialer directly.
		c, err := s.Sys().Dialer.Get().NetstackDialTCP(ctx, netip.AddrPortFrom(ip, port))
		if err != nil {
			if ctx.Err() != nil {
				return nil, ctx.Err()
			}
			return nil, errUnavailable
		}
		return t.track(c)
	}
	return nil, errUnavailable
}

func (t *transport) Accept() (net.Conn, error) {
	select {
	case <-t.ctx.Done():
		return nil, net.ErrClosed
	case <-t.listening:
	}
	c, err := t.listener.Accept()
	if err != nil {
		return nil, net.ErrClosed
	}
	return t.track(c)
}

type stream struct {
	net.Conn
	owner *transport
	once  sync.Once
}

func (t *transport) track(c net.Conn) (net.Conn, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.ctx.Err() != nil {
		c.Close()
		return nil, net.ErrClosed
	}
	conn := &stream{Conn: c, owner: t}
	t.streams[conn] = struct{}{}
	return conn, nil
}

func (c *stream) Close() (err error) {
	c.once.Do(func() {
		err = c.Conn.Close()
		c.owner.mu.Lock()
		delete(c.owner.streams, c)
		c.owner.mu.Unlock()
	})
	return err
}

func (t *transport) shutdown() {
	t.cancel()
	if t.listener != nil {
		t.listener.Close()
	}
	t.mu.Lock()
	t.server = nil
	conns := t.streams
	t.streams = nil
	t.mu.Unlock()
	for c := range conns {
		c.Close()
	}
	t.dials.Wait()
}

func (t *transport) Close() error {
	t.cancel()
	<-t.done
	return nil
}
