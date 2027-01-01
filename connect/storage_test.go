package main

import (
	"bytes"
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/zalando/go-keyring"
)

type memoryKeys struct {
	value  string
	locked bool
}

func (m *memoryKeys) Get(service, user string) (string, error) {
	if m.locked {
		return "", errors.New("locked")
	}
	if m.value == "" {
		return "", keyring.ErrNotFound
	}
	return m.value, nil
}
func (m *memoryKeys) Set(service, user, value string) error { m.value = value; return nil }

func TestVault(t *testing.T) {
	path := filepath.Join(t.TempDir(), "settings")
	keys := &memoryKeys{}
	open := func() *vault { return &vault{path: path, keys: keys} }
	v := open()
	if b, err := v.load(); err != nil || b != nil || keys.value != "" {
		t.Fatal("First open must not create credentials")
	}
	keys.locked = true
	if v.unlock(true) == nil || v.store([]byte("unprotected")) == nil {
		t.Fatal("accepted a locked keyring")
	}
	keys.locked = false
	if err := v.unlock(true); err != nil {
		t.Fatal(err)
	}
	data := bytes.Repeat([]byte("synthetic pairing details"), 512)
	if err := v.store(data); err != nil {
		t.Fatal(err)
	}
	disk, err := os.ReadFile(path)
	if err != nil || bytes.Contains(disk, []byte("synthetic")) || bytes.Contains(disk, []byte(keys.value)) {
		t.Fatal("credentials escaped the vault")
	}
	if got, err := open().load(); err != nil || !bytes.Equal(got, data) {
		t.Fatal("cannot restore saved settings")
	}
	saved := keys.value
	keys.value = ""
	if _, err = open().load(); err == nil || keys.value != "" {
		t.Fatal("replaced missing key")
	}
	keys.value = saved
	disk[len(disk)-1] ^= 1
	if err := os.WriteFile(path, disk, 0600); err != nil {
		t.Fatal(err)
	}
	if _, err = open().load(); err == nil {
		t.Fatal("accepted modified credentials")
	}
	if err := v.store(data); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(path, path+".pending"); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte("old"), 0600); err != nil {
		t.Fatal(err)
	}
	if got, err := open().load(); err != nil || !bytes.Equal(got, data) {
		t.Fatal("failed to recover a complete update")
	}
	if err := os.WriteFile(path+".pending", nil, 0600); err != nil {
		t.Fatal(err)
	}
	if _, err = open().load(); err == nil {
		t.Fatal("restored a possibly revoked pairing")
	}
}

func TestFailedSaveClosesAccess(t *testing.T) {
	host := &desktopHost{save: func([]byte) error { return errStorage }, stop: make(chan struct{}),
		query: func(context.Context, string) string { t.Fatal("served analytics after a failure"); return "" }}
	host.Save([]byte("synthetic"))
	host.Save([]byte("synthetic"))
	select {
	case <-host.stop:
	default:
		t.Fatal("node still running")
	}
	if !strings.Contains(host.Query("{}"), "error") {
		t.Fatal("did not fail closed")
	}
}

func TestStartupFiles(t *testing.T) {
	for _, platform := range []string{"linux", "darwin"} {
		t.Run(platform, func(t *testing.T) {
			base := t.TempDir()
			entry, err := fileEntry(platform, base, filepath.Join(base, "My & $Desktop%", "hyprtrack-connect"))
			if err != nil {
				t.Fatal(err)
			}
			for _, want := range []bool{false, true, true, false, false} {
				if err := entry.set(want); err != nil {
					t.Fatal(err)
				}
				if got, err := entry.enabled(); err != nil || got != want {
					t.Fatal("unexpected login state")
				}
				if want {
					data, _ := entry.read()
					if !strings.Contains(data, "serve") || strings.Contains(data, " open") {
						t.Fatal("invalid startup action")
					}
					if platform == "darwin" && !strings.Contains(data, "&amp;") {
						t.Fatal("missing XML escaping")
					}
					if platform == "linux" && !strings.Contains(data, `\\$Desktop%%`) {
						t.Fatal("unsafe Exec path")
					}
				}
			}
			if err := os.WriteFile(entry.path, []byte("unrelated"), 0600); err != nil {
				t.Fatal(err)
			}
			if entry.set(true) == nil || entry.set(false) == nil {
				t.Fatal("changed an unrelated startup entry")
			}
		})
	}
}

func TestNoFirstRunService(t *testing.T) {
	dir := t.TempDir()
	startup, err := fileEntry("linux", dir, filepath.Join(dir, "hyprtrack-connect"))
	if err != nil {
		t.Fatal(err)
	}
	if err := serve(t.Context(), dir, startup, true); err != nil {
		t.Fatal(err)
	}
	files, err := os.ReadDir(dir)
	if err != nil || len(files) > 0 {
		t.Fatal("created state during disabled startup")
	}
}

func TestIntegratedStorageFailureIsRetryable(t *testing.T) {
	if !integrated {
		t.Skip("the browser edition reports errors through its setup page")
	}
	dir := t.TempDir()
	// A non-regular pending entry exercises the failed load path without
	// accessing the runner's keyring or using an actual user's settings.
	pending := filepath.Join(dir, "devices.enc.pending")
	if err := os.Mkdir(pending, 0700); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(t.Context())
	cancel() // Avoid blocking if a regression starts serving with no identity.
	if err := serve(ctx, dir, nil, false); !errors.Is(err, errStorage) {
		t.Fatalf("wanted a startup failure that Devices can retry, got %v", err)
	}
	entries, err := os.ReadDir(dir)
	if err != nil || len(entries) != 1 || !entries[0].IsDir() || entries[0].Name() != filepath.Base(pending) {
		t.Fatal("changed settings after a failed load")
	}
}
