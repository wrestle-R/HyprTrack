package mesh

import (
	"bytes"
	"context"
	"errors"
	"strings"
	"testing"

	"github.com/wrestle-R/HyprTrack/android/connect/engine"
	"tailscale.com/ipn"
)

func TestCanceledStart(t *testing.T) {
	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	node, err := Start(ctx, engine.Options{})
	if node != nil || !errors.Is(err, context.Canceled) {
		t.Fatal("canceled start returned a live transport")
	}
}

func TestRefuseUnsafeConfiguration(t *testing.T) {
	opts := engine.Options{ID: strings.Repeat("A", 43), Save: func([]byte) {}}
	check := func() {
		t.Helper()
		node, err := start(t.Context(), opts, "http://127.0.0.1:0")
		if node != nil {
			node.Close()
			t.Fatal("unsafe Tailscale configuration started")
		}
		if err == nil || strings.Contains(err.Error(), "synthetic-secret") {
			t.Fatal("configuration error missing or exposed credential")
		}
	}
	if !safeBuild {
		check()
		return
	}
	for _, env := range []string{"TS_AUTHKEY", "TS_AUTH_KEY", "TS_CLIENT_SECRET", "TS_CLIENT_ID", "TS_ID_TOKEN", "TS_AUDIENCE"} {
		t.Setenv(env, "synthetic-secret")
		check()
		t.Setenv(env, "")
	}
	opts.State = []byte("synthetic-secret")
	check()
}

func TestLoginURL(t *testing.T) {
	const good = "https://login.tailscale.com/a/synthetic"
	if loginURL(good) != good {
		t.Fatal("rejected interactive login")
	}
	for _, raw := range []string{
		"http://login.tailscale.com/a/invalid",
		"https://login.tailscale.com.invalid/a/invalid",
		"https://login.tailscale.com@invalid.com/",
		"https://invalid@login.tailscale.com/",
		"https://login.tailscale.com:8080/",
		"javascript:alert(1)", good + "\n",
	} {
		if loginURL(raw) != "" {
			t.Fatal("untrusted login URL accepted")
		}
	}
}

func TestEngineStore(t *testing.T) {
	var snapshot []byte
	save := func(b []byte) { snapshot = b }
	s, err := loadStore(nil, save)
	if err != nil {
		t.Fatal(err)
	}
	input := []byte("test-only")
	if err := s.WriteState("a", input); err != nil {
		t.Fatal(err)
	}
	clear(input)
	if err := s.WriteState("b", []byte("delete")); err != nil {
		t.Fatal(err)
	}
	if err := s.WriteState("b", nil); err != nil {
		t.Fatal(err)
	}
	restored, err := loadStore(snapshot, save)
	if err != nil {
		t.Fatal(err)
	}
	clear(snapshot)
	b, err := restored.ReadState("a")
	if err != nil {
		t.Fatal(err)
	}
	clear(b)
	b, err = restored.ReadState("a")
	if err != nil || !bytes.Equal(b, []byte("test-only")) {
		t.Fatal("stored credentials were mutable")
	}
	if _, err := restored.ReadState("b"); !errors.Is(err, ipn.ErrStateNotExist) {
		t.Fatal("deleted credential restored")
	}
}
