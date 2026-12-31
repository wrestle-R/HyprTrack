package main

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"errors"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"

	"github.com/zalando/go-keyring"
)

const service = "HyprTrack Connect"
const account = "desktop-v1"

var errStorage = errors.New("Connect cannot unlock or save its device settings. Check your system keyring and disk, then reopen Connect.")

type secrets interface {
	Get(service, user string) (string, error)
	Set(service, user, secret string) error
}

type systemKeys struct{}

func (systemKeys) Get(s, u string) (string, error) { return keyring.Get(s, u) }
func (systemKeys) Set(s, u, v string) error        { return keyring.Set(s, u, v) }

// The OS keyring holds a single wrapping key. Device credentials and mesh
// settings can grow beyond the Windows and macOS credential size limits.
type vault struct {
	path string
	keys secrets
	mu   sync.Mutex
	aead cipher.AEAD
}

func (v *vault) unlock(create bool) error {
	v.mu.Lock()
	defer v.mu.Unlock()
	if v.aead != nil {
		return nil
	}
	encoded, err := v.keys.Get(service, account)
	if errors.Is(err, keyring.ErrNotFound) && create {
		key := make([]byte, 32)
		rand.Read(key)
		encoded = base64.StdEncoding.EncodeToString(key)
		if v.keys.Set(service, account, encoded) != nil {
			return errStorage
		}
		saved, checkErr := v.keys.Get(service, account)
		if checkErr != nil || saved != encoded {
			return errStorage
		}
		err = nil
	}
	if err != nil {
		return errStorage
	}
	key, err := base64.StdEncoding.DecodeString(encoded)
	if err != nil || len(key) != 32 {
		return errStorage
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return errStorage
	}
	v.aead, err = cipher.NewGCMWithRandomNonce(block)
	return err
}

func (v *vault) load() ([]byte, error) {
	// A complete pending update wins over old credentials. If the pending
	// file is truncated, never fall back to a potentially revoked pairing.
	path := v.path + ".pending"
	info, err := os.Lstat(path)
	if errors.Is(err, os.ErrNotExist) {
		path = v.path
		info, err = os.Lstat(path)
		if errors.Is(err, os.ErrNotExist) {
			return nil, nil
		}
	}
	if err != nil || !info.Mode().IsRegular() || info.Size() > 16<<20 {
		return nil, errStorage
	}
	blob, err := os.ReadFile(path)
	if err != nil || v.unlock(false) != nil {
		return nil, errStorage
	}
	data, err := v.aead.Open(nil, nil, blob, []byte(service+account))
	if err != nil || len(data) == 0 {
		return nil, errStorage
	}
	if path != v.path && os.Rename(path, v.path) != nil {
		return nil, errStorage
	}
	return data, nil
}

func (v *vault) store(data []byte) error {
	v.mu.Lock()
	defer v.mu.Unlock()
	if v.aead == nil || len(data) == 0 {
		return errStorage
	}
	path := v.path + ".pending"
	file, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if err != nil {
		return errStorage
	}
	blob := v.aead.Seal(nil, nil, data, []byte(service+account))
	return finishFile(file, v.path, blob)
}

func replaceFile(path string, data []byte) error {
	file, err := os.CreateTemp(filepath.Dir(path), ".connect-*")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	return finishFile(file, path, data)
}

func finishFile(file *os.File, path string, data []byte) error {
	_, err := file.Write(data)
	if err == nil {
		err = file.Sync()
	}
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	return os.Rename(file.Name(), path)
}

// The mobile API cannot return a Save error. Immediately refuse all queries
// and notify the supervisor to stop the node outside the engine callback.
type desktopHost struct {
	initial []byte
	save    func([]byte) error
	query   func(context.Context, string) string
	changed func()
	failed  atomic.Bool
	stop    chan struct{}
}

func (h *desktopHost) Load() []byte { data := h.initial; h.initial = nil; return data }
func (h *desktopHost) Save(data []byte) {
	if !h.failed.Load() && h.save(data) != nil && h.failed.CompareAndSwap(false, true) {
		close(h.stop)
	}
}
func (h *desktopHost) Query(request string) string {
	return h.QueryContext(context.Background(), request)
}
func (h *desktopHost) QueryContext(ctx context.Context, request string) string {
	if !h.failed.Load() {
		result := h.query(ctx, request)
		if !h.failed.Load() {
			return result
		}
	}
	return `{"error":"Desktop unavailable"}`
}
func (h *desktopHost) Changed() { h.changed() }
