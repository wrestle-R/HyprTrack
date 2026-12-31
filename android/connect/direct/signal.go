package direct

import (
	"context"
	"crypto/ed25519"
	"math/rand/v2"
	"net"
	"net/http"
	"strings"
	"time"

	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
	"github.com/pion/webrtc/v4"
)

type frame struct {
	TURN      bool               `json:"turn,omitempty"`
	Tunnel    bool               `json:"tunnel,omitempty"`
	Type      string             `json:"type"`
	ID        string             `json:"id,omitempty"`
	Key       string             `json:"key,omitempty"`
	Nonce     string             `json:"nonce,omitempty"`
	Mode      string             `json:"mode,omitempty"`
	Signature string             `json:"signature,omitempty"`
	Data      string             `json:"data,omitempty"`
	ICE       []webrtc.ICEServer `json:"ice,omitempty"`
}

func send(ctx context.Context, ws *websocket.Conn, m frame) error {
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	if wsjson.Write(ctx, ws, m) != nil {
		return errFailed
	}
	return nil
}

func receive(ctx context.Context, ws *websocket.Conn) (frame, error) {
	var m frame
	if wsjson.Read(ctx, ws, &m) != nil {
		return frame{}, errFailed
	}
	return m, nil
}

func (t *transport) authenticate(ctx context.Context, room string, key ed25519.PrivateKey, mode, clientNonce string) (*websocket.Conn, string, error) {
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	opts := &websocket.DialOptions{
		HTTPHeader: http.Header{"X-Room": {room}, "X-Key": {public(key)}},
		HTTPClient: &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }},
	}
	ws, _, err := websocket.Dial(ctx, t.cfg.url, opts)
	if err != nil {
		return nil, "", errFailed
	}
	ws.SetReadLimit(36 * 1024)
	challenge, err := receive(ctx, ws)
	_, invalid := decode32(challenge.ID)
	if err != nil || challenge.Type != "challenge" || invalid != nil {
		ws.CloseNow()
		return nil, "", errUnauthorized
	}
	// A v1 Worker or desktop without this capability still accepts direct.
	if mode == "turn" && !challenge.TURN {
		ws.CloseNow()
		return nil, "", errNoTURN
	}
	transcript := strings.Join([]string{"hyprtrack/v1", room, public(key), challenge.ID, clientNonce, mode}, "\n")
	sig := ed25519.Sign(key, []byte(transcript))
	err = send(ctx, ws, frame{Type: "auth", TURN: mode == "host" && !t.cfg.skipTURN, Nonce: clientNonce, Mode: mode, Signature: encoding.EncodeToString(sig)})
	if err != nil {
		ws.CloseNow()
		return nil, "", err
	}
	return ws, challenge.ID, nil
}

func (t *transport) dial(ctx context.Context, room string, c *credential, mode string) (net.Conn, error) {
	guestNonce := nonce()
	ws, id, err := t.authenticate(ctx, room, c.identity, mode, guestNonce)
	if err != nil {
		return nil, err
	}
	ready, err := receive(ctx, ws)
	if err == nil && mode == "turn" && unavailable(ready, id) {
		ws.CloseNow()
		return nil, errNoTURN
	}
	_, invalid := decode32(ready.Nonce)
	if err != nil || ready.Type != "ready" || ready.ID != id || invalid != nil {
		ws.CloseNow()
		return nil, errUnauthorized
	}
	x := exchange{room, id, guestNonce, ready.Nonce, mode, c}
	if mode == "relay" && ready.Tunnel && len(ready.ICE) == 0 {
		return t.tunnel(ctx, ws, x, true)
	}
	defer ws.CloseNow()
	if ready.Tunnel || mode == "relay" || (mode == "direct" && len(ready.ICE) != 0) {
		return nil, errUnauthorized
	}
	p, err := t.peer(mode, ready.ICE)
	if err != nil {
		return nil, err
	}
	defer p.release()
	offer, err := p.describe(ctx, true)
	if err != nil {
		if mode == "turn" && ctx.Err() != nil {
			return nil, errICE
		}
		return nil, err
	}
	if err = send(ctx, ws, frame{Type: "offer", ID: id, Data: x.seal("offer", offer)}); err != nil {
		return nil, err
	}
	answer, err := receive(ctx, ws)
	if mode == "turn" {
		if err == nil && unavailable(answer, id) {
			return nil, errNoTURN
		}
		if err != nil && ctx.Err() != nil {
			return nil, errICE
		}
	}
	if err != nil || answer.Type != "answer" || answer.ID != id {
		return nil, errFailed
	}
	sdp, err := x.open("answer", answer.Data)
	if err != nil {
		return nil, err
	}
	if err = p.remote(webrtc.SDPTypeAnswer, sdp); err != nil {
		return nil, err
	}
	return p.wait(ctx, t.ctx)
}

