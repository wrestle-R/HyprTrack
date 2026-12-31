// Package direct transports pinned Connect TLS sessions over ordered WebRTC
// DataChannels. Starting this transport is the explicit network opt-in.
package direct

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"errors"
	"net"
	"net/url"
	"sync"
	"sync/atomic"
	"time"

	"github.com/wrestle-R/HyprTrack/android/connect/engine"
)

// SignalURL is set by the builder to the HTTPS origin of the approved Worker.
// An unconfigured build makes no network requests. Never derive it from a QR.
var SignalURL string

var ErrUnconfigured = errors.New("direct: signaling unavailable")
var errNoTURN = errors.New("direct: relay unavailable")
var errFailed = errors.New("direct: connection failed")

type config struct {
	url string
	// These hooks are supplied only by the loopback integration test.
	loopback      bool
	blockDirect   bool
	skipTURN      bool
	turnTimeout   time.Duration
	directTimeout time.Duration
}

type transport struct {
	cfg     config
	ctx     context.Context
	cancel  context.CancelFunc
	changed func()
	key     ed25519.PrivateKey
	room    string
	ready   atomic.Bool
	accept  chan net.Conn
	permits chan struct{}
	mu      sync.RWMutex
	allowed map[string]*credential
}

var _ engine.AuthorizedTransport = (*transport)(nil)

func Start(ctx context.Context, opts engine.Options) (engine.Transport, error) {
	u, err := url.Parse(SignalURL)
	if err != nil || u.Scheme != "https" || u.Hostname() == "" || u.User != nil || (u.Path != "" && u.Path != "/") || u.RawQuery != "" || u.Fragment != "" {
		return nil, ErrUnconfigured
	}
	return start(ctx, opts, config{url: "wss://" + u.Host + "/v1", directTimeout: 15 * time.Second})
}

func start(ctx context.Context, opts engine.Options, cfg config) (*transport, error) {
	if !opts.Desktop {
		ctx, cancel := context.WithCancel(ctx)
		return &transport{cfg: cfg, ctx: ctx, cancel: cancel}, nil
	}
	seed := opts.State
	if len(seed) == 0 {
		if opts.Save == nil {
			return nil, ErrUnconfigured
		}
		seed = make([]byte, ed25519.SeedSize)
		rand.Read(seed)
		opts.Save(seed)
	}
	if len(seed) != ed25519.SeedSize {
		return nil, errUnauthorized
	}
	private := ed25519.NewKeyFromSeed(seed)
	ctx, cancel := context.WithCancel(ctx)
	t := &transport{cfg: cfg, ctx: ctx, cancel: cancel, changed: opts.Changed, key: private, room: public(private), accept: make(chan net.Conn), permits: make(chan struct{}, 8)}
	go t.listen()
	return t, nil
}

func (t *transport) SetSecrets(secrets []string) {
	allowed := make(map[string]*credential, len(secrets))
	for _, s := range secrets {
		if c, err := derive(t.room, s); err == nil {
			allowed[public(c.identity)] = c
		}
	}
	t.mu.Lock()
	t.allowed = allowed
	t.mu.Unlock()
}

func (t *transport) lookup(key string) *credential {
	t.mu.RLock()
	defer t.mu.RUnlock()
	return t.allowed[key]
}

func (t *transport) Endpoint() string {
	if t.ready.Load() && t.ctx.Err() == nil {
		return t.room
	}
	return ""
}

func (t *transport) status(ready bool) {
	if t.ready.Swap(ready) != ready && t.changed != nil {
		t.changed()
	}
}

func (t *transport) AuthURL() string { return "" }

func (t *transport) Accept() (net.Conn, error) {
	select {
	case conn := <-t.accept:
		return conn, nil
	case <-t.ctx.Done():
		return nil, net.ErrClosed
	}
}

func (t *transport) Close() error {
	t.cancel()
	return nil
}

func (t *transport) Dial(context.Context, string) (net.Conn, error) {
	return nil, errUnauthorized
}

func (t *transport) DialAuthorized(ctx context.Context, endpoint, secret string) (net.Conn, error) {
	if _, err := decode32(endpoint); err != nil || endpoint == t.room {
		return nil, errUnauthorized
	}
	cred, err := derive(endpoint, secret)
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithTimeout(ctx, 40*time.Second)
	defer cancel()
	stop := context.AfterFunc(t.ctx, cancel)
	defer stop()
	if t.ctx.Err() != nil {
		return nil, net.ErrClosed
	}

	// Each attempt gets fresh signing and exchange nonces. Never retry rejected
	// credentials, malformed replies or a failed end-to-end proof on another route.
	if !t.cfg.skipTURN {
		budget := t.cfg.turnTimeout
		if budget == 0 {
			budget = 12 * time.Second
		}
		turnCtx, end := context.WithTimeout(ctx, budget)
		conn, err := t.dial(turnCtx, endpoint, cred, "turn")
		end()
		if ctx.Err() != nil && err != nil {
			return nil, ctx.Err()
		}
		if !errors.Is(err, errNoTURN) && !errors.Is(err, errICE) {
			return conn, err
		}
	}
	directCtx, end := context.WithTimeout(ctx, t.cfg.directTimeout)
	conn, err := t.dial(directCtx, endpoint, cred, "direct")
	end()
	if errors.Is(err, errICE) && ctx.Err() == nil {
		conn, err = t.dial(ctx, endpoint, cred, "relay")
	}
	if ctx.Err() != nil && err != nil {
		return nil, ctx.Err()
	}
	return conn, err
}
