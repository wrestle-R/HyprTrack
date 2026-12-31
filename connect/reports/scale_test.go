//go:build linux

package reports

import (
	"bytes"
	"compress/flate"
	"encoding/json"
	"flag"
	"fmt"
	"math"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"syscall"
	"testing"
	"time"
)

var scale = flag.Bool("scale", false, "generate and remove synthetic SQLite histories up to 5 GiB")

func usage(t *testing.T) (float64, float64) {
	var u syscall.Rusage
	if err := syscall.Getrusage(syscall.RUSAGE_SELF, &u); err != nil {
		t.Fatal(err)
	}
	return float64(u.Utime.Nano()+u.Stime.Nano()) / 1e6, float64(u.Maxrss) / 1024
}

func deflated(data string, level int) int {
	var buf bytes.Buffer
	w, err := flate.NewWriter(&buf, level)
	if err != nil {
		panic(err)
	}
	_, _ = w.Write([]byte(data))
	_ = w.Close()
	return buf.Len()
}

// TestScale only ever opens a new file in its own private test directory.
// Leave this opt-in: an ordinary test run needs neither Python nor 5 GiB.
func TestScale(t *testing.T) {
	if !*scale {
		t.Skip("pass -args -scale for the full size sweep")
	}
	dir, err := os.MkdirTemp(".", ".scale-")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		if err := os.RemoveAll(dir); err != nil {
			t.Error(err)
		}
	})
	path := filepath.Join(dir, "synthetic.db")
	for _, target := range []int{10, 100, 500, 1024, 5120} {
		log, err := exec.Command("python3", "testdata/grow.py", dir, strconv.Itoa(target)).CombinedOutput()
		if err != nil {
			t.Fatalf("generator: %v %s", err, log)
		}
		info, err := os.Stat(path)
		if err != nil {
			t.Fatal(err)
		}
		t.Logf("target %d, %.3f MiB, %s days", target, float64(info.Size())/(1<<20), strings.TrimSpace(string(log)))
		for _, q := range []struct{ kind, from string }{
			{"day", "2025-12-31"}, {"summary", "2025-12-25"}, {"summary", "2025-12-02"},
			{"timeline", "2025-12-25"}, {"intervals", "2025-12-25"},
		} {
			raw := fmt.Sprintf(`{"v":1,"kind":"%s","from":"%s","through":"2025-12-31","zone":"Asia/Kolkata","cursor":0}`, q.kind, q.from)
			first := time.Now()
			reply := Query(path, raw)
			initial := time.Since(first)
			var check struct {
				Days      []day
				Intervals [][]any
				Error     string
				Detail    bool
			}
			if err := json.Unmarshal([]byte(reply), &check); err != nil || check.Error != "" || len(reply) > 96<<10 {
				t.Fatalf("invalid %s reply: %v %s", q.kind, err, check.Error)
			}
			if len(check.Days) > 0 {
				d := check.Days[len(check.Days)-1]
				if !d.Detail || d.MS != 1101*25000 || !d.Network || d.RX == 0 || d.TX == 0 {
					t.Fatalf("unexpected day %+v", d)
				}
			} else if len(check.Intervals) == 0 || !check.Detail {
				t.Fatal("missing intervals")
			}
			const runs = 21
			var lat [runs]float64
			var before, after runtime.MemStats
			runtime.GC()
			runtime.ReadMemStats(&before)
			cpu, _ := usage(t)
			for i := range lat {
				start := time.Now()
				result := Query(path, raw)
				lat[i] = float64(time.Since(start)) / 1e6
				if len(result) != len(reply) {
					t.Fatalf("inconsistent response sizes %d != %d", len(result), len(reply))
				}
			}
			stop, rss := usage(t)
			runtime.ReadMemStats(&after)
			slices.Sort(lat[:])
			fast := deflated(reply, flate.BestSpeed)
			transport := len(reply)
			if transport >= 4096 {
				transport = min(transport, fast)
			}
			t.Logf("%d %s %s first %.2f median %.2f p95 %.2f cpu %.2f alloc %.2f MiB peak %.2f MiB req %d resp %d fast %d default %d transport %d",
				target, q.kind, q.from, float64(initial)/1e6, lat[runs/2], lat[int(math.Ceil(.95*runs))-1],
				(stop-cpu)/runs, float64(after.TotalAlloc-before.TotalAlloc)/(runs<<20), rss, len(raw), len(reply),
				fast, deflated(reply, flate.DefaultCompression), len(raw)+transport+18)
		}
	}
}

// Compare requesting the same seven calendar days together and separately.
// Both paths exercise Query, including a new read-only snapshot per RPC.
func BenchmarkWeek(b *testing.B) {
	dir, err := os.MkdirTemp(".", ".scale-")
	if err != nil {
		b.Fatal(err)
	}
	b.Cleanup(func() {
		if err := os.RemoveAll(dir); err != nil {
			b.Error(err)
		}
	})
	if log, err := exec.Command("python3", "testdata/grow.py", dir, "10").CombinedOutput(); err != nil {
		b.Fatalf("generator: %v %s", err, log)
	}
	path := filepath.Join(dir, "synthetic.db")
	var daily []string
	for d := 25; d <= 31; d++ {
		date := fmt.Sprintf("2025-12-%02d", d)
		daily = append(daily, rpc("day", date, date, "Asia/Kolkata", 0))
	}
	run := func(b *testing.B, requests []string) {
		var size int
		for _, raw := range requests {
			reply := Query(path, raw)
			var result response
			if err := json.Unmarshal([]byte(reply), &result); err != nil || result.Error != "" || len(result.Days) == 0 {
				b.Fatal("invalid report", err, result.Error)
			}
			body := len(reply)
			if body >= 4096 {
				body = min(body, deflated(reply, flate.BestSpeed))
			}
			size += len(raw) + body + 18
		}
		b.ResetTimer()
		for i := 0; i < b.N; i++ {
			for _, raw := range requests {
				if result := Query(path, raw); len(result) < 200 {
					b.Fatal("missing data")
				}
			}
		}
		b.ReportMetric(float64(size), "framed-B/op")
	}
	b.Run("summary", func(b *testing.B) { run(b, []string{rpc("summary", "2025-12-25", "2025-12-31", "Asia/Kolkata", 0)}) })
	b.Run("individual_days", func(b *testing.B) { run(b, daily) })
}
