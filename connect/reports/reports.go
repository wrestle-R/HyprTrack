// Package reports serves bounded Connect v1 analytics from a desktop snapshot.
// The transport authenticates and authorizes the peer before calling Query.
// Only the host supplies the database path. The request never supplies SQL.
package reports

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"time"
	_ "time/tzdata" // Windows installations may lack an IANA zone database.

	_ "modernc.org/sqlite"
)

const (
	maxPage        = 96 << 10
	maxIntervals   = 1024
	maxDaysPerPage = 31
	maxRows        = 1_000_000
	invalid        = `{"error":"invalid request"}`
	unavailable    = `{"error":"history unavailable"}`
)

var ist = time.FixedZone("IST", 19800)

// DatabasePath mirrors collector_database_path in the desktop application.
// Resolving the path never creates the directory or opens any files.
func DatabasePath() (string, error) {
	var dir string
	switch runtime.GOOS {
	case "linux":
		dir = filepath.Join(os.Getenv("HOME"), ".local", "bin", "hyprtrack", "collector")
	case "darwin":
		dir = filepath.Join(os.Getenv("HOME"), "Library", "Application Support", "com.hyprtrack.desktop")
	case "windows":
		dir = filepath.Join(os.Getenv("LOCALAPPDATA"), "com.hyprtrack.desktop")
	}
	if !filepath.IsAbs(dir) {
		return "", errors.New("desktop data directory unavailable")
	}
	return filepath.Join(dir, "hyprtrack.db"), nil
}

type request struct {
	Tag     *string `json:"tag,omitempty"`
	V       int     `json:"v"`
	Kind    string  `json:"kind"`
	From    string  `json:"from"`
	Through string  `json:"through"`
	Zone    string  `json:"zone"`
	Cursor  int     `json:"cursor"`
}

type period struct {
	date       string
	start, end int64 // half-open Unix milliseconds, clipped to the snapshot
}

// Find the first instant whose local date is at least the requested date.
// Checking the actual offset periods handles ambiguous or nonexistent
// midnight and a date skipped entirely by a change of time zone.
func midnight(date time.Time, loc *time.Location) int64 {
	cursor := date.Add(-24 * time.Hour)
	for {
		local := cursor.In(loc)
		_, offset := local.Zone()
		_, until := local.ZoneBounds()
		candidate := date.Add(-time.Duration(offset) * time.Second)
		if candidate.Before(cursor) {
			candidate = cursor
		}
		if !until.After(cursor) || candidate.Before(until) {
			return candidate.UnixMilli()
		}
		cursor = until
	}
}

func (q *request) parse(raw string, now int64) ([]period, *time.Location) {
	if len(raw) > 1024 {
		return nil, nil
	}
	dec := json.NewDecoder(strings.NewReader(raw))
	dec.DisallowUnknownFields()
	if dec.Decode(q) != nil || dec.Decode(new(any)) != io.EOF || q.V != 1 ||
		q.Tag != nil && len(*q.Tag) > 43 || q.Cursor < 0 || q.Cursor > maxRows || q.Zone == "" || q.Zone == "Local" ||
		len(q.Zone) > 100 || strings.ContainsAny(q.Zone, ".\\\x00") {
		return nil, nil
	}
	first, e1 := time.Parse(time.DateOnly, q.From)
	last, e2 := time.Parse(time.DateOnly, q.Through)
	if e1 != nil || e2 != nil || last.Before(first) || !last.Before(first.AddDate(0, 0, 366)) {
		return nil, nil
	}
	n := int(last.Sub(first)/(24*time.Hour)) + 1
	switch q.Kind {
	case "day", "summary", "year", "wrapped":
		if q.Cursor >= n || q.Kind == "day" && n != 1 || q.Kind == "summary" && n > maxDaysPerPage ||
			q.Kind == "wrapped" && (q.Cursor == 0 || n <= maxDaysPerPage) {
			return nil, nil
		}
		first = first.AddDate(0, 0, q.Cursor)
		n -= q.Cursor
	case "timeline", "intervals":
	default:
		return nil, nil
	}
	loc, err := time.LoadLocation(q.Zone)
	if err != nil {
		return nil, nil
	}
	days := make([]period, n)
	start := midnight(first, loc)
	for i := range days {
		date := first.AddDate(0, 0, i)
		end := midnight(date.AddDate(0, 0, 1), loc)
		days[i] = period{date.Format(time.DateOnly), start, min(end, now)}
		start = end
	}
	return days, loc
}

// Query opens a fresh read-only snapshot so compaction cannot count a row
// both before and after it moves into a daily summary. Do not use immutable=1:
// a live collector may have uncheckpointed WAL transactions.
func Query(path, raw string) string {
	return QueryContext(context.Background(), path, raw)
}

// QueryContext also interrupts SQLite work when the peer cancels a request
// or disconnects. Keep a local deadline even when the transport has none.
func QueryContext(parent context.Context, path, raw string) string {
	if parent.Err() != nil || path == "" {
		return unavailable
	}
	now := time.Now().UnixMilli()
	var q request
	days, loc := q.parse(raw, now)
	if loc == nil {
		return invalid
	}
	path, err := filepath.Abs(path)
	if err != nil {
		return unavailable
	}
	path = filepath.ToSlash(path)
	if runtime.GOOS == "windows" && !strings.HasPrefix(path, "/") {
		path = "/" + path
	}
	u := url.URL{Scheme: "file", Path: path, RawQuery: "mode=ro&_pragma=query_only(1)&_pragma=trusted_schema(0)&_pragma=temp_store(memory)&_pragma=busy_timeout(300)"}
	db, err := sql.Open("sqlite", u.String())
	if err != nil {
		return unavailable
	}
	defer db.Close()
	ctx, cancel := context.WithTimeout(parent, 5*time.Second)
	defer cancel()
	tx, err := db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return unavailable
	}
	defer tx.Rollback()
	s := snapshot{ctx: ctx, tx: tx, loc: loc}
	var result string
	if q.Kind == "timeline" || q.Kind == "intervals" {
		result, err = s.intervals(q, days, now)
	} else {
		result, err = s.summary(q, days, now)
	}
	if err != nil || ctx.Err() != nil || len(result) > maxPage {
		return unavailable
	}
	if q.Tag != nil {
		return conditional(result, now, *q.Tag)
	}
	return result
}

// Include a validator only for clients that ask for one. All successful
// reports start with the same envelope. Exclude only its changing clock,
// never a matching string somewhere in an application name.
func conditional(body string, now int64, previous string) string {
	prefix := `{"v":1,"now":` + strconv.FormatInt(now, 10) + ","
	data, ok := strings.CutPrefix(body, prefix)
	if !ok {
		return body
	}
	digest := sha256.Sum256([]byte(data))
	tag := base64.RawURLEncoding.EncodeToString(digest[:])
	if previous == tag {
		return prefix + `"unchanged":true}`
	}
	result := prefix + `"tag":"` + tag + `",` + data
	if len(result) > maxPage {
		return body
	}
	return result
}

type snapshot struct {
	ctx context.Context
	tx  *sql.Tx
	loc *time.Location
}

// All statements are fixed by the provider. Prepare once per snapshot and
// reuse the day queries for the whole page. The transaction closes them.
func (s *snapshot) prepare(query string) (*sql.Stmt, error) {
	return s.tx.PrepareContext(s.ctx, query)
}

func (s *snapshot) each(stmt *sql.Stmt, visit func(*sql.Rows) error, args ...any) error {
	rows, err := stmt.QueryContext(s.ctx, args...)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		if err := visit(rows); err != nil {
			return err
		}
	}
	return rows.Err()
}
