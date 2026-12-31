package reports

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"testing"
	"time"
)

const privateTitle = "private window example"

func fixture(t *testing.T) (string, *sql.DB) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "test #1.db")
	db, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	for _, file := range []string{"../../collector/network-schema.sql", "testdata/desktop.sql"} {
		body, err := os.ReadFile(file)
		if err != nil {
			t.Fatal(err)
		}
		execSQL(t, db, string(body))
	}
	return path, db
}

func execSQL(t *testing.T, db *sql.DB, query string, args ...any) {
	t.Helper()
	if _, err := db.Exec(query, args...); err != nil {
		t.Fatal(err)
	}
}

func sample(t *testing.T, db *sql.DB, start string, end, seen any, id string) {
	t.Helper()
	execSQL(t, db, `INSERT INTO activity_samples(sampled_at,ended_at,last_seen_at,app_class,window_full,window_title,window_address)
	VALUES(?,?,?,?,?,?,?)`, start, end, seen, id, privateTitle, privateTitle, privateTitle)
}

func rpc(kind, first, last, zone string, cursor int) string {
	return fmt.Sprintf(`{"v":1,"kind":"%s","from":"%s","through":"%s","zone":"%s","cursor":%d}`, kind, first, last, zone, cursor)
}

type response struct {
	WrappedTotals bool
	V             int
	Now           int64
	Days          []day
	Detail        bool
	More          bool
	Next          int
	Zone          string
	Labels        map[string]string
	Intervals     [][]any
	Error         string
}

func report(t *testing.T, path, raw string) response {
	t.Helper()
	result := Query(path, raw)
	if len(result) > 96<<10 || strings.Contains(result, privateTitle) || strings.Contains(result, "focusMs") {
		t.Fatalf("unsafe or oversized report (%d bytes)", len(result))
	}
	var r response
	if err := json.Unmarshal([]byte(result), &r); err != nil || r.Error != "" || r.V != 1 || r.Now <= 0 {
		t.Fatalf("bad report: %v, %q", err, r.Error)
	}
	return r
}

func TestReadOnlyAndValidation(t *testing.T) {
	path, db := fixture(t)
	sample(t, db, "2025-01-01T12:00:00Z", nil, nil, "code")
	before, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	req := rpc("day", "2025-01-01", "2025-01-01", "UTC", 0)
	day := report(t, path, req).Days[0]
	if day.MS != 60000 || !day.Detail || day.Network {
		t.Fatal(day)
	}
	for _, raw := range []string{
		`{}`, req + req, strings.Repeat(" ", 1024) + req,
		strings.Replace(req, `"v":1`, `"v":2`, 1),
		strings.Replace(req, `"v":1`, `"v":1,"sql":"DELETE FROM activity_samples"`, 1),
		strings.Replace(req, `"day"`, `"raw"`, 1),
		rpc("day", "2025-01-01", "2025-01-02", "UTC", 0),
		rpc("day", "2025-01-01", "2025-01-01", "Local", 0),
		rpc("day", "2025-01-01", "2025-01-01", "../UTC", 0),
		rpc("timeline", "2025-01-01", "2025-01-01", "UTC", -1),
		rpc("intervals", "2024-01-01", "2025-01-01", "UTC", 0),
		rpc("summary", "2025-01-01", "2025-02-01", "UTC", 0),
		rpc("year", "2024-02-30", "2024-03-01", "UTC", 0),
		rpc("summary", "2024-05-02", "2024-05-01", "UTC", 0),
	} {
		var r response
		if json.Unmarshal([]byte(Query(path, raw)), &r) != nil || r.Error == "" || len(r.Days) > 0 {
			t.Errorf("accepted %s", raw)
		}
	}
	after, err := os.ReadFile(path)
	if err != nil || !bytes.Equal(before, after) {
		t.Fatal("report modified database", err)
	}
	missing := filepath.Join(t.TempDir(), "absent.db")
	if got := Query(missing, req); !strings.Contains(got, "error") || strings.Contains(got, missing) {
		t.Fatal(got)
	}
	if _, err := os.Stat(missing); !os.IsNotExist(err) {
		t.Fatal("created a missing database")
	}
}

