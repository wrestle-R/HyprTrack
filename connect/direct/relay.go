package direct

import (
	"context"
	"io"
	"net"
	"time"

	"github.com/coder/websocket"
)

// The Worker carries only end-to-end proofs and the engine's TLS records.
// Four outstanding messages bound queued data to 64 KiB per direction. Return
// credit only when the consuming side of the pipe has read the entire message.
const window = 4

type tunnel struct {
	net.Conn
	cancel context.CancelFunc
}

func (t *tunnel) Write(b []byte) (int, error) {
	if len(b) == 0 {
		return 0, nil
	}
	return t.Conn.Write(b)
}

func (t *tunnel) Close() error {
	t.cancel()
	return t.Conn.Close()
}

func bridge(lifetime context.Context, ws *websocket.Conn) *tunnel {
	ctx, cancel := context.WithTimeout(lifetime, 5*time.Minute)
	local, remote := net.Pipe()
	context.AfterFunc(ctx, func() { remote.Close(); ws.CloseNow() })
	ws.SetReadLimit(chunk + 1)
	inbound := make(chan []byte, window)
	credit := make(chan struct{}, window)
	for i := 0; i < window; i++ {
		credit <- struct{}{}
	}

	// Reading acknowledgments must never wait on a concurrent application read.
	go func() {
		defer cancel()
		for {
			kind, b, err := ws.Read(ctx)
			if err != nil || kind != websocket.MessageBinary || len(b) == 0 {
				return
			}
			switch {
			case b[0] == 0 && len(b) == 1:
				select {
				case credit <- struct{}{}:
				default:
					return
				}
			case b[0] == 1 && len(b) > 1:
				select {
				case inbound <- b[1:]:
				default:
					return
				}
			default:
				return
			}
		}
	}()
	go func() {
		defer cancel()
		for {
			select {
			case b := <-inbound:
				if _, err := remote.Write(b); err != nil {
					return
				}
				if ws.Write(ctx, websocket.MessageBinary, []byte{0}) != nil {
					return
				}
			case <-ctx.Done():
				return
			}
		}
	}()
	go func() {
		defer cancel()
		buf := make([]byte, chunk+1)
		buf[0] = 1
		for {
			select {
			case <-credit:
			case <-ctx.Done():
				return
			}
			n, err := remote.Read(buf[1:])
			if err != nil || n == 0 || ws.Write(ctx, websocket.MessageBinary, buf[:n+1]) != nil {
				return
			}
		}
	}()
	return &tunnel{local, cancel}
}

// Authenticate both ends with device-only material, independent of the
// Worker's authorization decision. Subsequent traffic must use pinned TLS.
func (t *transport) tunnel(ctx context.Context, ws *websocket.Conn, x exchange, guest bool) (net.Conn, error) {
	c := bridge(t.ctx, ws)
	stop := context.AfterFunc(ctx, func() { c.Close() })
	defer stop()
	c.SetDeadline(time.Now().Add(8 * time.Second))
	prove := func(role string) bool {
		_, err := io.WriteString(c, x.seal(role, x.id))
		return err == nil
	}
	verify := func(role string) bool {
		buf := make([]byte, encoding.EncodedLen(len(x.id)+x.cred.box.Overhead()))
		if _, err := io.ReadFull(c, buf); err != nil {
			return false
		}
		id, err := x.open(role, string(buf))
		return err == nil && id == x.id
	}
	var valid bool
	if guest {
		valid = prove("guest") && verify("host")
	} else {
		valid = verify("guest") && prove("host")
	}
	if !valid || !stop() {
		c.Close()
		return nil, errUnauthorized
	}
	c.SetDeadline(time.Time{})
	return c, nil
}

func (t *transport) attach(ctx context.Context, x exchange) (net.Conn, error) {
	ws, _, err := t.authenticate(ctx, t.room, t.key, "attach", x.id)
	if err != nil {
		return nil, err
	}
	ack, err := receive(ctx, ws)
	if err != nil || ack.Type != "attached" || ack.ID != x.id {
		ws.CloseNow()
		return nil, errUnauthorized
	}
	return t.tunnel(ctx, ws, x, false)
}
