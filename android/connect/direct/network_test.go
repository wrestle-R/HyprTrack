//go:build integration

package direct

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"io"
	"math/big"
	"net"
	"os"
	"os/exec"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/pion/logging"
	"github.com/pion/turn/v5"
	"github.com/pion/webrtc/v4"
	"github.com/wrestle-R/HyprTrack/android/connect/engine"
)

const marker = "synthetic-private-screen-time"

type monitor struct {
	net.PacketConn
	bytes   atomic.Int64
	exposed atomic.Bool
	denied  atomic.Bool
}

func (m *monitor) ReadFrom(b []byte) (int, net.Addr, error) {
	n, a, err := m.PacketConn.ReadFrom(b)
	m.bytes.Add(int64(n))
	if bytes.Contains(b[:n], []byte(marker)) {
		m.exposed.Store(true)
	}
	return n, a, err
}

// Keep even TURN allocation sockets and permissions bound to loopback.
func localRelay(t *testing.T, denyPeers bool) (*monitor, webrtc.ICEServer) {
	t.Helper()
	udp, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	m := &monitor{PacketConn: udp}
	user, password := nonce(), nonce()
	expires := time.Now().Add(time.Minute)
	const realm = "test.invalid"
	s, err := turn.NewServer(turn.ServerConfig{
		Realm:         realm,
		LoggerFactory: &logging.DefaultLoggerFactory{Writer: io.Discard, DefaultLogLevel: logging.LogLevelDisabled},
		AuthHandler: func(a *turn.RequestAttributes) (string, []byte, bool) {
			if user != a.Username || time.Now().After(expires) {
				return "", nil, false
			}
			return user, turn.GenerateAuthKey(user, realm, password), true
		},
		PacketConnConfigs: []turn.PacketConnConfig{{
			PacketConn:            m,
			RelayAddressGenerator: &turn.RelayAddressGeneratorStatic{RelayAddress: net.ParseIP("127.0.0.1"), Address: "127.0.0.1"},
			PermissionHandler: func(_ net.Addr, ip net.IP) bool {
				if denyPeers {
					m.denied.Store(true)
					return false
				}
				return ip.IsLoopback()
			},
		}},
	})
	if err != nil {
		udp.Close()
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	return m, webrtc.ICEServer{URLs: []string{"turn:" + udp.LocalAddr().String() + "?transport=udp"}, Username: user, Credential: password}
}

func worker(t *testing.T, server *webrtc.ICEServer) string {
	t.Helper()
	return testWorker(t, server, "")
}

func testWorker(t *testing.T, server *webrtc.ICEServer, failure string) string {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	t.Cleanup(cancel)
	cmd := exec.CommandContext(ctx, "node", "test/server.mjs")
	if failure != "" {
		cmd.Args = append(cmd.Args, failure)
	}
	cmd.Dir = "../../signaling"
	in, err := cmd.StdinPipe()
	if err != nil {
		t.Fatal(err)
	}
	out, err := cmd.StdoutPipe()
	if err != nil {
		t.Fatal(err)
	}
	cmd.Stderr = os.Stderr
	if err = cmd.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		in.Close()
		if err := cmd.Wait(); err != nil {
			t.Error("Worker did not exit cleanly", err)
		}
	})
	if err = json.NewEncoder(in).Encode(server); err != nil {
		t.Fatal(err)
	}
	origin, err := bufio.NewReader(out).ReadString('\n')
	if err != nil || !strings.HasPrefix(origin, "http://127.0.0.1:") {
		t.Fatal("local Worker failed to start", err)
	}
	return strings.Replace(strings.TrimSpace(origin), "http:", "ws:", 1) + "/v1"
}

func startPair(t *testing.T, cfg config) (*transport, *transport, string) {
	t.Helper()
	ready := make(chan struct{}, 1)
	opts := engine.Options{Desktop: true, Save: func([]byte) {}, Changed: func() {
		select {
		case ready <- struct{}{}:
		default:
		}
	}}
	host, err := start(t.Context(), opts, cfg)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { host.Close() })
	select {
	case <-time.After(8 * time.Second):
		t.Fatal("desktop did not register")
	case <-ready:
	}
	if host.Endpoint() == "" {
		t.Fatal("missing endpoint")
	}
	guest, err := start(t.Context(), engine.Options{}, cfg)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { guest.Close() })
	secret := nonce()
	host.SetSecrets([]string{secret})
	return host, guest, secret
}