func TestDatabasePath(t *testing.T) {
	dir := t.TempDir()
	key, rel := "HOME", ".local/bin/hyprtrack/collector"
	switch runtime.GOOS {
	case "darwin":
		rel = "Library/Application Support/com.hyprtrack.desktop"
	case "windows":
		key, rel = "LOCALAPPDATA", "com.hyprtrack.desktop"
	case "linux":
	default:
		t.Skip("unsupported desktop")
	}
	t.Setenv(key, dir)
	if path, err := DatabasePath(); err != nil || path != filepath.Join(dir, rel, "hyprtrack.db") {
		t.Fatal(path, err)
	}
	t.Setenv(key, "")
	if _, err := DatabasePath(); err == nil {
		t.Fatal("missing home accepted")
	}
}

func TestClipsSortsAndCountsEachMillisecondOnce(t *testing.T) {
	path, db := fixture(t)
	// Different offsets put these in the wrong lexical order. The first
	// row crosses several dates and is still open at its last checkpoint.
	sample(t, db, "2025-01-01T08:00:00", nil, "2025-01-05T05:30:00.125", "code")
	sample(t, db, "2025-01-04T17:00:00.125-07:00", "2025-01-05T00:01:00Z", nil, "code")
	sample(t, db, "2025-01-05T00:00:55Z", "2025-01-05T00:02:30Z", nil, "browser")
	sample(t, db, "2025-01-05T00:10:00Z", nil, nil, "old")
	sample(t, db, "2025-01-05T23:59:59.750Z", "2025-01-06T01:00:00Z", nil, "late")
	date := "2025-01-05"
	summary := report(t, path, rpc("day", date, date, "UTC", 0))
	d := summary.Days[0]
	if summary.Zone != "UTC" || d.Date != date || !d.Detail || d.MS != 210250 || d.Apps["code"] != 60000 || d.Apps["browser"] != 90000 ||
		d.Switches != 1 || d.Longest != 90000 || d.Hours[0] != 210000 || d.Hours[23] != 250 {
		t.Fatalf("%+v", d)
	}
	start := float64(time.Date(2025, 1, 5, 0, 0, 0, 0, time.UTC).UnixMilli())
	timeline := report(t, path, rpc("timeline", date, date, "UTC", 0))
	if !timeline.Detail || len(timeline.Intervals) != 4 || timeline.Labels["code"] != "code" ||
		!slices.Equal(timeline.Intervals[0], []any{start, start + 60000, "code"}) ||
		!slices.Equal(timeline.Intervals[3], []any{start + 86400000 - 250, start + 86400000, "late"}) {
		t.Fatalf("%+v", timeline)
	}
	r := report(t, path, rpc("intervals", date, date, "UTC", 0))
	if len(r.Labels) != 0 || len(r.Intervals) != 3 || !slices.Equal(r.Intervals[0], []any{start, start + 150000}) {
		t.Fatalf("%+v", r)
	}
}

func TestLocalHoursAcrossOffsetChanges(t *testing.T) {
	path, db := fixture(t)
	for _, c := range []struct {
		zone, date, start, end string
		minutes, hour, bin     int64
	}{
		{"America/New_York", "2025-03-09", "2025-03-09T05:00:00Z", "2025-03-10T04:00:00Z", 23 * 60, 2, 0},
		{"America/New_York", "2025-11-02", "2025-11-02T04:00:00Z", "2025-11-03T05:00:00Z", 25 * 60, 1, 120},
		{"Australia/Lord_Howe", "2025-10-05", "2025-10-04T13:30:00Z", "2025-10-05T13:00:00Z", 23*60 + 30, 2, 30},
		{"America/Sao_Paulo", "2018-11-04", "2018-11-04T03:00:00Z", "2018-11-05T02:00:00Z", 23 * 60, 0, 0},
	} {
		sample(t, db, c.start, c.end, nil, "app")
		d := report(t, path, rpc("day", c.date, c.date, c.zone, 0)).Days[0]
		var total int64
		for _, v := range d.Hours {
			total += v
		}
		if !d.Detail || d.MS != c.minutes*60000 || d.MS != total || d.Hours[c.hour] != c.bin*60000 {
			t.Errorf("%+v", d)
		}
	}
}

