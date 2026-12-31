package direct

import (
	"errors"
	"io"
	"net"
	"sync"
	"time"

	"github.com/pion/datachannel"
	"github.com/pion/webrtc/v4"
)

const chunk = 16 * 1024

// SCTP preserves message boundaries. TLS expects a byte stream and often
// reads fewer bytes than the sender wrote, even for a single record.
type stream struct {
	pc          *webrtc.PeerConnection
	ch          datachannel.ReadWriteCloserDeadliner
	stop        func() bool
	once        sync.Once
	read, write sync.Mutex
	packet      [chunk]byte
	rest        []byte
}

// ViaTURN reports the selected ICE pair, not just the requested policy.
func (s *stream) ViaTURN() bool {
	pair, err := s.pc.SCTP().Transport().ICETransport().GetSelectedCandidatePair()
	return err == nil && pair != nil && pair.Local.Typ == webrtc.ICECandidateTypeRelay &&
		pair.Remote.Typ == webrtc.ICECandidateTypeRelay
}

func (s *stream) Read(b []byte) (int, error) {
	if len(b) == 0 {
		return 0, nil
	}
	s.read.Lock()
	defer s.read.Unlock()
	for len(s.rest) == 0 {
		n, err := s.ch.Read(s.packet[:])
		if err != nil {
			return 0, err
		}
		s.rest = s.packet[:n]
	}
	n := copy(b, s.rest)
	s.rest = s.rest[n:]
	return n, nil
}

func (s *stream) Write(b []byte) (int, error) {
	s.write.Lock()
	defer s.write.Unlock()
	total := 0
	for len(b) > 0 {
		n, err := s.ch.Write(b[:min(chunk, len(b))])
		total += n
		if err != nil {
			return total, err
		}
		if n == 0 {
			return total, io.ErrShortWrite
		}
		b = b[n:]
	}
	return total, nil
}

func (s *stream) shutdown()    { s.once.Do(func() { s.pc.Close() }) }
func (s *stream) Close() error { s.stop(); s.shutdown(); return nil }
func (s *stream) SetDeadline(t time.Time) error {
	return errors.Join(s.SetReadDeadline(t), s.SetWriteDeadline(t))
}
func (s *stream) SetReadDeadline(t time.Time) error  { return s.ch.SetReadDeadline(t) }
func (s *stream) SetWriteDeadline(t time.Time) error { return s.ch.SetWriteDeadline(t) }

type address string

func (a address) String() string       { return string(a) }
func (a address) Network() string      { return "webrtc" }
func (s *stream) LocalAddr() net.Addr  { return address("local") }
func (s *stream) RemoteAddr() net.Addr { return address("peer") }