func connectPair(t *testing.T, h, g *transport, secret string) (net.Conn, net.Conn) {
	t.Helper()
	ctx, end := context.WithTimeout(t.Context(), 15*time.Second)
	defer end()
	client, err := g.DialAuthorized(ctx, h.Endpoint(), secret)
	if err != nil {
		t.Fatal("dial:", err)
	}
	return acceptPair(t, ctx, h, client)
}

func acceptPair(t *testing.T, ctx context.Context, h *transport, client net.Conn) (net.Conn, net.Conn) {
	t.Helper()
	t.Cleanup(func() { client.Close() })
	accept := make(chan net.Conn, 1)
	go func() { server, _ := h.Accept(); accept <- server }()
	select {
	case <-ctx.Done():
		t.Fatal("accept timed out")
	case server := <-accept:
		if server == nil {
			t.Fatal("accept failed")
		}
		t.Cleanup(func() { server.Close() })
		return client, server
	}
	panic("unreachable")
}

func certificate(t *testing.T, name string) (tls.Certificate, *x509.CertPool) {
	t.Helper()
	pub, priv, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	cert := &x509.Certificate{
		SerialNumber: big.NewInt(1), DNSNames: []string{name}, NotBefore: time.Now().Add(-time.Minute), NotAfter: time.Now().Add(time.Hour),
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth, x509.ExtKeyUsageClientAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, cert, cert, pub, priv)
	if err != nil {
		t.Fatal(err)
	}
	parsed, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	roots := x509.NewCertPool()
	roots.AddCert(parsed)
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: priv}, roots
}

func exerciseTLS(t *testing.T, client, server net.Conn) {
	t.Helper()
	clientCert, clientRoot := certificate(t, "phone.invalid")
	serverCert, serverRoot := certificate(t, "desktop.invalid")
	a := tls.Client(client, &tls.Config{Certificates: []tls.Certificate{clientCert}, RootCAs: serverRoot, ServerName: "desktop.invalid", MinVersion: tls.VersionTLS13})
	b := tls.Server(server, &tls.Config{Certificates: []tls.Certificate{serverCert}, ClientCAs: clientRoot, ClientAuth: tls.RequireAndVerifyClientCert, MinVersion: tls.VersionTLS13})
	if err := a.SetDeadline(time.Now().Add(12 * time.Second)); err != nil {
		t.Fatal(err)
	}
	if err := b.SetDeadline(time.Now().Add(12 * time.Second)); err != nil {
		t.Fatal(err)
	}
	data := bytes.Repeat([]byte(marker), 16000)
	result := make(chan error, 1)
	go func() {
		buf := make([]byte, len(data))
		_, err := io.ReadFull(b, buf)
		if err == nil {
			_, err = b.Write(buf)
		}
		result <- err
	}()
	if _, err := a.Write(data); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, len(data))
	if _, err := io.ReadFull(a, buf); err != nil {
		t.Fatal(err)
	}
	if err := <-result; err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(buf, data) || a.ConnectionState().Version != tls.VersionTLS13 || len(b.ConnectionState().VerifiedChains) == 0 {
		t.Fatal("TLS roundtrip or authentication failed")
	}
}

func TestDataChannels(t *testing.T) {
	for _, relay := range []bool{false, true} {
		name := "direct"
		if relay {
			name = "fallback"
		}
		t.Run(name, func(t *testing.T) {
			observed, ice := localRelay(t, false)
			cfg := config{loopback: true, url: worker(t, &ice), skipTURN: !relay, blockDirect: relay, directTimeout: 2 * time.Second}
			h, g, secret := startPair(t, cfg)
			if _, err := g.DialAuthorized(t.Context(), h.Endpoint(), nonce()); err == nil {
				t.Fatal("unpaired guest connected")
			}
			client, server := connectPair(t, h, g, secret)
			want := webrtc.ICECandidateTypeHost
			if relay {
				want = webrtc.ICECandidateTypeRelay
			}
			checkICEPair(t, want, client, server)
			h.SetSecrets(nil)
			if _, err := g.DialAuthorized(t.Context(), h.Endpoint(), secret); err == nil {
				t.Fatal("revoked guest connected")
			}
			// An already-established TLS handshake must not depend on the QR still being active.
			if err := client.SetReadDeadline(time.Now().Add(20 * time.Millisecond)); err != nil {
				t.Fatal(err)
			}
			if _, err := client.Read(make([]byte, 1)); !errors.Is(err, os.ErrDeadlineExceeded) {
				t.Fatal("expected deadline", err)
			}
			if err := client.SetDeadline(time.Time{}); err != nil {
				t.Fatal(err)
			}
			exerciseTLS(t, client, server)
			if observed.exposed.Load() {
				t.Fatal("plaintext visible to relay")
			}
			if count := observed.bytes.Load(); (relay && count < 100000) || (!relay && count != 0) {
				t.Fatalf("unexpected TURN traffic %d bytes", count)
			}
			done := make(chan error, 1)
			go func() { _, err := client.Read(make([]byte, 64)); done <- err }()
			g.Close()
			select {
			case err := <-done:
				if err == nil {
					t.Fatal("read succeeded after close")
				}
			case <-time.After(2 * time.Second):
				t.Fatal("stalled read after close")
			}
		})
	}
}