func TestIndependentArchivesCoverageAndMissingDays(t *testing.T) {
	path, db := fixture(t)
	execSQL(t, db, `
	INSERT INTO history_maintenance VALUES(1,'2025-03-03T00:00:00+05:30',1);
	INSERT INTO network_maintenance VALUES(1,'2025-03-05T00:00:00+05:30',2);
	INSERT INTO activity_daily_summaries VALUES('2025-03-01','editor',1.125,1);
	INSERT INTO network_daily_summaries VALUES('2025-03-01','editor','Editor','app',45,66);
	INSERT INTO network_daily_coverage VALUES('2025-03-02',500),('2025-03-03',0);`)
	sample(t, db, "2025-03-01T01:00:00+05:30", "2025-03-01T01:00:02+05:30", nil, "editor")
	sample(t, db, "2025-03-02T23:59:00+05:30", "2025-03-03T00:00:15+05:30", nil, "shell")
	start := time.Date(2025, 3, 1, 0, 0, 0, 0, time.FixedZone("IST", 19800)).Unix()
	execSQL(t, db, `INSERT INTO network_samples VALUES(?, 'editor','Editor','system',2,3),
		(?, 'editor','Editor','app',1,2), (?, 'shell','Shell','app',4,5)`,
		start, start+1, start+3*86400)
	execSQL(t, db, `INSERT INTO network_coverage VALUES(?,?)`, start+2*86400+1, start+4*86400+1)
	r := report(t, path, rpc("summary", "2025-03-01", "2025-03-06", "Asia/Kolkata", 0))
	if len(r.Days) != 6 {
		t.Fatal(r)
	}
	a, b, c, d, e, f := r.Days[0], r.Days[1], r.Days[2], r.Days[3], r.Days[4], r.Days[5]
	if !a.Available || !b.Available || !c.Available || d.Available || e.Available || f.Available {
		t.Fatal("activity coverage must include archived totals and exclude network-only days")
	}
	if a.Detail || a.MS != 3125 || a.Hours[1] != 2000 || a.Apps["editor"] != 3125 || a.RX != 48 || a.TX != 71 ||
		a.Traffic["editor"] != [2]int64{48, 71} || !a.Network || r.Labels["editor"] != "Editor" ||
		b.Detail || !b.Network || b.RX != 0 || b.MS != 60000 || !c.Detail || !c.Network || c.MS != 15000 ||
		c.RX != 0 || d.RX != 4 || d.Detail || !e.Network || f.Detail || f.Network {
		t.Fatalf("%+v", r)
	}
	for _, kind := range []string{"intervals", "timeline"} {
		if report(t, path, rpc(kind, "2025-03-01", "2025-03-03", "Asia/Kolkata", 0)).Detail {
			t.Fatal("archive reported as detailed")
		}
		if report(t, path, rpc(kind, "2025-03-03", "2025-03-04", "Asia/Kolkata", 0)).Detail {
			t.Fatal("gap reported as detailed")
		}
	}
	utc := report(t, path, rpc("day", "2025-03-01", "2025-03-01", "UTC", 0)).Days[0]
	if utc.Available || utc.Detail || utc.Network || utc.MS != 0 || utc.RX != 0 {
		t.Fatal("misattributed IST summary", utc)
	}
}

