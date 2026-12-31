package engine

import (
	"bytes"
	"compress/flate"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"unicode/utf8"
)

// TLS ALPN selects this wire version. Each frame has a type byte (bit 7
// means DEFLATE), a 32-bit call ID and a 32-bit big-endian payload length.
// Only analytics responses can be compressed, never authentication data.
const (
	greeting byte = iota + 1
	approved
	ack
	ready
	request
	response
	cancelCall
	ping
	pong
	addressUpdate
	compressed byte = 0x80
	maxHello        = 4096
	maxQuery        = 64 << 10
	maxReply        = 2 << 20
	compressAt      = 4096
)

var errProtocol = errors.New("invalid protocol frame")

type frame struct {
	kind byte
	id   uint32
	body []byte
}

func decode(b []byte, v any) bool {
	return utf8.Valid(b) && json.Unmarshal(b, v) == nil
}

func limit(kind byte) int {
	switch kind {
	case greeting, approved, addressUpdate:
		return maxHello
	case request:
		return maxQuery
	case response, response | compressed:
		return maxReply
	case ack, ready, cancelCall, ping, pong:
		return 0
	}
	return -1
}

// A lazy compressor belongs to one connection, never a global pool.
// Reset starts an independent stream for each response, with no shared
// dictionary. Dropping the link also drops its compression workspace.
type frameWriter struct {
	zip *flate.Writer
}

func (fw *frameWriter) deflate(b []byte) []byte {
	var buf bytes.Buffer
	if fw.zip == nil {
		fw.zip, _ = flate.NewWriter(&buf, flate.BestSpeed)
	} else {
		fw.zip.Reset(&buf)
	}
	fw.zip.Write(b)
	fw.zip.Close()
	out := buf.Bytes()
	buf = bytes.Buffer{}
	return out
}

func writeFrame(w io.Writer, f frame) error {
	var fw frameWriter
	return fw.write(w, f)
}

func (fw *frameWriter) write(w io.Writer, f frame) error {
	if len(f.body) > limit(f.kind) {
		return errProtocol
	}
	if f.kind == response && len(f.body) >= compressAt {
		if b := fw.deflate(f.body); len(b) < len(f.body) {
			f.kind |= compressed
			f.body = b
		}
	}
	buf := make([]byte, 9+len(f.body))
	buf[0] = f.kind
	binary.BigEndian.PutUint32(buf[1:5], f.id)
	binary.BigEndian.PutUint32(buf[5:9], uint32(len(f.body)))
	copy(buf[9:], f.body)
	n, err := w.Write(buf)
	if err == nil && n != len(buf) {
		return io.ErrShortWrite
	}
	return err
}

func readFrame(r io.Reader, expected byte) (frame, error) {
	var h [9]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return frame{}, err
	}
	f := frame{kind: h[0], id: binary.BigEndian.Uint32(h[1:5])}
	size := binary.BigEndian.Uint32(h[5:])
	if int64(size) > int64(limit(f.kind)) || (expected != 0 && (f.kind != expected || f.id != 0)) || (expected == 0 && f.kind < request) {
		return frame{}, errProtocol
	}
	if size > 0 {
		f.body = make([]byte, int(size))
		if _, err := io.ReadFull(r, f.body); err != nil {
			return frame{}, err
		}
	}
	if f.kind == response|compressed {
		z := flate.NewReader(bytes.NewReader(f.body))
		defer z.Close()
		b, err := io.ReadAll(io.LimitReader(z, maxReply+1))
		if err != nil || len(b) > maxReply {
			return frame{}, errProtocol
		}
		f.kind = response
		f.body = b
	}
	return f, nil
}
