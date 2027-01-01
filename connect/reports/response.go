package reports

import (
	"cmp"
	"encoding/json"
	"maps"
	"slices"
)

type day struct {
	Date      string              `json:"date"`
	MS        int64               `json:"ms"`
	Hours     [24]int64           `json:"hours"`
	Apps      map[string]int64    `json:"apps"`
	RX        int64               `json:"rx"`
	TX        int64               `json:"tx"`
	Traffic   map[string][2]int64 `json:"traffic"`
	Network   bool                `json:"network"`
	Available bool                `json:"available"`
	Detail    bool                `json:"detail"`
	Longest   int64               `json:"longest"`
	Switches  int                 `json:"switches"`
	names     map[string]string
}

func trim[V any](entries map[string]V, limit int, weight func(V) uint64, sum func(V, V) V) {
	if len(entries) <= limit {
		return
	}
	ids := slices.Sorted(maps.Keys(entries))
	slices.SortStableFunc(ids, func(a, b string) int {
		return cmp.Compare(weight(entries[b]), weight(entries[a]))
	})
	var other V
	for _, id := range ids[limit:] {
		other = sum(other, entries[id])
		delete(entries, id)
	}
	entries["#other"] = other
}

func (d *day) rank() {
	trim(d.Apps, 12, func(n int64) uint64 { return uint64(n) }, func(a, b int64) int64 { return a + b })
	trim(d.Traffic, 10, func(n [2]int64) uint64 { return uint64(n[0]) + uint64(n[1]) },
		func(a, b [2]int64) [2]int64 { return [2]int64{a[0] + b[0], a[1] + b[1]} })
}

type summaryReply struct {
	V             int               `json:"v"`
	Now           int64             `json:"now"`
	Zone          string            `json:"zone"`
	Days          []day             `json:"days"`
	Labels        map[string]string `json:"labels"`
	More          bool              `json:"more"`
	Next          int               `json:"next,omitempty"`
	WrappedTotals bool              `json:"wrappedTotals,omitempty"`
}

func (s *snapshot) summary(q request, periods []period, now int64) (string, error) {
	days := make([]day, min(len(periods), maxDaysPerPage))
	for i := range days {
		days[i] = day{Date: periods[i].date, Apps: map[string]int64{}, Traffic: map[string][2]int64{}, names: map[string]string{}}
	}
	page := periods[:len(days)]
	if _, err := s.walk(page, days, nil); err != nil {
		return "", err
	}
	if err := s.network(page, days, q.Kind == "wrapped"); err != nil {
		return "", err
	}
	for i := range days {
		// The desktop records activity spans and archived totals. Without
		// either, network coverage alone cannot establish zero screen time.
		days[i].Available = days[i].MS > 0
		days[i].rank()
	}
	return fit(len(days), func(n int) any {
		out := summaryReply{V: 1, Now: now, Zone: q.Zone, Days: days[:n], Labels: map[string]string{}, More: n < len(periods)}
		// The first year page is unchanged for older phones. Only a client
		// reading Wrapped can opt into totals on the following pages.
		out.WrappedTotals = q.Kind == "wrapped" || q.Kind == "year" && q.Cursor == 0 && len(periods) > maxDaysPerPage
		if out.More {
			out.Next = q.Cursor + n
		}
		for _, d := range out.Days {
			for id := range d.Apps {
				if _, ok := out.Labels[id]; !ok {
					out.Labels[id] = id
				}
			}
			for id := range d.Traffic {
				out.Labels[id] = cmp.Or(d.names[id], id)
			}
		}
		if _, ok := out.Labels["#other"]; ok {
			out.Labels["#other"] = "Other"
		}
		return out
	})
}

type intervalReply struct {
	V         int                `json:"v"`
	Now       int64              `json:"now"`
	Detail    bool               `json:"detail"`
	Intervals [][]any            `json:"intervals"`
	Labels    *map[string]string `json:"labels,omitempty"`
	More      bool               `json:"more"`
	Next      int                `json:"next"`
}

func (s *snapshot) intervals(q request, days []period, now int64) (string, error) {
	timeline := q.Kind == "timeline"
	page := make([]span, 0, maxIntervals)
	count := 0
	var pending span
	flush := func() {
		if pending.end <= pending.start {
			return
		}
		if count >= q.Cursor && len(page) < maxIntervals {
			page = append(page, pending)
		}
		count++
	}
	detail, err := s.walk(days, nil, func(v span) {
		if pending.end == v.start && pending.start < pending.end && (!timeline || v.app == pending.app) {
			pending.end = v.end
			return
		}
		flush()
		pending = v
	})
	if err != nil {
		return "", err
	}
	flush()
	if q.Cursor > count || count > maxRows {
		return invalid, nil
	}
	return fit(len(page), func(n int) any {
		out := intervalReply{V: 1, Now: now, Detail: detail, Intervals: make([][]any, n), More: q.Cursor+n < count, Next: q.Cursor + n}
		var labels map[string]string
		if timeline {
			labels = map[string]string{}
			out.Labels = &labels
		}
		for i, v := range page[:n] {
			if timeline {
				out.Intervals[i] = []any{v.start, v.end, v.app}
				labels[v.app] = v.app
			} else {
				out.Intervals[i] = []any{v.start, v.end}
			}
		}
		return out
	})
}

// Measure encoded bytes, including escapes and the page-local labels.
// Shorten a page for unusually long identifiers without skipping any rows.
func fit(n int, build func(int) any) (string, error) {
	for {
		data, err := json.Marshal(build(n))
		if err != nil {
			return "", err
		}
		if len(data) <= maxPage {
			return string(data), nil
		}
		if n <= 1 {
			return "", errLimit
		}
		n /= 2
	}
}
