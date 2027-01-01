package main

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strconv"
	"testing"
	"time"

	"golang.org/x/sys/windows"
)

func TestInstallerStop(t *testing.T) {
	dir := t.TempDir()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cleanup, err := startupCommand("").watchInstaller(dir, cancel)
	if err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "service.pid")
	name := windows.StringToUTF16Ptr(`Local\HyprTrack.Connect.Stop.` + strconv.Itoa(os.Getpid()))
	func() {
		defer cleanup()
		pid, err := os.ReadFile(path)
		if err != nil || string(pid) != strconv.Itoa(os.Getpid()) {
			t.Fatalf("unexpected PID file %q, %v", pid, err)
		}
		event, err := windows.OpenEvent(windows.EVENT_MODIFY_STATE, false, name)
		if err != nil {
			t.Fatal(err)
		}
		defer windows.CloseHandle(event)
		if ctx.Err() != nil {
			t.Fatal("service stopped before installer requested shutdown")
		}
		if err := windows.SetEvent(event); err != nil {
			t.Fatal(err)
		}
		select {
		case <-ctx.Done():
		case <-time.After(5 * time.Second):
			t.Fatal("installer event did not stop service")
		}
	}()
	if _, err := os.Stat(path); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("PID file remains after shutdown: %v", err)
	}
	if event, err := windows.OpenEvent(windows.EVENT_MODIFY_STATE, false, name); !errors.Is(err, windows.ERROR_FILE_NOT_FOUND) {
		if event != 0 {
			windows.CloseHandle(event)
		}
		t.Fatalf("stop event remains after shutdown: %v", err)
	}
}
