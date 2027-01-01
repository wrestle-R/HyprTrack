package reports

import (
	"context"
	"database/sql"
)

// Wrapped shows daily download and upload totals. Sorting millions of
// samples by app would compute rankings the story never uses.
type wrappedTraffic struct {
	bounds, contiguous, byTime *sql.Stmt
}

func (s *snapshot) prepareWrappedTraffic() (*wrappedTraffic, error) {
	// Count only the time index entries, stopping at the overflow sentinel.
	bounds, err := s.prepare(`
SELECT count(*), coalesce(min(rowid),0), coalesce(max(rowid),0)
FROM (SELECT rowid FROM network_samples
      WHERE sampled_at >= ?1 AND sampled_at < ?2 LIMIT 250001)`)
	if err != nil {
		return nil, err
	}

	// The collector normally appends a day's samples in one run. Seeking
	// once by rowid avoids a separate table lookup for each index entry.
	contiguous, err := s.prepare(`
SELECT sum(rx_bytes), sum(tx_bytes)
FROM network_samples NOT INDEXED
WHERE rowid BETWEEN ?3 AND ?4 AND sampled_at >= ?1 AND sampled_at < ?2`)
	if err != nil {
		return nil, err
	}
	byTime, err := s.prepare(`
SELECT sum(rx_bytes), sum(tx_bytes)
FROM network_samples WHERE sampled_at >= ?1 AND sampled_at < ?2`)
	if err != nil {
		return nil, err
	}
	return &wrappedTraffic{bounds, contiguous, byTime}, nil
}

func (w *wrappedTraffic) read(ctx context.Context, d *day, start, end int64) error {
	var n int
	var lo, hi, rx, tx int64
	if err := w.bounds.QueryRowContext(ctx, start, end).Scan(&n, &lo, &hi); err != nil {
		return err
	}
	if n == 0 {
		return nil
	}
	if n > 250000 {
		return errLimit
	}

	// Both statements use the same snapshot. Distinct integer rowids
	// spanning exactly n positions fill that whole range. Subtract unsigned
	// so negative rowids and a gap wider than MaxInt64 are safe.
	var row *sql.Row
	if uint64(hi)-uint64(lo) == uint64(n-1) {
		row = w.contiguous.QueryRowContext(ctx, start, end, lo, hi)
	} else {
		row = w.byTime.QueryRowContext(ctx, start, end)
	}
	if err := row.Scan(&rx, &tx); err != nil {
		return err
	}
	return d.addBytes(rx, tx)
}
