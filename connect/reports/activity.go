package reports

import (
	"cmp"
	"database/sql"
	"errors"
	"math"
	"slices"
	"strings"
	"time"
)

// The collector writes ISO text in IST. Imports can have other offsets and
// fractional precision, so a lexical timestamp order isn't an instant order.
// Include all possible local date spellings, then check instants in Go. The
// second, disjoint seek uses the desktop's partial index for long sessions.
const activitySQL = `
SELECT sampled_at, coalesce(ended_at,last_seen_at), substr(app_class,1,256)
FROM activity_samples INDEXED BY activity_samples_by_start
WHERE sampled_at >= ?1 AND sampled_at < ?2
UNION ALL
SELECT sampled_at, coalesce(ended_at,last_seen_at), substr(app_class,1,256)
FROM activity_samples INDEXED BY activity_samples_crossing_date
WHERE sampled_at < ?1
  AND (substr(ended_at, 1, 10) > substr(sampled_at, 1, 10)
    OR substr(last_seen_at, 1, 10) > substr(sampled_at, 1, 10))
  AND (ended_at >= ?1 OR last_seen_at >= ?1)
LIMIT ?3`

const archiveSQL = `
SELECT substr(app_class,1,256),seconds
FROM activity_daily_summaries WHERE day BETWEEN ? AND ? AND seconds > 0 LIMIT 4097`

type span struct {
	start, end int64
	app        string
}

var errLimit = errors.New("history exceeds report budget")

func timestamp(raw string) (int64, error) {
	if len(raw) == len(time.DateOnly) {
		v, err := time.ParseInLocation(time.DateOnly, raw, ist)
		return v.UnixMilli(), err
	}
	if len(raw) > 10 && raw[10] == ' ' {
		raw = raw[:10] + "T" + raw[11:]
	}
	t, err := time.Parse(time.RFC3339Nano, raw)
	if err != nil {
		t, err = time.ParseInLocation("2006-01-02T15:04:05", raw, ist)
	}
	return t.UnixMilli(), err
}

func appID(id string) string {
	id = strings.TrimSpace(id)
	if id == "" || id == "#other" {
		return "unknown"
	}
	return id
}

func (s *snapshot) activity(stmt *sql.Stmt, start, end int64) ([]span, error) {
	if start >= end {
		return nil, nil
	}
	const maxBatch = 131072
	lo := time.UnixMilli(start).UTC().AddDate(0, 0, -1).Format(time.DateOnly)
	hi := time.UnixMilli(end-1).UTC().AddDate(0, 0, 2).Format(time.DateOnly)
	var spans []span
	var raw, app string
	var until sql.NullString
	read := 0
	err := s.each(stmt, func(rows *sql.Rows) error {
		read++
		if read > maxBatch {
			return errLimit
		}
		if err := rows.Scan(&raw, &until, &app); err != nil {
			return err
		}
		a, err := timestamp(raw)
		if err != nil {
			return err
		}
		b := a + 60000 // legacy minute sample, both interval columns NULL
		if until.Valid {
			b, err = timestamp(until.String)
			if err != nil {
				return err
			}
		}
		if a < end && b > start && b > a {
			spans = append(spans, span{a, min(b, end), appID(app)})
		}
		return nil
	}, lo, hi, maxBatch+1)
	if err != nil {
		return nil, err
	}
	slices.SortStableFunc(spans, func(a, b span) int { return cmp.Compare(a.start, b.start) })
	// Use each millisecond only once if an import or clock adjustment made
	// rows overlap. Adjacent title changes in one app stay one session.
	out := spans[:0]
	for _, v := range spans {
		v.start = max(v.start, start)
		if len(out) > 0 {
			last := &out[len(out)-1]
			if v.start <= last.end && last.app == v.app {
				last.end = max(last.end, v.end)
				continue
			}
			v.start = max(v.start, last.end)
		}
		if v.end > v.start {
			out = append(out, v)
		}
	}
	return out, nil
}

