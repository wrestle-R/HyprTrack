use chrono::{
    DateTime, Datelike, Duration, FixedOffset, NaiveDate, NaiveDateTime, TimeZone, Timelike, Utc,
};
use rusqlite::{Connection, OpenFlags};
use serde::Serialize;
use std::collections::BTreeMap;

#[derive(Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Wrapped {
    year: i32,
    days: BTreeMap<NaiveDate, f64>,
    apps: BTreeMap<String, f64>,
    hours: [f64; 24],
    detail_days: usize,
    rx: f64,
    tx: f64,
}

impl Wrapped {
    fn add(&mut self, day: NaiveDate, app: &str, seconds: f64) {
        if seconds <= 0.0 || day.year() != self.year {
            return;
        }
        *self.days.entry(day).or_default() += seconds;
        *self.apps.entry(app.to_owned()).or_default() += seconds;
    }
}

fn parse(text: &str, zone: FixedOffset) -> Option<DateTime<FixedOffset>> {
    DateTime::parse_from_rfc3339(text)
        .map(|t| t.with_timezone(&zone))
        .ok()
        .or_else(|| {
            NaiveDateTime::parse_from_str(text, "%Y-%m-%dT%H:%M:%S%.f")
                .ok()?
                .and_local_timezone(zone)
                .single()
        })
}

// Archived records preserve app classes and days, but cannot reconstruct
// time of day. Only closed or checkpointed detail contributes to the clock.
pub fn read(path: &str) -> rusqlite::Result<Wrapped> {
    let db = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_ONLY)?;
    db.execute_batch("BEGIN DEFERRED")?;
    let zone = FixedOffset::east_opt(19800).unwrap();
    let now = Utc::now().with_timezone(&zone);
    let year = now.year();
    let start = zone.with_ymd_and_hms(year, 1, 1, 0, 0, 0).unwrap();
    let mut result = Wrapped {
        year,
        ..Default::default()
    };
    let bounds = [start.date_naive().to_string(), now.date_naive().to_string()];
    let mut archive = db.prepare(
        "SELECT day, app_class, seconds FROM activity_daily_summaries WHERE day BETWEEN ? AND ?",
    )?;
    let mut rows = archive.query([&bounds[0], &bounds[1]])?;
    while let Some(row) = rows.next()? {
        if let Ok(day) = row.get::<_, String>(0)?.parse() {
            result.add(day, &row.get::<_, String>(1)?, row.get(2)?);
        }
    }
    let mut detailed = std::collections::BTreeSet::new();
    let mut statement = db.prepare("SELECT sampled_at, coalesce(ended_at,last_seen_at),app_class FROM activity_samples WHERE sampled_at >= ? OR coalesce(ended_at,last_seen_at) >= ?")?;
    let lower = (start - Duration::days(1)).date_naive().to_string();
    let mut rows = statement.query([&lower, &lower])?;
    while let Some(row) = rows.next()? {
        let Some(mut t) = parse(&row.get::<_, String>(0)?, zone) else {
            continue;
        };
        let end = match row.get::<_, Option<String>>(1)? {
            Some(s) => match parse(&s, zone) {
                Some(end) => end,
                None => continue,
            },
            None => t + Duration::minutes(1),
        }
        .min(now);
        t = t.max(start);
        let app: String = row.get(2)?;
        while t < end {
            let next = (t
                .date_naive()
                .and_hms_opt(t.hour(), 0, 0)
                .unwrap()
                .and_local_timezone(zone)
                .unwrap()
                + Duration::hours(1))
            .min(end);
            let seconds = (next - t).num_microseconds().unwrap() as f64 / 1e6;
            result.add(t.date_naive(), &app, seconds);
            result.hours[t.hour() as usize] += seconds;
            detailed.insert(t.date_naive());
            t = next;
        }
    }
    result.detail_days = detailed.len();
    (result.rx, result.tx) = db.query_row(
        "SELECT total(rx_bytes), total(tx_bytes) FROM network_daily_summaries
         WHERE day BETWEEN ? AND ?",
        [&bounds[0], &bounds[1]],
        |r| Ok((r.get(0)?, r.get(1)?)),
    )?;
    let (rx, tx): (f64, f64) = db.query_row(
        "SELECT total(max(rx_bytes,0)), total(max(tx_bytes,0)) FROM network_samples NOT INDEXED
         WHERE sampled_at BETWEEN ? AND ?",
        [start.timestamp(), now.timestamp()],
        |r| Ok((r.get(0)?, r.get(1)?)),
    )?;
    result.rx += rx;
    result.tx += tx;
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn calendar_and_class_totals_agree() {
        let mut result = Wrapped {
            year: 2026,
            ..Default::default()
        };
        for (date, app, secs) in [
            ("2025-12-31", "editor", 55.),
            ("2026-01-01", "editor", 30.),
            ("2026-01-01", "browser", 10.),
            ("2026-01-02", "editor", 20.),
        ] {
            result.add(date.parse().unwrap(), app, secs)
        }
        assert_eq!(result.days.values().sum::<f64>(), 60.);
        assert_eq!(result.apps["editor"], 50.);
        assert_eq!(result.days.len(), 2);
    }
}
