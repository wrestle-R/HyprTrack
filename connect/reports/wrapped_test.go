package reports

import (
	"encoding/json"
	"maps"
	"math"
	"reflect"
	"strings"
	"testing"
	"time"
)

func TestWrappedContinuesYear(t *testing.T) {
	path, db := fixture(t)
	sample(t, db, "2025-02-01T23:59:59+05:30", "2025-02-02T00:00:02+05:30", nil, "editor")
	sample(t, db, "2025-02-02T00:00:02+05:30", "2025-02-02T00:00:05+05:30", nil, "shell")
	execSQL(t, db, `
	INSERT INTO activity_daily_summaries VALUES('2025-02-01','editor',1.125,1);
	INSERT INTO network_daily_summaries VALUES('2025-02-01','sync','Sync','app',32,33);
	INSERT INTO network_daily_coverage VALUES('2025-02-03',60),('2025-02-04',0);
	INSERT INTO network_coverage VALUES(unixepoch('2025-02-05'),unixepoch('2025-02-05')+10);`)

	// Row order deliberately interleaves dates inside and outside the page.
	start := time.Date(2025, 2, 1, 0, 0, 0, 0, time.FixedZone("IST", 19800)).Unix()
	execSQL(t, db, `INSERT INTO network_samples(rowid,sampled_at,app_id,app_name,scope,rx_bytes,tx_bytes) VALUES
		(10,?1-1,'net','Net','app',1,2),
		(-20,?1,'net','Net','app',2,3),
		(9007199254740993,?1,'net','Net','system',4,5),
		(0,?1+86399,'net','Net','app',8,9),
		(3,?1+86400,'net','Net','app',16,17),
		(-9223372036854775808,?1+31*86400-1,'net','Net','app',64,65),
		(9223372036854775807,?1+31*86400,'net','Net','app',128,129),
		(5,?1+32*86400,'net','Net','app',256,257)`, start)

	read := func(kind string, cursor int) response {
		return report(t, path, rpc(kind, "2025-01-01", "2025-03-04", "Asia/Kolkata", cursor))
	}
	first := read("year", 0)
	if !first.WrappedTotals || !first.More || first.Next != 31 || len(first.Days) != 31 ||
		first.Days[30].Traffic["net"] != [2]int64{1, 2} || first.Labels["net"] != "Net" {
		t.Fatal("expected full January traffic and a Wrapped continuation")
	}

	full, page := read("year", first.Next), read("wrapped", first.Next)
	if full.WrappedTotals || !full.More || full.Next != 62 || !page.WrappedTotals || !page.More || page.Next != 62 ||
		len(full.Days) != 31 || len(page.Days) != 31 || full.Labels["sync"] != "Sync" ||
		full.Days[0].Traffic["net"] != [2]int64{14, 17} {
		t.Fatal("incorrect continuation or missing legacy traffic")
	}
	if !maps.Equal(page.Labels, map[string]string{"editor": "editor", "shell": "shell"}) {
		t.Fatalf("expected only activity labels, got %v", page.Labels)
	}
	for i, want := range full.Days {
		want.Traffic = map[string][2]int64{}
		if got := page.Days[i]; !reflect.DeepEqual(got, want) {
			t.Fatalf("day %d: got %+v, want %+v", i, got, want)
		}
	}
	for i, want := range []struct {
		rx, tx  int64
		network bool
	}{
		{46, 50, true}, {16, 17, true}, {0, 0, true}, {0, 0, false}, {0, 0, true}, {0, 0, false},
	} {
		if d := page.Days[i]; d.RX != want.rx || d.TX != want.tx || d.Network != want.network {
			t.Errorf("%s: got (%d,%d,%t), want %+v", d.Date, d.RX, d.TX, d.Network, want)
		}
	}
	last := read("wrapped", page.Next)
	if page.Days[30].RX != 64 || last.More || !last.WrappedTotals || len(last.Days) != 1 ||
		last.Days[0].Date != "2025-03-04" || last.Days[0].RX != 128 || last.Days[0].TX != 129 {
		t.Fatal("traffic crossed the final page boundary")
	}
}

func wantWrappedError(t *testing.T, path, req, want string) {
	t.Helper()
	var r response
	if err := json.Unmarshal([]byte(Query(path, req)), &r); err != nil || r.Error != want || len(r.Days) != 0 {
		t.Fatalf("%s: expected %q without partial days, got error %q, %d days, decode %v", req, want, r.Error, len(r.Days), err)
	}
}

