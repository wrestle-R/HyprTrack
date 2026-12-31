package direct

import (
	"context"
	"errors"
	"strings"
	"testing"

	"github.com/pion/webrtc/v4"
	"github.com/wrestle-R/HyprTrack/android/connect/engine"
)

func TestNoImplicitSignaling(t *testing.T) {
	original := SignalURL
	defer func() { SignalURL = original }()
	for _, u := range []string{"", "http://example.com", "wss://example.com", "https://example.com/?id=abc", "https://user@example.com", "https://example.com/signal"} {
		SignalURL = u
		if tr, err := Start(t.Context(), engine.Options{Desktop: true, Save: func([]byte) { t.Fatal("unexpected credential creation") }}); !errors.Is(err, ErrUnconfigured) || tr != nil {
			t.Fatal("invalid origin accepted")
		}
	}
	SignalURL = "https://example.invalid"
	tr, err := Start(t.Context(), engine.Options{})
	if err != nil {
		t.Fatal(err)
	}
	defer tr.Close()
	if tr.Endpoint() != "" {
		t.Fatal("phone should not have an inbound endpoint")
	}
	if _, err := tr.Dial(t.Context(), nonce()); err == nil {
		t.Fatal("unauthorized dial accepted")
	}
	for _, endpoint := range []string{"https://example.com", strings.Repeat("A", 42) + "B", "", strings.Repeat("/", 43)} {
		if _, err := tr.(engine.AuthorizedTransport).DialAuthorized(t.Context(), endpoint, nonce()); !errors.Is(err, errUnauthorized) {
			t.Fatal("untrusted endpoint accepted")
		}
	}
	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	if _, err := tr.(engine.AuthorizedTransport).DialAuthorized(ctx, nonce(), nonce()); err == nil {
		t.Fatal("cancelled dial succeeded")
	}
}

func TestSealedSignaling(t *testing.T) {
	secret, room := nonce(), nonce()
	c, err := derive(room, secret)
	if err != nil {
		t.Fatal(err)
	}
	other, err := derive(nonce(), secret)
	if err != nil {
		t.Fatal(err)
	}
	if public(c.identity) == public(other.identity) {
		t.Fatal("cross-room tracking key")
	}
	x := exchange{room, nonce(), nonce(), nonce(), "direct", c}
	sdp := "v=0\r\na=ice-pwd:synthetic\r\n"
	sealed := x.seal("offer", sdp)
	if got, err := x.open("offer", sealed); err != nil || got != sdp {
		t.Fatal("SDP round trip")
	}
	if _, err := x.open("answer", sealed); err == nil {
		t.Fatal("reflected offer accepted")
	}
	replay := x
	replay.hostNonce = nonce()
	if _, err := replay.open("offer", sealed); err == nil {
		t.Fatal("replay accepted")
	}
	replay = x
	replay.mode = "relay"
	if _, err := replay.open("offer", sealed); err == nil {
		t.Fatal("forced relay accepted")
	}
	raw, _ := encoding.DecodeString(sealed)
	raw[0] ^= 1
	if _, err := x.open("offer", encoding.EncodeToString(raw)); err == nil {
		t.Fatal("tampering accepted")
	}
}

func TestRejectUntrustedRelay(t *testing.T) {
	var cfg config
	server := webrtc.ICEServer{URLs: []string{"turn:127.0.0.1:1234?transport=udp"}, Username: nonce(), Credential: nonce()}
	if _, err := cfg.ice("turn", []webrtc.ICEServer{server}); err == nil {
		t.Fatal("loopback relay accepted")
	}
	server.URLs = []string{"turns:turn.cloudflare.com:443?transport=tcp"}
	if c, err := cfg.ice("turn", []webrtc.ICEServer{server}); err != nil || c.ICETransportPolicy != webrtc.ICETransportPolicyRelay {
		t.Fatal("expected approved relay")
	}
	if c, err := cfg.ice("direct", []webrtc.ICEServer{server}); err != nil || !strings.HasPrefix(c.ICEServers[0].URLs[0], "stun:") {
		t.Fatal("unexpected direct allocation")
	}
}

func TestRefusalIsBoundToTheCurrentOffer(t *testing.T) {
	id := nonce()
	if !unavailable(frame{Type: "unavailable", ID: id}, id) {
		t.Fatal("provider refusal not recognized")
	}
	for _, m := range []frame{
		{Type: "reject", ID: id},
		{Type: "unavailable", ID: nonce()},
		{Type: "unavailable", ID: id, Data: nonce()},
		{Type: "unavailable", ID: id, Tunnel: true},
	} {
		if unavailable(m, id) {
			t.Fatal("unrelated or malformed frame permitted a retry")
		}
	}
}
