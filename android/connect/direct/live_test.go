//go:build integration

package direct

import (
	"bytes"
	"crypto/tls"
	"io"
	"os"
	"slices"
	"testing"
	"time"

	"github.com/pion/webrtc/v4"
)

// Explicit opt-in only. Run synthetic peers against the deployed signaling
// service. Loopback ICE restricts candidates to the runner, so that only the
// forced relay sends the encrypted test stream through Cloudflare.
func TestDeployedSignaling(t *testing.T) {
	if os.Getenv("HYPRTRACK_TEST_PUBLIC_WORKER") != "1" {
		t.Skip("requires explicit opt-in")
	}
	for _, tc := range []struct {
		name  string
		block bool
	}{{"DataChannel", false}, {"Relay", true}} {
		t.Run(tc.name, func(t *testing.T) {
			exerciseEngine(t, config{url: "wss://hyprtrack-connect.vidyoyo.workers.dev/v1", loopback: true, skipTURN: true, blockDirect: tc.block, directTimeout: 3 * time.Second})
		})
	}
}

// Measure the deployed signaling path separately from the synthetic SQL
// benchmarks. This is transport latency with a fixed payload, no database.
func TestPublicPathTimings(t *testing.T) {
	if os.Getenv("HYPRTRACK_TEST_PUBLIC_WORKER") != "1" {
		t.Skip("requires explicit opt-in")
	}
	for _, blocked := range []bool{false, true} {
		start := time.Now()
		h, g, secret := startPair(t, config{url: "wss://hyprtrack-connect.vidyoyo.workers.dev/v1", loopback: true, skipTURN: true, blockDirect: blocked, directTimeout: 3 * time.Second})
		client, server := connectPair(t, h, g, secret)
		_, tunnelled := client.(*tunnel)
		if tunnelled != blocked {
			t.Fatal("unexpected transport")
		}
		cc, cr := certificate(t, "phone.invalid")
		sc, sr := certificate(t, "desktop.invalid")
		a := tls.Client(client, &tls.Config{Certificates: []tls.Certificate{cc}, RootCAs: sr, ServerName: "desktop.invalid", MinVersion: tls.VersionTLS13})
		b := tls.Server(server, &tls.Config{Certificates: []tls.Certificate{sc}, ClientCAs: cr, ClientAuth: tls.RequireAndVerifyClientCert, MinVersion: tls.VersionTLS13})
		deadline := time.Now().Add(35 * time.Second)
		if a.SetDeadline(deadline) != nil || b.SetDeadline(deadline) != nil {
			t.Fatal("deadlines")
		}
		request := bytes.Repeat([]byte("q"), 96)
		response := bytes.Repeat([]byte("r"), 1150)
		done := make(chan error, 1)
		const n = 21
		go func() {
			buf := make([]byte, len(request))
			for range n {
				if _, err := io.ReadFull(b, buf); err != nil {
					done <- err
					return
				}
				if _, err := b.Write(response); err != nil {
					done <- err
					return
				}
			}
			done <- nil
		}()
		if err := a.Handshake(); err != nil {
			t.Fatal("handshake failed")
		}
		cold := time.Since(start)
		samples := make([]time.Duration, n)
		buf := make([]byte, len(response))
		for i := range n {
			before := time.Now()
			if _, err := a.Write(request); err != nil {
				t.Fatal("write failed")
			}
			if _, err := io.ReadFull(a, buf); err != nil || !bytes.Equal(buf, response) {
				t.Fatal("read failed")
			}
			samples[i] = time.Since(before)
		}
		if <-done != nil {
			t.Fatal("peer failed")
		}
		slices.Sort(samples)
		t.Logf("Worker relay=%v setup=%v 21 requests of 96 B + 1150 B p50=%v p95=%v", tunnelled, cold, samples[10], samples[19])
		client.Close()
		server.Close()
		h.Close()
		g.Close()
	}
}

// One paired synthetic stream only, with no fallback allowed to pass as TURN.
func TestDeployedTURN(t *testing.T) {
	if os.Getenv("HYPRTRACK_TEST_PUBLIC_TURN") != "1" {
		t.Skip("requires explicit opt-in")
	}
	began := time.Now()
	h, g, secret := startPair(t, config{url: "wss://hyprtrack-connect.vidyoyo.workers.dev/v1", directTimeout: 15 * time.Second})
	client, server := connectPair(t, h, g, secret)
	defer client.Close()
	defer server.Close()
	checkICEPair(t, webrtc.ICECandidateTypeRelay, client, server)
	exerciseTLS(t, client, server)
	t.Logf("verified both selected relay pairs and mutually authenticated TLS echo in %s", time.Since(began))
}