func TestTopAppsAndNetworkConserveTotals(t *testing.T) {
	path, db := fixture(t)
	date := "2025-01-01"
	for i := 1; i <= 16; i++ {
		id := fmt.Sprintf("app%d", i)
		execSQL(t, db, `INSERT INTO activity_daily_summaries VALUES(?,?,?,1)`, date, id, i)
		execSQL(t, db, `INSERT INTO network_daily_summaries VALUES(?,?,?,'app',?,?)`, date, id, id, i, 2*i)
	}
	r := report(t, path, rpc("day", date, date, "Asia/Kolkata", 0))
	d := r.Days[0]
	if d.MS != 136000 || len(d.Apps) != 13 || d.Apps["#other"] != 10000 || d.Apps["app16"] != 16000 ||
		len(d.Traffic) != 11 || d.Traffic["#other"] != [2]int64{21, 42} || d.TX != 272 || d.RX != 136 || r.Labels["app1"] != "" {
		t.Fatal(r)
	}
}

func TestPaginationAndByteBudget(t *testing.T) {
	path, db := fixture(t)
	execSQL(t, db, `
	WITH RECURSIVE ticks(i) AS (SELECT 0 UNION ALL SELECT i+1 FROM ticks WHERE i<1049)
	INSERT INTO activity_samples(sampled_at,ended_at,app_class,window_title,window_full)
	SELECT strftime('%Y-%m-%dT%H:%M:%SZ',1735689600+i*2,'unixepoch'),
	       strftime('%Y-%m-%dT%H:%M:%SZ',1735689601+i*2,'unixepoch'),
	       printf('app%04d',i)||?, '', '' FROM ticks`, strings.Repeat("<", 90))
	for _, kind := range []string{"timeline", "intervals"} {
		cursor := 0
		for {
			r := report(t, path, rpc(kind, "2025-01-01", "2025-01-01", "UTC", cursor))
			if len(r.Intervals) > 1024 || len(r.Intervals) == 0 || r.Next != cursor+len(r.Intervals) {
				t.Fatal("invalid cursor", cursor, r.Next)
			}
			for i, v := range r.Intervals {
				if v[0] != float64(1735689600000+2000*(cursor+i)) {
					t.Fatal("page skipped or duplicated a session", i, v)
				}
			}
			cursor = r.Next
			if !r.More {
				break
			}
		}
		if cursor != 1050 {
			t.Fatal(cursor)
		}
	}
	n := 0
	for {
		r := report(t, path, rpc("year", "2024-01-01", "2024-12-31", "UTC", n))
		if r.Days[0].Date != time.Date(2024, 1, n+1, 0, 0, 0, 0, time.UTC).Format(time.DateOnly) {
			t.Fatal("incorrect day cursor")
		}
		n += len(r.Days)
		if !r.More {
			break
		}
		if n != r.Next {
			t.Fatal(n, r.Next)
		}
	}
	if n != 366 {
		t.Fatal(n)
	}
}

func TestCancellationAndWALSnapshot(t *testing.T) {
	path, db := fixture(t)
	execSQL(t, db, "PRAGMA journal_mode=WAL")
	sample(t, db, "2025-01-01T18:29:59.500Z", "2025-01-01T18:30:00.250Z", nil, "test")
	raw := rpc("summary", "2025-01-01", "2025-01-02", "Asia/Kolkata", 0)
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	var r response
	if err := json.Unmarshal([]byte(QueryContext(ctx, path, raw)), &r); err != nil || r.Error == "" || r.Days != nil {
		t.Fatal("cancelled request returned history")
	}
	days := report(t, path, raw).Days
	if len(days) != 2 || days[0].MS != 500 || days[1].MS != 250 || !days[0].Detail || !days[1].Detail {
		t.Fatal(days)
	}
}

func TestSkippedDateAndRepeatedMidnight(t *testing.T) {
	path, db := fixture(t)
	sample(t, db, "2011-12-29T10:00:00Z", "2011-12-31T10:00:00Z", nil, "test")
	days := report(t, path, rpc("summary", "2011-12-29", "2011-12-31", "Pacific/Apia", 0)).Days
	if len(days) != 3 || days[0].MS != 86400000 || days[1].MS != 0 || days[1].Detail || days[2].MS != 86400000 {
		t.Fatal(days)
	}
	sample(t, db, "2025-11-02T04:00:00Z", "2025-11-03T05:00:00Z", nil, "test")
	d := report(t, path, rpc("day", "2025-11-02", "2025-11-02", "America/Havana", 0)).Days[0]
	if d.MS != 90000000 || d.Hours[0] != 7200000 {
		t.Fatal(d)
	}
}

