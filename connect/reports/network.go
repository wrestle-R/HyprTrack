package reports

import (
	"database/sql"
	"math"
	"time"
)

// Bound the input to the grouping step as well as its output. The extra
// row is an overflow sentinel. Never return silently truncated totals.
const trafficSQL = `
SELECT substr(app_id,1,256),substr(min(app_name),1,256),
       sum(rx_bytes),sum(tx_bytes),count(*)
FROM (SELECT app_id,app_name,rx_bytes,tx_bytes FROM network_samples
      WHERE sampled_at >= ?1 AND sampled_at < ?2 LIMIT 250001)
GROUP BY app_id LIMIT 4097`

const archivedTrafficSQL = `
SELECT substr(app_id,1,256),substr(app_name,1,256),rx_bytes,tx_bytes,1
FROM network_daily_summaries WHERE day=? LIMIT 4097`

// A covered interval with no packets means measured zero. The long-interval
// branch uses the same partial index and disjoint split as network.rs.
const coverageSQL = `
SELECT EXISTS (
 SELECT 1 FROM network_coverage
 WHERE started_at >= ?1 - 86400 AND started_at < ?2
   AND ended_at > ?1 AND ended_at > started_at
 UNION ALL
 SELECT 1 FROM network_coverage INDEXED BY network_long_coverage
 WHERE started_at < ?1 - 86400 AND ended_at > ?1 AND ended_at > started_at + 86400
 UNION ALL
 SELECT 1 FROM network_daily_coverage WHERE day=?3 AND observed_seconds>0
)`

func (d *day) addBytes(rx, tx int64) error {
	if rx < 0 || tx < 0 || rx > math.MaxInt64-d.RX || tx > math.MaxInt64-d.TX {
		return errLimit
	}
	d.RX += rx
	d.TX += tx
	d.Network = true
	return nil
}

func (s *snapshot) network(days []period, totals []day, totalsOnly bool) error {
	var samples *sql.Stmt
	var wrapped *wrappedTraffic
	var err error
	if totalsOnly {
		wrapped, err = s.prepareWrappedTraffic()
	} else {
		samples, err = s.prepare(trafficSQL)
	}
	if err != nil {
		return err
	}
	archive, err := s.prepare(archivedTrafficSQL)
	if err != nil {
		return err
	}
	coverage, err := s.prepare(coverageSQL)
	if err != nil {
		return err
	}

	for i, p := range days {
		if p.start >= p.end {
			continue
		}
		d := &totals[i]
		count, groups := 0, 0
		add := func(rows *sql.Rows) error {
			var app, label string
			var rx, tx int64
			var n int
			if err := rows.Scan(&app, &label, &rx, &tx, &n); err != nil {
				return err
			}
			count += n
			groups++
			if count > 250000 || groups > 4096 {
				return errLimit
			}
			if err := d.addBytes(rx, tx); err != nil || totalsOnly {
				return err
			}
			app = appID(app)
			t := d.Traffic[app]
			d.Traffic[app] = [2]int64{t[0] + rx, t[1] + tx}
			if _, ok := d.names[app]; !ok && label != "" {
				d.names[app] = label
			}
			return nil
		}
		// Samples use integral Unix seconds. Include second zero at the
		// start and exclude any sample at the following midnight.
		start, end := time.UnixMilli(p.start).Unix(), time.UnixMilli(p.end-1).Unix()+1
		if totalsOnly {
			if err := wrapped.read(s.ctx, d, start, end); err != nil {
				return err
			}
		} else if err := s.each(samples, add, start, end); err != nil {
			return err
		}
		var date any
		if p.matchesArchive() {
			date = archiveDate(p.start)
			count, groups = 0, 0
			if err := s.each(archive, add, date); err != nil {
				return err
			}
		}
		if !d.Network {
			if err := coverage.QueryRowContext(s.ctx, start, end, date).Scan(&d.Network); err != nil {
				return err
			}
		}
	}
	return nil
}