func TestWrappedRequestBounds(t *testing.T) {
	path, _ := fixture(t)
	for _, kind := range []string{"year", "summary"} {
		if report(t, path, rpc(kind, "2025-01-01", "2025-01-31", "UTC", 0)).WrappedTotals {
			t.Errorf("single-page %s advertised Wrapped", kind)
		}
	}
	for _, cursor := range []int{-1, 0, 32, 33} {
		wantWrappedError(t, path, rpc("wrapped", "2025-01-01", "2025-02-01", "UTC", cursor), "invalid request")
	}
	wantWrappedError(t, path, rpc("wrapped", "2025-01-01", "2025-01-31", "UTC", 1), "invalid request")
}

func TestWrappedValidator(t *testing.T) {
	path, db := fixture(t)
	execSQL(t, db, `
	INSERT INTO network_daily_summaries VALUES('2025-02-01','a','A','app',10,20);
	INSERT INTO network_samples VALUES(unixepoch('2025-02-01'),'a','A','app',1,2)`)
	raw := rpc("wrapped", "2025-01-01", "2025-02-01", "UTC", 1)
	type tagged struct {
		response
		Tag       string
		Unchanged bool
	}
	get := func(tag string) tagged {
		t.Helper()
		var r tagged
		body := Query(path, strings.TrimSuffix(raw, "}")+`,"tag":"`+tag+`"}`)
		if err := json.Unmarshal([]byte(body), &r); err != nil {
			t.Fatal(err)
		}
		return r
	}
	first := get("")
	if first.Tag == "" || len(first.Days) != 31 || first.Days[30].RX != 1 {
		t.Fatal("expected a tagged UTC page without IST summaries")
	}
	execSQL(t, db, "UPDATE network_samples SET app_name='Renamed'")
	if !get(first.Tag).Unchanged {
		t.Fatal("a hidden traffic label changed the Wrapped page")
	}
	execSQL(t, db, "UPDATE network_samples SET tx_bytes=3")
	if next := get(first.Tag); next.Tag == first.Tag || next.Tag == "" || len(next.Days) != 31 || next.Days[30].TX != 3 {
		t.Fatal("stale Wrapped totals")
	}
}

func TestWrappedRejectsOverflow(t *testing.T) {
	const limit int64 = math.MaxInt64
	const raw = `INSERT INTO network_samples VALUES(unixepoch('2025-02-01'),?,'Net','app',?,?)`
	const archive = `INSERT INTO network_daily_summaries VALUES('2025-02-01',?,'Net','app',?,?)`
	for _, tc := range []struct {
		name, first, extra string
		rx, tx             int64
	}{
		{"raw", raw, raw, 1, 0},
		{"archive", archive, archive, 0, 1},
		{"mixed", raw, archive, 0, 1},
	} {
		t.Run(tc.name, func(t *testing.T) {
			path, db := fixture(t)
			req := rpc("wrapped", "2025-01-01", "2025-02-01", "Asia/Kolkata", 31)
			execSQL(t, db, tc.first, "a", limit, limit)
			if r := report(t, path, req); len(r.Days) != 1 || r.Days[0].RX != limit || r.Days[0].TX != limit {
				t.Fatal(r.Days)
			}
			execSQL(t, db, tc.extra, "b", tc.rx, tc.tx)
			wantWrappedError(t, path, req, "history unavailable")
		})
	}
}

func TestWrappedDailyRowLimits(t *testing.T) {
	path, db := fixture(t)
	// Four apps per second keep every raw sample on the same IST date.
	execSQL(t, db, `
	WITH RECURSIVE ticks(i) AS (VALUES(0) UNION ALL SELECT i+1 FROM ticks WHERE i<249999)
	INSERT INTO network_samples SELECT unixepoch('2025-02-01')+i/4,i%4,'A','app',1,2 FROM ticks;
	WITH RECURSIVE apps(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM apps WHERE i<4096)
	INSERT INTO network_daily_summaries SELECT '2025-02-02',i,'B','app',2,1 FROM apps;`)
	r := report(t, path, rpc("wrapped", "2025-01-01", "2025-02-02", "Asia/Kolkata", 31))
	if len(r.Days) != 2 || r.Days[0].RX != 250000 || r.Days[0].TX != 500000 ||
		r.Days[1].RX != 8192 || r.Days[1].TX != 4096 {
		t.Fatal("truncated traffic at the daily limits", r.Days)
	}
	execSQL(t, db, `
	INSERT INTO network_samples VALUES(unixepoch('2025-02-01'),'extra','A','app',1,1);
	INSERT INTO network_daily_summaries VALUES('2025-02-02','extra','B','app',1,1);`)
	wantWrappedError(t, path, rpc("wrapped", "2025-01-01", "2025-02-01", "Asia/Kolkata", 31), "history unavailable")
	wantWrappedError(t, path, rpc("wrapped", "2025-01-01", "2025-02-02", "Asia/Kolkata", 32), "history unavailable")
}
