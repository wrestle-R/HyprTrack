//go:build ts_omit_logtail && ts_omit_netlog && ts_omit_cachenetmap && ts_omit_portmapper

package mesh

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"io"
	"log"
	"net"
	"net/http/httptest"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/wrestle-R/HyprTrack-Android/connect/engine"
	"tailscale.com/derp/derpserver"
	"tailscale.com/net/netns"
	"tailscale.com/net/stun/stuntest"
	"tailscale.com/tailcfg"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
)

type loopback struct{}

func (loopback) ListenPacket(context.Context, string, string) (net.PacketConn, error) {
	return net.ListenPacket("udp4", "127.0.0.1:0")
}

// Use the real tsnet, Noise control protocol, STUN, DERP and userspace TCP.
// Only the authority that approves the interactive login is simulated.
func controlServer(t testing.TB) *testcontrol.Server {
	t.Helper()
	for _, name := range []string{"TS_AUTHKEY", "TS_AUTH_KEY", "TS_CLIENT_SECRET", "TS_CLIENT_ID", "TS_ID_TOKEN", "TS_AUDIENCE"} {
		t.Setenv(name, "")
	}
	netns.SetEnabled(false)
	t.Cleanup(func() { netns.SetEnabled(true) })
	relay := derpserver.New(key.NewNode(), logger.Discard)
	server := httptest.NewUnstartedServer(derpserver.Handler(relay))
	server.Config.ErrorLog = logger.StdLogger(logger.Discard)
	server.StartTLS()
	t.Cleanup(func() { relay.Close(); server.Close() })
	stun, stop := stuntest.ServeWithPacketListener(t, loopback{})
	t.Cleanup(stop)
	const host = "127.0.0.1"
	control := &testcontrol.Server{
		RequireAuth: true,
		// This only sets the URL returned to the app. No browser or HTTP
		// client ever follows it. CompleteAuth handles it in memory.
		ExplicitBaseURL: "https://login.tailscale.com",
		DERPMap: &tailcfg.DERPMap{Regions: map[tailcfg.DERPRegionID]*tailcfg.DERPRegion{
			1: {RegionID: 1, RegionCode: "test", Nodes: []*tailcfg.DERPNode{{
				Name: "n1", RegionID: 1, HostName: host, IPv4: host, IPv6: "none",
				STUNPort: stun.Port, STUNTestIP: host, DERPPort: server.Listener.Addr().(*net.TCPAddr).Port,
				InsecureForTests: true,
			}}},
		}},
		Logf: logger.Discard,
	}
	control.HTTPTestServer = httptest.NewServer(control)
	t.Cleanup(control.HTTPTestServer.Close)
	return control
}

type device struct {
	engine.Transport
	change chan struct{}
	mu     sync.Mutex
	state  []byte
}

func (d *device) save(b []byte) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.state = slices.Clone(b)
}

func (d *device) snapshot() []byte {
	d.mu.Lock()
	defer d.mu.Unlock()
	return slices.Clone(d.state)
}

func startDevice(t testing.TB, ctx context.Context, control *testcontrol.Server, desktop bool, state []byte) *device {
	t.Helper()
	d := &device{change: make(chan struct{}, 1)}
	name := "Phone private label"
	if desktop {
		name = "Desktop private label"
	}
	id := sha256.Sum256([]byte(name))
	opts := engine.Options{
		ID: base64.RawURLEncoding.EncodeToString(id[:]), Desktop: desktop, Name: name, State: state,
		Save: d.save, Changed: func() {
			select {
			case d.change <- struct{}{}:
			default:
			}
		},
	}
	node, err := start(ctx, opts, control.HTTPTestServer.URL)
	if err != nil {
		t.Fatal(err)
	}
	d.Transport = node
	if _, benchmark := t.(*testing.B); !benchmark {
		t.Cleanup(func() { d.Close() })
	}
	return d
}

func (d *device) wait(t testing.TB, auth bool) string {
	t.Helper()
	timeout := time.After(12 * time.Second)
	for {
		select {
		case <-d.change:
			if auth && d.AuthURL() != "" && d.Endpoint() == "" {
				return d.AuthURL()
			}
			if !auth && d.Endpoint() != "" && d.AuthURL() == "" {
				return d.Endpoint()
			}
		case <-timeout:
			t.Fatalf("timeout waiting for status change (want login %v)", auth)
		}
	}
}

func (d *device) login(t testing.TB, control *testcontrol.Server) string {
	t.Helper()
	auth := d.wait(t, true)
	if !strings.HasPrefix(auth, "https://login.tailscale.com/auth/") || !control.CompleteAuth(auth) {
		t.Fatal("control did not approve the login URL")
	}
	return d.wait(t, false)
}

