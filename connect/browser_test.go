package main

import (
	"bufio"
	"context"
	"os"
	"os/exec"
	"strings"
	"testing"
	"time"
)

// Opt in with CONNECT_BROWSER_TEST=1. Never pass even a short-lived launch
// token or pairing code in test arguments, environment variables or logs.
func TestBrowser(t *testing.T) {
	if os.Getenv("CONNECT_BROWSER_TEST") != "1" {
		t.Skip("requires Playwright, Chromium and zbarimg")
	}
	s := setupDemo(t)
	if s.phone.Command(`{"op":"mode","mode":"local"}`) != "{}" {
		t.Fatal("cannot enable synthetic phone")
	}
	ctx, cancel := context.WithTimeout(t.Context(), 60*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, "node", "tests/dashboard.cjs")
	cmd.Stdin = strings.NewReader(s.launch(t))
	cmd.Stderr = os.Stderr
	pipe, err := cmd.StdoutPipe()
	if err != nil {
		t.Fatal(err)
	}
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	lines := bufio.NewScanner(pipe)
	for lines.Scan() {
		switch lines.Text() {
		case "offline":
			s.phone.Command(`{"op":"mode","mode":"off"}`)
		case "online":
			s.phone.Command(`{"op":"mode","mode":"local"}`)
		default:
			s.phone.Command(encode(map[string]string{"op": "pair", "qr": lines.Text()}))
		}
	}
	if err := cmd.Wait(); err != nil {
		t.Fatal(err)
	}
	if !s.d.inactive() {
		t.Fatal("failed to turn off")
	}
	if on, err := s.d.login.enabled(); on || err != nil {
		t.Fatal("login entry still active")
	}
}
