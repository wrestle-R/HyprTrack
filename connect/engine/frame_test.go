package engine

import (
	"bytes"
	"encoding/binary"
	"io"
	"sort"
	"strings"
	"testing"
	"time"
)

func TestFrameBoundsAndAdaptiveCompression(t *testing.T) {
	small := []byte(`{"total":1}`)
	large := bytes.Repeat(small, 2048)
	for _, b := range [][]byte{small, large} {
		var wire bytes.Buffer
		if err := writeFrame(&wire, frame{response, 77, b}); err != nil {
			t.Fatal(err)
		}
		if len(b) == len(small) && wire.Len() != 9+len(small) {
			t.Fatal("compressed a small response")
		}
		if len(b) == len(large) && wire.Len() >= len(large)/2 {
			t.Fatal("uncompressed large response")
		}
		got, err := readFrame(&wire, 0)
		if err != nil || got.id != 77 || got.kind != response || !bytes.Equal(got.body, b) {
			t.Fatal("frame round trip failed")
		}
	}
	for _, kind := range []byte{response, request, approved, ping, 0xff} {
		var header [9]byte
		header[0] = kind
		binary.BigEndian.PutUint32(header[5:], 0xffffffff)
		if _, err := readFrame(bytes.NewReader(header[:]), 0); err != errProtocol {
			t.Fatal("oversized frame not rejected at header")
		}
	}
	bomb := new(frameWriter).deflate(make([]byte, maxReply+1))
	var wire bytes.Buffer
	if writeFrame(&wire, frame{response | compressed, 1, bomb}) != nil {
		t.Fatal("bad synthetic frame")
	}
	if _, err := readFrame(&wire, 0); err != errProtocol {
		t.Fatal("unbounded inflation")
	}
	if err := writeFrame(io.Discard, frame{request, 0, make([]byte, maxQuery+1)}); err == nil {
		t.Fatal("request exceeds limit")
	}
}

func TestOversizedNativeResponseDoesNotEndSession(t *testing.T) {
	h := &testHost{reply: strings.Repeat("0", maxReply+1)}
	d, p := localNode(t, h, true), localNode(t, &testHost{}, false)
	approve(t, d, p, inviteQR(t, d))
	denied(t, p, command{Op: "query", ID: d.id, Request: `{}`})
	denied(t, p, command{Op: "query", ID: d.id, Request: strings.Repeat(" ", maxQuery) + `{}`})
	if h.calls.Load() != 1 || !online(t, p, d.id) {
		t.Fatal("response handling broke connection or query bounds")
	}
}

func BenchmarkConnect(b *testing.B) {
	for _, size := range []int{512, 8192, 65536} {
		payload := `{"usage":[` + strings.Repeat(`{"day":10,"seconds":1234},`, size/26) + `{}]}`
		b.Run(encode(len(payload)), func(b *testing.B) {
			d, p := localNode(b, &testHost{reply: payload}, true), localNode(b, &testHost{}, false)
			approve(b, d, p, inviteQR(b, d))
			input := encode(command{Op: "query", ID: d.id, Request: `{"op":"dashboard"}`})
			var wire bytes.Buffer
			if err := writeFrame(&wire, frame{response, 1, []byte(payload)}); err != nil {
				b.Fatal(err)
			}
			times := make([]time.Duration, 0, b.N)
			b.ReportAllocs()
			b.ResetTimer()
			for range b.N {
				start := time.Now()
				result := p.Command(input)
				times = append(times, time.Since(start))
				if result != payload {
					b.Fatal("incorrect response")
				}
			}
			b.StopTimer()
			sort.Slice(times, func(i, j int) bool { return times[i] < times[j] })
			b.ReportMetric(float64(wire.Len()), "response-bytes")
			b.ReportMetric(float64(times[b.N/2].Microseconds()), "p50-us")
			b.ReportMetric(float64(times[b.N*95/100].Microseconds()), "p95-us")
		})
	}
}
