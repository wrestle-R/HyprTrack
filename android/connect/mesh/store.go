package mesh

import (
	"bytes"
	"encoding/json"
	"errors"
	"sync"

	"tailscale.com/ipn"
)

// store is an ipn.StateStore. Each Save replaces the whole snapshot in the
// engine's credential store. Serialize writes through Save so concurrent key
// rotations cannot leave an older snapshot on disk.
type store struct {
	mu   sync.Mutex
	data map[ipn.StateKey][]byte
	save func([]byte)
}

func loadStore(state []byte, save func([]byte)) (*store, error) {
	s := &store{data: make(map[ipn.StateKey][]byte), save: save}
	if save == nil || (len(state) != 0 && (json.Unmarshal(state, &s.data) != nil || s.data == nil)) {
		return nil, errors.New("invalid Tailscale credential store")
	}
	return s, nil
}

func (s *store) ReadState(key ipn.StateKey) ([]byte, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	data, ok := s.data[key]
	if !ok {
		return nil, ipn.ErrStateNotExist
	}
	return bytes.Clone(data), nil
}

func (s *store) WriteState(key ipn.StateKey, data []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if data == nil {
		delete(s.data, key)
	} else {
		s.data[key] = bytes.Clone(data)
	}
	snapshot, err := json.Marshal(s.data)
	if err != nil {
		return err
	}
	s.save(snapshot)
	return nil
}
