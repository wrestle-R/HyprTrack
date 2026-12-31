// Package engine implements the HyprTrack Connect protocol. The only durable
// state is credentials and device settings. The host owns all analytics.
package engine

import (
	"context"
	"net"
)

// Host implementations must secure Load/Save, allow concurrent Query calls,
// and return promptly from Changed. Load returns nil on first use.
type Host interface {
	Load() []byte
	Save(data []byte)
	Query(request string) string
	Changed()
}

// Options are scoped to one enabled transport. State and Save are opaque
// credentials for that transport only. Changed requests a status refresh.
type Options struct {
	ID      string
	Name    string
	Desktop bool
	State   []byte
	Save    func([]byte)
	Changed func()
}

// Transport supplies reliable ordered byte streams. Endpoint is an opaque,
// non-secret, reconnectable address. Return "" while authenticating. Dial
// must validate the address, including addresses supplied by untrusted QR
// codes. Canceling Start's context or calling Close must unblock Accept.
type Transport interface {
	Endpoint() string
	AuthURL() string
	Dial(ctx context.Context, endpoint string) (net.Conn, error)
	Accept() (net.Conn, error)
	Close() error
}

type Factory func(context.Context, Options) (Transport, error)

// AuthorizedTransport can require proof of a single-use QR or per-pair
// credential before opening a stream. The credential itself must not leave
// either device. SetSecrets replaces the complete set of valid credentials.
type AuthorizedTransport interface {
	Transport
	DialAuthorized(ctx context.Context, endpoint, secret string) (net.Conn, error)
	SetSecrets([]string)
}