func unavailable(m frame, id string) bool {
	return m.Type == "unavailable" && m.ID == id && !m.Tunnel && len(m.ICE) == 0 && m.Data == "" && m.Nonce == ""
}

func (t *transport) listen() {
	delay := time.Second
	for t.ctx.Err() == nil {
		began := time.Now()
		t.serve()
		t.status(false)
		if time.Since(began) > time.Minute {
			delay = time.Second
		}
		select {
		case <-t.ctx.Done():
			return
		case <-time.After(delay + rand.N(delay)):
		}
		delay = min(30*time.Second, delay*2)
	}
}

func keepAlive(ctx context.Context, ws *websocket.Conn) {
	ticker := time.NewTicker(45 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			probe, stop := context.WithTimeout(ctx, 10*time.Second)
			err := ws.Ping(probe)
			stop()
			if err != nil {
				ws.CloseNow()
				return
			}
		}
	}
}

type pending struct {
	exchange
	key     string
	expires time.Time
}

func (t *transport) serve() {
	ctx, cancel := context.WithCancel(t.ctx)
	defer cancel()
	ws, id, err := t.authenticate(ctx, t.room, t.key, "host", nonce())
	if err != nil {
		return
	}
	defer ws.CloseNow()
	wait, stop := context.WithTimeout(ctx, 10*time.Second)
	ack, err := receive(wait, ws)
	stop()
	if err != nil || ack.Type != "listening" || ack.ID != id {
		return
	}
	t.status(true)
	go keepAlive(ctx, ws)
	requests := map[string]pending{}
	for {
		m, err := receive(ctx, ws)
		if err != nil {
			return
		}
		if _, err = decode32(m.ID); err != nil {
			return
		}
		for k, v := range requests {
			if time.Now().After(v.expires) {
				delete(requests, k)
			}
		}
		switch m.Type {
		case "withdraw":
			delete(requests, m.ID)
		case "knock":
			cred := t.lookup(m.Key)
			_, invalid := decode32(m.Nonce)
			if cred == nil || invalid != nil || (m.Mode != "direct" && m.Mode != "relay" && (m.Mode != "turn" || t.cfg.skipTURN)) || len(requests) >= 8 {
				if send(ctx, ws, frame{Type: "reject", ID: m.ID}) != nil {
					return
				}
				continue
			}
			x := exchange{t.room, m.ID, m.Nonce, nonce(), m.Mode, nil}
			requests[m.ID] = pending{x, m.Key, time.Now().Add(25 * time.Second)}
			if send(ctx, ws, frame{Type: "approve", ID: m.ID, Nonce: x.hostNonce}) != nil {
				return
			}
		case "offer", "attach":
			req, ok := requests[m.ID]
			delete(requests, m.ID)
			req.cred = t.lookup(req.key)
			if !ok || req.cred == nil || (m.Type == "attach") != (req.mode == "relay") {
				continue
			}
			select {
			case t.permits <- struct{}{}:
				go t.answer(ctx, ws, m, req.exchange)
			default:
				if send(ctx, ws, frame{Type: "reject", ID: m.ID}) != nil {
					return
				}
			}
		}
	}
}

func (t *transport) answer(parent context.Context, ws *websocket.Conn, m frame, x exchange) {
	defer func() { <-t.permits }()
	ctx, cancel := context.WithTimeout(parent, 25*time.Second)
	defer cancel()
	if m.Type == "attach" {
		conn, err := t.attach(ctx, x)
		if err == nil {
			t.deliver(ctx, conn)
		}
		return
	}
	sdp, err := x.open("offer", m.Data)
	if err != nil {
		// Reject immediately. An invalid proof must never look like a slow
		// relay candidate gathering attempt to the initiator.
		_ = send(ctx, ws, frame{Type: "reject", ID: x.id})
		return
	}
	p, err := t.peer(x.mode, m.ICE)
	if err != nil {
		return
	}
	defer p.release()
	if p.remote(webrtc.SDPTypeOffer, sdp) != nil {
		return
	}
	answer, err := p.describe(ctx, false)
	if err != nil {
		return
	}
	if send(ctx, ws, frame{Type: "answer", ID: x.id, Data: x.seal("answer", answer)}) != nil {
		return
	}
	conn, err := p.wait(ctx, t.ctx)
	if err != nil {
		return
	}
	t.deliver(ctx, conn)
}

func (t *transport) deliver(ctx context.Context, conn net.Conn) {
	select {
	case t.accept <- conn:
	case <-ctx.Done():
		conn.Close()
	}
}
