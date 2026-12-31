package mobile_test

import (
	"bytes"
	"encoding/json"
	"sync"
	"testing"

	"github.com/wrestle-R/HyprTrack-Android/connect/mobile"
)

type nativeHost struct {
	mu       sync.Mutex
	settings []byte
}

func (h *nativeHost) Load() []byte {
	h.mu.Lock()
	defer h.mu.Unlock()
	return bytes.Clone(h.settings)
}

func (h *nativeHost) Save(b []byte) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.settings = bytes.Clone(b)
}

func (*nativeHost) Query(string) string { panic("unpaired query reached the host") }
func (*nativeHost) Changed()            {}

func TestPhoneRestoresTheSameIdentityFromOnlySecureSettings(t *testing.T) {
	h := new(nativeHost)
	n := mobile.Open(h, "Synthetic phone", false)
	var status struct{ Mode, ID string }
	if json.Unmarshal([]byte(n.Command(`{"op":"status"}`)), &status) != nil || status.Mode != "off" || status.ID == "" {
		t.Fatal("bad standalone status")
	}
	id := status.ID
	if n.Command(`{"op":"mode","mode":"local"}`) != "{}" {
		t.Fatal("enable local mode")
	}
	n.Close()
	n = mobile.New(h, "Synthetic phone", false)
	defer n.Close()
	if json.Unmarshal([]byte(n.Command(`{"op":"status"}`)), &status) != nil || status.Mode != "local" || status.ID != id {
		t.Fatal("identity lost during native restore")
	}
	snapshot := h.Load()
	var reply struct{ Error string }
	if json.Unmarshal([]byte(n.Command(`{"op":"query","id":"missing","request":"{}"}`)), &reply) != nil || reply.Error == "" {
		t.Fatal("unpaired query allowed")
	}
	if !bytes.Equal(h.Load(), snapshot) {
		t.Fatal("query altered the native store")
	}
}