func TestLoginAndReconnect(t *testing.T) {
	var logs bytes.Buffer
	writer := log.Writer()
	log.SetOutput(&logs)
	defer log.SetOutput(writer)
	c := controlServer(t)
	d := startDevice(t, t.Context(), c, true, nil)
	addr := d.login(t, c)
	if !strings.HasPrefix(addr, "ts1-") || len(addr) > 1024 {
		t.Fatal("bad endpoint")
	}
	if len(d.snapshot()) == 0 {
		t.Fatal("engine did not receive credentials")
	}
	d.Close()
	if d.Endpoint() != "" || d.AuthURL() != "" {
		t.Fatal("published stale endpoint or URL after shutdown")
	}
	again := startDevice(t, t.Context(), c, true, d.snapshot())
	if again.wait(t, false) != addr || c.NumNodes() != 1 {
		t.Fatal("login did not survive restart")
	}
	again.Close()
	log.SetOutput(writer)
	for _, forbidden := range []string{"login.tailscale.com", "/auth/", "private label", "privkey:", "machinekey:"} {
		if strings.Contains(logs.String(), forbidden) {
			t.Fatal("sensitive data reached the default logger")
		}
	}
}

func TestStreamsAndStop(t *testing.T) {
	c := controlServer(t)
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	server := startDevice(t, ctx, c, true, nil)
	addr := server.login(t, c)
	client := startDevice(t, t.Context(), c, false, nil)
	client.login(t, c)

	for _, v := range []string{"", "localhost:47159", "https://example.org", "ts1-01", "ts1-0", "ts1-+1", "ts1-1\n", "ts1-99999999999999999999", client.Endpoint(), "ts1-9999999"} {
		if conn, err := client.Dial(t.Context(), v); err == nil || conn != nil {
			t.Fatalf("accepted invalid endpoint %q", v)
		}
	}
	dialCtx, stop := context.WithTimeout(ctx, 10*time.Second)
	defer stop()
	out, err := client.Dial(dialCtx, addr)
	if err != nil {
		t.Fatal(err)
	}
	in, err := server.Accept()
	if err != nil {
		t.Fatal(err)
	}
	for _, stream := range []net.Conn{out, in} {
		if err := stream.SetDeadline(time.Now().Add(5 * time.Second)); err != nil {
			t.Fatal(err)
		}
	}
	msg := []byte("hello")
	buf := make([]byte, len(msg))
	if _, err := out.Write(msg); err != nil {
		t.Fatal(err)
	}
	if _, err := io.ReadFull(in, buf); err != nil || !bytes.Equal(msg, buf) {
		t.Fatal("stream did not deliver the payload")
	}

	acceptDone := make(chan error, 1)
	go func() { _, err := server.Accept(); acceptDone <- err }()
	readDone := make(chan error, 1)
	go func() { _, err := in.Read(buf); readDone <- err }()
	cancel()
	for _, ch := range []chan error{acceptDone, readDone} {
		select {
		case err := <-ch:
			if err == nil {
				t.Fatal("stream survived cancellation")
			}
		case <-time.After(2 * time.Second):
			t.Fatal("cancellation did not unblock I/O")
		}
	}
	if server.Close() != nil || server.Close() != nil {
		t.Fatal("close failed")
	}
}

func TestCancelDuringLogin(t *testing.T) {
	c := controlServer(t)
	ctx, cancel := context.WithCancel(t.Context())
	d := startDevice(t, ctx, c, true, nil)
	d.wait(t, true)
	cancel()
	done := make(chan error, 1)
	go func() { _, err := d.Accept(); done <- err }()
	select {
	case err := <-done:
		if !errors.Is(err, net.ErrClosed) {
			t.Fatal("accept did not close")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("Accept blocked after cancellation")
	}
	d.Close()
	if d.AuthURL() != "" || d.Endpoint() != "" {
		t.Fatal("kept credentials visible after Close")
	}
}

func BenchmarkResumeAndStop(b *testing.B) {
	c := controlServer(b)
	first := startDevice(b, b.Context(), c, true, nil)
	first.login(b, c)
	first.Close()
	state := first.snapshot()
	b.ReportAllocs()
	for b.Loop() {
		d := startDevice(b, b.Context(), c, true, state)
		d.wait(b, false)
		d.Close()
	}
}

func TestExpiredNodeNeedsFreshLogin(t *testing.T) {
	c := controlServer(t)
	d := startDevice(t, t.Context(), c, true, nil)
	before := d.login(t, c)
	n := c.AllNodes()[0]
	n.KeyExpiry = time.Now().Add(-time.Minute)
	c.UpdateNode(n)
	challenge := d.wait(t, true)
	// testcontrol clones the expiring node for the replacement key,
	// including its past expiry date. Simulate the new key's lifetime.
	for _, replacement := range c.AllNodes() {
		if replacement.Key != n.Key {
			replacement.KeyExpiry = time.Now().Add(time.Hour)
			c.UpdateNode(replacement)
		}
	}
	if !c.CompleteAuth(challenge) {
		t.Fatal("could not approve re-authentication")
	}
	if before != d.wait(t, false) {
		t.Fatal("re-authentication changed the registered endpoint")
	}
}