func checkICEPair(t *testing.T, want webrtc.ICECandidateType, peers ...net.Conn) {
	t.Helper()
	for _, conn := range peers {
		s, ok := conn.(*stream)
		if !ok {
			t.Fatalf("expected WebRTC, got %T", conn)
		}
		pair, err := s.pc.SCTP().Transport().ICETransport().GetSelectedCandidatePair()
		if err != nil || pair == nil {
			t.Fatal("missing ICE pair")
		}
		if pair.Local.Typ != want || pair.Remote.Typ != want {
			t.Fatalf("unexpected ICE route %s / %s", pair.Local.Typ, pair.Remote.Typ)
		}
	}
}

// Exercise the same authorization, quota and retry path used in production.
// Only the provider (loopback TURN) and ICE candidate addresses differ.
func TestLocalTURNFirst(t *testing.T) {
	for _, tc := range []struct {
		name                  string
		denyTURN, blockDirect bool
	}{
		{"TURN", false, false},
		{"DirectAfterDeniedTURN", true, false},
		{"WebSocketAfterBothFail", true, true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			observed, ice := localRelay(t, tc.denyTURN)
			cfg := config{loopback: true, url: worker(t, &ice), blockDirect: tc.blockDirect, directTimeout: 2 * time.Second}
			if tc.denyTURN {
				cfg.turnTimeout = 3 * time.Second
			}
			h, g, secret := startPair(t, cfg)
			client, server := connectPair(t, h, g, secret)
			if observed.denied.Load() != tc.denyTURN || observed.bytes.Load() == 0 {
				t.Fatal("expected an actual local TURN attempt with the configured permissions")
			}
			switch {
			case tc.blockDirect:
				for _, conn := range []net.Conn{client, server} {
					if _, ok := conn.(*tunnel); !ok {
						t.Fatalf("expected WebSocket tunnel, got %T", conn)
					}
				}
			case tc.denyTURN:
				checkICEPair(t, webrtc.ICECandidateTypeHost, client, server)
			default:
				checkICEPair(t, webrtc.ICECandidateTypeRelay, client, server)
			}
			exerciseTLS(t, client, server)
			if observed.exposed.Load() || (!tc.denyTURN && observed.bytes.Load() < 100000) {
				t.Fatal("unexpected TURN payload")
			}
		})
	}
}

func TestFreeWorkerRelay(t *testing.T) {
	cfg := config{loopback: true, url: worker(t, nil), blockDirect: true, directTimeout: time.Second}
	h, g, secret := startPair(t, cfg)
	client, server := connectPair(t, h, g, secret)
	if _, ok := client.(*tunnel); !ok {
		t.Fatal("expected Worker tunnel")
	}
	exerciseTLS(t, client, server)
	h.Close()
	if _, err := h.Accept(); !errors.Is(err, net.ErrClosed) {
		t.Fatal("accept did not close")
	}
}

func TestCredentialServiceFailure(t *testing.T) {
	for _, failure := range []string{"both", "host"} {
		t.Run(failure, func(t *testing.T) {
			_, ice := localRelay(t, false)
			cfg := config{loopback: true, url: testWorker(t, &ice, failure), directTimeout: 2 * time.Second}
			h, g, secret := startPair(t, cfg)
			client, server := connectPair(t, h, g, secret)
			checkICEPair(t, webrtc.ICECandidateTypeHost, client, server)
			exerciseTLS(t, client, server)
		})
	}
}

func TestNewGuestOlderListener(t *testing.T) {
	observed, ice := localRelay(t, false)
	h, g, secret := startPair(t, config{loopback: true, url: worker(t, &ice), skipTURN: true, directTimeout: 2 * time.Second})
	g.cfg.skipTURN = false
	client, server := connectPair(t, h, g, secret)
	checkICEPair(t, webrtc.ICECandidateTypeHost, client, server)
	exerciseTLS(t, client, server)
	if observed.bytes.Load() != 0 {
		t.Fatal("TURN used without host opt-in")
	}
}
