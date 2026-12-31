package direct

import (
	"context"
	"errors"
	"io"
	"net"
	"strings"
	"time"

	"github.com/pion/datachannel"
	"github.com/pion/ice/v4"
	"github.com/pion/logging"
	"github.com/pion/webrtc/v4"
)

var errICE = errors.New("direct: ICE connection failed")

type peer struct {
	pc     *webrtc.PeerConnection
	opened chan datachannel.ReadWriteCloserDeadliner
	failed chan struct{}
}

func (cfg config) ice(mode string, servers []webrtc.ICEServer) (webrtc.Configuration, error) {
	var c webrtc.Configuration
	if mode == "direct" {
		if !cfg.loopback {
			c.ICEServers = []webrtc.ICEServer{{URLs: []string{"stun:stun.cloudflare.com:3478"}}}
		}
		return c, nil
	}
	if mode != "relay" || len(servers) != 1 {
		return c, errFailed
	}
	s := servers[0]
	password, ok := s.Credential.(string)
	if !ok || s.Username == "" || password == "" || len(s.URLs) == 0 || len(s.URLs) > 6 {
		return c, errFailed
	}
	// Signaling cannot redirect a peer to an arbitrary ICE server.
	for _, url := range s.URLs {
		switch url {
		case "turn:turn.cloudflare.com:3478?transport=udp", "turn:turn.cloudflare.com:3478?transport=tcp",
			"turns:turn.cloudflare.com:5349?transport=tcp", "turn:turn.cloudflare.com:80?transport=udp",
			"turn:turn.cloudflare.com:80?transport=tcp", "turns:turn.cloudflare.com:443?transport=tcp":
		default:
			if !cfg.loopback || !strings.HasPrefix(url, "turn:127.0.0.1:") {
				return c, errFailed
			}
		}
	}
	c.ICETransportPolicy = webrtc.ICETransportPolicyRelay
	c.ICEServers = servers
	return c, nil
}

func (t *transport) peer(mode string, servers []webrtc.ICEServer) (*peer, error) {
	cfg, err := t.cfg.ice(mode, servers)
	if err != nil {
		return nil, err
	}
	var settings webrtc.SettingEngine
	settings.LoggerFactory = &logging.DefaultLoggerFactory{Writer: io.Discard, DefaultLogLevel: logging.LogLevelDisabled}
	settings.DetachDataChannels()
	settings.EnableDataChannelBlockWrite(true)
	settings.SetSCTPMaxMessageSize(chunk)
	settings.SetICEMulticastDNSMode(ice.MulticastDNSModeDisabled)
	settings.SetSTUNGatherTimeout(3 * time.Second)
	settings.SetRemoteIPFilter(func(ip net.IP) bool { return ip.IsGlobalUnicast() })
	if t.cfg.loopback {
		settings.SetNetworkTypes([]webrtc.NetworkType{webrtc.NetworkTypeUDP4})
		settings.SetIncludeLoopbackCandidate(true)
		settings.SetIPFilter(func(ip net.IP) bool { return ip.IsLoopback() })
		settings.SetRemoteIPFilter(func(ip net.IP) bool { return ip.IsLoopback() && (!t.cfg.blockDirect || mode == "relay") })
	}
	api := webrtc.NewAPI(webrtc.WithSettingEngine(settings), webrtc.WithMediaEngine(&webrtc.MediaEngine{}))
	pc, err := api.NewPeerConnection(cfg)
	if err != nil {
		return nil, errFailed
	}
	p := &peer{pc: pc, opened: make(chan datachannel.ReadWriteCloserDeadliner, 1), failed: make(chan struct{}, 1)}
	fail := func() {
		select {
		case p.failed <- struct{}{}:
		default:
		}
	}
	pc.OnConnectionStateChange(func(state webrtc.PeerConnectionState) {
		if state == webrtc.PeerConnectionStateFailed || state == webrtc.PeerConnectionStateClosed {
			fail()
		}
	})
	// Negotiate exactly one reliable ordered stream without an in-band DCEP
	// handshake. Both endpoints use the same fixed channel ID.
	id, negotiated := uint16(0), true
	dc, err := pc.CreateDataChannel("hyprtrack/v1", &webrtc.DataChannelInit{ID: &id, Negotiated: &negotiated})
	if err != nil {
		pc.Close()
		return nil, errFailed
	}
	dc.OnOpen(func() {
		rw, err := dc.DetachWithDeadline()
		if err != nil {
			fail()
			return
		}
		p.opened <- rw
	})
	return p, nil
}

func (p *peer) release() {
	if p.pc != nil {
		p.pc.Close()
	}
}

func (p *peer) remote(kind webrtc.SDPType, sdp string) error {
	if p.pc.SetRemoteDescription(webrtc.SessionDescription{Type: kind, SDP: sdp}) != nil {
		return errFailed
	}
	return nil
}

func (p *peer) describe(ctx context.Context, offer bool) (string, error) {
	var desc webrtc.SessionDescription
	var err error
	if offer {
		desc, err = p.pc.CreateOffer(nil)
	} else {
		desc, err = p.pc.CreateAnswer(nil)
	}
	if err != nil {
		return "", errFailed
	}
	done := webrtc.GatheringCompletePromise(p.pc)
	if p.pc.SetLocalDescription(desc) != nil {
		return "", errFailed
	}
	select {
	case <-ctx.Done():
		return "", ctx.Err()
	case <-done:
		d := p.pc.LocalDescription()
		if d == nil {
			return "", errFailed
		}
		return d.SDP, nil
	}
}

func (p *peer) wait(ctx, lifetime context.Context) (net.Conn, error) {
	select {
	case <-ctx.Done():
		return nil, errICE
	case <-p.failed:
		return nil, errICE
	case ch := <-p.opened:
		c := &stream{ch: ch, pc: p.pc}
		p.pc = nil
		c.stop = context.AfterFunc(lifetime, func() { c.shutdown() })
		return c, nil
	}
}