func TestEmptyTimelineAndNetworkBoundary(t *testing.T) {
	path, db := fixture(t)
	date := "2025-01-01"
	execSQL(t, db, `INSERT INTO network_samples VALUES
		(1735689599,'a','A','app',1,1),
		(1735689600,'a','A','app',2,2),
		(1735775999,'b','B','system',4,4),
		(1735776000,'b','B','system',8,8)`)
	d := report(t, path, rpc("day", date, date, "UTC", 0)).Days[0]
	if d.Detail || !d.Network || d.RX != 6 || d.TX != 6 {
		t.Fatal(d)
	}
	r := report(t, path, rpc("timeline", date, date, "UTC", 0))
	if r.Detail || r.More || r.Intervals == nil || r.Labels == nil || len(r.Intervals) > 0 {
		t.Fatal(r)
	}
}

// A scan of an input history table grows with all recorded years. Check
// the planner on the desktop schema, allowing SQLite to scan a bounded
// intermediate result when it groups the matching traffic samples.
func TestHistoryTablesUseIndexSeeks(t *testing.T) {
	_, db := fixture(t)
	for _, c := range []struct {
		query  string
		args   []any
		tables []string
	}{
		{activitySQL, []any{"2025-01-01", "2025-01-05", 131073}, []string{"activity_samples"}},
		{archiveSQL, []any{"2025-01-01", "2025-01-05"}, []string{"activity_daily_summaries"}},
		{trafficSQL, []any{0, 86400}, []string{"network_samples"}},
		{archivedTrafficSQL, []any{"2025-01-01"}, []string{"network_daily_summaries"}},
		{coverageSQL, []any{0, 86400, "2025-01-01"}, []string{"network_coverage", "network_daily_coverage"}},
	} {
		rows, err := db.Query("EXPLAIN QUERY PLAN "+c.query, c.args...)
		if err != nil {
			t.Fatal(err)
		}
		var plan string
		for rows.Next() {
			var id, parent, unused int
			var step string
			if err := rows.Scan(&id, &parent, &unused, &step); err != nil {
				t.Fatal(err)
			}
			plan += step + "\n"
		}
		if err := rows.Err(); err != nil {
			t.Fatal(err)
		}
		for _, table := range c.tables {
			if strings.Contains(plan, "SCAN "+table) || !strings.Contains(plan, "SEARCH "+table) {
				t.Fatalf("unbounded read of %s\n%s", table, plan)
			}
		}
	}
}

func TestOnlyChangesTravel(t *testing.T) {
	path, db := fixture(t)
	sample(t, db, "2025-01-01T12:00:00Z", nil, nil, "notes")
	raw := rpc("day", "2025-01-01", "2025-01-01", "UTC", 0)
	get := func(tag string) string { return Query(path, strings.TrimSuffix(raw, "}")+`,"tag":"`+tag+`"}`) }
	var first, second struct{ Tag string }
	body := get("")
	if json.Unmarshal([]byte(body), &first) != nil || len(first.Tag) != 43 {
		t.Fatal("no revision")
	}
	time.Sleep(2 * time.Millisecond)
	short := get(first.Tag)
	if !strings.Contains(short, `"unchanged":true`) || len(short) > 64 || strings.Contains(short, "notes") {
		t.Fatal("repeated report")
	}
	sample(t, db, "2025-01-01T12:02:00Z", nil, nil, "reading")
	change := get(first.Tag)
	if json.Unmarshal([]byte(change), &second) != nil || second.Tag == first.Tag || !strings.Contains(change, "reading") {
		t.Fatal("stale data")
	}
	t.Logf("initial=%d unchanged=%d changed=%d", len(body), len(short), len(change))
}
