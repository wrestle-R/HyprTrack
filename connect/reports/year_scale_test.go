//go:build linux

package reports

import (
	"context"
	"encoding/json"
	"flag"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"strconv"
	"strings"
	"testing"
	"time"
)

var yearScale = flag.Bool("year-scale", false, "measure paged 2025 reports on a disposable history (-short for a sparse year)")

// From connect on Linux with Python 3, using only a new grow.py fixture:
//
//	GOMAXPROCS=2 go test -p 2 -mod=readonly -count=1 -v -timeout=10m -run '^TestYearScale$' ./reports -args -year-scale
//
// Add -short before ./reports to check the same 365 summary dates with only
// about a month of recorded history. Always request intervals on detailed days.
func TestYearScale(t *testing.T) {
	if !*yearScale {
		t.Skip("pass -args -year-scale to generate a synthetic year")
	}
	target, minDays := 375, 365
	if testing.Short() {
		target, minDays = 32, 30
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
	python := func(t *testing.T, args ...string) string {
		t.Helper()
		ctx, cancel := context.WithTimeout(t.Context(), 2*time.Minute)
		defer cancel()
		log, err := exec.CommandContext(ctx, "python3", append([]string{"-I", "-B"}, args...)...).CombinedOutput()
		if err != nil {
			t.Fatalf("fixture setup: %v %s", err, log)
		}
		return strings.TrimSpace(string(log))
	}
	days, err := strconv.Atoi(python(t, "testdata/grow.py", dir, strconv.Itoa(target)))
	if err != nil || days < minDays {
		t.Fatalf("insufficient fixture coverage: days=%d err=%v", days, err)
	}
	// grow.py takes a size in MiB and inserts whole days backwards from Dec 31.
	first := time.Date(2025, 1, max(1, 366-days), 0, 0, 0, 0, ist)
	t.Logf("generated %d days, target %d MiB, recorded in 2025 since %s", days, target, first.Format(time.DateOnly))

	for _, mode := range []string{"keep", "smart"} {
		t.Run(mode, func(t *testing.T) {
			if mode == "smart" {
				// Compact the same synthetic history as of Jan 1. This leaves
				// activity since Oct 1 and network samples since Dec 2.
				python(t, "-c", `
import sqlite3, sys
sys.path.insert(0, "../../collector")
import hyprtrack_network as history
path = sys.argv[1]
with sqlite3.connect(path) as db:
    db.execute("UPDATE history_policy SET mode='summarize' WHERE id=1")
db.close()
now = history.datetime(2026, 1, 1, tzinfo=history.IST)
while history.compact_history(path, now, batch_size=50000):
    pass
`, path)
			}
			t.Run("summary", func(t *testing.T) {
				full := measureYearPages(t, path, "year", first, mode == "smart")
				wrapped := measureYearPages(t, path, "wrapped", first, mode == "smart")
				// Both walks check the traffic shape on each page. Compare by
				// date position since the smaller replies may fit more days.
				for i, got := range wrapped {
					want := full[i]
					if len(got.Traffic) == 0 {
						want.Traffic = map[string][2]int64{}
					}
					if !reflect.DeepEqual(got, want) {
						t.Fatalf("wrapped day %s: got %+v want %+v", want.Date, got, want)
					}
				}
			})
			t.Run("last30", func(t *testing.T) {
				measureYearPages(t, path, "intervals", time.Date(2025, 12, 2, 0, 0, 0, 0, ist), mode == "smart")
			})
			// Combined skips year-wide overlap when some days are archived.
			if mode == "keep" {
				t.Run("intervals", func(t *testing.T) {
					measureYearPages(t, path, "intervals", first, false)
				})
				t.Run("windowed", func(t *testing.T) {
					measureYearPages(t, path, "windowed", first, false)
				})
			}
		})
	}
}

// Derive every expected pair from grow.py's schedule, independently of Query.
// The fixture omits every 23rd 25-second sample and breaks at 1 pm for lunch.
func yearIntervals(first time.Time) [][2]int64 {
	var pairs [][2]int64
	for date := first; date.Year() == 2025; date = date.AddDate(0, 0, 1) {
		hours := 8
		if date.Weekday() == time.Saturday || date.Weekday() == time.Sunday {
			hours = 6
		}
		for sec := 0; sec < hours*3600; sec += 25 {
			if sec%(23*25) == 0 {
				continue
			}
			start := date.Unix() + 9*3600 + int64(sec)
			if sec >= 4*3600 {
				start += 3600
			}
			if n := len(pairs); n > 0 && pairs[n-1][1] == start*1000 {
				pairs[n-1][1] += 25000
			} else {
				pairs = append(pairs, [2]int64{start * 1000, (start + 25) * 1000})
			}
		}
	}
	return pairs
}

// Sum grow.py's four streams before any app ranking or archiving.
func yearTraffic(daysAgo, ticks int) (rx, tx int64) {
	for i := range ticks {
		for stream, limit := range [...]int{12, 8, 3, 1} {
			if (i+daysAgo)%13 < limit {
				rx += int64((i*1039 + daysAgo*719 + stream*4967) % 500000 >> (3 * stream))
				tx += int64((i*119 + daysAgo*397 + stream*211) % 80000 >> (2 * stream))
			}
		}
	}
	return rx, tx
}

func checkYearCollections(t *testing.T, r response, compact bool) {
	t.Helper()
	ids := make(map[string]bool)
	for _, d := range r.Days {
		// Every recorded day has 15 activity apps and 18 network apps.
		// The full report keeps the top 12 and 10 plus each remainder.
		wantApps, wantTraffic := 0, 0
		if d.Available {
			wantApps = 13
		}
		if d.Network && !compact {
			wantTraffic = 11
		}
		var apps, hours, rx, tx int64
		for id, ms := range d.Apps {
			ids[id] = true
			apps += ms
		}
		for _, ms := range d.Hours {
			hours += ms
		}
		if d.Apps == nil || len(d.Apps) != wantApps || apps != d.MS || d.Detail && hours != d.MS ||
			!d.Detail && (hours != 0 || d.Longest != 0 || d.Switches != 0) {
			t.Fatalf("inconsistent activity: %+v", d)
		}
		for id, pair := range d.Traffic {
			ids[id] = true
			rx += pair[0]
			tx += pair[1]
		}
		if d.Traffic == nil || len(d.Traffic) != wantTraffic || !compact && (rx != d.RX || tx != d.TX) {
			t.Fatalf("inconsistent traffic (compact=%t): %+v", compact, d)
		}
	}
	// A full page may use a network display name for an activity app.
	// Only the set of visible IDs and nonempty labels must match.
	for id := range ids {
		if strings.TrimSpace(r.Labels[id]) == "" {
			t.Fatalf("missing label for %q", id)
		}
	}
	if len(r.Labels) != len(ids) {
		t.Fatalf("unexpected labels for %v: %v", ids, r.Labels)
	}
}

// Sum Query wall time and process CPU only. Exclude fixture setup, validation
// and client-side decoding. Bytes count every uncompressed JSON response.
func measureYearPages(t *testing.T, path, kind string, first time.Time, smart bool) []day {
	from, want := "2025-01-01", 365
	label := kind
	windowCount := 1
	last := time.Date(2026, 1, 1, 0, 0, 0, 0, ist)
	days := int(last.Sub(first) / (24 * time.Hour))
	if kind == "windowed" {
		kind = "intervals"
		// Mirror the Android client. Only the query dates change. Compare
		// against the exact same expected pairs as the single-range test.
		if days > 31 {
			windowCount = (days + 19) / 20
		}
	}
	var pairs [][2]int64
	if kind == "intervals" {
		from = first.Format(time.DateOnly)
		pairs = yearIntervals(first)
		want = len(pairs)
	}
	var elapsed time.Duration
	var cpu float64
	var summaries []day
	var totalBytes, cursor int
	// The 2025 schedule yields 17,263 merged pairs (17 pages). Guard
	// against expensive repeated range scans if pagination regresses.
	window, base := 0, 0
	for page := 1; page <= 32; page++ {
		low, high := from, "2025-12-31"
		if windowCount > 1 {
			low = first.AddDate(0, 0, window*days/windowCount).Format(time.DateOnly)
			high = first.AddDate(0, 0, (window+1)*days/windowCount-1).Format(time.DateOnly)
		}
		requestKind := kind
		if kind == "wrapped" && cursor == 0 {
			requestKind = "year"
		}
		raw := rpc(requestKind, low, high, "Asia/Kolkata", cursor-base)
		before, _ := usage(t)
		start := time.Now()
		body := Query(path, raw)
		wall := time.Since(start)
		after, _ := usage(t)
		elapsed += wall
		cpu += after - before
		totalBytes += len(body)

		var r response
		if err := json.Unmarshal([]byte(body), &r); err != nil || r.Error != "" || r.V != 1 || len(body) > 96<<10 {
			t.Fatalf("page=%d cursor=%d elapsed=%v err=%v error=%q bytes=%d", page, cursor, wall, err, r.Error, len(body))
		}
		n := len(r.Days)
		if kind == "intervals" {
			n = len(r.Intervals)
		}
		if page <= 2 {
			t.Logf("%s from=%s page=%d cursor=%d rows=%d elapsed=%v cpu_ms=%.2f bytes=%d",
				label, low, page, cursor-base, n, wall, after-before, len(body))
		}
		end := cursor + n
		checkNext := r.More || kind == "intervals" || r.Next != 0
		if n == 0 || end > want || (r.More || window+1 < windowCount) != (end < want) || checkNext && r.Next != end-base {
			t.Fatalf("bad pagination: cursor=%d rows=%d next=%d more=%t want=%d", cursor, n, r.Next, r.More, want)
		}
		if kind == "intervals" {
			if !r.Detail || n > 1024 {
				t.Fatalf("invalid interval page: detail=%t rows=%d", r.Detail, n)
			}
			for i, pair := range r.Intervals {
				expected := pairs[cursor+i]
				if len(pair) != 2 || pair[0] != float64(expected[0]) || pair[1] != float64(expected[1]) {
					t.Fatalf("interval %d: got %v want %v", cursor+i, pair, expected)
				}
			}
		} else {
			if r.Zone != "Asia/Kolkata" || n > 31 {
				t.Fatalf("invalid summary page: zone=%q rows=%d", r.Zone, n)
			}
			if (cursor == 0 || requestKind == "wrapped") && !r.WrappedTotals {
				t.Fatalf("%s cursor=%d missing wrappedTotals", requestKind, cursor)
			}
			checkYearCollections(t, r, requestKind == "wrapped")
			for i, d := range r.Days {
				date := time.Date(2025, 1, 1+cursor+i, 0, 0, 0, 0, ist)
				recorded := !date.Before(first)
				var samples, rx, tx int64
				if recorded {
					samples = 1101
					ticks := 5760
					if date.Weekday() == time.Saturday || date.Weekday() == time.Sunday {
						samples = 826
						ticks = 4320
					}
					rx, tx = yearTraffic(365-date.YearDay(), ticks)
				}
				detail := recorded && (!smart || d.Date >= "2025-10-01")
				if d.Date != date.Format(time.DateOnly) || d.Available != recorded || d.MS != samples*25000 ||
					d.Detail != detail || d.Network != recorded || d.RX != rx || d.TX != tx {
					t.Fatalf("invalid summary for %s: %+v", date.Format(time.DateOnly), d)
				}
			}
			summaries = append(summaries, r.Days...)
		}
		if !r.More && window+1 == windowCount {
			t.Logf("%s from=%s through=2025-12-31 pages=%d rows=%d elapsed=%v cpu_ms=%.2f bytes=%d",
				label, from, page, end, elapsed, cpu, totalBytes)
			return summaries
		}
		cursor = end
		if !r.More {
			window++
			base = cursor
		}
	}
	t.Fatalf("stopped after 32 pages: verified only %d/%d rows", cursor, want)
	return nil
}