// Walk the same clipped spans for summaries and overlap requests. Buffer
// at most one month of samples, irrespective of the history's total size.
func (s *snapshot) walk(days []period, totals []day, visit func(span)) (bool, error) {
	var cutoff int64
	cut, err := s.prepare("SELECT compacted_before FROM history_maintenance WHERE id=1")
	if err != nil {
		return false, err
	}
	var raw string
	switch err := cut.QueryRowContext(s.ctx).Scan(&raw); err {
	case nil:
		cutoff, err = timestamp(raw)
		if err != nil {
			return false, err
		}
	case sql.ErrNoRows:
		cutoff = math.MinInt64
	default:
		return false, err
	}
	stmt, err := s.prepare(activitySQL)
	if err != nil {
		return false, err
	}
	archive, err := s.prepare(archiveSQL)
	if err != nil {
		return false, err
	}

	all := true
	for at := 0; at < len(days); at += maxDaysPerPage {
		stop := min(at+maxDaysPerPage, len(days))
		spans, err := s.activity(stmt, days[at].start, days[stop-1].end)
		if err != nil {
			return false, err
		}
		if visit != nil {
			for _, v := range spans {
				visit(v)
			}
		}
		for i := at; i < stop; i++ {
			p := days[i]
			if p.start >= p.end {
				all = false
				continue
			}
			var d *day
			if totals != nil {
				d = &totals[i]
			}
			detail := p.start >= cutoff && len(spans) > 0 && spans[0].start < p.end
			// Maintenance runs in batches: archived totals and disjoint raw
			// intervals can coexist on the same date. A cutoff alone does
			// not mean all detail rows have already been summarized.
			count := 0
			err := s.each(archive, func(rows *sql.Rows) error {
				count++
				if count > 4096 {
					return errLimit
				}
				detail = false
				if d == nil || !p.matchesArchive() {
					return nil
				}
				var app string
				var sec float64
				if err := rows.Scan(&app, &sec); err != nil {
					return err
				}
				// Reserve room for the remaining raw portion of the day.
				if sec >= float64(math.MaxInt64-d.MS-(p.end-p.start))/1000 {
					return errLimit
				}
				ms := int64(math.Round(sec * 1000))
				d.Apps[appID(app)] += ms
				d.MS += ms
				return nil
			}, archiveDate(p.start), archiveDate(p.end-1))
			if err != nil {
				return false, err
			}
			all = all && detail
			var previous span
			for len(spans) > 0 && spans[0].start < p.end {
				v := spans[0]
				v.start = max(v.start, p.start)
				v.end = min(v.end, p.end)
				if d != nil {
					d.add(v, previous, s.loc)
				}
				previous = v
				if spans[0].end <= p.end {
					spans = spans[1:]
				} else {
					break
				}
			}
			if d != nil {
				d.Detail = detail
			}
		}
	}
	return all, nil
}

func archiveDate(ms int64) string {
	return time.UnixMilli(ms).In(ist).Format(time.DateOnly)
}

func (p period) matchesArchive() bool {
	// A daily IST total cannot be redistributed across another zone's
	// midnight. Only include it if its exact boundaries were requested.
	return (p.start+19800000)%86400000 == 0 && p.end-p.start == 86400000
}

func (d *day) add(v, prev span, loc *time.Location) {
	ms := v.end - v.start
	d.MS += ms
	d.Apps[v.app] += ms
	d.Longest = max(d.Longest, ms)
	if prev.app != "" && v.app != prev.app && v.start-prev.end <= 300000 {
		d.Switches++
	}
	for t := v.start; t < v.end; {
		local := time.UnixMilli(t).In(loc)
		boundary := t + 3600000 - int64(local.Minute()*60000+local.Second()*1000+local.Nanosecond()/1e6)
		// A transition may occur part way through an hour (Lord Howe).
		if _, change := local.ZoneBounds(); !change.IsZero() && change.UnixMilli() > t {
			boundary = min(boundary, change.UnixMilli())
		}
		next := min(boundary, v.end)
		d.Hours[local.Hour()] += next - t
		t = next
	}
}
